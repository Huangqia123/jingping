package com.huangqia.screencast;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

public class ChatStore extends SQLiteOpenHelper {

    private static final String DB = "chat.db";
    private static final int VERSION = 4;

    public ChatStore(Context ctx) {
        super(ctx, DB, null, VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE msg (_id INTEGER PRIMARY KEY AUTOINCREMENT, ch TEXT DEFAULT '0813', who TEXT, av TEXT, dir TEXT, kind TEXT, body TEXT, ts INTEGER)");
        db.execSQL("CREATE INDEX idx_ts ON msg(ts)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int o, int n) {
        try { db.execSQL("ALTER TABLE msg ADD COLUMN ch TEXT DEFAULT '0813'"); } catch (Exception ignored) {}
        try { db.execSQL("ALTER TABLE msg ADD COLUMN who TEXT"); } catch (Exception ignored) {}
        try { db.execSQL("ALTER TABLE msg ADD COLUMN av TEXT"); } catch (Exception ignored) {}
    }

    public void clear() {
        try {
            getWritableDatabase().delete("msg", null, null);
        } catch (Exception ignored) {
        }
    }

    public void insert(String dir, String kind, String body, long ts) {
        insert(dir, kind, body, ts, "0813", null);
    }

    public void insert(String dir, String kind, String body, long ts, String ch) {
        insert(dir, kind, body, ts, ch, null);
    }

    public void insert(String dir, String kind, String body, long ts, String ch, String who) {
        insert(dir, kind, body, ts, ch, who, null);
    }

    public void insert(String dir, String kind, String body, long ts, String ch, String who, String av) {
        ContentValues cv = new ContentValues();
        cv.put("ch", ch);
        cv.put("who", who);
        cv.put("av", av);
        cv.put("dir", dir);
        cv.put("kind", kind);
        cv.put("body", body);
        cv.put("ts", ts);
        getWritableDatabase().insert("msg", null, cv);
    }

    /** 同一方向 + 同一内容，在时间窗内已出现过就认作重复（retain 重投递 / 每秒轮询都会撞上） */
    public boolean hasDup(String dir, String body, long ts) {
        return hasDup(dir, body, ts, 6L * 3600 * 1000);
    }

    public boolean hasDup(String dir, String body, long ts, long windowMs) {
        try {
            android.database.Cursor c = getReadableDatabase().rawQuery(
                    "select _id from msg where dir=? and body=? and ts between ? and ? limit 1",
                    new String[]{dir, body, String.valueOf(ts - windowMs), String.valueOf(ts + windowMs)});
            boolean dup = c.moveToFirst();
            c.close();
            return dup;
        } catch (Exception e) {
            return false;
        }
    }

    public List<Msg> loadAll(int limit, String ch) {
        List<Msg> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT dir, kind, body, ts, who, av FROM msg WHERE ifnull(ch,'0813')=? ORDER BY ts ASC LIMIT " + limit,
                new String[]{ch == null || ch.isEmpty() ? "0813" : ch});
        while (c.moveToNext()) {
            out.add(new Msg(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getString(4), c.getString(5)));
        }
        c.close();
        return out;
    }

    public static class Msg {
        public final String dir;
        public final String kind;
        public final String body;
        public final long ts;
        public final String who;
        public final String av;

        public Msg(String dir, String kind, String body, long ts) {
            this(dir, kind, body, ts, null);
        }

        public Msg(String dir, String kind, String body, long ts, String who) {
            this(dir, kind, body, ts, who, null);
        }

        public Msg(String dir, String kind, String body, long ts, String who, String av) {
            this.dir = dir;
            this.kind = kind;
            this.body = body;
            this.ts = ts;
            this.who = who;
            this.av = av;
        }
    }
}
