package com.huangqia.screencast;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * 镜屏 3.0：WebSocket 中继客户端（替代 Paho MQTT）。
 *
 * 保持和原来 MqttClient 几乎一样的调用姿势：connect / subscribe / unsubscribe /
 * publish / disconnect / isConnected + Callback，底层说 relay.py 的 JSON 文本协议。
 * 不做自动重连——上层原本就有看门狗（MainActivity tick / CastService watchdog），
 * 断开后由上层重新 new RelayClient 连接，逻辑更可控。
 */
public class RelayClient {

    public interface Callback {
        /** 连接建立（reconnect=true 仅表示这是本对象生命周期内的再次连接，正常首次为 false） */
        void onOpen(boolean reconnect, String url);
        void onClosed(String why);
        void onMessage(String topic, String payload);
    }

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)   // 长连接，靠 ping 保活
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build();

    private final String wsUrl;
    private final String clientId;
    private volatile Callback callback;
    private volatile WebSocket ws;
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final AtomicBoolean closingByUser = new AtomicBoolean(false);
    private final AtomicInteger seq = new AtomicInteger(1);
    /** 订阅表：重连（如果将来开启）时可用于补订阅，当前只做记录 */
    private final Set<String> subs = ConcurrentHashMap.newKeySet();

    public RelayClient(String wsUrl, String clientId) {
        this.wsUrl = wsUrl;
        this.clientId = clientId == null ? "" : clientId;
    }

    public void setCallback(Callback cb) { this.callback = cb; }

    public boolean isConnected() { return connected.get() && ws != null; }

    public void subscribe(String topic, int qos) {
        if (topic == null || topic.isEmpty()) return;
        subs.add(topic);
        JSONObject o = new JSONObject();
        try {
            o.put("t", "sub");
            o.put("id", seq.getAndIncrement());
            JSONArray a = new JSONArray();
            a.put(topic);
            o.put("topics", a);
        } catch (Exception ignored) {}
        send(o.toString());
    }

    public void unsubscribe(String topic) {
        if (topic == null || topic.isEmpty()) return;
        subs.remove(topic);
        JSONObject o = new JSONObject();
        try {
            o.put("t", "unsub");
            o.put("id", seq.getAndIncrement());
            JSONArray a = new JSONArray();
            a.put(topic);
            o.put("topics", a);
        } catch (Exception ignored) {}
        send(o.toString());
    }

    /** 发布字符串负载。返回是否成功交给 WebSocket 发送队列（未连接时 false）。 */
    public boolean publish(String topic, String payload, boolean retain) {
        WebSocket c = ws;
        if (c == null || !connected.get()) return false;
        JSONObject o = new JSONObject();
        try {
            o.put("t", "pub");
            o.put("topic", topic);
            o.put("d", payload == null ? "" : payload);
            o.put("retain", retain);
        } catch (Exception e) {
            return false;
        }
        return c.send(o.toString());
    }

    private void send(String text) {
        WebSocket c = ws;
        if (c != null) {
            try { c.send(text); } catch (Throwable ignored) {}
        }
    }

    /**
     * 阻塞式连接，和 Paho mqtt.connect(o) 一样在后台线程调用，最多等 timeoutMs。
     * 失败抛 IOException，便于上层 catch 后显示原因。
     */
    public void connect(long timeoutMs) throws IOException {
        closingByUser.set(false);
        final CountDownLatch openLatch = new CountDownLatch(1);
        final CountDownLatch doneLatch = new CountDownLatch(1);
        final String[] err = {null};

        Request req;
        try {
            req = new Request.Builder().url(wsUrl).build();
        } catch (Exception e) {
            throw new IOException("中继地址无效: " + wsUrl);
        }
        WebSocket nws = HTTP.newWebSocket(req, new WebSocketListener() {
            @Override public void onOpen(WebSocket webSocket, Response response) {
                ws = webSocket;
                connected.set(true);
                openLatch.countDown();
                Callback cb = callback;
                if (cb != null) {
                    try { cb.onOpen(false, wsUrl); } catch (Throwable ignored) {}
                }
            }

            @Override public void onMessage(WebSocket webSocket, String text) {
                if (text == null || text.isEmpty()) return;
                try {
                    JSONObject o = new JSONObject(text);
                    String t = o.optString("t");
                    if (!"msg".equals(t)) return;
                    String topic = o.optString("topic", "");
                    String d = o.optString("d", "");
                    Callback cb = callback;
                    if (cb != null) cb.onMessage(topic, d);
                } catch (Throwable ignored) {}
            }

            @Override public void onClosing(WebSocket webSocket, int code, String reason) {
                try { webSocket.close(1000, null); } catch (Throwable ignored) {}
            }

            @Override public void onClosed(WebSocket webSocket, int code, String reason) {
                boolean was = connected.getAndSet(false);
                doneLatch.countDown();
                if (was && !closingByUser.get()) {
                    Callback cb = callback;
                    if (cb != null) {
                        try { cb.onClosed("closed " + code + (reason == null ? "" : " " + reason)); } catch (Throwable ignored) {}
                    }
                }
            }

            @Override public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                boolean was = connected.getAndSet(false);
                String why = t == null ? "unknown" : (t.getClass().getSimpleName()
                        + (t.getMessage() == null ? "" : " " + t.getMessage()));
                if (err[0] == null) err[0] = why;
                openLatch.countDown();
                doneLatch.countDown();
                if (was && !closingByUser.get()) {
                    Callback cb = callback;
                    if (cb != null) {
                        try { cb.onClosed(why); } catch (Throwable ignored) {}
                    }
                }
            }
        });
        this.ws = nws;
        boolean ok;
        try {
            ok = openLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ok = false;
        }
        if (!ok || !connected.get()) {
            closingByUser.set(true);
            try { nws.cancel(); } catch (Throwable ignored) {}
            throw new IOException(err[0] != null ? err[0] : "连接超时（" + wsUrl + "）");
        }
    }

    /** 主动断开：不触发 onClosed 回调（和 Paho 主动 disconnect 行为一致）。 */
    public void disconnect() {
        closingByUser.set(true);
        connected.set(false);
        WebSocket c = ws;
        ws = null;
        if (c != null) {
            try { c.close(1000, "bye"); } catch (Throwable ignored) {}
            try { c.cancel(); } catch (Throwable ignored) {}
        }
    }
}