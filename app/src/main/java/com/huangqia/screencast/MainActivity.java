package com.huangqia.screencast;

import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.res.Configuration;
import android.content.DialogInterface;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.content.ComponentName;
import android.provider.Settings;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Rational;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;


import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity implements BackgroundCore.UiCallback {

    private GhPanel ghPanel;
    private FrameLayout pipRoot;
    private TextView pipStatus;
    private int[] pipSavedVis;
    private android.speech.tts.TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean autoRead = true;
    private TextView scanTts;

    private static final int REQ_PROJECTION = 1001;
    private static final int REQ_IMAGE = 1003;
    private static final int REQ_AVATAR = 1004;
    private static final String PREF = "camlink";

    private MediaProjectionManager mpm;
    private EditText channelInput;
    private Button startBtn;
    private TextView status;
    private boolean running = false;

    private LinearLayout chatList;
    private ScrollView chatScroll;
    private EditText chatInput;
    private TextView chatState;

    private ChatStore store;
    private TextView rxLine;
    private int rxCount = 0;
    private TextView btnCtrl;
    private TextView btnAdb;
    private volatile boolean remoteCtrlOn = false;
    /** 远控通道：accessibility=无障碍手势；adb=Shizuku ADB shell（不依赖无障碍） */
    private volatile String remoteChannel = "accessibility";
    private volatile boolean pendingAdbStart = false;
    private volatile boolean pendingA11yStart = false;
    // 每条 shell 命令独立线程：单条卡死也不会堵死后续 MQTT shell 指令
    private final ExecutorService shellExec = Executors.newCachedThreadPool();
    private final ExecutorService fileExec = Executors.newSingleThreadExecutor();
    private static final int REQ_SHIZUKU = 2001;
    private static final Pattern SHELL_SENSITIVE_RE = Pattern.compile(
            "(?i)(支付密码|锁屏密码|银行卡|信用卡|卡号|CVV|安全码|验证码|支付口令|开屏密码|解锁密码)");
    private int ctrlRxCount = 0;
    private final Set<String> ctrlIds = Collections.synchronizedSet(new LinkedHashSet<String>());
    private volatile long lastCtrlNotify = 0L;
    private ImageView avatar;
    private TextView nickTv;
    private String myName = "";
    private String myAvatarB64 = "";
    private String avatarFile = "";
    private RelayClient mqtt;
    private final java.util.concurrent.ExecutorService mqttExec =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile String mqttTopic = "";
    private volatile int mqttGen = 0;
    private String channel = "0813";
    private String roomPwd = "";
    private boolean roomPublic = false;
    private String myId = "and-" + UUID.randomUUID().toString().substring(0, 6);
    private final java.util.Set<String> rcvIds = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());

    private final java.util.Set<String> sentIds =
            Collections.synchronizedSet(new LinkedHashSet<String>());

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);

    /** Shizuku 授权结果 / binder 状态回调（可能在 binder 线程，切回主线程刷 UI） */
    private final rikka.shizuku.Shizuku.OnRequestPermissionResultListener shizukuPermListener =
            new rikka.shizuku.Shizuku.OnRequestPermissionResultListener() {
                @Override public void onRequestPermissionResult(int requestCode, int grantResult) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            refreshAdbButton();
                            boolean ok = grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED;
                            if (requestCode == REQ_SHIZUKU) {
                                Toast.makeText(MainActivity.this,
                                        ok ? "Shizuku 已授权，ADB 控制通道就绪" : "Shizuku 授权被拒绝",
                                        Toast.LENGTH_LONG).show();
                            }
                            if (ok && pendingAdbStart && !remoteCtrlOn) {
                                pendingAdbStart = false;
                                setRemoteControl(true, "adb", true);
                            } else if (!ok && requestCode == REQ_SHIZUKU) {
                                pendingAdbStart = false;
                            }
                            if (remoteCtrlOn) publishCtlState(true);
                        }
                    });
                }
            };
    private final rikka.shizuku.Shizuku.OnBinderReceivedListener shizukuBinderReceived =
            new rikka.shizuku.Shizuku.OnBinderReceivedListener() {
                @Override public void onBinderReceived() {
                    ui.post(new Runnable() { @Override public void run() { refreshAdbButton(); } });
                }
            };
    private final rikka.shizuku.Shizuku.OnBinderDeadListener shizukuBinderDead =
            new rikka.shizuku.Shizuku.OnBinderDeadListener() {
                @Override public void onBinderDead() {
                    ui.post(new Runnable() { @Override public void run() {
                        refreshAdbButton();
                        if (remoteCtrlOn) publishCtlState(true);
                    } });
                }
            };

    private int tickCount = 0;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            tickCount++;
            // 公共 broker 不保留消息：远控中每 ~2.4 秒重播一次状态，后进来的网页 / Agent 也能发现
            if (tickCount % 3 == 0 && remoteCtrlOn) publishCtlState(true);
            if (tickCount % 12 == 0) {
                boolean up = false;
                try { up = (mqtt != null && mqtt.isConnected()); } catch (Exception ignored) {}
                if (!up) connectChat();
            }
            ui.postDelayed(this, 800);
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        autoRead = getSharedPreferences(PREF, MODE_PRIVATE).getBoolean("auto_read", true);
        scanTts = (TextView) findViewById(R.id.btn_tts);
        initTts();

        final ViewGroup rootView = findViewById(R.id.root);
        pipRoot = (FrameLayout) rootView;
        pipStatus = new TextView(this);
        pipStatus.setText("镜屏\n连接守护中");
        pipStatus.setTextColor(0xFFE6EDF3);
        pipStatus.setTextSize(16f);
        pipStatus.setGravity(Gravity.CENTER);
        pipStatus.setBackgroundColor(0xFF0B0D10);
        pipStatus.setVisibility(View.GONE);
        pipRoot.addView(pipStatus, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setupPictureInPicture();
        ghPanel = new GhPanel(this, rootView);
        findViewById(R.id.btn_menu).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { ghPanel.show(); }
        });
        scanTts.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                autoRead = !autoRead;
                getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean("auto_read", autoRead).apply();
                scanTts.setText(ttsReady ? (autoRead ? "🔊" : "🔇") : "无语音");
                Toast.makeText(MainActivity.this, autoRead ? "自动朗读：开" : "自动朗读：关", Toast.LENGTH_SHORT).show();
            }
        });
        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            ((TextView) findViewById(R.id.tv_title)).setText("镜屏 MirrorCast · " + vn);
        } catch (Exception ignored) {}
        findViewById(R.id.btn_gh).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { ghPanel.show(); }
        });
        findViewById(R.id.btn_pip).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!enterPipIfPossible()) {
                    Toast.makeText(MainActivity.this, "当前系统不支持画中画悬浮窗", Toast.LENGTH_SHORT).show();
                }
            }
        });
        try {
            android.widget.TextView title = (android.widget.TextView) ((android.view.ViewGroup)
                    findViewById(R.id.btn_gh).getParent()).getChildAt(1);
            title.setText("镜屏 MirrorCast · " + getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName);
        } catch (Exception ignored) {}
        findViewById(R.id.left_edge).setOnTouchListener(new View.OnTouchListener() {
            float downX;
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                switch (e.getAction()) {
                    case android.view.MotionEvent.ACTION_DOWN: downX = e.getRawX(); return true;
                    case android.view.MotionEvent.ACTION_UP:
                        if (e.getRawX() - downX > dp(40)) { ghPanel.show(); }
                        return true;
                }
                return false;
            }
        });

        mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        channelInput = findViewById(R.id.channel);
        startBtn = findViewById(R.id.btn_start);
        status = findViewById(R.id.status);
        chatList = findViewById(R.id.chat_list);
        chatScroll = findViewById(R.id.chat_scroll);
        chatInput = findViewById(R.id.chat_input);
        chatState = findViewById(R.id.chat_state);
        rxLine = findViewById(R.id.rx);

        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        String saved = sp.getString("channel", null);
        if (saved == null || TextUtils.isEmpty(saved)) {
            java.security.SecureRandom rnd = new java.security.SecureRandom();
            StringBuilder sb = new StringBuilder("jp-");
            String ab = "abcdefghjkmnpqrstuvwxyz23456789";
            for (int i = 0; i < 6; i++) sb.append(ab.charAt(rnd.nextInt(ab.length())));
            saved = sb.toString();
            sp.edit().putString("channel", saved).apply();
        }
        channel = saved;
        channelInput.setText(channel);
        roomPwd = sp.getString("room_pwd", "");
        roomPublic = sp.getBoolean("room_pub", false);

        findViewById(R.id.btn_room).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showRoomSettings(); }
        });
        findViewById(R.id.btn_plaza).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showPlaza(); }
        });
        btnCtrl = findViewById(R.id.btn_ctrl);
        btnCtrl.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleRemoteControl(); }
        });
        btnAdb = findViewById(R.id.btn_shizuku);
        btnAdb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onAdbClick(); }
        });
        try {
            rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceived);
            rikka.shizuku.Shizuku.addBinderDeadListener(shizukuBinderDead);
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuPermListener);
        } catch (Throwable ignored) {}
        refreshAdbButton();

        channelInput.addTextChangedListener(new android.text.TextWatcher() {
            private android.os.Handler h = new android.os.Handler(ui.getLooper());
            private Runnable r;
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                if (r != null) h.removeCallbacks(r);
                r = new Runnable() { @Override public void run() { commitChannel(); } };
                h.postDelayed(r, 700);
            }
        });
        channelInput.setOnEditorActionListener(new android.widget.TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(android.widget.TextView v, int id, android.view.KeyEvent ev) {
                commitChannel();
                return true;
            }
        });

        store = new ChatStore(this);

        avatar = findViewById(R.id.avatar);
        nickTv = findViewById(R.id.nickname);
        loadProfile();
        buildMyAvatar();
        ensureGhAvatar();
        autoRepairGhAvatar();
        if (myName.isEmpty()) {
            ui.postDelayed(new Runnable() { @Override public void run() { setupAccount(true); } }, 200);
        }
        findViewById(R.id.edit_profile).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { accountCenter(); }
        });
        findViewById(R.id.btn_refresh).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                renderHistory();
                connectChat();
                postChatState("已刷新 · 重连 " + chatTopic());
            }
        });

        findViewById(R.id.btn_clear).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("清空本机聊天记录？")
                        .setMessage("只删这台手机里的 SQLite 记录，不影响对方。")
                        .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                store.clear();
                                renderHistory();
                                postChatState("已清空本地记录");
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        });
        renderHistory();

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1002);
        }

        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (running) {
                    stopCast();
                } else {
                    commitChannel();
                    startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
                }
            }
        });

        findViewById(R.id.btn_battery).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) {
                    chatState.setText("该机型无此入口");
                }
            }
        });

        findViewById(R.id.btn_send).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { sendText(); }
        });

        findViewById(R.id.btn_img).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("image/*");
                startActivityForResult(i, REQ_IMAGE);
            }
        });

        // 先拉起后台中继守护服务：Activity 退后台/被回收时远控长连接由它继续持有
        BackgroundCore.get(getApplicationContext());
        startGuardService();
        connectChat();
        // 不再每秒新建客户端轮询：retained + 自动重连已够，轮询是 ANR 主因之一
        ui.post(tick);
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    if (mqtt != null && mqtt.isConnected()) {
                        mqtt.subscribe(chatTopic(), 1);
                        mqtt.subscribe("dbt/msg/+", 1);
                    }
                } catch (Exception ignored) {}
                ui.postDelayed(this, 6000);
            }
        }, 6000);
        handleAutoRemote(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAutoRemote(intent);
    }

    /**
     * 外部联动入口（Termux AI Harness 2.1.6+ 或本机 shell/ADB）：
     * am start ... --ez auto_remote true
     * 无障碍已授权且未在远控时自动开启远控；已开启 / 未授权都会给出可见反馈。
     */
    private void handleAutoRemote(Intent intent) {
        if (intent == null || !intent.getBooleanExtra("auto_remote", false)) return;
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (remoteCtrlOn) {
                    Toast.makeText(MainActivity.this,
                            "收到联动启动：镜屏远控已在运行",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                if (RemoteControlService.isReady()) {
                    setRemoteControl(true, "accessibility", false);
                    Toast.makeText(MainActivity.this,
                            "收到联动启动：镜屏远控已通过无障碍开启",
                            Toast.LENGTH_SHORT).show();
                } else if (ShizukuShell.isAuthorized()) {
                    setRemoteControl(true, "adb", false);
                    Toast.makeText(MainActivity.this,
                            "收到联动启动：镜屏远控已通过 ADB 开启",
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MainActivity.this,
                            "收到联动启动，但无障碍未连接且 Shizuku ADB 未授权：请打开镜屏手动选择启动方式",
                            Toast.LENGTH_LONG).show();
                }
            }
        }, 600);
    }

    private void initTts() {
        try {
            tts = new android.speech.tts.TextToSpeech(this, new android.speech.tts.TextToSpeech.OnInitListener() {
                @Override public void onInit(int status) {
                    if (status == android.speech.tts.TextToSpeech.SUCCESS && tts != null) {
                        int r = tts.setLanguage(java.util.Locale.CHINA);
                        ttsReady = r != android.speech.tts.TextToSpeech.LANG_MISSING_DATA
                                && r != android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED;
                        scanTts.setText(ttsReady ? (autoRead ? "🔊" : "🔇") : "无语音");
                    } else {
                        ttsReady = false;
                        scanTts.setText("无语音");
                    }
                }
            });
        } catch (Exception e) {
            ttsReady = false;
        }
    }

    private void speak(String text) {
        if (!ttsReady || tts == null || TextUtils.isEmpty(text)) return;
        if (text.startsWith("data:image")) return;
        try {
            tts.stop();
            tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "jp_tts");
        } catch (Exception ignored) {}
    }

    private void loadProfile() {
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        myName = sp.getString("nick", "");
        avatarFile = sp.getString("avatar", "");
        nickTv.setText(myName);
        showAvatar();
    }

    /** 绑了 GitHub 但本地头像丢了/是字母头像时，用 token 重新拉一次真实头像 */
    private void ensureGhAvatar() {
        final String tok = GitHubAuth.token(this);
        if (tok.isEmpty()) return;
        java.io.File f = new java.io.File(getFilesDir(), "avatar_gh.jpg");
        if (f.exists() && f.length() > 10 * 1024) {
            if (TextUtils.isEmpty(avatarFile) || !new java.io.File(avatarFile).exists()) {
                avatarFile = f.getAbsolutePath();
                getSharedPreferences(PREF, MODE_PRIVATE).edit().putString("avatar", avatarFile).apply();
                showAvatar();
                buildMyAvatar();
            }
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                            new java.net.URL("https://api.github.com/user").openConnection();
                    c.setRequestProperty("Authorization", "Bearer " + tok);
                    c.setRequestProperty("User-Agent", "jingping");
                    java.io.BufferedReader br = new java.io.BufferedReader(
                            new java.io.InputStreamReader(c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();
                    org.json.JSONObject u = new org.json.JSONObject(sb.toString());
                    String url = u.optString("avatar_url");
                    String login = u.optString("login");
                    if (url.isEmpty()) return;
                    java.net.HttpURLConnection ic = (java.net.HttpURLConnection)
                            new java.net.URL(url).openConnection();
                    ic.setRequestProperty("User-Agent", "jingping");
                    java.io.InputStream in = ic.getInputStream();
                    java.io.FileOutputStream out = new java.io.FileOutputStream(f);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.close(); in.close();
                    avatarFile = f.getAbsolutePath();
                    if (!TextUtils.isEmpty(login)) myName = login;
                    getSharedPreferences(PREF, MODE_PRIVATE).edit()
                            .putString("avatar", avatarFile)
                            .putString("nick", myName).apply();
                    runOnUiThread(new Runnable() { @Override public void run() {
                        nickTv.setText(myName);
                        showAvatar();
                        buildMyAvatar();
                        renderHistory();
                    }});
                } catch (Exception ignored) {}
            }
        }).start();
    }

    private void showAvatar() {
        try {
            if (!avatarFile.isEmpty() && new java.io.File(avatarFile).exists()) {
                Bitmap bm = BitmapFactory.decodeFile(avatarFile);
                avatar.setImageBitmap(bm);
            } else {
                avatar.setImageBitmap(letterAvatar(myName));
            }
        } catch (Exception ignored) {}
    }

    private void buildMyAvatar() {
        try {
            Bitmap src = null;
            if (!avatarFile.isEmpty() && new java.io.File(avatarFile).exists()) {
                src = BitmapFactory.decodeFile(avatarFile);
            }
            if (src == null) src = letterAvatar(myName);
            int s = dp(64);
            Bitmap out = Bitmap.createScaledBitmap(src, s, s, true);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            out.compress(Bitmap.CompressFormat.JPEG, 60, bos);
            myAvatarB64 = "data:image/jpeg;base64,"
                    + android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            myAvatarB64 = "";
        }
    }

    private boolean avatarUsable() {
        try {
            return !avatarFile.isEmpty() && new java.io.File(avatarFile).exists()
                    && BitmapFactory.decodeFile(avatarFile) != null;
        } catch (Exception e) { return false; }
    }

    private void autoRepairGhAvatar() {
        if (GitHubAuth.token(this).isEmpty()) return;
        if (avatarUsable()) return;
        refreshGhAvatar(false);
    }

    private void refreshGhAvatar(final boolean loud) {
        final String tok = GitHubAuth.token(this);
        if (tok.isEmpty()) { if (loud) Toast.makeText(this, "先登录 GitHub", Toast.LENGTH_SHORT).show(); return; }
        if (loud) Toast.makeText(this, "正在重新拉取头像…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                            new URL("https://api.github.com/user").openConnection();
                    c.setRequestProperty("Authorization", "Bearer " + tok);
                    c.setRequestProperty("Accept", "application/vnd.github+json");
                    c.setRequestProperty("User-Agent", "jingping");
                    c.setConnectTimeout(15000); c.setReadTimeout(20000);
                    java.io.BufferedReader r = new java.io.BufferedReader(
                            new java.io.InputStreamReader(c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder(); String l;
                    while ((l = r.readLine()) != null) sb.append(l);
                    r.close();
                    org.json.JSONObject u = new org.json.JSONObject(sb.toString());
                    final String nick = u.optString("login", myName);
                    String avUrl = u.optString("avatar_url");
                    if (avUrl.contains("?")) avUrl += "&s=200"; else avUrl += "?s=200";

                    java.net.HttpURLConnection ac = (java.net.HttpURLConnection) new URL(avUrl).openConnection();
                    ac.setRequestProperty("User-Agent", "jingping");
                    ac.setConnectTimeout(15000); ac.setReadTimeout(25000);
                    java.io.InputStream in = ac.getInputStream();
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    in.close();
                    final byte[] bytes = bos.toByteArray();
                    android.graphics.Bitmap bm = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    if (bm == null) throw new Exception("非图片响应 " + bytes.length + "B");

                    java.io.File f = new java.io.File(getFilesDir(), "avatar_gh_img");
                    java.io.FileOutputStream out = new java.io.FileOutputStream(f);
                    out.write(bytes); out.close();
                    avatarFile = f.getAbsolutePath();
                    myName = nick;
                    getSharedPreferences(PREF, MODE_PRIVATE).edit()
                            .putString("avatar", avatarFile).putString("nick", myName).apply();
                    runOnUiThread(new Runnable() { @Override public void run() {
                        nickTv.setText(myName);
                        showAvatar();
                        buildMyAvatar();
                        renderHistory();
                        if (loud) Toast.makeText(MainActivity.this, "头像已更新为 GitHub 头像", Toast.LENGTH_SHORT).show();
                    }});
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() { @Override public void run() {
                        if (loud) Toast.makeText(MainActivity.this, "拉取失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                    }});
                }
            }
        }).start();
    }

    private void accountCenter() {
        new AlertDialog.Builder(this)
                .setTitle("账号")
                .setItems(new CharSequence[]{"本地账号（改名 / 换头像）", "GitHub 账号（浏览器登录）", "粘贴 GitHub Token 登录", "重新拉取 GitHub 头像", "退出 GitHub 账号"}, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) setupAccount(false);
                        else if (which == 1) githubLogin();
                        else if (which == 2) githubTokenLogin();
                        else if (which == 3) refreshGhAvatar(true);
                        else {
                            getSharedPreferences(GitHubAuth.PREF, MODE_PRIVATE).edit()
                                    .remove("gh_token").remove("gh_login").apply();
                            Toast.makeText(MainActivity.this, "已退出 GitHub，本地账号保留，浏览照旧", Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
    private void githubLogin() {
        final AlertDialog wait = new AlertDialog.Builder(this)
                .setTitle("正在连 GitHub")
                .setMessage("正在申请设备验证码，网络不稳会自动重试。稍后跳到浏览器，登录并点「Authorize」就行。")
                .setCancelable(false)
                .create();
        wait.show();
        new GitHubAuth().start(this, new GitHubAuth.Callback() {
            @Override public void onCode(final String userCode, final String uri) {
                wait.dismiss();
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("code", userCode));
                Toast.makeText(MainActivity.this, "验证码 " + userCode + " 已复制", Toast.LENGTH_LONG).show();
                try {
                    String u = uri + (uri.contains("?") ? "&" : "?") + "user_code=" + userCode;
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "没浏览器，手输码：" + userCode, Toast.LENGTH_LONG).show();
                }
            }
            @Override public void onDone(final String login, final String avatarUrl) {
                finishGhLogin(login, avatarUrl);
            }
            @Override public void onError(final String msg) {
                wait.dismiss();
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void githubTokenLogin() {
        final EditText et = new EditText(this);
        et.setHint("ghp_... 或 github_pat_...");
        et.setSingleLine(true);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(10), dp(24), 0);

        TextView tip = new TextView(this);
        tip.setText("浏览器登录一直超时时可用这个兜底。在 GitHub 生成 Personal Access Token（勾选 read:user），粘贴到这里。");
        tip.setTextSize(13);
        tip.setTextColor(Color.parseColor("#8b98a8"));
        tip.setPadding(0, 0, 0, dp(12));
        box.addView(tip);
        box.addView(et);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("GitHub Token 登录")
                .setView(box)
                .setPositiveButton("登录", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface d) {
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        String tok = et.getText().toString().trim();
                        if (tok.isEmpty()) {
                            et.setError("先粘贴 Token");
                            return;
                        }
                        dlg.dismiss();
                        githubTokenLoginWith(tok);
                    }
                });
            }
        });
        dlg.show();
    }

    private void githubTokenLoginWith(final String tok) {
        final AlertDialog wait = new AlertDialog.Builder(this)
                .setTitle("正在验证 Token")
                .setMessage("连不上时会自动重试，请稍等…")
                .setCancelable(false)
                .create();
        wait.show();
        new GitHubAuth().loginWithToken(this, tok, new GitHubAuth.Callback() {
            @Override public void onCode(String userCode, String verificationUri) {}
            @Override public void onDone(String login, String avatarUrl) {
                wait.dismiss();
                finishGhLogin(login, avatarUrl);
            }
            @Override public void onError(String msg) {
                wait.dismiss();
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void finishGhLogin(final String login, final String avatarUrl) {
        final String safeLogin = TextUtils.isEmpty(login) ? "GitHub 用户" : login;
        Toast.makeText(MainActivity.this, "授权成功，正在拉资料…", Toast.LENGTH_SHORT).show();
        if (TextUtils.isEmpty(avatarUrl)) {
            myName = safeLogin;
            getSharedPreferences(PREF, MODE_PRIVATE).edit()
                    .putString("nick", myName).apply();
            nickTv.setText(myName);
            showAvatar();
            buildMyAvatar();
            renderHistory();
            Toast.makeText(MainActivity.this, "已绑定 GitHub：" + myName + "（资料稍后自动同步）", Toast.LENGTH_SHORT).show();
            refreshGhAvatar(false);
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    java.io.InputStream in = openAvatar(avatarUrl);
                    if (in == null) throw new Exception("头像全部通道都失败");
                    java.io.File f = new java.io.File(getFilesDir(), "avatar_gh.jpg");
                    java.io.FileOutputStream out = new java.io.FileOutputStream(f);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.close(); in.close();
                    avatarFile = f.getAbsolutePath();
                    myName = safeLogin;
                    getSharedPreferences(PREF, MODE_PRIVATE).edit()
                            .putString("avatar", avatarFile)
                            .putString("nick", myName).apply();
                    runOnUiThread(new Runnable() { @Override public void run() {
                        nickTv.setText(myName);
                        showAvatar();
                        buildMyAvatar();
                        renderHistory();
                        Toast.makeText(MainActivity.this, "已绑定 GitHub：" + myName, Toast.LENGTH_SHORT).show();
                    }});
                } catch (Exception e) {
                    runOnUiThread(new Runnable() { @Override public void run() {
                        myName = safeLogin;
                        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                                .putString("nick", myName).apply();
                        Toast.makeText(MainActivity.this, "头像下载失败，名字已更新", Toast.LENGTH_SHORT).show();
                        nickTv.setText(myName); buildMyAvatar(); renderHistory();
                    }});
                }
            }
        }).start();
    }


    private void setupAccount(final boolean firstRun) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(40, 26, 40, 0);

        final EditText et = new EditText(this);
        et.setHint("本地账号名（必填）");
        et.setText(myName);
        box.addView(et);

        TextView tip = new TextView(this);
        tip.setText("头像");
        tip.setPadding(0, 24, 0, 8);
        tip.setTextColor(Color.parseColor("#8b98a8"));
        box.addView(tip);

        final ImageView prev = new ImageView(this);
        prev.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(56)));
        box.addView(prev);

        TextView useDefault = new TextView(this);
        useDefault.setText("使用默认头像（按名字自动生成）");
        useDefault.setPadding(0, 14, 0, 6);
        useDefault.setTextColor(Color.parseColor("#1d6fff"));
        box.addView(useDefault);

        TextView useCustom = new TextView(this);
        useCustom.setText("从相册选一张做头像");
        useCustom.setPadding(0, 6, 0, 18);
        useCustom.setTextColor(Color.parseColor("#1d6fff"));
        box.addView(useCustom);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(firstRun ? "先设个本地账号" : "本地账号")
                .setView(box)
                .setPositiveButton(firstRun ? "进入" : "保存", null)
                .setNegativeButton(firstRun ? null : "取消", null)
                .setCancelable(!firstRun)
                .create();

        useDefault.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                avatarFile = "";
                getSharedPreferences(PREF, MODE_PRIVATE).edit().remove("avatar").apply();
                prev.setImageBitmap(letterAvatar(et.getText().toString().trim()));
            }
        });
        useCustom.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("image/*");
                startActivityForResult(i, REQ_AVATAR);
            }
        });

        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface d) {
                prev.setImageBitmap(letterAvatar(myName));
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        String n = et.getText().toString().trim();
                        if (n.isEmpty()) {
                            et.setError("名字不能空");
                            return;
                        }
                        myName = n;
                        nickTv.setText(n);
                        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString("nick", n).apply();
                        showAvatar();
                        buildMyAvatar();
                        renderHistory();
                        dlg.dismiss();
                    }
                });
            }
        });
        dlg.show();
    }

    private Bitmap letterAvatar(String name) {
        int size = dp(56);
        Bitmap bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bm);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        int[] colors = {0xFF1D6FFF, 0xFF3DDC97, 0xFFE08A3C, 0xFF9B6BFF, 0xFFE05C8A, 0xFF2FA8B4};
        int idx = Math.abs((name == null ? "?" : name).hashCode()) % colors.length;
        p.setColor(colors[idx]);
        c.drawCircle(size / 2f, size / 2f, size / 2f, p);
        p.setColor(0xFFFFFFFF);
        p.setTextSize(size * 0.42f);
        p.setTextAlign(android.graphics.Paint.Align.CENTER);
        String ch = (name == null || name.isEmpty()) ? "?" : name.substring(0, 1);
        c.drawText(ch, size / 2f, size / 2f + size * 0.15f, p);
        return bm;
    }

    private String newChannel() {
        final String AB = "abcdefghijkmnpqrstuvwxyz23456789";
        java.security.SecureRandom r = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) sb.append(AB.charAt(r.nextInt(AB.length())));
        return sb.toString();
    }

    private void commitChannel() {
        String c = channelInput.getText().toString().trim();
        if (TextUtils.isEmpty(c)) c = channel;
        if (!c.equals(channel)) {
            if (remoteCtrlOn) setRemoteControl(false, false);
            channel = c;
            getSharedPreferences(PREF, MODE_PRIVATE).edit().putString("channel", c).apply();
            connectChat();
            renderHistory();
        }
    }

    /* ---------- 反向远控（房主手动开启） ---------- */

    private boolean isAccessibilityEnabled() {
        if (RemoteControlService.isReady()) return true;
        try {
            ComponentName cn = new ComponentName(this, RemoteControlService.class);
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                for (String s : enabled.split(":")) {
                    if (s.equalsIgnoreCase(cn.flattenToString())
                            || s.equalsIgnoreCase(cn.flattenToShortString())) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void refreshCtrlButton() {
        if (btnCtrl == null) return;
        if (remoteCtrlOn) {
            btnCtrl.setText("adb".equals(remoteChannel) ? "远控中·ADB" : "远控中·无障碍");
            btnCtrl.setTextColor(Color.parseColor("#ff5252"));
        } else {
            btnCtrl.setText("远控");
            btnCtrl.setTextColor(Color.parseColor("#8b98a8"));
        }
    }

    /** 当前启动方式对应的控制通道是否真的就绪 */
    private boolean isRemoteChannelReady() {
        if ("adb".equals(remoteChannel)) return ShizukuShell.isAuthorized();
        return RemoteControlService.isReady();
    }

    private boolean isRemoteChannelReady(String channel) {
        if ("adb".equals(channel)) return ShizukuShell.isAuthorized();
        return RemoteControlService.isReady();
    }

    private void refreshAdbButton() {
        if (btnAdb == null) return;
        boolean alive = ShizukuShell.isBinderAlive();
        boolean ok = ShizukuShell.isAuthorized();
        if (ok) {
            btnAdb.setText("ADB ✓");
            btnAdb.setTextColor(Color.parseColor("#3ddc97"));
        } else if (alive) {
            btnAdb.setText("ADB 授权");
            btnAdb.setTextColor(Color.parseColor("#e5c07b"));
        } else {
            btnAdb.setText("ADB 未启动");
            btnAdb.setTextColor(Color.parseColor("#8b98a8"));
        }
    }

    private void onAdbClick() {
        if (!ShizukuShell.isBinderAlive()) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Shizuku 未运行")
                    .setMessage("镜屏 2.12 通过 Shizuku 借一条 ADB shell 通道（UID 2000），用来执行安卓 shell 命令。\n\n"
                            + "1. 安装并打开 Shizuku\n"
                            + "2. 用无线调试或 ADB 启动 Shizuku\n"
                            + "3. 回到镜屏点「ADB 未启动」授权\n\n"
                            + "授权后网页端 / AI Agent 可发 sh 命令执行安卓 shell。")
                    .setPositiveButton("打开 Shizuku", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            try {
                                Intent it = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                                if (it == null) {
                                    Toast.makeText(MainActivity.this, "没装 Shizuku，先安装 Shizuku 再回来", Toast.LENGTH_LONG).show();
                                } else {
                                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                    startActivity(it);
                                }
                            } catch (Throwable t) {
                                Toast.makeText(MainActivity.this, "打不开 Shizuku，请手动打开", Toast.LENGTH_SHORT).show();
                            }
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        if (!ShizukuShell.isAuthorized()) {
            ShizukuShell.requestPermission(REQ_SHIZUKU);
            Toast.makeText(this, "请在 Shizuku 弹窗里允许「镜屏」", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "正在测试 Shizuku shell…", Toast.LENGTH_SHORT).show();
        shellExec.execute(new Runnable() {
            @Override public void run() {
                final ShizukuShell.Result r = ShizukuShell.run("id; echo SHIZUKU_OK", 6000);
                ui.post(new Runnable() {
                    @Override public void run() {
                        refreshAdbButton();
                        new AlertDialog.Builder(MainActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle(r.ok ? "Shizuku Shell 已就绪" : "Shizuku Shell 不可用")
                                .setMessage((r.out.isEmpty() ? "(无输出)" : r.out)
                                        + (r.why.isEmpty() ? "" : "\n\n" + r.why))
                                .setPositiveButton("知道了", null)
                                .show();
                    }
                });
            }
        });
    }

    private int[] screenSizePx() {
        try {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            android.view.WindowManager wm =
                    (android.view.WindowManager) getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && wm.getDefaultDisplay() != null) {
                wm.getDefaultDisplay().getRealMetrics(dm);
                if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                    return new int[]{dm.widthPixels, dm.heightPixels};
                }
            }
        } catch (Throwable ignored) {}
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        return new int[]{dm.widthPixels, dm.heightPixels};
    }

    private boolean isLockedNow() {
        try {
            android.app.KeyguardManager km =
                    (android.app.KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void toggleRemoteControl() {
        if (remoteCtrlOn) {
            setRemoteControl(false, true);
            return;
        }
        pendingA11yStart = false;
        pendingAdbStart = false;
        final String[] options = new String[]{"无障碍启动", "ADB / Shizuku 启动"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("选择远控启动方式")
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) startRemoteViaAccessibility();
                        else startRemoteViaAdb();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 选项一：走系统无障碍服务（手势/节点输入） */
    private void startRemoteViaAccessibility() {
        if (RemoteControlService.isReady()) {
            setRemoteControl(true, "accessibility", true);
            return;
        }
        pendingA11yStart = true;
        String hint = isAccessibilityEnabled()
                ? "系统里已勾选镜屏，但无障碍服务还没连上（可能被系统冻结或需要重启）。\n\n请点「去无障碍设置」把「镜屏」关掉再打开，返回镜屏后会自动启动远控。"
                : "远控需要通过系统「无障碍」执行点击、滑动和输入。\n\n请点「去无障碍设置」，在列表找到「镜屏」并打开，返回镜屏后会自动启动远控。";
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("无障碍服务未就绪")
                .setMessage(hint)
                .setPositiveButton("去无障碍设置", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        } catch (Throwable t) {
                            pendingA11yStart = false;
                            Toast.makeText(MainActivity.this, "打不开设置，请手动到 系统设置 → 无障碍", Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { pendingA11yStart = false; }
                })
                .show();
    }

    /** 选项二：走 Shizuku 借的 ADB shell（不依赖无障碍服务） */
    private void startRemoteViaAdb() {
        if (ShizukuShell.isAuthorized()) {
            setRemoteControl(true, "adb", true);
            return;
        }
        if (ShizukuShell.isBinderAlive()) {
            pendingAdbStart = true;
            ShizukuShell.requestPermission(REQ_SHIZUKU);
            Toast.makeText(this, "请在 Shizuku 弹窗里允许「镜屏」", Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Shizuku 未运行")
                .setMessage("ADB 启动方式通过 Shizuku 借一条 ADB shell 通道（UID 2000），不依赖无障碍服务。\n\n"
                        + "1. 打开 Shizuku\n"
                        + "2. 通过无线调试或 ADB 启动 Shizuku\n"
                        + "3. 回到镜屏再点「远控」→「ADB / Shizuku 启动」")
                .setPositiveButton("打开 Shizuku", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            Intent it = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                            if (it == null) {
                                Toast.makeText(MainActivity.this, "没装 Shizuku，先安装 Shizuku 再回来", Toast.LENGTH_LONG).show();
                            } else {
                                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(it);
                            }
                        } catch (Throwable t) {
                            Toast.makeText(MainActivity.this, "打不开 Shizuku，请手动打开", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private PictureInPictureParams buildPipParams() {
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(1, 1));
        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(true);
            b.setSeamlessResizeEnabled(true);
        }
        return b.build();
    }

    private void setupPictureInPicture() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            setPictureInPictureParams(buildPipParams());
        } catch (Throwable ignored) {}
    }

    private boolean enterPipIfPossible() {
        if (Build.VERSION.SDK_INT < 26 || isInPictureInPictureMode()) return false;
        try {
            return enterPictureInPictureMode(buildPipParams());
        } catch (Throwable ignored) { return false; }
    }

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // Android 12+ 由 autoEnterEnabled 自动进入；旧版本在这里手动进入悬浮窗
        if (Build.VERSION.SDK_INT >= 26 && Build.VERSION.SDK_INT < 31) enterPipIfPossible();
    }

    @Override public void onPictureInPictureModeChanged(boolean inPip, Configuration cfg) {
        super.onPictureInPictureModeChanged(inPip, cfg);
        if (pipRoot == null || pipStatus == null) return;
        int n = pipRoot.getChildCount();
        if (inPip) {
            if (pipSavedVis == null) {
                pipSavedVis = new int[n];
                for (int i = 0; i < n; i++) pipSavedVis[i] = pipRoot.getChildAt(i).getVisibility();
            }
            for (int i = 0; i < n; i++) {
                View child = pipRoot.getChildAt(i);
                if (child != pipStatus) child.setVisibility(View.GONE);
            }
            pipStatus.setVisibility(View.VISIBLE);
            BackgroundCore core = BackgroundCore.get(getApplicationContext());
            pipStatus.setText(core.isRemoteOn() ? "镜屏\n远控在线" : "镜屏\n连接守护中");
        } else {
            pipStatus.setVisibility(View.GONE);
            if (pipSavedVis != null) {
                for (int i = 0; i < n && i < pipSavedVis.length; i++)
                    pipRoot.getChildAt(i).setVisibility(pipSavedVis[i]);
                pipSavedVis = null;
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        setupPictureInPicture();
        BackgroundCore.bindUi(this);
        BackgroundCore core = BackgroundCore.get(getApplicationContext());
        remoteCtrlOn = core.isRemoteOn();
        remoteChannel = core.getRemoteChannel();
        refreshCtrlButton();
        refreshAdbButton();
        if (pendingA11yStart && !remoteCtrlOn && RemoteControlService.isReady()) {
            pendingA11yStart = false;
            setRemoteControl(true, "accessibility", true);
        }
        if (pendingAdbStart && !remoteCtrlOn && ShizukuShell.isAuthorized()) {
            pendingAdbStart = false;
            setRemoteControl(true, "adb", true);
        }
    }

    private void startGuardService() {
        KeepAliveService.start(this);
    }

    private void stopGuardService() {
        try {
            Intent svc = new Intent(this, KeepAliveService.class);
            svc.setAction(KeepAliveService.ACTION_STOP);
            startService(svc);
        } catch (Throwable ignored) {}
    }

    private void setRemoteControl(final boolean on, boolean announce) {
        setRemoteControl(on, remoteChannel, announce);
    }

    private void setRemoteControl(final boolean on, String channel, boolean announce) {
        if (on) {
            if (channel == null || channel.isEmpty()) channel = "accessibility";
            if (!"adb".equals(channel)) channel = "accessibility";
            if (!isRemoteChannelReady(channel)) {
                Toast.makeText(this, "adb".equals(channel)
                        ? "Shizuku ADB 未授权，无法通过 ADB 启动"
                        : "无障碍服务未就绪，无法通过无障碍启动", Toast.LENGTH_SHORT).show();
                return;
            }
            remoteChannel = channel;
        }
        boolean changed = (remoteCtrlOn != on);
        remoteCtrlOn = on;
        pendingAdbStart = false;
        pendingA11yStart = false;
        refreshCtrlButton();
        // 后台服务始终保活：开关状态、订阅控制主题、心跳与自动重连都由 BackgroundCore 负责
        startGuardService();
        BackgroundCore.get(getApplicationContext()).setRemote(on, remoteChannel);
        if (announce) {
            String how = "adb".equals(remoteChannel) ? "ADB" : "无障碍";
            Toast.makeText(this, on ? "远控已开启（" + how + "）：后台持续在线，可随时再点关闭" : "远控已关闭", Toast.LENGTH_SHORT).show();
        }
    }

    /** 状态变化时通知后台核心立即重发 ctlstate。 */
    private void publishCtlState(final boolean on) {
        try { BackgroundCore.get(getApplicationContext()).publishStateNow(); } catch (Throwable ignored) {}
    }

    @Override public void onCoreControlDone(String suffix) {
        ctrlRxCount++;
        if (rxLine != null) {
            rxLine.setText("收到 " + rxCount + " 条 · 远控 " + ctrlRxCount + " 次 · " + suffix);
        }
    }

    private void publishCtlAck(final String id, final String a, final boolean ok,
                               final String why, final String mode) {
        publishCtlAckFull(id, a, ok, why, mode, null, null);
    }

    private void publishCtlAckFull(final String id, final String a, final boolean ok,
                                   final String why, final String mode,
                                   final String out, final Integer exitCode) {
        final String ackTopic = ctlAckTopic();
        try {
            JSONObject j = new JSONObject();
            j.put("s", "ack");
            j.put("id", id == null ? "" : id);
            j.put("a", a == null ? "" : a);
            j.put("ok", ok);
            j.put("mode", mode == null ? "human" : mode);
            if (!ok && why != null && !why.isEmpty()) j.put("why", why);
            if (out != null || exitCode != null) {
                j.put("out", out == null ? "" : out);
                j.put("code", exitCode == null ? -1 : exitCode.intValue());
            }
            j.put("t", System.currentTimeMillis());
            final String payload = j.toString();
            mqttExec.execute(new Runnable() {
                @Override public void run() {
                    try {
                        if (mqtt != null && mqtt.isConnected()) mqtt.publish(ackTopic, payload, false);
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    private void publishFileAck(final String id, final boolean ok, final String why, final String path) {
        final String ackTopic = ctlAckTopic();
        try {
            JSONObject j = new JSONObject();
            j.put("s", "ack");
            j.put("id", id == null ? "" : id);
            j.put("a", "file");
            j.put("ok", ok);
            j.put("mode", "agent");
            if (ok && path != null && !path.isEmpty()) j.put("out", path);
            if (!ok && why != null && !why.isEmpty()) j.put("why", why);
            j.put("t", System.currentTimeMillis());
            final String payload = j.toString();
            mqttExec.execute(new Runnable() {
                @Override public void run() {
                    try {
                        if (mqtt != null && mqtt.isConnected()) mqtt.publish(ackTopic, payload, false);
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    /** 网页端拖进来的文件分块：远控开启且未锁屏时接收，写完回执真实路径。 */
    private void onFileMessage(final JSONObject o) {
        if (!remoteCtrlOn) return;
        final String fid = o.optString("id", "");
        if (isLockedNow()) {
            if (o.optInt("seq", -1) == 0) publishFileAck(fid, false, "设备已锁屏，无法接收文件", null);
            return;
        }
        fileExec.execute(new Runnable() {
            @Override public void run() {
                final FileReceiver.Result r = FileReceiver.accept(MainActivity.this, o);
                if (r == null || !r.done) return;
                if (r.ok) {
                    ctrlRxCount++;
                    final String saved = r.path == null ? "" : r.path;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (rxLine != null) {
                                rxLine.setText("收到 " + rxCount + " 条 · 远控 " + ctrlRxCount
                                        + " 次 · AI Agent · 文件");
                            }
                        }
                    });
                    publishFileAck(r.id, true, null, saved);
                } else {
                    publishFileAck(r.id, false, r.why, null);
                }
            }
        });
    }

    private String validateShellCommand(String cmd) {
        if (cmd == null || cmd.trim().isEmpty()) return "shell 命令不能为空";
        String c = cmd.trim();
        if (c.length() > 2000) return "命令太长（上限 2000 字符）";
        if (SHELL_SENSITIVE_RE.matcher(c).find()) {
            return "高危内容已拒绝：不支持支付密码/银行卡/锁屏密码等敏感 shell 命令";
        }
        return null;
    }

    /** MQTT 回调线程收到控制指令：校验开关、去重、交给 RemoteControlService。 */
    private void onControlMessage(String raw) {
        JSONObject o;
        try { o = new JSONObject(raw); } catch (Throwable e) { return; }
        if ("file".equals(o.optString("s"))) {
            onFileMessage(o);
            return;
        }
        if (!"ctl".equals(o.optString("s"))) return;
        String mode = "agent".equals(o.optString("mode")) ? "agent" : "human";
        String a = o.optString("a", "");
        String id = o.optString("id", "");
        long now = System.currentTimeMillis();
        if (id.isEmpty()) id = "noid_" + now;
        if (id.length() > 80) id = id.substring(0, 80);
        synchronized (ctrlIds) {
            if (!ctrlIds.add(id)) return;
            while (ctrlIds.size() > 256) {
                java.util.Iterator<String> it = ctrlIds.iterator();
                if (it.hasNext()) { it.next(); it.remove(); } else break;
            }
        }
        if (!remoteCtrlOn) return;
        final boolean adbMode = "adb".equals(remoteChannel);
        if (!adbMode && !RemoteControlService.isReady()) {
            publishCtlAck(id, a, false, "无障碍服务未开启", mode);
            return;
        }
        if (adbMode && !ShizukuShell.isAuthorized()) {
            publishCtlAck(id, a, false, "Shizuku ADB 未运行或未授权", mode);
            return;
        }
        if ("sh".equals(a) || "shell".equals(a) || "exec".equals(a)) {
            String cmd = o.optString("cmd", o.optString("command", "")).trim();
            final String guard = validateShellCommand(cmd);
            if (guard != null) {
                publishCtlAck(id, a, false, guard, mode);
                return;
            }
            if (isLockedNow()) {
                publishCtlAck(id, a, false, "设备已锁屏，无法执行 shell", mode);
                return;
            }
            final String fcmd = cmd;
            final long timeout = Math.max(1000L, Math.min(15000L, o.optLong("timeout", 12000L)));
            final String fmode = mode;
            final String fid = id;
            final String fa = a;
            shellExec.execute(new Runnable() {
                @Override public void run() {
                    final ShizukuShell.Result r = ShizukuShell.run(fcmd, timeout);
                    if (r.ok) {
                        ctrlRxCount++;
                        ui.post(new Runnable() {
                            @Override public void run() {
                                if (rxLine != null) {
                                    rxLine.setText("收到 " + rxCount + " 条 · 远控 " + ctrlRxCount
                                            + " 次 · " + ("agent".equals(fmode) ? "AI Agent" : "真人")
                                            + " · shell");
                                }
                            }
                        });
                    }
                    String why = r.ok ? null : (r.why.isEmpty() ? "shell 执行失败" : r.why);
                    publishCtlAckFull(fid, fa, r.ok, why, fmode, r.out, r.exitCode);
                }
            });
            return;
        }
        if (adbMode) {
            if (isLockedNow()) {
                publishCtlAck(id, a, false, "设备已锁屏，无法执行远控操作", mode);
                return;
            }
            int[] sz = screenSizePx();
            final AdbControl.Cmd cmd = AdbControl.build(o, sz[0], sz[1], getPackageName());
            if (cmd.err != null) {
                publishCtlAck(id, a, false, cmd.err, mode);
                return;
            }
            final String fid = id;
            final String fa = a;
            final String fmode = mode;
            shellExec.execute(new Runnable() {
                @Override public void run() {
                    final ShizukuShell.Result r = ShizukuShell.run(cmd.sh, 12000);
                    if (r.ok) {
                        ctrlRxCount++;
                        ui.post(new Runnable() {
                            @Override public void run() {
                                if (rxLine != null) {
                                    rxLine.setText("收到 " + rxCount + " 条 · 远控 " + ctrlRxCount
                                            + " 次 · " + ("agent".equals(fmode) ? "AI Agent" : "真人")
                                            + " · " + fa);
                                }
                            }
                        });
                    }
                    String why = r.ok ? null : (r.why.isEmpty() ? "ADB 指令执行失败" : r.why);
                    publishCtlAck(fid, fa, r.ok, why, fmode);
                }
            });
            return;
        }
        String err = RemoteControlService.execute(o);
        final boolean ok = err == null;
        if (ok) {
            ctrlRxCount++;
            final String label = ("agent".equals(mode) ? "AI Agent" : "真人") + " · " + a;
            ui.post(new Runnable() {
                @Override public void run() {
                    if (rxLine != null) {
                        rxLine.setText("收到 " + rxCount + " 条 · 远控 " + ctrlRxCount + " 次 · " + label);
                    }
                }
            });
        }
        publishCtlAck(id, a, ok, err, mode);
    }

    /* ---------- 聊天 ---------- */

    private String chatTopic() { return "dbt/msg/" + roomKey(); }
    private String controlTopic() { return "dbt/ctl/" + roomKey(); }
    private String ctlStateTopic() { return "dbt/ctlstate/" + roomKey(); }
    private String ctlAckTopic() { return "dbt/ack/" + roomKey(); }

    /** 订阅带重试：连接刚建立时 Paho 偶发抛 MqttException，等 1.5 秒再补一次 */
    private void subscribeSafe(final int attempt) {
        if (mqtt == null || !mqtt.isConnected()) return;
        boolean ok = true;
        java.util.List<String> topics = new java.util.ArrayList<String>();
        topics.add(chatTopic());
        topics.add("dbt/msg/+");
        for (String t : topics) {
            try { mqtt.subscribe(t, 1); } catch (Throwable e) { ok = false; }
        }
        if (!ok) {
            if (attempt < 3) {
                postChatState("订阅重试中…");
                ui.postDelayed(new Runnable() {
                    @Override public void run() { subscribeSafe(attempt + 1); }
                }, 1500L * (attempt + 1));
            } else {
                postChatState("订阅失败：中继拒绝，稍后自动重连");
            }
        }
    }

    private void connectChat() {
        final String want = chatTopic();
        if (want.equals(mqttTopic) && mqtt != null && mqtt.isConnected()) {
            postChatState("已连接 · " + want);
            return;
        }
        mqttGen++;
        final int gen = mqttGen;
        mqttTopic = want;
        mqttExec.execute(new Runnable() {
            @Override public void run() {
                if (gen != mqttGen) return;   // 目标已被顶掉，放弃这次
                connectInline();
            }
        });
    }

    /** 真正的连接动作，只在 mqttExec 这一个线程里跑，绝不在主线程碰 socket */
    private void connectInline() {
        try {
            if (mqtt != null) {
                try { mqtt.disconnect(); } catch (Throwable ignored) {}
                mqtt = null;
            }
            final RelayClient rc = new RelayClient(RelayConfig.url(MainActivity.this),
                    "andc_" + UUID.randomUUID().toString().substring(0, 8));
            rc.setCallback(new RelayClient.Callback() {
                @Override
                public void onOpen(boolean reconnect, String url) {
                    postChatState((reconnect ? "已重连 · " : "已连接 · ") + chatTopic());
                    subscribeSafe(1);
                    if (remoteCtrlOn) publishCtlState(true);
                }

                @Override
                public void onClosed(String why) {
                    postChatState("中继断开，自动重连…");
                }

                @Override
                public void onMessage(String topic, String payload) {
                    String raw = payload;
                    if (topic != null && topic.equals(controlTopic())) {
                        onControlMessage(raw);
                        return;
                    }
                    if (topic != null && (topic.startsWith("dbt/ack/") || topic.startsWith("dbt/ctlstate/"))) {
                        return;
                    }
                    if (topic != null && !topic.equals(chatTopic())) {
                        if (!topic.endsWith("/" + roomKey())) return;
                    }
                    onRemoteMessage(raw);
                }
            });
            mqtt = rc;   // 先挂字段：onOpen 回调里还会用到 mqtt
            rc.connect(10000L);
            postChatState("已连接 · " + chatTopic());
            subscribeSafe(1);
            mqttExec.execute(new Runnable() { @Override public void run() { publishPresenceNow(); } });
        } catch (Exception e) {
            postChatState("连接失败：" + e.getClass().getSimpleName());
        }
    }

    private void startPolling() {
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                new Thread(new Runnable() {
                    @Override public void run() { pollOnce(); }
                }).start();
                ui.postDelayed(this, 1000);
            }
        }, 1000);
    }

    private void pollOnce() {
        RelayClient pc = null;
        try {
            pc = new RelayClient(RelayConfig.url(this), "poll_" + UUID.randomUUID().toString().substring(0, 8));
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            final String[] got = {null};
            pc.setCallback(new RelayClient.Callback() {
                @Override public void onOpen(boolean r, String u) {}
                @Override public void onClosed(String why) {}
                @Override public void onMessage(String topic, String payload) {
                    if (got[0] == null) {
                        got[0] = payload;
                        latch.countDown();
                    }
                }
            });
            pc.connect(3000L);
            pc.subscribe(chatTopic(), 1);
            latch.await(800, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (got[0] != null) onRemoteMessage(got[0]);
        } catch (Exception ignored) {
        } finally {
            try { if (pc != null) pc.disconnect(); } catch (Exception ignored) {}
        }
    }

    private void postChatState(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() { chatState.setText(s); }
        });
    }

    private void onRemoteMessage(String raw) {
        rxCount++;
        final String stamp = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date());
        final String preview = preview(raw);
        ui.post(new Runnable() {
            @Override public void run() {
                if (rxLine != null) rxLine.setText("收到 " + rxCount + " 条 · " + stamp + " · " + preview);
            }
        });
        try {
            JSONObject o = new JSONObject(raw);
            if (!"msg".equals(o.optString("s"))) return;
            String kind = o.optString("k");
            String body = o.optString("d");
            long ts = o.optLong("t", System.currentTimeMillis());
            String id = o.optString("id");
            if (!TextUtils.isEmpty(id) && rcvIds.contains(id)) return;
            if (!TextUtils.isEmpty(id)) {
                rcvIds.add(id);
                if (rcvIds.size() > 300) {
                    java.util.Iterator<String> it = rcvIds.iterator();
                    if (it.hasNext()) { it.next(); it.remove(); }
                }
            }
            if (!TextUtils.isEmpty(id) && sentIds.contains(id)) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (rxLine != null) rxLine.setText(rxLine.getText() + "（自身回声，已忽略）");
                    }
                });
                return;
            }
            if (TextUtils.isEmpty(body)) return;
            String who = o.optString("n", "对方");
            if (store.hasDup("in", body, ts)) return;
            String av = o.optString("a", "");
            store.insert("in", kind, body, ts, channel, who, av);
            if ("text".equals(kind) && autoRead) speak(body);
            final ChatStore.Msg m = new ChatStore.Msg("in", kind, body, ts, who, av);
            ui.post(new Runnable() {
                @Override
                public void run() { addBubble(m); scrollToBottom(); }
            });
        } catch (Exception e) {
            final String err = "解析失败：" + e.getClass().getSimpleName();
            ui.post(new Runnable() {
                @Override public void run() {
                    if (rxLine != null) rxLine.setText(err);
                }
            });
        }
    }

    private String preview(String raw) {
        try {
            JSONObject p = new JSONObject(raw);
            String d = p.optString("d");
            return d.length() > 14 ? d.substring(0, 14) + "…" : d;
        } catch (Exception e) {
            return "非JSON:" + raw.substring(0, Math.min(20, raw.length()));
        }
    }

    private void sendText() {
        String v = chatInput.getText().toString().trim();
        if (TextUtils.isEmpty(v)) return;
        publish("text", v);
        chatInput.setText("");
    }

    private void publish(final String kind, final String body) {
        final long ts = System.currentTimeMillis();
        final String mid = myId + "-" + ts;
        sentIds.add(mid);
        if (sentIds.size() > 200) {
            java.util.Iterator<String> it = sentIds.iterator();
            if (it.hasNext()) { it.next(); it.remove(); }
        }
        addBubble(new ChatStore.Msg("out", kind, body, ts, "软件_" + myName, myAvatarB64));
        scrollToBottom();
        mqttExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    store.insert("out", kind, body, ts, channel, "软件_" + myName, myAvatarB64);
                    if (mqtt == null || !mqtt.isConnected()) connectInline();
                    if (mqtt == null || !mqtt.isConnected()) throw new java.io.IOException("中继未连接");
                    JSONObject o = new JSONObject();
                    o.put("s", "msg");
                    o.put("from", "sender");
                    o.put("k", kind);
                    o.put("d", body);
                    o.put("t", ts);
                    o.put("id", mid);
                    o.put("src", "app");
                    o.put("n", myName);
                    if (!myAvatarB64.isEmpty()) o.put("a", myAvatarB64);
                    mqtt.publish(chatTopic(), o.toString(), true);
                } catch (Exception e) {
                    postChatState("发送失败：" + e.getClass().getSimpleName());
                }
            }
        });
    }

    private int renderToken = 0;

    /** 按目标像素降采样解码，绝不把原图整张读进内存（ANR 主因） */
    private Bitmap decodeB64(String dataUrl, int targetPx) {
        if (dataUrl == null || dataUrl.length() < 10) return null;
        try {
            String b64 = dataUrl.contains(",") ? dataUrl.split(",", 2)[1] : dataUrl;
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
            if (o.outWidth <= 0) return null;
            int ss = 1;
            while ((o.outWidth / ss) > targetPx * 2) ss *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = ss;
            o2.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o2);
        } catch (Throwable e) {
            return null;
        }
    }

    private boolean renderPending = false;

    /** 外部一律走这里：250ms 内多次触发只渲染一次 */
    private void renderHistory() {
        if (renderPending) return;
        renderPending = true;
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                renderPending = false;
                doRenderHistory();
            }
        }, 250);
    }

    private void doRenderHistory() {
        final int token = ++renderToken;
        chatList.removeAllViews();
        new Thread(new Runnable() {
            @Override public void run() {
                List<ChatStore.Msg> all = store.loadAll(80, channel);
                final List<ChatStore.Msg> copy = all;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (token != renderToken) return;
                        addChunk(copy, 0, token);
                    }
                });
            }
        }).start();
    }

    /** 一批 5 条：解码在后台线程做，主线程只负责拼 View（CPU 抢主线程才会 ANR） */
    private void addChunk(final List<ChatStore.Msg> all, final int from, final int token) {
        if (token != renderToken) return;
        final int end = Math.min(all.size(), from + 5);
        new Thread(new Runnable() {
            @Override public void run() {
                final Map<String, Bitmap> cache = new HashMap<>();
                for (int i = from; i < end; i++) {
                    ChatStore.Msg m = all.get(i);
                    try {
                        if ("img".equals(m.kind)) {
                            Bitmap b = decodeB64(m.body, dp(200));
                            if (b != null) cache.put("i" + m.ts, b);
                        }
                        if (m.av != null && m.av.length() > 10) {
                            Bitmap a = decodeB64(m.av, dp(30));
                            if (a != null) cache.put("a" + m.ts, a);
                        }
                    } catch (Throwable ignored) {}
                }
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (token != renderToken) return;
                        for (int i = from; i < end; i++) {
                            try { addBubble(all.get(i), cache); } catch (Throwable ignored) {}
                        }
                        if (end < all.size()) addChunk(all, end, token);
                        else scrollToBottom();
                    }
                });
            }
        }).start();
    }

    private void addBubble(ChatStore.Msg m) { addBubble(m, null); }

    private void addBubble(ChatStore.Msg m, Map<String, Bitmap> pre) {
        boolean mine = "out".equals(m.dir);
        String who = (m.who == null || m.who.isEmpty()) ? (mine ? ("软件_" + myName) : "对方") : m.who;

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(mine ? 8 : 8, 0, mine ? 8 : 8, 0);

        TextView nameTag = new TextView(this);
        nameTag.setText(who);
        nameTag.setTextColor(Color.parseColor("#8b98a8"));
        nameTag.setTextSize(10.5f);
        nameTag.setGravity(mine ? Gravity.END : Gravity.START);
        nameTag.setPadding(6, 2, 6, 2);

        Bitmap avBm = pre != null ? pre.get("a" + m.ts) : null;
        if (avBm == null) avBm = decodeB64(m.av, dp(30));
        if (avBm == null) avBm = letterAvatar(who);

        ImageView avView = new ImageView(this);
        int as = dp(30);
        avView.setLayoutParams(new LinearLayout.LayoutParams(as, as));
        avView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avView.setImageBitmap(avBm);

        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setGravity(mine ? Gravity.END : Gravity.START);
        row.setPadding(0, 4, 0, 4);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(22, 14, 22, 10);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(22f);
        bg.setColor(mine ? Color.parseColor("#1d6fff") : Color.parseColor("#1a2029"));
        box.setBackground(bg);

        if ("img".equals(m.kind)) {
            try {
                final String full64 = m.body;
                Bitmap bmp = pre != null ? pre.get("i" + m.ts) : null;
                if (bmp == null) bmp = decodeB64(full64, dp(200));
                if (bmp != null) {
                    ImageView iv = new ImageView(this);
                    int w = dp(200);
                    int h = (int) (w * (bmp.getHeight() / (float) bmp.getWidth()));
                    iv.setLayoutParams(new LinearLayout.LayoutParams(w, h));
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setImageBitmap(bmp);
                    iv.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            showImagePreview64(full64);
                        }
                    });
                    box.addView(iv);
                }
            } catch (Exception e) {
                TextView t = new TextView(this);
                t.setText("[图片解析失败]");
                t.setTextColor(Color.WHITE);
                box.addView(t);
            }
        } else {
            TextView t = new TextView(this);
            t.setText(m.body);
            t.setTextColor(Color.WHITE);
            t.setTextSize(13.5f);
            box.addView(t);
        }

        TextView meta = new TextView(this);
        meta.setText(fmt.format(new Date(m.ts)));
        meta.setTextColor(mine ? Color.parseColor("#CFE0FF") : Color.parseColor("#8b98a8"));
        meta.setTextSize(10f);
        meta.setGravity(mine ? Gravity.END : Gravity.START);
        box.addView(meta);

        if (!"img".equals(m.kind) && !TextUtils.isEmpty(m.body)) {
            TextView spk = new TextView(this);
            spk.setText("🔊 朗读");
            spk.setTextColor(Color.parseColor("#9FB4CC"));
            spk.setTextSize(10f);
            spk.setPadding(0, 6, 0, 0);
            spk.setGravity(mine ? Gravity.END : Gravity.START);
            final String toSay = m.body;
            spk.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { speak(toSay); }
            });
            box.addView(spk);
        }

        col.addView(nameTag);
        col.addView(box);
        if (mine) {
            row.addView(col);
            row.addView(avView);
        } else {
            row.addView(avView);
            row.addView(col);
        }
        chatList.addView(row);
    }

    /** 头像下载：先直连，失败走 images.weserv.nl 代理（国内 avatars.githubusercontent.com 常被墙） */
    private java.io.InputStream openAvatar(String url) {
        String[] tries = new String[]{
                url,
                "https://images.weserv.nl/?url=" + url.replace("https://", "").replace("http://", "") + "&w=200&h=200&fit=cover",
                "https://wsrv.nl/?url=" + url.replace("https://", "").replace("http://", "") + "&w=200&h=200&fit=cover"
        };
        for (String u : tries) {
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) jingping");
                c.setRequestProperty("Accept", "image/*");
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                c.setInstanceFollowRedirects(true);
                if (c.getResponseCode() == 200) return c.getInputStream();
            } catch (Exception ignored) {}
        }
        return null;
    }

    private void showImagePreview64(final String b64) {
        final android.app.Dialog wait = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(Color.BLACK);
        TextView t = new TextView(this);
        t.setText("加载中…");
        t.setTextColor(0xFF888888);
        t.setGravity(Gravity.CENTER);
        f.addView(t, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wait.setContentView(f);
        wait.show();
        new Thread(new Runnable() {
            @Override public void run() {
                final Bitmap bm = decodeB64(b64, dp(900));
                ui.post(new Runnable() {
                    @Override public void run() {
                        try { wait.dismiss(); } catch (Throwable ignored) {}
                        if (bm != null) try { showImagePreview(bm); } catch (Throwable ignored) {}
                    }
                });
            }
        }).start();
    }

    /** 全屏看图：黑色底 + 返回箭头 + 双指缩放/拖动，返回键也能退 */
    private void showImagePreview(final Bitmap bmp) {
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        final ImageView iv = new ImageView(this);
        iv.setImageBitmap(bmp);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        iv.setLayoutParams(lp);

        final android.graphics.Matrix mx = new android.graphics.Matrix();
        iv.setImageMatrix(mx);
        final float[] vals = new float[9];
        final android.view.ScaleGestureDetector sg = new android.view.ScaleGestureDetector(this,
                new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(android.view.ScaleGestureDetector det) {
                mx.postScale(det.getScaleFactor(), det.getScaleFactor(), det.getFocusX(), det.getFocusY());
                iv.setImageMatrix(mx);
                return true;
            }
        });
        final float[] last = new float[2];
        iv.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                sg.onTouchEvent(e);
                if (e.getPointerCount() == 1) {
                    if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                        last[0] = e.getX(); last[1] = e.getY();
                    } else if (e.getActionMasked() == android.view.MotionEvent.ACTION_MOVE) {
                        mx.postTranslate(e.getX() - last[0], e.getY() - last[1]);
                        iv.setImageMatrix(mx);
                        last[0] = e.getX(); last[1] = e.getY();
                    }
                }
                return true;
            }
        });
        root.addView(iv);

        TextView back = new TextView(this);
        back.setText("‹  返回");
        back.setTextColor(Color.WHITE);
        back.setTextSize(16);
        back.setPadding(dp(18), dp(28), dp(18), dp(12));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bl.gravity = Gravity.TOP | Gravity.START;
        back.setLayoutParams(bl);
        root.addView(back);

        d.setContentView(root);
        d.setOnShowListener(null);
        d.show();
        // 双击还原
        iv.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                mx.reset();
                iv.setImageMatrix(mx);
                return true;
            }
        });
        d.setOnDismissListener(null);
        // 返回键由 Dialog 自己吃掉
        d.setCanceledOnTouchOutside(false);
    }

    @Override
    public void onBackPressed() {
        if (ghPanel != null && ghPanel.isShown()) {
            ghPanel.hide();
            return;
        }
        super.onBackPressed();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void scrollToBottom() {
        chatScroll.post(new Runnable() {
            @Override
            public void run() { chatScroll.fullScroll(View.FOCUS_DOWN); }
        });
    }

    /* ---------- 状态 ---------- */

    /* ---------- 房间口令 / 公开广场 ---------- */

    private static String fnv6(String pwd) {
        int h = 0x811c9dc5;
        for (int i = 0; i < pwd.length(); i++) {
            h ^= (pwd.charAt(i) & 0xff);
            h *= 0x01000193;
        }
        String hex = Integer.toHexString(h);
        while (hex.length() < 8) hex = "0" + hex;
        return hex.substring(hex.length() - 8);
    }

    /** 实际对外的房间键：房间号 + 口令盐，没口令就是房间号本身 */
    private String roomKey() {
        String c = currentChannel().trim().toLowerCase();
        return TextUtils.isEmpty(roomPwd) ? c : c + "-" + fnv6(roomPwd);
    }

    private String presenceTopic() {
        return "dbt/pub/list/" + roomKey();
    }

    /** 公开就挂到广场（retained），设了口令或取消公开就从广场摘掉 */
    private void publishPresence() {
        mqttExec.execute(new Runnable() { @Override public void run() { publishPresenceNow(); } });
    }

    private void publishPresenceNow() {
        if (mqtt == null || !mqtt.isConnected()) return;
        try {
            String t = presenceTopic();
            if (roomPublic && TextUtils.isEmpty(roomPwd)) {
                org.json.JSONObject j = new org.json.JSONObject();
                j.put("s", "pub");
                j.put("ch", roomKey());
                j.put("n", TextUtils.isEmpty(myName) ? "匿名房主" : myName);
                j.put("t", System.currentTimeMillis());
                mqtt.publish(t, j.toString(), true);
            } else {
                mqtt.publish(t, "", true);   // 空负载 retain = 从广场摘掉
                if (!TextUtils.isEmpty(roomPwd)) {
                    // 设了口令的房间，哪怕之前挂过，也要摘掉
                    mqtt.publish("dbt/pub/list/" + currentChannel().trim().toLowerCase(), "", true);
                }
            }
        } catch (Exception e) {
            chatState.setText("广场登记失败：" + e.getClass().getSimpleName());
        }
    }

    private void showRoomSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(4));

        TextView t1 = new TextView(this);
        t1.setText("房间口令（留空＝任何人可进）");
        t1.setTextSize(12);
        box.addView(t1);

        final EditText pwd = new EditText(this);
        pwd.setHint("例如 1234");
        pwd.setSingleLine(true);
        pwd.setText(roomPwd);
        box.addView(pwd);

        final CheckBox pub = new CheckBox(this);
        pub.setText("公开到广场（设了口令会自动下架）");
        pub.setTextSize(12);
        pub.setChecked(roomPublic && TextUtils.isEmpty(roomPwd));
        box.addView(pub);

        TextView note = new TextView(this);
        note.setTextSize(11);
        note.setText("口令会参与房间地址计算，对方必须填一致的口令才能连上、也才看得见画面。");
        note.setTextColor(0xFF8B98A8);
        box.addView(note);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("房间设置")
                .setView(box)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String p = pwd.getText().toString().trim();
                        if (remoteCtrlOn && !p.equals(roomPwd)) setRemoteControl(false, false);
                        roomPwd = p;
                        roomPublic = pub.isChecked() && p.isEmpty();
                        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                                .putString("room_pwd", roomPwd)
                                .putBoolean("room_pub", roomPublic).apply();
                        connectChat();
                        publishPresence();
                        chatState.setText("房间设置已保存 · " + roomKey());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showPlaza() {
        final AlertDialog dlg = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("公开广场")
                .setMessage("正在拉取房间…")
                .setNegativeButton("关闭", null)
                .create();
        dlg.show();

        final java.util.List<String[]> rooms = java.util.Collections.synchronizedList(new java.util.ArrayList<String[]>());
        final Set<String> seen = new HashSet<String>();
        new Thread(new Runnable() {
            @Override public void run() {
                RelayClient pc = null;
                try {
                    pc = new RelayClient(RelayConfig.url(MainActivity.this),
                            "plz" + UUID.randomUUID().toString().substring(0, 8));
                    pc.setCallback(new RelayClient.Callback() {
                        @Override public void onOpen(boolean r, String u) {}
                        @Override public void onClosed(String why) {}
                        @Override public void onMessage(String topic, String payload) {
                            try {
                                if (payload == null || payload.isEmpty()) return;
                                org.json.JSONObject j = new org.json.JSONObject(payload);
                                String ch = j.optString("ch", "");
                                if (TextUtils.isEmpty(ch) || !seen.add(ch)) return;
                                rooms.add(new String[]{ch, j.optString("n", "匿名房主")});
                            } catch (Exception ignore) {}
                        }
                    });
                    pc.connect(10000L);
                    pc.subscribe("dbt/pub/list/+", 1);
                    Thread.sleep(4000);
                } catch (Exception e) {
                    ui.post(new Runnable() { @Override public void run() {
                        if (dlg.isShowing()) dlg.setMessage("拉取失败，检查网络");
                    }});
                } finally {
                    if (pc != null) { try { pc.disconnect(); } catch (Exception ignore) {} }
                }
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (!dlg.isShowing()) return;
                        if (rooms.isEmpty()) {
                            dlg.setMessage("现在还没有人把房间公开出来。");
                            return;
                        }
                        String[] items = new String[rooms.size()];
                        for (int i = 0; i < rooms.size(); i++) {
                            items[i] = rooms.get(i)[0] + "   · " + rooms.get(i)[1];
                        }
                        dlg.dismiss();
                        new AlertDialog.Builder(MainActivity.this,
                                android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle("公开广场 · " + items.length + " 个房间")
                                .setItems(items, new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface dd, int which) {
                                        enterRoom(rooms.get(which)[0]);
                                    }
                                })
                                .setNegativeButton("关闭", null)
                                .show();
                    }
                });
            }
        }).start();
    }

    private void enterRoom(final String key) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(4));

        final EditText pwd = new EditText(this);
        pwd.setHint("房间口令（房主没设就留空）");
        pwd.setSingleLine(true);
        box.addView(pwd);

        TextView note = new TextView(this);
        note.setTextSize(11);
        note.setTextColor(0xFF8B98A8);
        note.setText("房间号：" + key);
        box.addView(note);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("进入房间")
                .setView(box)
                .setPositiveButton("进入", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String p = pwd.getText().toString().trim();
                        roomPwd = p;
                        roomPublic = false;
                        pwdInputSet(key);
                        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                                .putString("room_pwd", p).putBoolean("room_pub", false).apply();
                        connectChat();
                        chatState.setText("已进入 · " + roomKey());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pwdInputSet(String key) {
        // 广场里给出的可能是已经带盐的房间键，口令留空就原样进入
        channelInput.setText(key.contains("-") ? key.substring(0, key.lastIndexOf('-')) : key);
        channel = channelInput.getText().toString();
    }

    private String currentChannel() {
        String c = channelInput.getText().toString().trim();
        return TextUtils.isEmpty(c) ? channel : c;
    }

    private void refreshStatus() {
        if (!running) return;
        if (!CastService.ALIVE) {
            running = false;
            startBtn.setText("开始共享");
            status.setText("已断开 · " + CastService.LAST_ERR);
            return;
        }
        long last = CastService.LAST_TS.get();
        String lastStr = last == 0 ? "尚未出帧" : fmt.format(new Date(last));
        status.setText("共享中 · 已发 " + CastService.SENT.get() + " 帧 · 最后 " + lastStr
                + "\n状态: " + CastService.LAST_ERR);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQ_PROJECTION) {
            if (resultCode != Activity.RESULT_OK || data == null) {
                status.setText("你取消了屏幕共享授权");
                return;
            }
            Intent svc = new Intent(this, CastService.class);
            svc.setAction(CastService.ACTION_START);
            svc.putExtra(CastService.EXTRA_CODE, resultCode);
            svc.putExtra(CastService.EXTRA_DATA, data);
            svc.putExtra(CastService.EXTRA_CHANNEL, roomKey());
            ContextCompat.startForegroundService(this, svc);
            running = true;
            startBtn.setText("停止共享");
            status.setText("启动中 · 通道 " + roomKey());
            return;
        }

        if (requestCode == REQ_AVATAR && resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            try {
                java.io.InputStream in = getContentResolver().openInputStream(data.getData());
                java.io.File f = new java.io.File(getFilesDir(), "avatar.jpg");
                java.io.FileOutputStream out = new java.io.FileOutputStream(f);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.close();
                in.close();
                avatarFile = f.getAbsolutePath();
                getSharedPreferences(PREF, MODE_PRIVATE).edit().putString("avatar", avatarFile).apply();
                showAvatar();
                buildMyAvatar();
            } catch (Exception ignored) {}
            return;
        }

        if (requestCode == REQ_IMAGE && resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            try {
                InputStream in = getContentResolver().openInputStream(data.getData());
                Bitmap src = BitmapFactory.decodeStream(in);
                if (in != null) in.close();
                if (src == null) return;
                int w = src.getWidth(), h = src.getHeight(), maxW = 720;
                if (w > maxW) {
                    h = (int) (h * (maxW / (float) w));
                    w = maxW;
                }
                Bitmap scaled = Bitmap.createScaledBitmap(src, w, h, true);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                scaled.compress(Bitmap.CompressFormat.JPEG, 62, out);
                String b64 = "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                publish("img", b64);
            } catch (Exception e) {
                chatState.setText("图片读取失败");
            }
        }
    }

    private void stopCast() {
        Intent svc = new Intent(this, CastService.class);
        svc.setAction(CastService.ACTION_STOP);
        startService(svc);
        running = false;
        startBtn.setText("开始共享");
        status.setText("已停止 · 通道 " + roomKey());
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(tick);
        try {
            rikka.shizuku.Shizuku.removeBinderReceivedListener(shizukuBinderReceived);
            rikka.shizuku.Shizuku.removeBinderDeadListener(shizukuBinderDead);
            rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuPermListener);
        } catch (Throwable ignored) {}
        try { shellExec.shutdownNow(); } catch (Throwable ignored) {}
        try { fileExec.shutdownNow(); } catch (Throwable ignored) {}
        // 只清理 Activity 自己的聊天连接；远控连接/守护服务由 BackgroundCore + KeepAliveService 独立持有
        try { if (mqtt != null) mqtt.disconnect(); } catch (Throwable ignored) {}
        try { mqttExec.shutdownNow(); } catch (Throwable ignored) {}
        BackgroundCore.bindUi(null);
        super.onDestroy();
    }
}
