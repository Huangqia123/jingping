package com.huangqia.screencast;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Environment;
import android.text.TextUtils;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ArrayAdapter;
import android.widget.ProgressBar;
import android.widget.HorizontalScrollView;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * GitHub 商店抽屉（Komi Store 风格浅色 UI）：平台筛选 + 搜索 + 卡片列表 + 应用内浏览文件 + 翻译 + 按需下载。
 */
public class GhPanel {

    public static final String[] MIRROR_NAMES = {"直连 GitHub", "ghfast.top", "gh-proxy.com", "ghproxy.net", "moeyy 镜像"};
    public static final String[] MIRROR_PREFIX = {"", "https://ghfast.top/", "https://gh-proxy.com/", "https://ghproxy.net/", "https://github.moeyy.xyz/"};

    private static final String BG = "#F1F2F6";
    private static final String CARD = "#FAFAFD";
    private static final String INK = "#1B1B21";
    private static final String SUB = "#62656E";
    private static final String ACCENT = "#5C6BC0";
    private static final String CHIP = "#E6E6EF";

    private static final String[] PLATFORMS = {"全部", "Android", "Windows", "macOS", "Linux", "HarmonyOS", "iOS"};

    private final Activity act;
    private final LinearLayout panel;
    private final LinearLayout listBox;
    private final ImageView avatarIv;
    private final Spinner mirrorSp;
    private final EditText searchEt;
    private final LinearLayout chipRow;
    private int widthPx;
    private boolean shown;
    private int platform = 0;
    private String curRepo = "";
    private String curPath = "";
    private String curBranch = "main";
    private String lastQuery = "";
    private final LinearLayout dlBox;
    private final Handler uiH = new Handler(Looper.getMainLooper());
    private final Map<Long, Object[]> dls = new LinkedHashMap<>();
    private boolean polling = false;

    public GhPanel(Activity a, ViewGroup root) {
        act = a;
        widthPx = act.getResources().getDisplayMetrics().widthPixels;

        panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.parseColor(BG));
        panel.setElevation(dp(10));
        panel.setPadding(dp(12), dp(14), dp(10), dp(8));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.LEFT;
        panel.setLayoutParams(lp);
        panel.setTranslationX(-widthPx);
        panel.setVisibility(View.GONE);

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        avatarIv = new ImageView(act);
        avatarIv.setLayoutParams(new LinearLayout.LayoutParams(dp(26), dp(26)));
        avatarIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        head.addView(avatarIv);

        TextView title = new TextView(act);
        title.setText("GitHub 商店");
        title.setTextColor(Color.parseColor(INK));
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tp.setMargins(dp(8), 0, 0, 0);
        title.setLayoutParams(tp);
        head.addView(title);

