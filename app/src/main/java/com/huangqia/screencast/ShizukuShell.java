package com.huangqia.screencast;

import android.content.pm.PackageManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 镜屏 2.12：通过 Shizuku 获得 ADB shell（UID 2000）执行能力。
 * 仅在房主手动开启「远控」且非锁屏时由 MainActivity 调用。
 */
public final class ShizukuShell {
    public static final int MAX_OUTPUT_BYTES = 8000;

    public static final class Result {
        public final boolean ok;
        public final int exitCode;
        public final String out;
        public final String why;

        public Result(boolean ok, int exitCode, String out, String why) {
            this.ok = ok;
            this.exitCode = exitCode;
            this.out = out == null ? "" : out;
            this.why = why == null ? "" : why;
        }
    }

    private ShizukuShell() {}

    public static boolean isBinderAlive() {
        try {
            return rikka.shizuku.Shizuku.pingBinder();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isAuthorized() {
        try {
            return isBinderAlive()
                    && rikka.shizuku.Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void requestPermission(int requestCode) {
        try {
            if (isBinderAlive()) rikka.shizuku.Shizuku.requestPermission(requestCode);
        } catch (Throwable ignored) {}
    }

    /** 在 Shizuku 的 shell 身份下执行一条 sh 命令，返回 stdout + stderr。 */
    public static Result run(String cmd, long timeoutMs) {
        if (!isBinderAlive()) {
            return new Result(false, -1, "", "Shizuku 未运行：请先安装并用无线调试/ADB 启动 Shizuku");
        }
        if (!isAuthorized()) {
            return new Result(false, -1, "", "Shizuku 未授权：请在镜屏里点「ADB」并允许授权");
        }
        rikka.shizuku.ShizukuRemoteProcess p = null;
        try {
            p = rikka.shizuku.Shizuku.newProcess(new String[]{"sh", "-c", cmd}, null, null);
            final CappedBuffer outBuf = new CappedBuffer(MAX_OUTPUT_BYTES);
            final CappedBuffer errBuf = new CappedBuffer(MAX_OUTPUT_BYTES);
            Thread tOut = drainThread(p.getInputStream(), outBuf, "jp-sh-out");
            Thread tErr = drainThread(p.getErrorStream(), errBuf, "jp-sh-err");
            tOut.start();
            tErr.start();
            boolean finished = p.waitForTimeout(Math.max(1000L, timeoutMs), TimeUnit.MILLISECONDS);
            if (!finished) {
                try { p.destroy(); } catch (Throwable ignored) {}
                return new Result(false, -1, outBuf.text(), "命令超时（" + timeoutMs + "ms）");
            }
            int code = p.exitValue();
            try { tOut.join(500); } catch (Throwable ignored) {}
            try { tErr.join(500); } catch (Throwable ignored) {}
            String out = outBuf.text();
            String err = errBuf.text();
            String merged = out;
            if (!err.isEmpty()) {
                merged = merged.isEmpty() ? ("[stderr]\n" + err) : (merged + "\n[stderr]\n" + err);
            }
            boolean ok = code == 0;
            String why = "";
            if (!ok) {
                String firstLine = err.isEmpty() ? "" : err.split("\\r?\\n", 2)[0];
                why = "exit " + code + (firstLine.isEmpty() ? "" : ": " + firstLine);
            }
            return new Result(ok, code, merged, why);
        } catch (Throwable e) {
            String msg = e.getClass().getSimpleName()
                    + (e.getMessage() == null || e.getMessage().isEmpty() ? "" : ": " + e.getMessage());
            return new Result(false, -1, "", "Shizuku shell 调用失败：" + msg);
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    private static Thread drainThread(final InputStream in, final CappedBuffer buf, String name) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                byte[] tmp = new byte[4096];
                try {
                    int n;
                    while ((n = in.read(tmp)) != -1) buf.append(tmp, n);
                } catch (Throwable ignored) {
                } finally {
                    try { in.close(); } catch (Throwable ignored) {}
                }
            }
        }, name);
        t.setDaemon(true);
        return t;
    }

    private static final class CappedBuffer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final int cap;
        private boolean truncated = false;

        CappedBuffer(int cap) { this.cap = cap; }

        synchronized void append(byte[] data, int len) {
            int remain = cap - out.size();
            if (remain > 0) out.write(data, 0, Math.min(remain, len));
            if (len > remain) truncated = true;
        }

        synchronized String text() {
            String s = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
            if (truncated) s = s + "\n…（输出过长，已截断）";
            return s;
        }
    }
}