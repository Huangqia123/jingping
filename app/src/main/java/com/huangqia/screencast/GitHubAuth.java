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
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;

import javax.net.ssl.SSLException;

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

    // 国内直连 GitHub 偶尔会卡到十几秒以上，15 秒直接判死刑太容易误报。
    private static final int CONNECT_TIMEOUT_MS = 20000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final int REQUEST_ATTEMPTS = 3;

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
                JSONObject d;
                try {
                    final String codeBody = "client_id=" + enc(cid) + "&scope=" + enc("read:user");
                    d = withRetry(new Request() {
                        @Override public JSONObject run() throws Exception {
                            return post(DEVICE_CODE_URL, codeBody);
                        }
                    }, REQUEST_ATTEMPTS);
                } catch (Exception e) {
                    fail(cb, "连不上 GitHub（" + friendly(e) + "），检查网络后重试");
                    return;
                }

                final String device = d.optString("device_code", "");
                final String userCode = d.optString("user_code", "");
                final String uri = d.optString("verification_uri", "https://github.com/login/device");
                int interval = Math.max(5, d.optInt("interval", 5));
                if (TextUtils.isEmpty(device) || TextUtils.isEmpty(userCode)) {
                    String why = d.optString("error_description", d.optString("error", "请稍后重试"));
                    fail(cb, "GitHub 没返回验证码：" + why);
                    return;
                }
                ui.post(new Runnable() { @Override public void run() { cb.onCode(userCode, uri); } });

                final String pollBody = "client_id=" + enc(cid) + "&device_code=" + enc(device)
                        + "&grant_type=" + enc("urn:ietf:params:oauth:grant-type:device_code");
                long deadline = System.currentTimeMillis() + 15L * 60 * 1000;
                int consecutiveNetFails = 0;
                while (System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(interval * 1000L);
                    } catch (InterruptedException ie) {
                        fail(cb, "登录已中断");
                        return;
                    }

                    JSONObject t;
                    try {
                        t = post(TOKEN_URL, pollBody);
                        consecutiveNetFails = 0;
                    } catch (Exception netErr) {
                        // 轮询途中的偶发超时不要直接判死，下一轮继续等；连续失败才提示
                        consecutiveNetFails++;
                        if (consecutiveNetFails >= REQUEST_ATTEMPTS) {
                            fail(cb, "连接 GitHub 超时（已重试 " + consecutiveNetFails + " 次），检查网络或代理后再试");
                            return;
                        }
                        continue;
                    }

                    String tok = t.optString("access_token", "");
                    if (!TextUtils.isEmpty(tok)) {
                        // token 到手就算授权成功，先落盘；资料接口超时不能把整次登录判失败
                        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
                        sp.edit().putString("gh_token", tok).apply();

                        String nick = login(ctx);
                        String avatar = "";
                        try {
                            JSONObject u = getJsonWithRetry(USER_URL, tok, 2);
                            String gotLogin = u.optString("login", "");
                            if (!TextUtils.isEmpty(gotLogin)) {
                                nick = gotLogin;
                                avatar = u.optString("avatar_url", "");
                                sp.edit().putString("gh_login", nick).apply();
                            }
                        } catch (Exception ignored) {
                            // api.github.com 偶尔超时：保留已存 token，界面先完成登录，头像/昵称稍后自动同步
                        }
                        if (TextUtils.isEmpty(nick)) nick = "GitHub 用户";
                        final String fn = nick;
                        final String fa = avatar;
                        ui.post(new Runnable() {
                            @Override public void run() { cb.onDone(fn, fa); }
                        });
                        return;
                    }

                    String err = t.optString("error", "");
                    if ("authorization_pending".equals(err)) continue;
                    if ("slow_down".equals(err)) { interval += 5; continue; }
                    if ("access_denied".equals(err)) { fail(cb, "你取消了 GitHub 授权"); return; }
                    if ("expired_token".equals(err)) { fail(cb, "验证码已过期，请重新登录"); return; }
                    if ("device_flow_disabled".equals(err)) { fail(cb, "GitHub OAuth App 未开启 Device Flow"); return; }
                    fail(cb, "授权失败：" + (TextUtils.isEmpty(err) ? "未知错误" : err));
                    return;
                }
                fail(cb, "等待超时（15 分钟），请重新登录");
            }
        }).start();
    }

    /** 浏览器 OAuth 一直连不上时的兜底：直接粘贴 Personal Access Token（需 read:user）。 */
    public void loginWithToken(final Context ctx, final String rawToken, final Callback cb) {
        final String tok = rawToken == null ? "" : rawToken.trim();
        if (TextUtils.isEmpty(tok)) {
            ui.post(new Runnable() { @Override public void run() { cb.onError("Token 不能为空"); } });
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    JSONObject u = getJsonWithRetry(USER_URL, tok, 2);
                    String nick = u.optString("login", "");
                    if (TextUtils.isEmpty(nick)) {
                        String why = u.optString("message", "未返回用户信息");
                        fail(cb, "Token 无效：" + why);
                        return;
                    }
                    final String avatar = u.optString("avatar_url", "");
                    ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                            .putString("gh_token", tok).putString("gh_login", nick).apply();
                    final String fn = nick;
                    ui.post(new Runnable() {
                        @Override public void run() { cb.onDone(fn, avatar); }
                    });
                } catch (HttpException he) {
                    if (he.code == 401) fail(cb, "Token 无效或已过期");
                    else fail(cb, "GitHub 返回 HTTP " + he.code);
                } catch (Exception e) {
                    fail(cb, "连不上 GitHub（" + friendly(e) + "），检查网络后重试");
                }
            }
        }).start();
    }

    private static void fail(final Callback cb, final String msg) {
        // 调用方可能在任意线程；统一回到主线程回调
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() { cb.onError(msg); }
        });
    }

    private interface Request {
        JSONObject run() throws Exception;
    }

    private static JSONObject withRetry(Request req, int attempts) throws Exception {
        Exception last = null;
        for (int i = 0; i < attempts; i++) {
            try {
                return req.run();
            } catch (Exception e) {
                last = e;
                if (e instanceof HttpException) {
                    int code = ((HttpException) e).code;
                    if (code >= 400 && code < 500) throw e;
                }
                if (i + 1 < attempts) {
                    try { Thread.sleep(1200L * (i + 1)); }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw ie;
                    }
                }
            }
        }
        throw last == null ? new Exception("请求失败") : last;
    }

    private static JSONObject getJsonWithRetry(final String url, final String token, int attempts) throws Exception {
        return withRetry(new Request() {
            @Override public JSONObject run() throws Exception {
                return getJson(url, token);
            }
        }, attempts);
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static String friendly(Exception e) {
        if (e instanceof SocketTimeoutException) return "连接超时";
        if (e instanceof UnknownHostException) return "域名解析失败";
        if (e instanceof ConnectException) return "连接被拒绝";
        if (e instanceof SSLException) return "TLS 握手失败";
        return e.getClass().getSimpleName();
    }

    private static JSONObject post(String url, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setRequestProperty("User-Agent", "jingping");
        c.setDoInput(true);
        c.setDoOutput(true);
        c.setUseCaches(false);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(READ_TIMEOUT_MS);
        OutputStream os = c.getOutputStream();
        os.write(body.getBytes("UTF-8"));
        os.flush();
        os.close();
        return read(c);
    }

    private static JSONObject getJson(String url, String token) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("GET");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("User-Agent", "jingping");
        c.setUseCaches(false);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(READ_TIMEOUT_MS);
        return read(c);
    }

    private static JSONObject read(HttpURLConnection c) throws Exception {
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) in = c.getInputStream();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) sb.append(line);
        r.close();
        String text = sb.toString();
        if (code >= 400) {
            String msg = "HTTP " + code;
            try {
                JSONObject err = new JSONObject(text);
                if (!TextUtils.isEmpty(err.optString("message", ""))) msg = err.optString("message");
            } catch (Exception ignored) {}
            throw new HttpException(code, msg);
        }
        return new JSONObject(text);
    }

    private static class HttpException extends Exception {
        final int code;
        HttpException(int code, String message) {
            super(message);
            this.code = code;
        }
    }
}