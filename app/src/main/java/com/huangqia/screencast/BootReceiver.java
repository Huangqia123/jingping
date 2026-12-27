package com.huangqia.screencast;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** 开机 / 覆盖安装后恢复后台守护服务（仅当用户此前开启过镜屏后台连接）。 */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "MirrorBoot";
    private static final String PREF = "camlink";

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            Context app = context.getApplicationContext();
            boolean enabled = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getBoolean("service_enabled", false);
            if (!enabled) return;
            Log.i(TAG, "restoring KeepAliveService after " + (intent == null ? "" : intent.getAction()));
            KeepAliveService.start(app);
            KeepAliveReceiver.scheduleNext(app);
        } catch (Throwable ignored) {}
    }
}