package com.huangqia.screencast;

import android.content.Context;

/** 镜屏 3.0：WebSocket 中继地址配置（默认地址内置，可在房间设置里覆盖）。 */
public final class RelayConfig {
    /** 云电脑 srv.us 固定隧道 → relay.py（重连地址不变）。 */
    public static final String DEFAULT_WS = "wss://krj4jnazvj2q4hgslfte4ydiqi.srv.us/ws";
    private static final String PREF = "camlink";
    private static final String KEY = "relay_url";

    private RelayConfig() {}

    public static String url(Context c) {
        try {
            String v = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, "");
            if (v != null) {
                v = v.trim();
                if (v.startsWith("ws://") || v.startsWith("wss://")) return v;
            }
        } catch (Throwable ignored) {}
        return DEFAULT_WS;
    }

    public static void setUrl(Context c, String url) {
        try {
            c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, url == null ? "" : url.trim()).apply();
        } catch (Throwable ignored) {}
    }
}