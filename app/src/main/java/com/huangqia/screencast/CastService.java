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
    private HandlerThread worker;
    private Handler workerHandler;
    private MqttClient mqtt;
    private PowerManager.WakeLock wakeLock;

    private String topic = "dbt/scr/0813";
    private long lastPublish = 0;
    private int outW, outH;
    private Bitmap target;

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
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "screencast:cast");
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

        worker = new HandlerThread("cast-worker");
        worker.start();
        workerHandler = new Handler(worker.getLooper());

        projection.registerCallback(projectionCallback, workerHandler);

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
        workerHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (mqtt != null && mqtt.isConnected()) return;
                    String cid = "and_" + UUID.randomUUID().toString().substring(0, 8);
                    mqtt = new MqttClient(BROKER, cid, new MemoryPersistence());
                    MqttConnectOptions opt = new MqttConnectOptions();
                    opt.setAutomaticReconnect(true);
                    opt.setCleanSession(true);
                    opt.setConnectionTimeout(10);
                    opt.setKeepAliveInterval(20);
                    mqtt.connect(opt);
                    LAST_ERR = "已连接中继";
                    Log.i(TAG, "mqtt connected, topic=" + topic);
                } catch (Exception e) {
                    LAST_ERR = "MQTT: " + e.getClass().getSimpleName() + " " + e.getMessage();
                    Log.e(TAG, "mqtt connect failed", e);
                }
            }
        });
    }

    private void startWatchdog() {
        workerHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!ALIVE) return;
                long now = System.currentTimeMillis();
                long last = LAST_TS.get();
                if (last > 0 && now - last > 4000) {
                    LAST_ERR = "超过 4 秒没有出帧";
                }
                if (mqtt == null || !mqtt.isConnected()) {
                    connectMqtt();
                }
                workerHandler.postDelayed(this, 3000);
            }
        });
    }

    private void startCapture(int screenW, int screenH) {
        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2);
        virtualDisplay = projection.createVirtualDisplay(
                "cast-vd", screenW, screenH, getResources().getDisplayMetrics().densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, workerHandler);

        imageReader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override
            public void onImageAvailable(ImageReader reader) {
                Image image = null;
                try {
                    image = reader.acquireLatestImage();
                    if (image == null) return;
                    long now = System.currentTimeMillis();
                    if (now - lastPublish < 400) return;
                    lastPublish = now;
                    publishFrame(image);
                } catch (Throwable e) {
                    LAST_ERR = "取帧: " + e.getClass().getSimpleName() + " " + e.getMessage();
                    Log.w(TAG, "frame error", e);
                } finally {
                    if (image != null) image.close();
                }
            }
        }, workerHandler);
    }

    private void publishFrame(Image image) {
        if (mqtt == null || !mqtt.isConnected()) {
            LAST_ERR = "MQTT 未连接";
            return;
        }

        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buffer = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int imgW = image.getWidth();
        int imgH = image.getHeight();
        int rowPadding = rowStride - pixelStride * imgW;

        Bitmap padded = Bitmap.createBitmap(imgW + rowPadding / pixelStride, imgH, Bitmap.Config.ARGB_8888);
        padded.copyPixelsFromBuffer(buffer);

        Canvas canvas = new Canvas(target);
        canvas.drawBitmap(padded, null, new android.graphics.Rect(0, 0, outW, outH), null);
        padded.recycle();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        target.compress(Bitmap.CompressFormat.JPEG, 78, out);

        String b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        String payload = "{\"s\":\"frame\",\"k\":\"scr\",\"t\":" + System.currentTimeMillis()
                + ",\"w\":" + outW + ",\"h\":" + outH
                + ",\"d\":\"data:image/jpeg;base64," + b64 + "\"}";
        try {
            MqttMessage msg = new MqttMessage(payload.getBytes("UTF-8"));
            msg.setQos(0);
            msg.setRetained(true);
            mqtt.publish(topic, msg);
            int n = SENT.incrementAndGet();
            LAST_TS.set(System.currentTimeMillis());
            if (n == 1) LAST_ERR = "首帧已发出";
        } catch (Throwable e) {
            LAST_ERR = "发布: " + e.getClass().getSimpleName() + " " + e.getMessage();
            Log.w(TAG, "publish failed", e);
        }
    }

    private void shutdown() {
        ALIVE = false;
        try {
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
            if (mqtt != null) {
                try { if (mqtt.isConnected()) mqtt.disconnect(); } catch (Exception ignored) {}
                mqtt = null;
            }
            if (worker != null) {
                worker.quitSafely();
                worker = null;
            }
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
