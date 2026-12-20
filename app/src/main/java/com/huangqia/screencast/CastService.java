package com.huangqia.screencast;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.WindowManager;

import androidx.annotation.Nullable;

import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class CastService extends Service {

    public static final String ACTION_START = "com.huangqia.screencast.START";
    public static final String ACTION_STOP = "com.huangqia.screencast.STOP";
    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";
    public static final String EXTRA_CHANNEL = "channel";

    public static final AtomicInteger SENT = new AtomicInteger(0);
    public static final AtomicLong LAST_TS = new AtomicLong(0);
    public static volatile String LAST_ERR = "无";
    public static volatile boolean ALIVE = false;

    private static final String TAG = "CastService";
    private static final String BROKER = "tcp://broker.emqx.io:1883";
    private static final String NOTIFY_CHANNEL = "cast";
    private static final int OUT_W = 1080;
    private static final int JPEG_QUALITY = 70;
    private static final long FRAME_INTERVAL_MS = 500L;

    private MediaProjection projection;
    private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            LAST_ERR = "系统撤销了屏幕共享（锁屏、切权限或其它录屏抢占）";
            Log.w(TAG, "projection stopped by system");
            ALIVE = false;
            stopForeground(true);
            stopSelf();
        }
    };
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private HandlerThread netThread;
    private Handler netHandler;
    private PowerManager.WakeLock wakeLock;

    private volatile MqttClient mqtt;
    private String topic = "dbt/scr/0813";
    private int outW, outH;
    private Bitmap target;
    private Bitmap padded;
    private boolean frameDirty = true;
    private String cachedDataUrl = null;

    private final Object payloadLock = new Object();
    private String latestPayload = null;

    /** 固定 500ms 一拍：有新图就编码最新画面，没新图就重发上一帧，保证不断流。 */
    private final Runnable frameTick = new Runnable() {
        @Override
        public void run() {
            if (!ALIVE) return;
            long start = SystemClock.uptimeMillis();
            try {
                captureAndPublishOnce();
            } catch (Throwable e) {
                LAST_ERR = "帧: " + e.getClass().getSimpleName() + " " + e.getMessage();
                Log.w(TAG, "frame tick error", e);
            }
            long elapsed = SystemClock.uptimeMillis() - start;
            Handler h = captureHandler;
            if (ALIVE && h != null) {
                h.postDelayed(this, Math.max(0L, FRAME_INTERVAL_MS - elapsed));
            }
        }
    };

    /** 网络线程单飞：始终只发最新一帧，慢网时自动丢旧帧，不堵抓屏线程。 */
    private final Runnable publishTask = new Runnable() {
        @Override
        public void run() {
            String payload;
            synchronized (payloadLock) {
                payload = latestPayload;
            }
            if (payload == null) return;
            try {
                if (mqtt == null || !mqtt.isConnected()) {
                    connectMqttNow();
                }
                MqttClient c = mqtt;
                if (c == null || !c.isConnected()) {
                    LAST_ERR = "MQTT 未连接";
                    return;
                }
                MqttMessage msg = new MqttMessage(payload.getBytes(StandardCharsets.UTF_8));
                msg.setQos(0);
                msg.setRetained(false);
                c.publish(topic, msg);
                int n = SENT.incrementAndGet();
                LAST_TS.set(System.currentTimeMillis());
                if (n == 1) LAST_ERR = "首帧已发出";
            } catch (Throwable e) {
                LAST_ERR = "发布: " + e.getClass().getSimpleName() + " " + e.getMessage();
                Log.w(TAG, "publish failed", e);
                closeMqttQuietly();
            }
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;

        if (ACTION_STOP.equals(intent.getAction())) {
            shutdown();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        String channel = intent.getStringExtra(EXTRA_CHANNEL);
        if (channel != null && channel.trim().length() > 0) {
            topic = "dbt/scr/" + channel.trim();
        }

        startForegroundWithNotification();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (wakeLock == null) {
            // 屏幕共享期间保持屏幕点亮，避免息屏后拿不到帧（也方便远控 / Agent 连续操作）
            wakeLock = pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "screencast:cast");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        }

        int code = intent.getIntExtra(EXTRA_CODE, 0);
        Intent data = (Intent) intent.getParcelableExtra(EXTRA_DATA);
        if (data == null) {
            LAST_ERR = "缺少授权令牌";
            Log.w(TAG, "no projection token");
            stopSelf();
            return START_NOT_STICKY;
        }

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(code, data);
        if (projection == null) {
            LAST_ERR = "系统拒绝创建投影（令牌失效或授权已用）";
            Log.w(TAG, "projection null");
            stopSelf();
            return START_NOT_STICKY;
        }

        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        int screenW = wm.getDefaultDisplay().getWidth();
        int screenH = wm.getDefaultDisplay().getHeight();
        outW = Math.min(OUT_W, screenW);
        outH = (int) Math.round(screenH * (outW / (double) screenW));
        if (outH % 2 != 0) outH++;
        target = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        padded = null;
        cachedDataUrl = null;
        frameDirty = true;
        synchronized (payloadLock) { latestPayload = null; }

        captureThread = new HandlerThread("cast-capture");
        captureThread.start();
        captureHandler = new Handler(captureThread.getLooper());

        netThread = new HandlerThread("cast-net");
        netThread.start();
        netHandler = new Handler(netThread.getLooper());

        projection.registerCallback(projectionCallback, captureHandler);

        ALIVE = true;
        SENT.set(0);
        LAST_TS.set(0);
        LAST_ERR = "启动中";

        connectMqtt();
        startCapture(screenW, screenH);
        startWatchdog();

        return START_STICKY;
    }

    private void startForegroundWithNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    NOTIFY_CHANNEL, "屏幕共享", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("屏幕内容正在共享到相机链路");
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, NOTIFY_CHANNEL)
                : new Notification.Builder(this);
        b.setContentTitle("屏幕共享中")
                .setContentText("内容发往 " + topic)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true);
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    private void connectMqtt() {
        Handler h = netHandler;
        if (h == null) return;
        h.post(new Runnable() {
            @Override public void run() { connectMqttNow(); }
        });
    }

    private void connectMqttNow() {
        if (mqtt != null && mqtt.isConnected()) return;
        closeMqttQuietly();
        MqttClient c = null;
        try {
            String cid = "and_" + UUID.randomUUID().toString().substring(0, 8);
            c = new MqttClient(BROKER, cid, new MemoryPersistence());
            MqttConnectOptions opt = new MqttConnectOptions();
            opt.setAutomaticReconnect(true);
            opt.setCleanSession(true);
            opt.setConnectionTimeout(4);
            opt.setKeepAliveInterval(15);
            c.connect(opt);
            mqtt = c;
            LAST_ERR = "已连接中继";
            Log.i(TAG, "mqtt connected, topic=" + topic);
        } catch (Exception e) {
            LAST_ERR = "MQTT: " + e.getClass().getSimpleName() + " " + e.getMessage();
            Log.e(TAG, "mqtt connect failed", e);
            if (c != null) {
                try { c.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private void closeMqttQuietly() {
        MqttClient old = mqtt;
        mqtt = null;
        if (old == null) return;
        // 强制快速断开，避免网络差时 disconnect() 卡住网络线程
        try { old.disconnectForcibly(0, 100, false); } catch (Throwable ignored) {}
        try { old.close(); } catch (Throwable ignored) {}
    }

    private void startWatchdog() {
        Handler h = netHandler;
        if (h == null) return;
        h.post(new Runnable() {
            @Override
            public void run() {
                if (!ALIVE) return;
                long now = System.currentTimeMillis();
                long last = LAST_TS.get();
                if (last > 0 && now - last > 2000) {
                    LAST_ERR = "超过 2 秒没有发帧";
                }
                if (mqtt == null || !mqtt.isConnected()) {
                    connectMqttNow();
                }
                Handler hh = netHandler;
                if (hh != null && ALIVE) hh.postDelayed(this, 1000);
            }
        });
    }

    private void startCapture(int screenW, int screenH) {
        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2);
        virtualDisplay = projection.createVirtualDisplay(
                "cast-vd", screenW, screenH, getResources().getDisplayMetrics().densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, captureHandler);

        // 不在回调里做重活；固定 500ms 的 frameTick 会 acquireLatestImage 取最新一帧
        imageReader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override public void onImageAvailable(ImageReader reader) {}
        }, captureHandler);

        captureHandler.post(frameTick);
    }

    private void captureAndPublishOnce() {
        if (!ALIVE) return;
        Image image = null;
        try {
            if (imageReader != null) image = imageReader.acquireLatestImage();
        } catch (Throwable ignored) {}
        if (image != null) {
            try {
                Image.Plane plane = image.getPlanes()[0];
                ByteBuffer buffer = plane.getBuffer();
                int pixelStride = plane.getPixelStride();
                int rowStride = plane.getRowStride();
                int imgW = image.getWidth();
                int imgH = image.getHeight();
                int rowPadding = Math.max(0, rowStride - pixelStride * imgW);
                int paddedW = imgW + rowPadding / pixelStride;
                if (padded == null || padded.getWidth() != paddedW || padded.getHeight() != imgH) {
                    if (padded != null) padded.recycle();
                    padded = Bitmap.createBitmap(paddedW, imgH, Bitmap.Config.ARGB_8888);
                }
                buffer.rewind();
                padded.copyPixelsFromBuffer(buffer);
                Canvas canvas = new Canvas(target);
                canvas.drawBitmap(padded, null, new Rect(0, 0, outW, outH), null);
                frameDirty = true;
            } catch (Throwable e) {
                LAST_ERR = "取帧: " + e.getClass().getSimpleName() + " " + e.getMessage();
                Log.w(TAG, "capture error", e);
            } finally {
                try { image.close(); } catch (Throwable ignored) {}
            }
        }

        if ((frameDirty || cachedDataUrl == null) && target != null) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream(160000);
                target.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out);
                String b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                cachedDataUrl = "data:image/jpeg;base64," + b64;
                frameDirty = false;
            } catch (Throwable e) {
                LAST_ERR = "编码: " + e.getClass().getSimpleName() + " " + e.getMessage();
                Log.w(TAG, "encode error", e);
            }
        }

        if (cachedDataUrl != null) {
            long now = System.currentTimeMillis();
            String payload = "{\"s\":\"frame\",\"k\":\"scr\",\"t\":" + now
                    + ",\"w\":" + outW + ",\"h\":" + outH
                    + ",\"d\":\"" + cachedDataUrl + "\"}";
            enqueuePublish(payload);
        }
    }

    private void enqueuePublish(String payload) {
        synchronized (payloadLock) {
            latestPayload = payload;
        }
        Handler h = netHandler;
        if (h == null) return;
        h.removeCallbacks(publishTask);
        h.post(publishTask);
    }

    private void shutdown() {
        ALIVE = false;
        try {
            Handler ch = captureHandler;
            if (ch != null) ch.removeCallbacksAndMessages(null);
            captureHandler = null;
            Handler nh = netHandler;
            if (nh != null) nh.removeCallbacksAndMessages(null);
            netHandler = null;
            if (imageReader != null) {
                imageReader.setOnImageAvailableListener(null, null);
                imageReader.close();
                imageReader = null;
            }
            if (virtualDisplay != null) {
                virtualDisplay.release();
                virtualDisplay = null;
            }
            if (projection != null) {
                try { projection.unregisterCallback(projectionCallback); } catch (Exception ignored) {}
                projection.stop();
                projection = null;
            }
            closeMqttQuietly();
            if (captureThread != null) {
                captureThread.quitSafely();
                captureThread = null;
            }
            if (netThread != null) {
                netThread.quitSafely();
                netThread = null;
            }
            // 不在这里 recycle：captureHandler 可能还有一拍正在用，交给 GC 更安全
            padded = null;
            target = null;
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
                wakeLock = null;
            }
        } catch (Throwable e) {
            Log.w(TAG, "shutdown error", e);
        }
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}