package com.huangqia.screencast;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import androidx.annotation.Nullable;

/**
 * 镜屏后台连接守护前台服务：持有独立于 Activity 的 WebSocket 中继长连接、自动重连、
 * 心跳与远控执行核心（BackgroundCore）。Activity 退后台或被回收也不断连；通知常驻提醒。
 */
public class KeepAliveService extends Service {
    public static final String ACTION_START = "com.huangqia.screencast.GUARD_START";
    public static final String ACTION_STOP = "com.huangqia.screencast.GUARD_STOP";
    private static final String TAG = "KeepAlive";
    private static final String CHANNEL_ID = "mirror_guard";
    private static final int NOTIF_ID = 8801;
    private static final long WAKE_LOCK_MS = 30L * 60L * 1000L;
    private static final long WAKE_RENEW_MS = 10L * 60L * 1000L;

    private static volatile boolean running = false;

    private PowerManager.WakeLock wakeLock;
    private Handler handler;

    public static boolean isRunning() {
        return running;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private final Runnable renewWake = new Runnable() {
        @Override
        public void run() {
            acquireWakeLock();
            if (handler != null) handler.postDelayed(this, WAKE_RENEW_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        handler = new Handler(Looper.getMainLooper());
        BackgroundCore.get(getApplicationContext()).start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundWithNotification();
        BackgroundCore.get(getApplicationContext()).start();
        acquireWakeLock();
        if (handler != null) {
            handler.removeCallbacks(renewWake);
            handler.postDelayed(renewWake, WAKE_RENEW_MS);
        }
        return START_STICKY;
    }

    private void startForegroundWithNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "后台连接守护", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("镜屏切后台时保持 WebSocket 中继连接与远控待命");
                ch.setShowBadge(false);
                if (nm != null) nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            b.setContentTitle("镜屏后台连接守护中")
                    .setContentText("中继长连接 · 断开自动重连 · 远控随时待命")
                    .setSmallIcon(android.R.drawable.ic_menu_view)
                    .setOngoing(true)
                    .setShowWhen(false)
                    .setCategory(Notification.CATEGORY_SERVICE)
                    .setContentIntent(pi);
            Notification n = b.build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable e) {
            Log.w(TAG, "startForeground failed", e);
        }
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm == null) return;
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "screencast:guard");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire(WAKE_LOCK_MS);
        } catch (Throwable e) {
            Log.w(TAG, "acquire wake lock failed", e);
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {}
        wakeLock = null;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (handler != null) handler.removeCallbacksAndMessages(null);
        BackgroundCore.get(getApplicationContext()).stop();
        releaseWakeLock();
        try { stopForeground(true); } catch (Throwable ignored) {}
        super.onDestroy();
    }
}