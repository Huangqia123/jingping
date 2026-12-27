package com.huangqia.screencast;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * 镜屏 3.2：后台远控核心。
 *
 * 独立于 MainActivity 持有 WebSocket 中继长连接 + 自动重连 + 心跳 + 远控/文件执行。
 * 由 KeepAliveService 前台守护，Activity 退后台/被系统回收也不影响远控通道；
 * Activity 只负责 UI，通过静态方法读取状态或下发开关。
 */
public final class BackgroundCore implements RelayClient.Callback {
    public interface UiCallback {
        void onCoreControlDone(String suffix);
    }

    private static final String TAG = "MirrorCore";
    private static final String PREF = "camlink";
    private static final String KEY_ON = "remote_on";
    private static final String KEY_CHANNEL = "remote_channel";
    private static final Pattern SHELL_SENSITIVE_RE = Pattern.compile(
            "(?i)(支付密码|锁屏密码|银行卡|信用卡|卡号|CVV|安全码|验证码|支付口令|开屏密码|解锁密码)");

    private static BackgroundCore instance;

    private final Context app;
    private volatile ExecutorService netExec = Executors.newSingleThreadExecutor();
    private final ExecutorService shellExec = Executors.newCachedThreadPool();
    private final ExecutorService fileExec = Executors.newSingleThreadExecutor();
    private final Set<String> ctrlIds = Collections.synchronizedSet(new LinkedHashSet<String>());
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile RelayClient client;
    private volatile boolean running = false;
    private volatile boolean remoteOn = false;
    private volatile String remoteChannel = "accessibility";
    private volatile String subscribedRoom = "";
    private volatile long lastStateAt = 0L;
    private volatile long lastPublishOkAt = 0L;
    private volatile boolean reconnectRequested = false;
    private volatile boolean whitelisted = false;
    private volatile Thread loopThread;
    private volatile WeakReference<UiCallback> uiRef;
    private final ConnectivityManager.NetworkCallback networkCallback =
            new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) { reconnectRequested = true; }
                @Override public void onLost(Network network) { reconnectRequested = true; }
            };

    private BackgroundCore(Context c) {
        this.app = c.getApplicationContext();
        SharedPreferences sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        this.remoteOn = sp.getBoolean(KEY_ON, false);
        String ch = sp.getString(KEY_CHANNEL, "accessibility");
        this.remoteChannel = "adb".equals(ch) ? "adb" : "accessibility";
    }

    public static synchronized BackgroundCore get(Context c) {
        if (instance == null) instance = new BackgroundCore(c);
        return instance;
    }

    public static boolean isRemoteOn() {
        return instance != null && instance.remoteOn;
    }

    public static String getRemoteChannel() {
        return instance == null ? "accessibility" : instance.remoteChannel;
    }

    public static void bindUi(UiCallback cb) {
        if (instance != null) instance.uiRef = cb == null ? null : new WeakReference<>(cb);
    }

    public boolean isConnected() {
        RelayClient c = client;
        return c != null && c.isConnected();
    }

    public static void ensureRunning(Context c) {
        if (c == null) return;
        BackgroundCore b = get(c);
        if (!b.running) { b.start(); return; }
        Thread t = b.loopThread;
        if (t == null || !t.isAlive()) b.restartLoop();
    }

    private synchronized void restartLoop() {
        if (!running) { start(); return; }
        RelayClient old = client;
        client = null;
        if (old != null) { try { old.disconnect(); } catch (Throwable ignored) {} }
        ExecutorService oldExec = netExec;
        if (oldExec != null) { try { oldExec.shutdownNow(); } catch (Throwable ignored) {} }
        netExec = Executors.newSingleThreadExecutor();
        subscribedRoom = "";
        lastPublishOkAt = 0L;
        try { netExec.execute(new Runnable() { @Override public void run() { runLoop(); } }); } catch (Throwable ignored) {}
    }

    /** 由前台服务调用：启动连接循环（幂等）。 */
    public synchronized void start() {
        if (running) return;
        running = true;
        applyPowerWhitelist();
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) cm.registerDefaultNetworkCallback(networkCallback);
        } catch (Throwable e) { Log.w(TAG, "network callback failed", e); }
        try { netExec.execute(new Runnable() { @Override public void run() { runLoop(); } }); } catch (Throwable ignored) {}
    }

    /** ADB/Shizuku 可用时顺手把镜屏加入 Doze 白名单，降低国产 ROM 后台冻结概率；失败不影响功能。 */
    private void applyPowerWhitelist() {
        if (whitelisted) return;
        whitelisted = true;
        try {
            shellExec.execute(new Runnable() { @Override public void run() {
                try {
                    String pkg = app.getPackageName();
                    ShizukuShell.run("dumpsys deviceidle whitelist +" + pkg
                            + " >/dev/null 2>&1; cmd appops set " + pkg
                            + " RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1", 5000L);
                } catch (Throwable ignored) {}
            } });
        } catch (Throwable ignored) {}
    }

    /** 由前台服务 onDestroy 调用。 */
    public synchronized void stop() {
        running = false;
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) cm.unregisterNetworkCallback(networkCallback);
        } catch (Throwable ignored) {}
        RelayClient c = client;
        client = null;
        if (c != null) { try { c.disconnect(); } catch (Throwable ignored) {} }
        try { if (netExec != null && !netExec.isShutdown()) netExec.shutdownNow(); } catch (Throwable ignored) {}
        if (!shellExec.isShutdown()) shellExec.shutdownNow();
        if (!fileExec.isShutdown()) fileExec.shutdownNow();
        synchronized (BackgroundCore.class) {
            if (instance == this) instance = null;
        }
    }

    /** 设置远控开关和启动方式，立即持久化并广播状态。 */
    public void setRemote(boolean on, String channel) {
        SharedPreferences sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String ch = "adb".equals(channel) ? "adb" : "accessibility";
        remoteOn = on;
        if (on) remoteChannel = ch;
        sp.edit().putBoolean(KEY_ON, on).putString(KEY_CHANNEL, remoteChannel).apply();
        publishStateNow();
    }

    public void publishStateNow() {
        publishState(remoteOn);
    }

    private void publishState(boolean on) {
        RelayClient c = client;
        if (c == null || !c.isConnected()) return;
        try {
            String rk = roomKey();
            boolean a11y = RemoteControlService.isReady();
            boolean sh = ShizukuShell.isAuthorized();
            String via = remoteChannel;
            boolean ready = "adb".equals(via) ? sh : a11y;
            JSONObject j = new JSONObject();
            j.put("s", "ctlstate");
            j.put("on", on);
            // acc 兼容旧网页/Agent：表示远控通道已就绪；a11y 才是无障碍真实状态
            j.put("acc", a11y || (on && "adb".equals(via) && sh));
            j.put("a11y", a11y);
            j.put("sh", sh);
            j.put("via", on ? via : "");
            j.put("ready", on && ready);
            j.put("bg", true);
            j.put("room", rk);
            j.put("t", System.currentTimeMillis());
            boolean queued = c.publish("dbt/ctlstate/" + rk, j.toString(), false);
            long now = SystemClock.elapsedRealtime();
            lastStateAt = now;
            if (queued) lastPublishOkAt = now;
        } catch (Throwable ignored) {}
    }

    private void runLoop() {
        loopThread = Thread.currentThread();
        int failCount = 0;
        try {
        while (running) {
            RelayClient c = client;
            boolean connected = false;
            try {
                if (reconnectRequested) {
                    reconnectRequested = false;
                    if (c != null) { try { c.disconnect(); } catch (Throwable ignored) {} }
                    client = null;
                    c = null;
                    subscribedRoom = "";
                    lastPublishOkAt = 0L;
                }
                if (c == null || !c.isConnected()) {
                    subscribedRoom = "";
                    if (c != null) { try { c.disconnect(); } catch (Throwable ignored) {} }
                    RelayClient rc = new RelayClient(RelayConfig.url(app),
                            "bg_" + UUID.randomUUID().toString().substring(0, 8));
                    rc.setCallback(this);
                    client = rc;
                    try {
                        rc.connect(10000L);
                        if (rc.isConnected()) {
                            failCount = 0;
                            connected = true;
                            lastPublishOkAt = SystemClock.elapsedRealtime();
                        } else {
                            failCount++;
                        }
                    } catch (Throwable e) {
                        failCount++;
                        Log.w(TAG, "relay connect failed: " + e.getMessage());
                        if (client == rc) client = null;
                        try { rc.disconnect(); } catch (Throwable ignored) {}
                    }
                } else {
                    connected = true;
                    String rk = roomKey();
                    if (!rk.equals(subscribedRoom)) {
                        String old = subscribedRoom;
                        if (!old.isEmpty()) {
                            try { c.unsubscribe("dbt/ctl/" + old); } catch (Throwable ignored) {}
                        }
                        c.subscribe("dbt/ctl/" + rk, 1);
                        subscribedRoom = rk;
                        publishState(remoteOn);
                    } else if (SystemClock.elapsedRealtime() - lastStateAt >= 1800L) {
                        publishState(remoteOn);
                    }
                    // 15 秒没有任何成功发布：认为连接半死，主动断开重连
                    if (lastPublishOkAt > 0L
                            && SystemClock.elapsedRealtime() - lastPublishOkAt > 15000L) {
                        Log.w(TAG, "publish watchdog timeout, reconnecting");
                        reconnectRequested = true;
                    }
                }
            } catch (Throwable e) {
                Log.w(TAG, "loop error: " + e.getMessage());
            }
            long wait = connected ? 500L : Math.min(5000L, 700L * (1L + Math.min(6, failCount)));
            try { Thread.sleep(wait); } catch (InterruptedException e) { break; }
        }
        } finally {
            if (loopThread == Thread.currentThread()) loopThread = null;
        }
    }

    @Override public void onOpen(boolean reconnect, String url) {
        subscribedRoom = "";
        lastPublishOkAt = SystemClock.elapsedRealtime();
        reconnectRequested = false;
    }

    @Override public void onClosed(String why) {
        // runLoop 会在 500ms 内发现 isConnected=false 并重连
    }

    @Override public void onMessage(String topic, String payload) {
        try {
            String rk = roomKey();
            if (topic == null || !topic.equals("dbt/ctl/" + rk)) return;
            JSONObject o = new JSONObject(payload);
            if ("file".equals(o.optString("s"))) {
                onFileMessage(o);
                return;
            }
            if ("ctl".equals(o.optString("s"))) onControlMessage(o);
        } catch (Throwable ignored) {}
    }

    private void onControlMessage(JSONObject o) {
        String mode = "agent".equals(o.optString("mode")) ? "agent" : "human";
        String a = o.optString("a", "");
        String id = o.optString("id", "");
        long now = System.currentTimeMillis();
        if (id.isEmpty()) id = "noid_" + now;
        if (id.length() > 80) id = id.substring(0, 80);
        synchronized (ctrlIds) {
            if (!ctrlIds.add(id)) return;
            while (ctrlIds.size() > 256) {
                Iterator<String> it = ctrlIds.iterator();
                if (it.hasNext()) { it.next(); it.remove(); } else break;
            }
        }
        if (!remoteOn) return;
        final boolean adbMode = "adb".equals(remoteChannel);
        if (!adbMode && !RemoteControlService.isReady()) {
            publishCtlAck(id, a, false, "无障碍服务未开启", mode);
            return;
        }
        if (adbMode && !ShizukuShell.isAuthorized()) {
            publishCtlAck(id, a, false, "Shizuku ADB 未运行或未授权", mode);
            return;
        }
        if ("sh".equals(a) || "shell".equals(a) || "exec".equals(a)) {
            String cmd = o.optString("cmd", o.optString("command", "")).trim();
            final String guard = validateShellCommand(cmd);
            if (guard != null) {
                publishCtlAck(id, a, false, guard, mode);
                return;
            }
            if (isLockedNow()) {
                publishCtlAck(id, a, false, "设备已锁屏，无法执行 shell", mode);
                return;
            }
            final String fcmd = cmd;
            final long timeout = Math.max(1000L, Math.min(15000L, o.optLong("timeout", 12000L)));
            final String fmode = mode;
            final String fid = id;
            final String fa = a;
            shellExec.execute(new Runnable() {
                @Override public void run() {
                    final ShizukuShell.Result r = ShizukuShell.run(fcmd, timeout);
                    if (r.ok) notifyUi(("agent".equals(fmode) ? "AI Agent" : "真人") + " · shell");
                    String why = r.ok ? null : (r.why.isEmpty() ? "shell 执行失败" : r.why);
                    publishCtlAckFull(fid, fa, r.ok, why, fmode, r.out, r.exitCode);
                }
            });
            return;
        }
        if (adbMode) {
            if (isLockedNow()) {
                publishCtlAck(id, a, false, "设备已锁屏，无法执行远控操作", mode);
                return;
            }
            int[] sz = screenSizePx();
            final AdbControl.Cmd cmd = AdbControl.build(o, sz[0], sz[1], app.getPackageName());
            if (cmd.err != null) {
                publishCtlAck(id, a, false, cmd.err, mode);
                return;
            }
            final String fid = id;
            final String fa = a;
            final String fmode = mode;
            shellExec.execute(new Runnable() {
                @Override public void run() {
                    final ShizukuShell.Result r = ShizukuShell.run(cmd.sh, 12000);
                    if (r.ok) notifyUi(("agent".equals(fmode) ? "AI Agent" : "真人") + " · " + fa);
                    String why = r.ok ? null : (r.why.isEmpty() ? "ADB 指令执行失败" : r.why);
                    publishCtlAck(fid, fa, r.ok, why, fmode);
                }
            });
            return;
        }
        String err = RemoteControlService.execute(o);
        boolean ok = err == null;
        if (ok) notifyUi(("agent".equals(mode) ? "AI Agent" : "真人") + " · " + a);
        publishCtlAck(id, a, ok, err, mode);
    }

    private void onFileMessage(final JSONObject o) {
        if (!remoteOn) return;
        final String fid = o.optString("id", "");
        if (isLockedNow()) {
            if (o.optInt("seq", -1) == 0) publishFileAck(fid, false, "设备已锁屏，无法接收文件", null);
            return;
        }
        fileExec.execute(new Runnable() {
            @Override public void run() {
                final FileReceiver.Result r = FileReceiver.accept(app, o);
                if (r == null || !r.done) return;
                if (r.ok) {
                    notifyUi("AI Agent · 文件");
                    publishFileAck(r.id, true, null, r.path == null ? "" : r.path);
                } else {
                    publishFileAck(r.id, false, r.why, null);
                }
            }
        });
    }

    private void notifyUi(final String suffix) {
        final WeakReference<UiCallback> ref = uiRef;
        final UiCallback cb = ref == null ? null : ref.get();
        if (cb == null) return;
        mainHandler.post(new Runnable() { @Override public void run() {
            try { cb.onCoreControlDone(suffix); } catch (Throwable ignored) {}
        } });
    }

    private String validateShellCommand(String cmd) {
        if (cmd == null || cmd.trim().isEmpty()) return "shell 命令不能为空";
        String c = cmd.trim();
        if (c.length() > 2000) return "命令太长（上限 2000 字符）";
        if (SHELL_SENSITIVE_RE.matcher(c).find()) {
            return "高危内容已拒绝：不支持支付密码/银行卡/锁屏密码等敏感 shell 命令";
        }
        return null;
    }

    private boolean isLockedNow() {
        try {
            KeyguardManager km = (KeyguardManager) app.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable ignored) { return false; }
    }

    private int[] screenSizePx() {
        try {
            DisplayManager dm = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d != null) {
                DisplayMetrics m = new DisplayMetrics();
                d.getRealMetrics(m);
                if (m.widthPixels > 0 && m.heightPixels > 0) return new int[]{m.widthPixels, m.heightPixels};
            }
        } catch (Throwable ignored) {}
        DisplayMetrics m = app.getResources().getDisplayMetrics();
        return new int[]{m.widthPixels, m.heightPixels};
    }

    private String roomKey() {
        SharedPreferences sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String c = sp.getString("channel", "").trim().toLowerCase();
        if (TextUtils.isEmpty(c)) c = "0813";
        String pwd = sp.getString("room_pwd", "");
        return TextUtils.isEmpty(pwd) ? c : c + "-" + fnv6(pwd);
    }

    private static String fnv6(String pwd) {
        int h = 0x811c9dc5;
        for (int i = 0; i < pwd.length(); i++) {
            h ^= (pwd.charAt(i) & 0xff);
            h *= 0x01000193;
        }
        String hex = Integer.toHexString(h);
        while (hex.length() < 8) hex = "0" + hex;
        return hex.substring(hex.length() - 8);
    }

    private void publishCtlAck(String id, String a, boolean ok, String why, String mode) {
        publishCtlAckFull(id, a, ok, why, mode, null, null);
    }

    private void publishCtlAckFull(String id, String a, boolean ok, String why, String mode,
                                   String out, Integer exitCode) {
        try {
            JSONObject j = new JSONObject();
            j.put("s", "ack");
            j.put("id", id == null ? "" : id);
            j.put("a", a == null ? "" : a);
            j.put("ok", ok);
            j.put("mode", mode == null ? "human" : mode);
            if (!ok && why != null && !why.isEmpty()) j.put("why", why);
            if (out != null || exitCode != null) {
                j.put("out", out == null ? "" : out);
                j.put("code", exitCode == null ? -1 : exitCode.intValue());
            }
            j.put("t", System.currentTimeMillis());
            RelayClient c = client;
            if (c != null && c.isConnected()) c.publish("dbt/ack/" + roomKey(), j.toString(), false);
        } catch (Throwable ignored) {}
    }

    private void publishFileAck(String id, boolean ok, String why, String path) {
        try {
            JSONObject j = new JSONObject();
            j.put("s", "ack");
            j.put("id", id == null ? "" : id);
            j.put("a", "file");
            j.put("ok", ok);
            j.put("mode", "agent");
            if (ok && path != null && !path.isEmpty()) j.put("out", path);
            if (!ok && why != null && !why.isEmpty()) j.put("why", why);
            j.put("t", System.currentTimeMillis());
            RelayClient c = client;
            if (c != null && c.isConnected()) c.publish("dbt/ack/" + roomKey(), j.toString(), false);
        } catch (Throwable ignored) {}
    }
}