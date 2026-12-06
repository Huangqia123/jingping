package com.huangqia.screencast;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * GitHub 设备码登录（Device Flow）。
 * 需要一个 OAuth App 的 client_id：GitHub → Settings → Developer settings
 * → OAuth Apps → New OAuth App 里创建，勾选 "Enable Device Flow"。
 */
public class GitHubAuth {

    public static final String PREF = "jingping";
    private static final String DEVICE_CODE_URL = "https://github.com/login/device/code";
    private static final String TOKEN_URL = "https://github.com/login/oauth/access_token";
    private static final String USER_URL = "https://api.github.com/user";
    // 内置 client_id：用户无需自己注册 OAuth App，点一下就能走设备码登录
    private static final String DEFAULT_CLIENT_ID = "Iv1.b507a08c87ecfe98";

    public interface Callback {
        void onCode(String userCode, String verificationUri);
        void onDone(String login, String avatarUrl);
        void onError(String msg);
    }

    private final Handler ui = new Handler(Looper.getMainLooper());

    public static String clientId(Context c) {
        String v = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("gh_client_id", "");
        return TextUtils.isEmpty(v) ? DEFAULT_CLIENT_ID : v;
    }

    public static void setClientId(Context c, String id) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("gh_client_id", id).apply();
    }

    public static String token(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("gh_token", "");
    }

    public static String login(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("gh_login", "");
    }

    public void start(final Context ctx, final Callback cb) {
        final String cid = clientId(ctx);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    JSONObject d = post(DEVICE_CODE_URL,
                            "client_id=" + enc(cid) + "&scope=" + enc("read:user"));
                    final String device = d.optString("device_code");
                    final String userCode = d.optString("user_code");
                    final String uri = d.optString("verification_uri", "https://github.com/login/device");
                    final int interval = Math.max(5, d.optInt("interval", 5));
                    ui.post(new Runnable() { @Override public void run() { cb.onCode(userCode, uri); } });

                    long deadline = System.currentTimeMillis() + 15L * 60 * 1000;
                    while (System.currentTimeMillis() < deadline) {
                        Thread.sleep(interval * 1000L);
                        JSONObject t = post(TOKEN_URL,
                                "client_id=" + enc(cid) + "&device_code=" + enc(device)
                                        + "&grant_type=" + enc("urn:ietf:params:oauth:grant-type:device_code"));
                        String tok = t.optString("access_token");
                        if (!TextUtils.isEmpty(tok)) {
                            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                                    .putString("gh_token", tok).apply();
                            JSONObject u = getJson(USER_URL, tok);
                            final String nick = u.optString("login");
                            final String av = u.optString("avatar_url");
                            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                                    .putString("gh_login", nick).apply();
                            ui.post(new Runnable() { @Override public void run() { cb.onDone(nick, av); } });
                            return;
                        }
                        String err = t.optString("error");
                        if ("authorization_pending".equals(err) || "slow_down".equals(err)) continue;
                        if ("expired_token".equals(err)) break;
                        final String msg = "授权失败：" + err;
                        ui.post(new Runnable() { @Override public void run() { cb.onError(msg); } });
                        return;
                    }
                    ui.post(new Runnable() { @Override public void run() { cb.onError("等待超时，重新试一次"); } });
                } catch (Exception e) {
                    final String msg = "出错：" + e.getClass().getSimpleName();
                    ui.post(new Runnable() { @Override public void run() { cb.onError(msg); } });
                }
            }
        }).start();
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static JSONObject post(String url, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(15000);
        OutputStream os = c.getOutputStream();
        os.write(body.getBytes("UTF-8"));
        os.flush();
        os.close();
        return read(c);
    }

    private static JSONObject getJson(String url, String token) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("User-Agent", "jingping");
        c.setConnectTimeout(15000);
        c.setReadTimeout(15000);
        return read(c);
    }

    private static JSONObject read(HttpURLConnection c) throws Exception {
        InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) sb.append(line);
        r.close();
        return new JSONObject(sb.toString());
    }
}
