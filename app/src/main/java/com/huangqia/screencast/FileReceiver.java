package com.huangqia.screencast;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 镜屏 2.12.1：网页端把本机文件分块经 MQTT 传进手机，App 在后台拼接后存入
 * 公共 Download/JingpingInbox/ 目录，返回真实路径供 sh 进一步安装/处理。
 */
public final class FileReceiver {
    public static final long MAX_SIZE = 200L * 1024 * 1024;
    private static final long STALE_MS = 10L * 60 * 1000;

    private static final Map<String, Session> SESSIONS = new HashMap<>();
    private static final LinkedHashMap<String, Long> DONE_IDS = new LinkedHashMap<>();

    public static final class Result {
        public boolean done;
        public boolean ok;
        public String id;
        public String path;
        public String why;
    }

    private static final class Session {
        File tmp;
        RandomAccessFile raf;
        String name;
        long size;
        int chunks;
        int cs;
        boolean[] got;
        int received;
        long last;
    }

    private FileReceiver() {}

    private static Result fail(String id, String why) {
        Result r = new Result();
        r.done = true;
        r.ok = false;
        r.id = id == null ? "" : id;
        r.why = why == null ? "文件传输失败" : why;
        return r;
    }

    private static void cleanupStale() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Session>> it = SESSIONS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Session> e = it.next();
            Session s = e.getValue();
            if (now - s.last > STALE_MS) {
                closeQuietly(s.raf);
                try { if (s.tmp != null) s.tmp.delete(); } catch (Throwable ignored) {}
                it.remove();
            }
        }
        Iterator<Map.Entry<String, Long>> dit = DONE_IDS.entrySet().iterator();
        while (dit.hasNext()) {
            if (now - dit.next().getValue() > STALE_MS) dit.remove();
            else break;
        }
        while (DONE_IDS.size() > 64) {
            Iterator<String> k = DONE_IDS.keySet().iterator();
            if (k.hasNext()) { k.next(); k.remove(); } else break;
        }
    }

    private static void closeQuietly(RandomAccessFile raf) {
        if (raf != null) {
            try { raf.close(); } catch (Throwable ignored) {}
        }
    }

    private static String sanitizeName(String raw) {
        String name = raw == null ? "" : raw.trim();
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5 ]", "_");
        while (name.startsWith(".")) name = name.substring(1);
        if (name.isEmpty()) name = "file_" + System.currentTimeMillis();
        if (name.length() > 100) {
            String ext = "";
            int dot = name.lastIndexOf('.');
            if (dot > 0 && name.length() - dot <= 12) ext = name.substring(dot);
            name = name.substring(0, Math.min(100 - ext.length(), name.length())) + ext;
        }
        return name;
    }

    private static String guessMime(String name) {
        String n = name == null ? "" : name.toLowerCase();
        if (n.endsWith(".apk")) return "application/vnd.android.package-archive";
        if (n.endsWith(".txt") || n.endsWith(".log")) return "text/plain";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    public static synchronized Result accept(Context ctx, JSONObject o) {
        String fid = o.optString("id", "").trim();
        if (fid.isEmpty() || fid.length() > 120) return fail(fid, "文件传输 id 无效");
        cleanupStale();
        if (DONE_IDS.containsKey(fid)) {
            Result r = new Result();
            r.done = false;
            r.ok = true;
            r.id = fid;
            return r;
        }
        int seq = o.optInt("seq", -1);
        long size = o.optLong("size", -1);
        int chunks = o.optInt("chunks", 0);
        int cs = o.optInt("cs", 0);
        if (seq < 0 || chunks <= 0 || chunks > 20000 || size <= 0 || size > MAX_SIZE
                || cs <= 0 || cs > 512 * 1024 || (long) chunks * cs < size) {
            return fail(fid, "文件参数无效或超过 200MB 上限");
        }
        Session s = SESSIONS.get(fid);
        if (s == null) {
            if (seq != 0) return fail(fid, "文件头丢失，请重试传输");
            String name = sanitizeName(o.optString("name", ""));
            try {
                File tmp = new File(ctx.getCacheDir(),
                        "jpfile_" + fid.replaceAll("[^A-Za-z0-9_.-]", "_") + ".part");
                RandomAccessFile raf = new RandomAccessFile(tmp, "rw");
                raf.setLength(0);
                s = new Session();
                s.tmp = tmp;
                s.raf = raf;
                s.name = name;
                s.size = size;
                s.chunks = chunks;
                s.cs = cs;
                s.got = new boolean[chunks];
                s.received = 0;
                s.last = System.currentTimeMillis();
                SESSIONS.put(fid, s);
            } catch (Throwable e) {
                return fail(fid, "创建临时文件失败：" + e.getClass().getSimpleName());
            }
        }
        if (s.size != size || s.chunks != chunks || s.cs != cs) {
            closeQuietly(s.raf);
            SESSIONS.remove(fid);
            try { s.tmp.delete(); } catch (Throwable ignored) {}
            return fail(fid, "分块参数中途变化");
        }
        byte[] data;
        try {
            data = Base64.decode(o.optString("b64", ""), Base64.DEFAULT);
        } catch (Throwable e) {
            return fail(fid, "base64 解码失败");
        }
        if (data.length > cs) return fail(fid, "分块过大");
        try {
            if (!s.got[seq]) {
                long off = (long) seq * s.cs;
                if (off + data.length > s.size + 2) return fail(fid, "分块越界");
                s.raf.seek(off);
                s.raf.write(data);
                s.got[seq] = true;
                s.received++;
                s.last = System.currentTimeMillis();
            }
            if (s.received == s.chunks) {
                closeQuietly(s.raf);
                SESSIONS.remove(fid);
                long len = s.tmp.length();
                if (len != s.size) {
                    s.tmp.delete();
                    return fail(fid, "文件大小不一致：" + len + "/" + s.size);
                }
                String saved = saveToDownloads(ctx, s.tmp, s.name);
                s.tmp.delete();
                DONE_IDS.put(fid, System.currentTimeMillis());
                Result r = new Result();
                r.done = true;
                r.ok = true;
                r.id = fid;
                r.path = saved;
                return r;
            }
        } catch (Throwable e) {
            closeQuietly(s.raf);
            SESSIONS.remove(fid);
            try { s.tmp.delete(); } catch (Throwable ignored) {}
            return fail(fid, "写入失败：" + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : "：" + e.getMessage()));
        }
        Result pending = new Result();
        pending.done = false;
        pending.ok = true;
        pending.id = fid;
        return pending;
    }

    private static String saveToDownloads(Context ctx, File tmp, String name) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, guessMime(name));
            v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/JingpingInbox");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException("MediaStore insert 返回空");
            InputStream in = null;
            OutputStream out = null;
            try {
                out = ctx.getContentResolver().openOutputStream(uri, "w");
                if (out == null) throw new IOException("openOutputStream 返回空");
                in = new FileInputStream(tmp);
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                out.flush();
            } finally {
                if (in != null) try { in.close(); } catch (Throwable ignored) {}
                if (out != null) try { out.close(); } catch (Throwable ignored) {}
            }
            ContentValues fin = new ContentValues();
            fin.put(MediaStore.MediaColumns.IS_PENDING, 0);
            ctx.getContentResolver().update(uri, fin, null, null);
            String savedName = name;
            Cursor c = null;
            try {
                c = ctx.getContentResolver().query(uri,
                        new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null);
                if (c != null && c.moveToFirst()) savedName = c.getString(0);
            } finally {
                if (c != null) try { c.close(); } catch (Throwable ignored) {}
            }
            File pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            return new File(new File(pub, "JingpingInbox"), savedName).getAbsolutePath();
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "JingpingInbox");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建目录");
        File dst = new File(dir, name);
        InputStream in = new FileInputStream(tmp);
        OutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.flush();
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
            try { out.close(); } catch (Throwable ignored) {}
        }
        return dst.getAbsolutePath();
    }
}