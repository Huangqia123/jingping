package com.huangqia.screencast;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Path;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 远程操控执行器：只有房主在 App 里手动打开「远控」并且系统开启本无障碍服务时，
 * MainActivity 才会把 MQTT 控制指令交到这里执行。
 */
public class RemoteControlService extends AccessibilityService {

    private static volatile RemoteControlService instance;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Pattern PKG_RE = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$");
    private static final Pattern SENSITIVE_RE = Pattern.compile("(?i)(支付密码|锁屏密码|银行卡|信用卡|卡号|CVV|安全码|验证码|支付口令|开屏密码|解锁密码)");

    public static boolean isReady() {
        return instance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 不需要监听界面事件，只用来执行授权手势 / 输入
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    private float clamp01(double v) {
        if (Double.isNaN(v)) return 0f;
        if (v < 0) return 0f;
        if (v > 1) return 1f;
        return (float) v;
    }

    private float[] screenSize() {
        DisplayMetrics dm = new DisplayMetrics();
        try {
            android.view.WindowManager wm = (android.view.WindowManager) getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && wm.getDefaultDisplay() != null) {
                wm.getDefaultDisplay().getRealMetrics(dm);
                return new float[]{dm.widthPixels, dm.heightPixels};
            }
        } catch (Throwable ignored) {}
        dm = getResources().getDisplayMetrics();
        return new float[]{dm.widthPixels, dm.heightPixels};
    }

