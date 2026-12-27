package com.huangqia.screencast;

import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 镜屏 3.1：ADB / Shizuku 启动方式下的远控动作 -> shell 命令。
 * 不依赖无障碍服务，统一用 UID 2000 的 input / monkey / cmd 执行。
 */
final class AdbControl {
    static final class Cmd {
        final String sh;
        final String err;

        private Cmd(String sh, String err) {
            this.sh = sh;
            this.err = err;
        }

        static Cmd ok(String sh) { return new Cmd(sh, null); }
        static Cmd fail(String err) { return new Cmd(null, err); }
    }

    private static final Pattern PKG_RE = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$");
    private static final Pattern SENSITIVE_RE = Pattern.compile(
            "(?i)(支付密码|锁屏密码|银行卡|信用卡|卡号|CVV|安全码|验证码|支付口令|开屏密码|解锁密码)");

    private AdbControl() {}

    private static double clamp01(double v) {
        if (Double.isNaN(v) || v < 0) return 0;
        if (v > 1) return 1;
        return v;
    }

    private static int px(double n, int size) {
        int max = Math.max(0, size - 1);
        long v = Math.round(clamp01(n) * size);
        if (v < 0) v = 0;
        if (v > max) v = max;
        return (int) v;
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c > 0x7e) return false;
        }
        return true;
    }

    /** 把一条控制指令转换成 ADB shell 命令；坐标按屏幕像素还原。 */
    static Cmd build(JSONObject o, int w, int h, String selfPkg) {
        if (w <= 0 || h <= 0) return Cmd.fail("读取屏幕尺寸失败，无法换算坐标");
        final String a = o.optString("a", "");
        final double x = o.optDouble("x", 0.5);
        final double y = o.optDouble("y", 0.5);
        final double x1 = o.optDouble("x1", 0.5);
        final double y1 = o.optDouble("y1", 0.5);
        final double x2 = o.optDouble("x2", 0.5);
        final double y2 = o.optDouble("y2", 0.5);
        final long dur = Math.max(40L, Math.min(3000L, o.optLong("duration", 300)));

        if ("tap".equals(a) || "click".equals(a)) {
            return Cmd.ok(String.format(Locale.US, "input tap %d %d", px(x, w), px(y, h)));
        }
        if ("long".equals(a) || "longpress".equals(a)) {
            int tx = px(x, w), ty = px(y, h);
            return Cmd.ok(String.format(Locale.US, "input swipe %d %d %d %d %d",
                    tx, ty, tx, ty, Math.max(500L, dur)));
        }
        if ("swipe".equals(a) || "drag".equals(a)) {
            return Cmd.ok(String.format(Locale.US, "input swipe %d %d %d %d %d",
                    px(x1, w), px(y1, h), px(x2, w), px(y2, h), dur <= 0 ? 300L : dur));
        }
        if ("scroll".equals(a)) {
            double delta = o.optDouble("delta", 0.35);
            if (Double.isNaN(delta)) delta = 0.35;
            double dir = "up".equals(o.optString("dir", "down")) ? 1d : -1d;
            double ny2 = clamp01(y + dir * delta);
            return Cmd.ok(String.format(Locale.US, "input swipe %d %d %d %d 280",
                    px(x, w), px(y, h), px(x, w), px(ny2, h)));
        }
        if ("key".equals(a)) {
            String key = o.optString("key", "");
            if ("back".equals(key)) return Cmd.ok("input keyevent KEYCODE_BACK");
            if ("home".equals(key)) return Cmd.ok("input keyevent KEYCODE_HOME");
            if ("recents".equals(key)) return Cmd.ok("input keyevent KEYCODE_APP_SWITCH");
            if ("notifications".equals(key)) return Cmd.ok("cmd statusbar expand-notifications");
            return Cmd.fail("未知按键：" + key);
        }
        if ("open".equals(a) || "launch".equals(a) || "app".equals(a)) {
            String pkg = o.optString("pkg", o.optString("package", o.optString("app", ""))).trim();
            if (!PKG_RE.matcher(pkg).matches()) return Cmd.fail("APP 包名格式不对，例如 com.ss.android.ugc.aweme");
            if (pkg.equals(selfPkg)) return Cmd.fail("不能通过远控打开镜屏自身");
            return Cmd.ok("monkey -p " + quote(pkg) + " -c android.intent.category.LAUNCHER 1");
        }
        if ("text".equals(a)) {
            String text = o.optString("text", "");
            if (text.isEmpty()) return Cmd.fail("文字不能为空");
            if (SENSITIVE_RE.matcher(text).find()) {
                return Cmd.fail("高危内容已拒绝：不支持支付密码/银行卡/锁屏密码等敏感输入");
            }
            if (isAscii(text)) {
                // input text 用 %s 表示空格
                return Cmd.ok("input text " + quote(text.replace(" ", "%s")));
            }
            // 中文等非 ASCII 字符：先写入系统剪贴板再触发粘贴
            return Cmd.ok("cmd clipboard set text " + quote(text) + " >/dev/null 2>&1 && input keyevent 279");
        }
        return Cmd.fail("未知动作：" + a);
    }
}