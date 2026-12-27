package com.huangqia.screencast;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

/**
 * 镜屏 3.2.5 后台连接守护前台服务。
 *
 * - specialUse（Android 14+）/ dataSync（Android 10~13）前台服务，常驻通知
 * - 独立于 Activity 持有 BackgroundCore（WebSocket 长连接/自动重连/远控执行）
 * - Partial WakeLock + WifiLock + 60 秒 Alarm 看门狗 + 开机/升级重启
 */
public class KeepAliveService extends Service {
    public static final String ACTION_START = "com.huangqia.screencast.GUARD_START";
    public static final String ACTION_STOP = "com.huangqia.screencast.GUARD_STOP";
    private static final String TAG = "KeepAlive";
    private static final String PREF = "camlink";
    private static final String KEY_ENABLED = "service_enabled";
    private static final String CHANNEL_ID = "mirror_guard";
    private static final int NOTIF_ID = 8801;
    private static final long WAKE_LOCK_MS = 30L * 60L * 1000L;
    private static final long WAKE_RENEW_MS = 5L * 60L * 1000L;
    private static final long WATCHDOG_MS = 60L * 1000L;

    private static volatile boolean running = false;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private Handler handler;

    public static boolean isRunning() {
        return running;
    }

    public static void start(Context c) {
        if (c == null) return;
        try {
            Context app = c.getApplicationContext();
            app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_ENABLED, true).apply();
            Intent svc = new Intent(app, KeepAliveService.class).setAction(ACTION_START);
            ContextCompat.startForegroundService(app, svc);
        } catch (Throwable e) {
            Log.w(TAG, "start service failed", e);
        }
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
            acquireWifiLock();
            if (handler != null) handler.postDelayed(this, WAKE_RENEW_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        handler = new Handler(Looper.getMainLooper());
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, true).apply();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, false).apply();
            cancelWatchdog();
            stopSelf();
            return START_NOT_STICKY;
        }
        // 第一件事：变成真正的前台服务（失败也不能让服务裸奔）
        startForegroundWithNotification();
        BackgroundCore.ensureRunning(getApplicationContext());
        acquireWakeLock();
        acquireWifiLock();
        scheduleWatchdog();
        if (handler != null) {
            handler.removeCallbacks(renewWake);
            handler.postDelayed(renewWake, WAKE_RENEW_MS);
        }
        return START_STICKY;
    }

    private Notification buildNotification() {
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
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    private void startForegroundWithNotification() {
        Notification n;
        try { n = buildNotification(); } catch (Throwable e) {
            Log.w(TAG, "build notification failed", e);
            return;
        }
        boolean ok = false;
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, n);
            }
            ok = true;
        } catch (Throwable e) {
            Log.w(TAG, "typed startForeground failed", e);
        }
        if (!ok) {
            try { startForeground(NOTIF_ID, n); } catch (Throwable e) {
                Log.e(TAG, "fallback startForeground failed", e);
            }
        }
    }

    /** 60 秒看门狗：服务被系统杀掉后，Alarm 广播负责把它重新拉起。 */
    private void scheduleWatchdog() {
        try {
            Intent it = new Intent(this, KeepAliveReceiver.class)
                    .setAction(KeepAliveReceiver.ACTION_WATCHDOG);
            PendingIntent pi = PendingIntent.getBroadcast(this, 8802, it,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + WATCHDOG_MS, pi);
            }
        } catch (Throwable e) {
            Log.w(TAG, "schedule watchdog failed", e);
        }
    }

    private void cancelWatchdog() {
        try {
            Intent it = new Intent(this, KeepAliveReceiver.class)
                    .setAction(KeepAliveReceiver.ACTION_WATCHDOG);
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(PendingIntent.getBroadcast(this, 8802, it,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_NO_CREATE));
        } catch (Throwable ignored) {}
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

    private void acquireWifiLock() {
        try {
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                if (wm == null) return;
                int mode = Build.VERSION.SDK_INT >= 29
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                wifiLock = wm.createWifiLock(mode, "screencast:relay");
                wifiLock.setReferenceCounted(false);
            }
            if (!wifiLock.isHeld()) wifiLock.acquire();
        } catch (Throwable e) {
            Log.w(TAG, "acquire wifi lock failed", e);
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {}
        wakeLock = null;
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Throwable ignored) {}
        wifiLock = null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 从最近任务划掉也不停：服务继续跑，并再补一次看门狗
        if (getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(KEY_ENABLED, false)) {
            scheduleWatchdog();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (handler != null) handler.removeCallbacksAndMessages(null);
        BackgroundCore.get(getApplicationContext()).stop();
        releaseLocks();
        if (getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(KEY_ENABLED, false)) {
            scheduleWatchdog();
        }
        try { stopForeground(true); } catch (Throwable ignored) {}
        super.onDestroy();
    }
}