package com.huangqia.screencast;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Environment;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.FrameLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.ArrayAdapter;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 左侧 GitHub 抽屉：绑定账号后下滑唤出，列出你的仓库、Release，并支持多种镜像加速下载。
 */
public class GhPanel {

    public static final String[] MIRROR_NAMES = {"直连 GitHub", "ghfast.top", "gh-proxy.com", "ghproxy.net", "moeyy 镜像"};
    public static final String[] MIRROR_PREFIX = {"", "https://ghfast.top/", "https://gh-proxy.com/", "https://ghproxy.net/", "https://github.moeyy.xyz/"};

    private final Activity act;
    private final LinearLayout panel;
    private final LinearLayout listBox;
    private final TextView titleTv;
    private final ImageView avatarIv;
    private final Spinner mirrorSp;
    private final TextView hintTv;
    private int widthPx;
    private boolean shown;

    public GhPanel(Activity a, ViewGroup root) {
        act = a;
        widthPx = Math.min(dp(320), act.getResources().getDisplayMetrics().widthPixels * 4 / 5);

        panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.parseColor("#10141a"));
        panel.setElevation(dp(10));
        panel.setPadding(dp(12), dp(16), dp(12), dp(10));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.LEFT;
        panel.setLayoutParams(lp);
        panel.setTranslationX(-widthPx);
        panel.setVisibility(View.GONE);

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        avatarIv = new ImageView(act);
        avatarIv.setLayoutParams(new LinearLayout.LayoutParams(dp(30), dp(30)));
        avatarIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        head.addView(avatarIv);

        titleTv = new TextView(act);
        titleTv.setText("GitHub");
        titleTv.setTextColor(Color.parseColor("#e6edf3"));
        titleTv.setTextSize(14);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tp.setMargins(dp(8), 0, 0, 0);
        titleTv.setLayoutParams(tp);
        head.addView(titleTv);