        TextView logout = pill("退出账号", CHIP, "#C0453D");
        logout.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (GitHubAuth.token(act).isEmpty()) {
                    Toast.makeText(act, "当前本来就没登录", Toast.LENGTH_SHORT).show();
                    return;
                }
                act.getSharedPreferences(GitHubAuth.PREF, Context.MODE_PRIVATE).edit()
                        .remove("gh_token").remove("gh_login").apply();
                Toast.makeText(act, "已退出 GitHub，仍可正常浏览（只是没账号权限）", Toast.LENGTH_LONG).show();
                searchRepos(lastQuery);
            }
        });
        LinearLayout.LayoutParams lo = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lo.setMargins(0, 0, dp(6), 0);
        logout.setLayoutParams(lo);
        head.addView(logout);

        TextView close = pill("关闭", CHIP, SUB);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { hide(); }
        });
        head.addView(close);
        panel.addView(head);

        // 平台胶囊
        LinearLayout chipScroll = new LinearLayout(act);
        chipScroll.setOrientation(LinearLayout.HORIZONTAL);
        chipScroll.setPadding(0, dp(10), 0, dp(4));
        chipRow = chipScroll;
        panel.addView(chipScroll);
        rebuildChips();

        // 搜索栏
        LinearLayout srow = new LinearLayout(act);
        srow.setOrientation(LinearLayout.HORIZONTAL);
        srow.setGravity(Gravity.CENTER_VERTICAL);
        srow.setPadding(0, dp(4), 0, dp(2));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(Color.parseColor(CARD));
        sbg.setCornerRadius(dp(24));
        srow.setBackground(sbg);
        srow.setPadding(dp(12), dp(2), dp(4), dp(2));

        searchEt = new EditText(act);
        searchEt.setHint("搜索仓库、描述…");
        searchEt.setHintTextColor(Color.parseColor("#9A9CA5"));
        searchEt.setTextColor(Color.parseColor(INK));
        searchEt.setTextSize(12);
        searchEt.setSingleLine(true);
        searchEt.setBackgroundColor(Color.TRANSPARENT);
        searchEt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        srow.addView(searchEt);

        TextView go = pill("搜索", ACCENT, "#FFFFFF");
        go.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { searchRepos(searchEt.getText().toString().trim()); }
        });
        srow.addView(go);
        panel.addView(srow);

        // 镜像
        LinearLayout mrow = new LinearLayout(act);
        mrow.setOrientation(LinearLayout.HORIZONTAL);
        mrow.setGravity(Gravity.CENTER_VERTICAL);
        mrow.setPadding(0, dp(6), 0, dp(4));
        TextView ml = new TextView(act);
        ml.setText("下载镜像");
        ml.setTextColor(Color.parseColor(SUB));
        ml.setTextSize(10);
        mrow.addView(ml);
        mirrorSp = new Spinner(act);
        mirrorSp.setAdapter(new ArrayAdapter<>(act, android.R.layout.simple_spinner_dropdown_item, MIRROR_NAMES));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        sp.setMargins(dp(6), 0, dp(6), 0);
        mirrorSp.setLayoutParams(sp);
        mrow.addView(mirrorSp);
        TextView mine = pill("我的仓库", CHIP, SUB);
        mine.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { loadMine(); }
        });
        mrow.addView(mine);
        panel.addView(mrow);

        dlBox = new LinearLayout(act);
        dlBox.setOrientation(LinearLayout.VERTICAL);
        panel.addView(dlBox);

        ScrollView sv = new ScrollView(act);
        listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        panel.addView(sv);

        root.addView(panel);
    }

    private void rebuildChips() {
        chipRow.removeAllViews();
        for (int i = 0; i < PLATFORMS.length; i++) {
            final int idx = i;
            boolean on = i == platform;
            TextView c = pill(PLATFORMS[i], on ? ACCENT : CHIP, on ? "#FFFFFF" : INK);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(0, 0, dp(6), 0);
            c.setLayoutParams(p);
            c.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    platform = idx;
                    rebuildChips();
                    searchRepos(searchEt.getText().toString().trim());
                }
            });
            chipRow.addView(c);
        }
    }

    public boolean isShown() { return shown; }

    public void show() {
        shown = true;
        panel.setVisibility(View.VISIBLE);
        panel.animate().translationX(0).setDuration(220).start();
        String av = act.getSharedPreferences(GitHubAuth.PREF, Context.MODE_PRIVATE).getString("avatar", "");
        if (!TextUtils.isEmpty(av)) {
            try { avatarIv.setImageBitmap(BitmapFactory.decodeFile(av)); } catch (Exception ignored) {}
        }
        if (listBox.getChildCount() == 0) searchRepos("");
    }

    public void hide() {
        shown = false;
        panel.animate().translationX(-widthPx).setDuration(200)
                .withEndAction(new Runnable() {
                    @Override public void run() { panel.setVisibility(View.GONE); }
                }).start();
    }

    /* ---------- 搜索 ---------- */

    private String queryFor(String kw) {
        String base = kw;
        switch (platform) {
            case 1: base = base.isEmpty() ? "topic:android" : base + " topic:android"; break;
            case 2: base = base.isEmpty() ? "topic:windows" : base + " topic:windows"; break;
            case 3: base = base.isEmpty() ? "topic:macos" : base + " topic:macos"; break;
            case 4: base = base.isEmpty() ? "topic:linux" : base + " topic:linux"; break;
            case 5: base = base.isEmpty() ? "harmonyos" : base + " harmonyos"; break;
            case 6: base = base.isEmpty() ? "topic:ios" : base + " topic:ios"; break;
            default: if (base.isEmpty()) base = "stars:>1000";
        }
        return base;
    }

    private void backToStore() {
        searchRepos(lastQuery);
    }

    private void searchRepos(final String kw) {
        lastQuery = kw;
        listBox.removeAllViews();
        addLoading("正在检索仓库…");
        final String q = queryFor(kw);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String url = "https://api.github.com/search/repositories?q=" + enc(q)
                            + "&sort=" + (platform == 0 && kw.isEmpty() ? "stars" : "stars")
                            + "&order=desc&per_page=30";
                    JSONObject o = jsonObject(url);
                    JSONArray arr = o.optJSONArray("items");
                    final List<JSONObject> list = new ArrayList<>();
                    if (arr != null) for (int i = 0; i < arr.length(); i++) list.add(arr.getJSONObject(i));
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            if (list.isEmpty()) { listBox.addView(tip("没有结果")); return; }
                            listBox.addView(tip(PLATFORMS[platform] + " · " + list.size() + " 个"));
                            for (JSONObject it : list) addCard(it);
                        }
                    });
                } catch (Exception e) { err(e); }
            }
        }).start();
    }

    private void loadMine() {
        if (GitHubAuth.token(act).isEmpty()) {
            Toast.makeText(act, "先绑定 GitHub 再看自己的仓库", Toast.LENGTH_SHORT).show();
            return;
        }
        listBox.removeAllViews();
        addLoading("正在加载…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    JSONArray arr = jsonArray("https://api.github.com/user/repos?per_page=100&sort=updated&affiliation=owner");
                    final List<JSONObject> list = new ArrayList<>();
                    for (int i = 0; i < arr.length(); i++) list.add(arr.getJSONObject(i));
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            for (JSONObject it : list) addCard(it);
                        }
                    });
                } catch (Exception e) { err(e); }
            }
        }).start();
    }

    /* ---------- 卡片 ---------- */

    private void addCard(final JSONObject o) {
        final String full = o.optString("full_name");
        String desc = o.optString("description", "");
        int stars = o.optInt("stargazers_count");
        String lang = o.optString("language");
        final String branch = TextUtils.isEmpty(o.optString("default_branch")) ? "main" : o.optString("default_branch");
        String ownerAvatar = "";
        JSONObject owner = o.optJSONObject("owner");
        if (owner != null) ownerAvatar = owner.optString("avatar_url");

        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(CARD));
        g.setCornerRadius(dp(18));
        card.setBackground(g);
        card.setPadding(dp(12), dp(12), dp(12), dp(10));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.setMargins(0, dp(5), 0, dp(5));
        card.setLayoutParams(cp);

        // 头部：图标 + 名称/作者
        LinearLayout hr = new LinearLayout(act);
        hr.setOrientation(LinearLayout.HORIZONTAL);
        hr.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(act);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable ig = new GradientDrawable();
        ig.setColor(Color.parseColor(CHIP));
        ig.setCornerRadius(dp(12));
        icon.setBackground(ig);
        if (!TextUtils.isEmpty(ownerAvatar)) loadIcon(icon, ownerAvatar);
        hr.addView(icon);

        LinearLayout info = new LinearLayout(act);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        ip.setMargins(dp(10), 0, dp(6), 0);
        info.setLayoutParams(ip);

        TextView nm = new TextView(act);
        nm.setText(full.contains("/") ? full.substring(full.indexOf('/') + 1) : full);
        nm.setTextColor(Color.parseColor(INK));
        nm.setTextSize(15);
        nm.setTypeface(Typeface.DEFAULT_BOLD);
        nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(nm);

        TextView sub = new TextView(act);
        sub.setText("@" + (full.contains("/") ? full.substring(0, full.indexOf('/')) : "") + "  ◆  " + (TextUtils.isEmpty(lang) || "null".equals(lang) ? "—" : lang));
        sub.setTextColor(Color.parseColor(SUB));
        sub.setTextSize(11);
        info.addView(sub);
        hr.addView(info);

        TextView star = pill("★" + fmt(stars), "#E7E7F5", ACCENT);
        hr.addView(star);
        card.addView(hr);

        if (!TextUtils.isEmpty(desc) && !"null".equals(desc)) {
            TextView d = new TextView(act);
            d.setText(desc);
            d.setTextColor(Color.parseColor("#3C3F47"));
            d.setTextSize(12);
            d.setPadding(0, dp(8), 0, dp(2));
            d.setMaxLines(4);
            d.setEllipsize(android.text.TextUtils.TruncateAt.END);
            card.addView(d);
        }

        // 平台标签
        LinearLayout chips = new LinearLayout(act);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(0, dp(8), 0, dp(8));
        String[] plats = detectPlatforms(o);
        for (String p : plats) {
            TextView c = pill(p, CHIP, "#3C3F47");
            LinearLayout.LayoutParams pcp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pcp.setMargins(0, 0, dp(6), 0);
            c.setLayoutParams(pcp);
            chips.addView(c);
        }
        card.addView(chips);

        // 底栏
        View line = new View(act);
        line.setBackgroundColor(Color.parseColor("#E3E4EC"));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp2.setMargins(0, dp(2), 0, dp(6));
        line.setLayoutParams(lp2);
        card.addView(line);

        LinearLayout foot = new LinearLayout(act);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        TextView meta = new TextView(act);
        meta.setText("★ " + fmt(stars) + " stars   ·   " + daysAgo(o.optString("pushed_at")));
        meta.setTextColor(Color.parseColor(SUB));
        meta.setTextSize(11);
        meta.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        foot.addView(meta);
        TextView read = pill("浏览 ›", CHIP, INK);
        foot.addView(read);
        card.addView(foot);

        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openRepo(full, branch); }
        });
        listBox.addView(card);
    }

    private String[] detectPlatforms(JSONObject o) {
        String lang = o.optString("language");
        String name = o.optString("name", "").toLowerCase();
        String desc = o.optString("description", "").toLowerCase();
        List<String> ps = new ArrayList<>();
        String topics = o.optJSONArray("topics") == null ? "" : o.optJSONArray("topics").toString().toLowerCase();
        String all = (name + " " + desc + " " + topics).toLowerCase();
        if (all.contains("android") || all.contains("apk") || all.contains("kotlin") || all.contains("f-droid") || all.contains("fdroid")) ps.add("Android");
        if (all.contains("windows") || all.contains("win32") || all.contains("win64")) ps.add("Windows");
        if (all.contains("macos") || all.contains("mac os") || all.contains("swift") || all.contains("darwin")) ps.add("macOS");
        if (all.contains("linux") || all.contains("ubuntu") || all.contains("deb")) ps.add("Linux");
        if (all.contains("鸿蒙") || all.contains("harmonyos") || all.contains("openharmony")) ps.add("HarmonyOS");
        if (all.contains("ios") || all.contains("iphone") || all.contains("ipad")) ps.add("iOS");
        if (ps.isEmpty()) {
            if ("Java".equals(lang) || "Kotlin".equals(lang) || "Dart".equals(lang)) ps.add("Android");
            else if ("C++".equals(lang) || "Rust".equals(lang) || "C".equals(lang) || "Go".equals(lang)) { ps.add("Windows"); ps.add("Linux"); }
            else ps.add("通用");
        }
        return ps.toArray(new String[0]);
    }

    private void loadIcon(final ImageView iv, final String url) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    InputStream in = new URL(url).openStream();
                    final Bitmap bm = BitmapFactory.decodeStream(in);
                    in.close();
                    if (bm == null) return;
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() { iv.setImageBitmap(bm); }
                    });
                } catch (Exception ignored) {}
            }
        }).start();
    }

    /* ---------- 仓库页（先看发布版，再看源码） ---------- */

    private void openRepo(final String full, final String branch) {
        curRepo = full; curPath = ""; curBranch = branch;
        listBox.removeAllViews();
        listBox.addView(crumb(full, ""));
        listBox.addView(tabRow(full, branch));
        addLoading("正在读取发布版本…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    JSONArray arr = jsonArray("https://api.github.com/repos/" + full + "/releases?per_page=" + REL_PAGE);
                    final JSONArray rel = arr;
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            listBox.addView(crumb(full, ""));
                            listBox.addView(tabRow(full, branch));
                            if (rel.length() == 0) {
                                listBox.addView(tip("这个仓库没有 Release（很多文档类仓库就没有）。"));
                                TextView toCode = pill("看源码文件 ›", ACCENT, "#FFFFFF");
                                toCode.setOnClickListener(new View.OnClickListener() {
                                    @Override public void onClick(View v) { browse(full, "", branch); }
                                });
                                listBox.addView(toCode);
                                return;
                            }
                            for (int i = 0; i < rel.length(); i++) {
                                try { addReleaseCard(full, branch, rel.getJSONObject(i)); } catch (Exception ignored) {}
                            }
                            if (rel.length() >= REL_PAGE) addMoreReleases(full, branch, 2);
                        }
                    });
                } catch (Exception e) {
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            listBox.addView(crumb(full, ""));
                            listBox.addView(tabRow(full, branch));
                            listBox.addView(tip("Release 读取失败，可以直接看源码"));
                        }
                    });
                }
            }
        }).start();
    }

    private static final int REL_PAGE = 10;

    /** 追加下一页发布版本；GitHub 单页最多 100，按页翻能看全 */
    private void addMoreReleases(final String full, final String branch, final int page) {
        final TextView more = pill("加载更多发布版本 ›", ACCENT, "#FFFFFF");
        more.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                listBox.removeView(more);
                more.setText("读取中…");
                more.setEnabled(false);
                new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            final JSONArray arr = jsonArray("https://api.github.com/repos/" + full
                                    + "/releases?per_page=" + REL_PAGE + "&page=" + page);
                            act.runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    for (int i = 0; i < arr.length(); i++) {
                                        try { addReleaseCard(full, branch, arr.getJSONObject(i)); } catch (Exception ignored) {}
                                    }
                                    if (arr.length() >= REL_PAGE) addMoreReleases(full, branch, page + 1);
                                    else listBox.addView(tip("没有更多了"));
                                }
                            });
                        } catch (Exception e) {
                            act.runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    more.setText("加载失败，点我再试");
                                    more.setEnabled(true);
                                    listBox.addView(more);
                                }
                            });
                        }
                    }
                }).start();
            }
        });
        listBox.addView(more);
    }

    private View tabRow(final String full, final String branch) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(4), 0, dp(4));
        TextView back = pill("← 商店", CHIP, INK);
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { backToStore(); }
        });
        row.addView(back);
        LinearLayout.LayoutParams pb = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pb.setMargins(dp(6), 0, 0, 0);
        TextView rel = pill("发布版本", ACCENT, "#FFFFFF");
        rel.setLayoutParams(pb);
        rel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openRepo(full, branch); }
        });
        row.addView(rel);
        TextView code = pill("源码文件", CHIP, INK);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(6), 0, 0, 0);
        code.setLayoutParams(p);
        code.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { browse(full, "", branch); }
        });
        row.addView(code);
        TextView star = pill("★ 收藏", CHIP, INK);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p2.setMargins(dp(6), 0, 0, 0);
        star.setLayoutParams(p2);
        row.addView(star);
        return row;
    }

    private void addReleaseCard(final String full, final String branch, JSONObject rel) throws Exception {
        String tag = rel.optString("tag_name");
        String rname = rel.optString("name");
        String date = rel.optString("published_at");
        JSONArray assets = rel.optJSONArray("assets");

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(CARD));
        g.setCornerRadius(dp(16));
        box.setBackground(g);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.setMargins(0, dp(5), 0, dp(5));
        box.setLayoutParams(bp);

        TextView t = new TextView(act);
        t.setText(tag + (TextUtils.isEmpty(rname) || rname.equals(tag) ? "" : " · " + rname));
        t.setTextColor(Color.parseColor(INK));
        t.setTextSize(13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(t);

        TextView d = new TextView(act);
        d.setText("发布 " + daysAgo(date));
        d.setTextColor(Color.parseColor(SUB));
        d.setTextSize(10);
        d.setPadding(0, dp(2), 0, dp(4));
        box.addView(d);

        if (assets != null && assets.length() > 0) {
            for (int i = 0; i < assets.length(); i++) {
                final JSONObject a = assets.getJSONObject(i);
                final String an = a.optString("name");
                long size = a.optLong("size");
                final String url = a.optString("browser_download_url");
                LinearLayout ar = new LinearLayout(act);
                ar.setOrientation(LinearLayout.HORIZONTAL);
                ar.setGravity(Gravity.CENTER_VERTICAL);
                ar.setPadding(0, dp(5), 0, 0);
                TextView anTv = new TextView(act);
                anTv.setText(an + "\n" + human(size));
                anTv.setTextColor(Color.parseColor("#25262B"));
                anTv.setTextSize(11);
                anTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                ar.addView(anTv);
                TextView dl = pill("下载", ACCENT, "#FFFFFF");
                dl.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { download(url, an); }
                });
                ar.addView(dl);
                box.addView(ar);
            }
        } else {
            box.addView(tip("这个版本没有上传附件，只能看源码"));
        }
        listBox.addView(box);
    }

    /* ---------- 文件树 ---------- */

    private void browse(final String full, final String path, final String branch) {
        curRepo = full; curPath = path; curBranch = branch;
        listBox.removeAllViews();
        listBox.addView(crumb(full, path));
        addLoading("正在读取目录…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String raw = rawString("https://api.github.com/repos/" + full + "/contents/"
                            + encPath(path) + "?ref=" + enc(branch));
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            listBox.addView(crumb(full, path));
                            try {
                                if (raw.trim().startsWith("[")) {
                                    JSONArray arr = new JSONArray(raw);
                                    for (int i = 0; i < arr.length(); i++) addEntry(full, branch, arr.getJSONObject(i));
                                } else {
                                    addEntry(full, branch, new JSONObject(raw));
                                }
                            } catch (Exception e) { listBox.addView(tip("解析失败")); }
                        }
                    });
                } catch (Exception e) { err(e); }
            }
        }).start();
    }

    private void addEntry(final String full, final String branch, JSONObject o) {
        final String type = o.optString("type");
        final String name = o.optString("name");
        final String path = o.optString("path");
        final long size = o.optLong("size");
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(10), dp(10), dp(10));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(CARD));
        g.setCornerRadius(dp(12));
        row.setBackground(g);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.setMargins(0, dp(3), 0, dp(3));
        row.setLayoutParams(rp);

        TextView n = new TextView(act);
        n.setText(("dir".equals(type) ? "📁 " : "📄 ") + name + ("file".equals(type) && size > 0 ? "  " + human(size) : ""));
        n.setTextColor("dir".equals(type) ? Color.parseColor(ACCENT) : Color.parseColor(INK));
        n.setTextSize(12);
        n.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(n);

        if ("dir".equals(type)) {
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { browse(full, path, branch); }
            });
        } else {
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openFile(full, path, branch, name, size); }
            });
        }
        listBox.addView(row);
    }

    /* ---------- 文件查看 ---------- */

    private void openFile(final String full, final String path, final String branch, final String name, final long size) {
        String lower = name.toLowerCase();
        boolean isImg = lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".bmp");
        boolean isZip = lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".apk") || lower.endsWith(".aar");
        boolean isDocx = lower.endsWith(".docx") || lower.endsWith(".xlsx") || lower.endsWith(".pptx") || lower.endsWith(".epub");
        boolean isText = lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".json") || lower.endsWith(".xml")
                || lower.endsWith(".java") || lower.endsWith(".kt") || lower.endsWith(".js") || lower.endsWith(".ts")
                || lower.endsWith(".py") || lower.endsWith(".sh") || lower.endsWith(".c") || lower.endsWith(".h")
                || lower.endsWith(".cpp") || lower.endsWith(".gradle") || lower.endsWith(".yml") || lower.endsWith(".yaml")
                || lower.endsWith(".html") || lower.endsWith(".css") || lower.endsWith(".sql") || lower.endsWith(".ini")
                || lower.endsWith(".cfg") || lower.endsWith(".toml") || lower.endsWith(".log") || lower.endsWith(".csv")
                || size < 60 * 1024;

        listBox.removeAllViews();
        listBox.addView(crumb(full, path));

        if (isImg) { showImage(full, path, branch); return; }
        if (isZip) { showZip(full, path, branch, name); return; }
        if (!isText && !isDocx) { notViewable(full, path, name, branch); return; }
        addLoading("正在读取文件…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    JSONObject o = jsonObject("https://api.github.com/repos/" + full + "/contents/" + encPath(path) + "?ref=" + enc(branch));
                    String b64 = o.optString("content").replace("\n", "").replace("\r", "");
                    byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                    String text = isDocx ? extractDocx(bytes) : new String(bytes, "UTF-8");
                    final String body = text;
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            listBox.addView(crumb(full, path));
                            listBox.addView(readerBar(full, path, branch, name, body, false));
                            listBox.addView(readerText(body));
                        }
                    });
                } catch (Exception e) {
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            listBox.addView(crumb(full, path));
                            listBox.addView(tip("读不出来（可能超 1MB），下载看"));
                            listBox.addView(dlBtn(full, path, branch, name));
                        }
                    });
                }
            }
        }).start();
    }

    private View dlBtn(final String full, final String path, final String branch, final String name) {
        TextView dl = pill("下载", ACCENT, "#FFFFFF");
        dl.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                download("https://github.com/" + full + "/raw/" + branch + "/" + path, name);
            }
        });
        return dl;
    }

    private View readerBar(final String full, final String path, final String branch, final String name, final String body, boolean isListing) {
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(4), 0, dp(6));
        if (!isListing) {
            TextView tr = pill("翻译成中文", ACCENT, "#FFFFFF");
            tr.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { translate(body, name); }
            });
            bar.addView(tr);
        }
        TextView dl = pill("下载", CHIP, INK);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(6), 0, 0, 0);
        dl.setLayoutParams(p);
        dl.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                download("https://github.com/" + full + "/raw/" + branch + "/" + path, name);
            }
        });
        bar.addView(dl);
        return bar;
    }

    private View readerText(String body) {
        TextView tv = new TextView(act);
        tv.setText(body.length() > 60000 ? body.substring(0, 60000) + "\n…（截断）" : body);
        tv.setTextColor(Color.parseColor("#25262B"));
        tv.setTextSize(10);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(dp(2), 1.2f);
        tv.setPadding(dp(8), dp(8), dp(8), dp(12));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(CARD));
        g.setCornerRadius(dp(12));
        tv.setBackground(g);
        return tv;
    }

    private void showImage(final String full, final String path, final String branch) {
        String url = "https://raw.githubusercontent.com/" + full + "/" + branch + "/" + path;
        final String fu = MIRROR_PREFIX[mirrorSp.getSelectedItemPosition()] + url;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    InputStream in = new URL(fu).openStream();
                    final Bitmap bm = BitmapFactory.decodeStream(in);
                    in.close();
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (bm == null) { listBox.addView(tip("图片解码失败")); return; }
                            ImageView iv = new ImageView(act);
                            iv.setImageBitmap(bm);
                            iv.setAdjustViewBounds(true);
                            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                            listBox.addView(iv);
                        }
                    });
                } catch (Exception e) { err(e); }
            }
        }).start();
    }

    private void showZip(final String full, final String path, final String branch, final String name) {
        addLoading("正在解析压缩包…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String url = "https://github.com/" + full + "/raw/" + branch + "/" + path;
                    InputStream in = new URL(MIRROR_PREFIX[mirrorSp.getSelectedItemPosition()] + url).openStream();
                    java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(in);
                    StringBuilder sb = new StringBuilder();
                    int cnt = 0;
                    java.util.zip.ZipEntry e;
                    while ((e = z.getNextEntry()) != null && cnt < 300) {
                        sb.append(e.isDirectory() ? "📁 " : "📄 ").append(e.getName())
                                .append(e.getSize() > 0 ? "  " + human(e.getSize()) : "").append("\n");
                        cnt++;
                    }
                    z.close(); in.close();
                    final String listing = sb.toString();
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.addView(readerBar(full, path, branch, name, listing, true));
                            listBox.addView(readerText(listing.isEmpty() ? "空包或无法解析" : listing));
                        }
                    });
                } catch (Exception e) {
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() { notViewable(full, path, name, branch); }
                    });
                }
            }
        }).start();
    }

    private void notViewable(String full, String path, String name, String branch) {
        listBox.addView(tip("这个格式不便在线读，下载再看：" + name));
        listBox.addView(dlBtn(full, path, branch, name));
    }

    private String extractDocx(byte[] bytes) throws Exception {
        java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes));
        java.util.zip.ZipEntry e;
        StringBuilder plain = new StringBuilder();
        while ((e = z.getNextEntry()) != null) {
            String n = e.getName();
            if (!n.endsWith(".xml")) continue;
            if (!(n.contains("word/document") || n.contains("sharedStrings") || n.contains("slide") || n.contains("content.xhtml"))) continue;
            BufferedReader r = new BufferedReader(new InputStreamReader(z, "UTF-8"));
            StringBuilder x = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null) x.append(l);
            plain.append(x.toString().replaceAll("<w:p[^>]*>", "\n").replaceAll("<[^>]+>", "")).append("\n");
        }
        z.close();
        return plain.toString().replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replaceAll("(?m)^\\s*\\n", "").replaceAll("\n{3,}", "\n\n").trim();
    }

    /* ---------- 翻译 ---------- */

    private void translate(final String text, final String name) {
        if (text.trim().isEmpty()) return;
        listBox.addView(tip("翻译中…（免费公共接口）"));
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String src = text.length() > 30000 ? text.substring(0, 30000) : text;
                    StringBuilder out = new StringBuilder();
                    for (int i = 0; i < src.length(); i += 1200) {
                        out.append(gt(src.substring(i, Math.min(src.length(), i + 1200))));
                    }
                    final String res = out.toString();
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.removeAllViews();
                            listBox.addView(crumb(curRepo, curPath));
                            listBox.addView(tip("译文：" + name));
                            listBox.addView(readerText(res));
                            TextView back = pill("重开原文", CHIP, INK);
                            back.setOnClickListener(new View.OnClickListener() {
                                @Override public void onClick(View v) { openFile(curRepo, curPath, curBranch, name, 1); }
                            });
                            listBox.addView(back);
                        }
                    });
                } catch (Exception e) {
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            listBox.addView(tip("翻译失败：" + e.getClass().getSimpleName() + "，换网络再试"));
                        }
                    });
                }
            }
        }).start();
    }

    private String gt(String q) throws Exception {
        String u = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=zh-CN&dt=t&q=" + enc(q);
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        JSONArray arr = new JSONArray(sb.toString());
        JSONArray segs = arr.getJSONArray(0);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < segs.length(); i++) {
            JSONArray s = segs.optJSONArray(i);
            if (s != null) out.append(s.optString(0));
        }
        return out.toString();
    }

    /* ---------- 下载 ---------- */

    private void download(String url, String name) {
        try {
            int idx = mirrorSp.getSelectedItemPosition();
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(MIRROR_PREFIX[idx] + url));
            r.setTitle(name);
            r.setDescription(MIRROR_NAMES[idx]);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            r.setAllowedOverMetered(true);
            DownloadManager dm = (DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
            long id = dm.enqueue(r);
            Toast.makeText(act, "开始下载：" + name + "（" + MIRROR_NAMES[idx] + "）", Toast.LENGTH_SHORT).show();
            addDlRow(id, name);
            startPolling();
        } catch (Exception e) {
            Toast.makeText(act, "下载失败：" + e.getClass().getSimpleName(), Toast.LENGTH_SHORT).show();
        }
    }

    /* ---------- 下载进度 / 自动安装 ---------- */

    private void addDlRow(final long id, final String name) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(CARD));
        g.setCornerRadius(dp(14));
        row.setBackground(g);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.setMargins(0, 0, 0, dp(6));
        row.setLayoutParams(rp);

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView nm = new TextView(act);
        nm.setText(name);
        nm.setTextColor(Color.parseColor(INK));
        nm.setTextSize(12);
        nm.setSingleLine(true);
        nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        nm.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        top.addView(nm);

        TextView st = new TextView(act);
        st.setText("0%");
        st.setTextColor(Color.parseColor(SUB));
        st.setTextSize(11);
        top.addView(st);
        row.addView(top);

        ProgressBar pb = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setProgress(0);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        pp.setMargins(0, dp(6), 0, 0);
        pb.setLayoutParams(pp);
        row.addView(pb);

        dlBox.addView(row);
        dls.put(id, new Object[]{name, row, pb, st});
    }

    private void startPolling() {
        if (polling) return;
        polling = true;
        uiH.post(new Runnable() {
            @Override public void run() {
                if (dls.isEmpty()) { polling = false; return; }
                DownloadManager dm = (DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
                java.util.Iterator<Map.Entry<Long, Object[]>> it = dls.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<Long, Object[]> e = it.next();
                    long id = e.getKey();
                    Object[] v = e.getValue();
                    String name = (String) v[0];
                    ProgressBar pb = (ProgressBar) v[2];
                    TextView st = (TextView) v[3];
                    try {
                        android.database.Cursor c = dm.query(new DownloadManager.Query().setFilterById(id));
                        if (c == null) { it.remove(); continue; }
                        if (c.moveToFirst()) {
                            int status = c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS));
                            long done = c.getLong(c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                            long total = c.getLong(c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                            if (status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PENDING) {
                                int pct = total > 0 ? (int) (done * 100 / total) : 0;
                                pb.setProgress(pct);
                                st.setText(pct + "%  ·  " + human(done) + " / " + (total > 0 ? human(total) : "?"));
                            } else if (status == DownloadManager.STATUS_SUCCESSFUL) {
                                pb.setProgress(100);
                                st.setText("完成");
                                it.remove();
                                onDlDone(name);
                            } else if (status == DownloadManager.STATUS_FAILED) {
                                st.setText("失败");
                                st.setTextColor(Color.parseColor("#C0453D"));
                                it.remove();
                            }
                        }
                        c.close();
                    } catch (Exception ex) { it.remove(); }
                }
                if (!dls.isEmpty()) uiH.postDelayed(this, 700);
                else polling = false;
            }
        });
    }

    private void onDlDone(String name) {
        File f = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), name);
        if (name.toLowerCase().endsWith(".apk")) {
            Toast.makeText(act, "下载完成，准备安装…（需允许「安装未知应用」）", Toast.LENGTH_LONG).show();
            uiH.postDelayed(new Runnable() {
                @Override public void run() { installApk(f); }
            }, 600);
        } else {
            Toast.makeText(act, "已保存到 Download/" + name, Toast.LENGTH_SHORT).show();
        }
    }

    /** Shizuku / ADB 授权下静默安装：不校验权限布尔值，直接尝试并回读真实输出 */
    private boolean adbInstall(File f) {
        try {
            if (!rikka.shizuku.Shizuku.pingBinder()) return false;
            if (rikka.shizuku.Shizuku.checkSelfPermission() != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                try { rikka.shizuku.Shizuku.requestPermission(1001); } catch (Throwable ignored) {}
            }
            Process p = rikka.shizuku.Shizuku.newProcess(
                    new String[]{"sh", "-c", "pm install -r --user 0 " + f.getAbsolutePath()}, null, null);
            StringBuilder log = new StringBuilder();
            try {
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
                String l;
                while ((l = r.readLine()) != null) log.append(l).append(' ');
                r.close();
            } catch (Throwable ignored) {}
            try {
                java.io.BufferedReader er = new java.io.BufferedReader(new java.io.InputStreamReader(p.getErrorStream()));
                String l;
                while ((l = er.readLine()) != null) log.append(l).append(' ');
                er.close();
            } catch (Throwable ignored) {}
            int code = p.waitFor();
            String out = log.toString().trim();
            boolean ok = code == 0 || out.contains("Success");
            Toast.makeText(act, ok ? "ADB 静默安装成功" : ("ADB 输出：" + (out.isEmpty() ? ("exit " + code) : out)),
                    ok ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
            return ok;
        } catch (Throwable e) {
            Toast.makeText(act, "ADB 调用异常：" + e.getClass().getSimpleName(), Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    private boolean hasRoot() {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            String line = r.readLine();
            r.close();
            p.waitFor();
            return line != null && line.contains("uid=0");
        } catch (Exception e) {
            return false;
        }
    }

    private void installApk(File f) {
        if (!f.exists()) { Toast.makeText(act, "文件不存在：" + f.getName(), Toast.LENGTH_SHORT).show(); return; }
        // 优先级：Shizuku(ADB) → su(root) → 系统安装器
        if (adbInstall(f)) return;
        if (hasRoot()) {
            try {
                Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "pm install -r " + f.getAbsolutePath()});
                int code = p.waitFor();
                if (code == 0) { Toast.makeText(act, "已静默安装：" + f.getName(), Toast.LENGTH_SHORT).show(); return; }
            } catch (Exception ignored) {}
        }
        try {
            android.content.pm.PackageManager pm = act.getPackageManager();
            android.content.pm.PackageInfo pi = pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    act, act.getPackageName() + ".fileprovider", f);
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
            if (pi != null) {
                Toast.makeText(act, "开始安装：" + pi.packageName, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(act, "打不开安装器：" + e.getClass().getSimpleName() + "，去 Download 目录手动装", Toast.LENGTH_LONG).show();
        }
    }

    /* ---------- 工具 ---------- */

    private View crumb(final String full, final String path) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(act);
        t.setText(full);
        t.setTextColor(Color.parseColor(ACCENT));
        t.setTextSize(12);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(t);
        if (!TextUtils.isEmpty(path)) {
            TextView p = new TextView(act);
            p.setText("/" + path);
            p.setTextColor(Color.parseColor(SUB));
            p.setTextSize(10);
            box.addView(p);
        }
        LinearLayout nav = new LinearLayout(act);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setPadding(0, dp(4), 0, dp(2));
        TextView up = pill("← 上一级", CHIP, INK);
        up.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String parent = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
                browse(full, parent, curBranch);
            }
        });
        nav.addView(up);
        TextView home = pill("根目录", CHIP, INK);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p2.setMargins(dp(6), 0, 0, 0);
        home.setLayoutParams(p2);
        home.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { browse(full, "", curBranch); }
        });
        nav.addView(home);
        box.addView(nav);
        return box;
    }

    private String encPath(String path) {
        if (TextUtils.isEmpty(path)) return "";
        String[] parts = path.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(enc(parts[i]));
        }
        return sb.toString();
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static String human(long b) {
        if (b > 1048576L) return String.format("%.1f MB", b / 1048576.0);
        if (b > 1024L) return String.format("%.0f KB", b / 1024.0);
        return b + " B";
    }

    private static String fmt(int n) {
        if (n >= 1000) return String.format("%.0fk", n / 1000.0);
        return String.valueOf(n);
    }

    private static String daysAgo(String iso) {
        if (TextUtils.isEmpty(iso)) return "—";
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'");
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            long t = f.parse(iso.substring(0, 19) + "Z").getTime();
            long d = (System.currentTimeMillis() - t) / 86400000L;
            if (d <= 0) return "今天";
            if (d < 30) return d + " 天前";
            if (d < 365) return (d / 30) + " 个月前";
            return (d / 365) + " 年前";
        } catch (Exception e) { return "—"; }
    }

    private void err(final Exception e) {
        act.runOnUiThread(new Runnable() {
            @Override public void run() {
                listBox.removeAllViews();
                String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                if (m.contains("403")) m = "GitHub 限流了（未登录配额小），等一会或先绑账号";
                if (m.contains("404")) m = "404：路径或分支不对";
                listBox.addView(tip("出错了：" + m));
            }
        });
    }

    private String rawString(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        String tok = GitHubAuth.token(act);
        if (!TextUtils.isEmpty(tok)) c.setRequestProperty("Authorization", "Bearer " + tok);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "jingping");
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) sb.append(line);
        r.close();
        if (code >= 400) throw new Exception("HTTP " + code);
        return sb.toString();
    }

    private JSONObject jsonObject(String url) throws Exception { return new JSONObject(rawString(url)); }

    private JSONArray jsonArray(String url) throws Exception { return new JSONArray(rawString(url)); }

    private void addLoading(String label) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(0, dp(18), 0, dp(8));
        LoadingView lv = new LoadingView(act);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(46), dp(46));
        lv.setLayoutParams(lp);
        box.addView(lv);
        WaveBar wb = new WaveBar(act);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(20));
        wp.setMargins(dp(16), dp(10), dp(16), dp(4));
        wb.setLayoutParams(wp);
        box.addView(wb);
        TextView t = new TextView(act);
        t.setText(label);
        t.setTextColor(Color.parseColor(SUB));
        t.setTextSize(11);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        listBox.addView(box);
    }

    private TextView tip(String s) {
        TextView t = new TextView(act);
        t.setText(s);
        t.setTextColor(Color.parseColor(SUB));
        t.setTextSize(11);
        t.setPadding(dp(4), dp(10), 0, dp(4));
        return t;
    }

    private TextView pill(String text, String bg, String fg) {
        TextView t = new TextView(act);
        t.setText(text);
        t.setTextColor(Color.parseColor(fg));
        t.setTextSize(11);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(bg));
        g.setCornerRadius(dp(16));
        t.setBackground(g);
        t.setPadding(dp(12), dp(5), dp(12), dp(5));
        return t;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, act.getResources().getDisplayMetrics());
    }
}
