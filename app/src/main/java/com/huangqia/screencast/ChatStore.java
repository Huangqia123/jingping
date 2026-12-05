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
    private static final int VERSION = 1;

    public ChatStore(Context ctx) {
        super(ctx, DB, null, VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE msg (_id INTEGER PRIMARY KEY AUTOINCREMENT, dir TEXT, kind TEXT, body TEXT, ts INTEGER)");
        db.execSQL("CREATE INDEX idx_ts ON msg(ts)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int o, int n) {
    }

    public void clear() {
        try {
            getWritableDatabase().delete("msg", null, null);
        } catch (Exception ignored) {
        }
    }

    public void insert(String dir, String kind, String body, long ts) {
        ContentValues cv = new ContentValues();
        cv.put("dir", dir);
        cv.put("kind", kind);
        cv.put("body", body);
        cv.put("ts", ts);
        getWritableDatabase().insert("msg", null, cv);
    }

    public List<Msg> loadAll(int limit) {
        List<Msg> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT dir, kind, body, ts FROM msg ORDER BY ts ASC LIMIT " + limit, null);
        while (c.moveToNext()) {
            out.add(new Msg(c.getString(0), c.getString(1), c.getString(2), c.getLong(3)));
        }
        c.close();
        return out;
    }

    public static class Msg {
        public final String dir;
        public final String kind;
        public final String body;
        public final long ts;

        public Msg(String dir, String kind, String body, long ts) {
            this.dir = dir;
            this.kind = kind;
            this.body = body;
            this.ts = ts;
        }
    }
}