    private boolean gesture(float x1, float y1, float x2, float y2, long durationMs) {
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        long dur = Math.max(40L, Math.min(3000L, durationMs));
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, dur);
        GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
        return dispatchGesture(gd, null, null);
    }

    private boolean tap(float nx, float ny, long durationMs) {
        float[] sz = screenSize();
        float x = clamp01(nx) * sz[0];
        float y = clamp01(ny) * sz[1];
        // 轻微 1px 位移，避免某些 Android 版本把零长度 Path 判成空手势
        float ex = x >= sz[0] - 1 ? x - 1 : x + 1;
        return gesture(x, y, ex, y, durationMs);
    }

    private boolean swipe(float nx1, float ny1, float nx2, float ny2, long durationMs) {
        float[] sz = screenSize();
        float x1 = clamp01(nx1) * sz[0];
        float y1 = clamp01(ny1) * sz[1];
        float x2 = clamp01(nx2) * sz[0];
        float y2 = clamp01(ny2) * sz[1];
        return gesture(x1, y1, x2, y2, durationMs);
    }

    private boolean global(String key) {
        int action;
        if ("back".equals(key)) action = GLOBAL_ACTION_BACK;
        else if ("home".equals(key)) action = GLOBAL_ACTION_HOME;
        else if ("recents".equals(key)) action = GLOBAL_ACTION_RECENTS;
        else if ("notifications".equals(key)) action = GLOBAL_ACTION_NOTIFICATIONS;
        else return false;
        return performGlobalAction(action);
    }

    private boolean isDeviceLocked() {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 打开指定包名的应用；要求设备已安装且有 Launcher 入口。 */
    private String launchPackage(String pkg) {
        if (pkg == null) pkg = "";
        pkg = pkg.trim();
        if (!PKG_RE.matcher(pkg).matches()) return "APP 包名格式不对，例如 com.ss.android.ugc.aweme";
        if (pkg.equals(getPackageName())) return "不能通过远控打开镜屏自身";
        if (isDeviceLocked()) return "设备已锁屏，无法打开应用";
        Intent it;
        try {
            it = getPackageManager().getLaunchIntentForPackage(pkg);
        } catch (Throwable e) {
            return "读取应用信息失败：" + e.getClass().getSimpleName();
        }
        if (it == null) return "设备未安装该应用或没有启动入口：" + pkg;
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(it);
            return null;
        } catch (Throwable e) {
            return "打开应用失败：" + e.getClass().getSimpleName();
        }
    }

    /** 在当前焦点输入框里写入文字；拒绝密码输入框。返回 null 表示成功，否则返回拒绝/失败原因。 */
    private String inputTextSafe(String text) {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            AccessibilityNodeInfo focus = root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focus == null && root != null) focus = findEditable(root, 0);
            if (focus == null) return "未找到可输入的焦点输入框";
            if (focus.isPassword()) return "密码输入框不支持远控输入";
            if (!focus.isEditable()) return "当前焦点不支持文字输入";
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            if (focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return null;
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("jingping", text));
                if (focus.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return null;
            }
            return "文字输入失败（目标输入框拒绝写入）";
        } catch (Throwable e) {
            return "文字输入失败：" + e.getClass().getSimpleName();
        }
    }

    private AccessibilityNodeInfo findEditable(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 12) return null;
        if (node.isEditable() && node.isVisibleToUser()) return node;
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            AccessibilityNodeInfo c = null;
            try { c = node.getChild(i); } catch (Throwable ignored) {}
            if (c == null) continue;
            if (c.isEditable() && c.isVisibleToUser()) return c;
            AccessibilityNodeInfo r = findEditable(c, depth + 1);
            if (r != null) return r;
        }
        return null;
    }

    /**
     * 执行一条控制 JSON。返回 null 表示已提交执行，否则返回失败原因。
     * 手势类在真实设备上执行；没有无障碍实例时调用方已经拦截。
     */
    public static String execute(final JSONObject o) {
        if (instance == null) return "无障碍服务未开启";
        final String a = o.optString("a", "");
        if (instance.isDeviceLocked()) return "设备已锁屏，无法执行远控操作";
        final double x = o.optDouble("x", 0.5);
        final double y = o.optDouble("y", 0.5);
        final double x1 = o.optDouble("x1", 0.5);
        final double y1 = o.optDouble("y1", 0.5);
        final double x2 = o.optDouble("x2", 0.5);
        final double y2 = o.optDouble("y2", 0.5);
        final long dur = o.optLong("duration", 300);
        final String text = o.optString("text", "");
        final String key = o.optString("key", "");

        if ("open".equals(a) || "launch".equals(a) || "app".equals(a)) {
            String pkg = o.optString("pkg", o.optString("package", o.optString("app", ""))).trim();
            final String[] err = {null};
            final boolean[] done = {false};
            final String fp = pkg;
            final CountDownLatch latch = new CountDownLatch(1);
            MAIN.post(new Runnable() {
                @Override public void run() {
                    if (instance == null) err[0] = "无障碍服务未开启";
                    else err[0] = instance.launchPackage(fp);
                    done[0] = true;
                    latch.countDown();
                }
            });
            try { latch.await(1800, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
            return done[0] ? err[0] : "打开应用超时";
        }

        if ("text".equals(a)) {
            final String safeText = text == null ? "" : text;
            if (SENSITIVE_RE.matcher(safeText).find()) {
                return "高危内容已拒绝：不支持支付密码/银行卡/锁屏密码等敏感输入";
            }
            final String[] err = {null};
            final boolean[] done = {false};
            final CountDownLatch latch = new CountDownLatch(1);
            MAIN.post(new Runnable() {
                @Override public void run() {
                    if (instance == null) err[0] = "无障碍服务未开启";
                    else err[0] = instance.inputTextSafe(safeText);
                    done[0] = true;
                    latch.countDown();
                }
            });
            try { latch.await(1800, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
            return done[0] ? err[0] : "文字输入超时";
        }

        MAIN.post(new Runnable() {
            @Override public void run() {
                if (instance == null) return;
                try {
                    if ("tap".equals(a) || "click".equals(a)) {
                        instance.tap((float) x, (float) y, 60);
                    } else if ("long".equals(a) || "longpress".equals(a)) {
                        instance.tap((float) x, (float) y, Math.max(500, dur));
                    } else if ("swipe".equals(a) || "drag".equals(a)) {
                        instance.swipe((float) x1, (float) y1, (float) x2, (float) y2,
                                dur <= 0 ? 300 : dur);
                    } else if ("scroll".equals(a)) {
                        float cx = (float) x, cy = (float) y;
                        float delta = (float) o.optDouble("delta", 0.35);
                        float dir = o.optString("dir", "down").equals("up") ? 1f : -1f;
                        instance.swipe(cx, cy, cx, cy + dir * delta, 280);
                    } else if ("key".equals(a)) {
                        instance.global(key);
                    }
                } catch (Throwable ignored) {}
            }
        });
        if ("tap".equals(a) || "click".equals(a) || "long".equals(a) || "longpress".equals(a)
                || "swipe".equals(a) || "drag".equals(a) || "scroll".equals(a)
                || "key".equals(a)) {
            return null;
        }
        return "未知动作：" + a;
    }
}