package com.huangqia.screencast;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

/** 60 秒看门狗广播：进程/服务被系统清掉后负责重新拉起前台守护服务。 */
public class KeepAliveReceiver extends BroadcastReceiver {
    public static final String ACTION_WATCHDOG = "com.huangqia.screencast.WATCHDOG";
    private static final String TAG = "KeepAliveWD";
    private static final String PREF = "camlink";
    private static final long WATCHDOG_MS = 60L * 1000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            Context app = context.getApplicationContext();
            boolean enabled = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getBoolean("service_enabled", false);
            if (!enabled) return;
            if (!KeepAliveService.isRunning()) {
                Log.i(TAG, "watchdog restarting KeepAliveService");
                KeepAliveService.start(app);
            } else {
                BackgroundCore.ensureRunning(app);
            }
            // 无论服务是否已在运行，都续上下一枪，避免服务启动失败后看门狗断档
            scheduleNext(app);
        } catch (Throwable e) {
            Log.w(TAG, "watchdog failed", e);
        }
    }

    public static void scheduleNext(Context context) {
        try {
            Context app = context.getApplicationContext();
            Intent it = new Intent(app, KeepAliveReceiver.class).setAction(ACTION_WATCHDOG);
            PendingIntent pi = PendingIntent.getBroadcast(app, 8802, it,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + WATCHDOG_MS, pi);
            }
        } catch (Throwable ignored) {}
    }
}