        TextView close = pill("关闭", "#1b2028", "#8b98a8");
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { hide(); }
        });
        head.addView(close);
        panel.addView(head);

        LinearLayout mrow = new LinearLayout(act);
        mrow.setOrientation(LinearLayout.HORIZONTAL);
        mrow.setGravity(Gravity.CENTER_VERTICAL);
        mrow.setPadding(0, dp(10), 0, dp(4));

        TextView ml = new TextView(act);
        ml.setText("加速镜像");
        ml.setTextColor(Color.parseColor("#8b98a8"));
        ml.setTextSize(12);
        mrow.addView(ml);

        mirrorSp = new Spinner(act);
        ArrayAdapter<String> ad = new ArrayAdapter<>(act, android.R.layout.simple_spinner_dropdown_item, MIRROR_NAMES);
        mirrorSp.setAdapter(ad);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        sp.setMargins(dp(8), 0, 0, 0);
        mirrorSp.setLayoutParams(sp);
        mrow.addView(mirrorSp);

        TextView rf = pill("刷新", "#12324f", "#7cc4ff");
        rf.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { loadRepos(); }
        });
        mrow.addView(rf);
        panel.addView(mrow);

        hintTv = new TextView(act);
        hintTv.setText("下拉列表 = 你的仓库，点仓库看 Release");
        hintTv.setTextColor(Color.parseColor("#5b6674"));
        hintTv.setTextSize(11);
        hintTv.setPadding(0, dp(2), 0, dp(6));
        panel.addView(hintTv);

        ScrollView sv = new ScrollView(act);
        listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        sv.setLayoutParams(slp);
        panel.addView(sv);

        root.addView(panel);
    }

    public boolean isShown() { return shown; }

    public void show() {
        shown = true;
        panel.setVisibility(View.VISIBLE);
        panel.animate().translationX(0).setDuration(220).start();
        String av = act.getSharedPreferences(GitHubAuth.PREF, Context.MODE_PRIVATE).getString("avatar", "");
        if (!TextUtils.isEmpty(av)) {
            try {
                avatarIv.setImageBitmap(android.graphics.BitmapFactory.decodeFile(av));
            } catch (Exception ignored) {}
        }
        String login = GitHubAuth.login(act);
        titleTv.setText(TextUtils.isEmpty(login) ? "GitHub" : login);
        if (GitHubAuth.token(act).isEmpty()) {
            listBox.removeAllViews();
            hintTv.setText("还没绑定 GitHub，先去右上角「账号」绑一下");
        } else {
            loadRepos();
        }
    }

    public void hide() {
        shown = false;
        panel.animate().translationX(-widthPx).setDuration(200)
                .withEndAction(new Runnable() {
                    @Override public void run() { panel.setVisibility(View.GONE); }
                }).start();
    }

    private void loadRepos() {
        final String tok = GitHubAuth.token(act);
        if (tok.isEmpty()) return;
        listBox.removeAllViews();
        listBox.addView(tip("加载中…"));
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    JSONArray arr = json("https://api.github.com/user/repos?per_page=40&sort=updated&affiliation=owner", tok);
                    final List<JSONObject> repos = new ArrayList<>();
                    for (int i = 0; i < arr.length(); i++) repos.add(arr.getJSONObject(i));
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            hintTv.setText("共 " + repos.size() + " 个仓库 · " + GitHubAuth.login(act));
                            if (repos.isEmpty()) listBox.addView(tip("没有仓库"));
                            for (JSONObject o : repos) addRepoRow(o);
                        }
                    });
                } catch (Exception e) {
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            listBox.addView(tip("拉取失败：" + e.getClass().getSimpleName()));
                        }
                    });
                }
            }
        }).start();
    }

    private void addRepoRow(final JSONObject o) {
        String name = o.optString("name");
        String desc = o.optString("description");
        int stars = o.optInt("stargazers_count");
        boolean priv = o.optBoolean("private");
        LinearLayout row = card();
        TextView t1 = new TextView(act);
        t1.setText((priv ? "🔒 " : "") + name + (stars > 0 ? "  ★" + stars : ""));
        t1.setTextColor(Color.parseColor("#e6edf3"));
        t1.setTextSize(13);
        row.addView(t1);
        if (!TextUtils.isEmpty(desc)) {
            TextView t2 = new TextView(act);
            t2.setText(desc);
            t2.setTextColor(Color.parseColor("#8b98a8"));
            t2.setTextSize(10);
            t2.setPadding(0, dp(2), 0, 0);
            row.addView(t2);
        }
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { loadReleases(o.optString("full_name")); }
        });
        listBox.addView(row);
    }

    private void loadReleases(final String full) {
        final String tok = GitHubAuth.token(act);
        listBox.removeAllViews();
        TextView back = pill("← 返回仓库", "#1b2028", "#8b98a8");
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { loadRepos(); }
        });
        listBox.addView(back);
        listBox.addView(tip("读取 Release…"));
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    JSONArray arr = json("https://api.github.com/repos/" + full + "/releases?per_page=6", tok);
                    final JSONArray rel = arr;
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            TextView b = pill("← 返回仓库", "#1b2028", "#8b98a8");
                            b.setOnClickListener(new View.OnClickListener() {
                                @Override public void onClick(View v) { loadRepos(); }
                            });
                            listBox.addView(b);
                            if (rel.length() == 0) { listBox.addView(tip("这个仓库没有 Release")); return; }
                            for (int i = 0; i < rel.length(); i++) {
                                try { addReleaseRow(full, rel.getJSONObject(i)); } catch (Exception ignored) {}
                            }
                        }
                    });
                } catch (Exception e) {
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            listBox.addView(tip("拉取失败：" + e.getClass().getSimpleName()));
                        }
                    });
                }
            }
        }).start();
    }

    private void addReleaseRow(String full, JSONObject rel) throws Exception {
        String tag = rel.optString("tag_name");
        String rname = rel.optString("name");
        JSONArray assets = rel.optJSONArray("assets");
        LinearLayout box = card();
        TextView t = new TextView(act);
        t.setText(tag + (TextUtils.isEmpty(rname) || rname.equals(tag) ? "" : " · " + rname));
        t.setTextColor(Color.parseColor("#7cc4ff"));
        t.setTextSize(12);
        box.addView(t);
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                final JSONObject a = assets.getJSONObject(i);
                final String an = a.optString("name");
                long size = a.optLong("size");
                final String url = a.optString("browser_download_url");
                LinearLayout ar = new LinearLayout(act);
                ar.setOrientation(LinearLayout.HORIZONTAL);
                ar.setGravity(Gravity.CENTER_VERTICAL);
                ar.setPadding(0, dp(6), 0, 0);
                TextView anTv = new TextView(act);
                anTv.setText(an + "  (" + human(size) + ")");
                anTv.setTextColor(Color.parseColor("#c9d4e0"));
                anTv.setTextSize(11);
                anTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                ar.addView(anTv);
                TextView dl = pill("下载", "#12324f", "#7cc4ff");
                dl.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { download(url, an); }
                });
                ar.addView(dl);
                box.addView(ar);
            }
        }
        listBox.addView(box);
    }

    private void download(String url, String name) {
        try {
            int idx = mirrorSp.getSelectedItemPosition();
            String finalUrl = MIRROR_PREFIX[idx] + url;
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(finalUrl));
            r.setTitle(name);
            r.setDescription(MIRROR_NAMES[idx]);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            r.setAllowedOverMetered(true);
            DownloadManager dm = (DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
            dm.enqueue(r);
            Toast.makeText(act, "开始下载：" + name + "（" + MIRROR_NAMES[idx] + "）", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(act, "下载失败：" + e.getClass().getSimpleName(), Toast.LENGTH_SHORT).show();
        }
    }

    private static String human(long b) {
        if (b > 1024L * 1024L) return String.format("%.1f MB", b / 1048576.0);
        if (b > 1024L) return String.format("%.0f KB", b / 1024.0);
        return b + " B";
    }

    private JSONArray json(String url, String tok) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("Authorization", "Bearer " + tok);
        c.setRequestProperty("User-Agent", "jingping");
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) sb.append(line);
        r.close();
        return new JSONArray(sb.toString());
    }

    private TextView tip(String s) {
        TextView t = new TextView(act);
        t.setText(s);
        t.setTextColor(Color.parseColor("#8b98a8"));
        t.setTextSize(11);
        t.setPadding(dp(4), dp(10), 0, dp(4));
        return t;
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(act);
        l.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor("#161b22"));
        g.setCornerRadius(dp(8));
        l.setBackground(g);
        l.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, dp(4), 0, dp(4));
        l.setLayoutParams(p);
        return l;
    }

    private TextView pill(String text, String bg, String fg) {
        TextView t = new TextView(act);
        t.setText(text);
        t.setTextColor(Color.parseColor(fg));
        t.setTextSize(11);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(bg));
        g.setCornerRadius(dp(6));
        t.setBackground(g);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        return t;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, act.getResources().getDisplayMetrics());
    }
}
