# 镜屏 · MirrorCast

一块可以「反向看回去」的屏：安卓端用 MediaProjection 抓屏，按 2 fps 编码为 JPEG，
经 **WebSocket 中继**（`relay/relay.py`）推给网页端 / AI Agent，网页端订阅同一个通道就能实时看到画面，并支持双向文字 / 图片消息与反向远控。

- 3.0.0 起**彻底移除 MQTT / Paho**，改用自托管 WebSocket 中继（纯 JSON 文本帧，支持 `+`/`#` 通配与 retained）
- 默认中继：`wss://krj4jnazvj2q4hgslfte4ydiqi.srv.us/ws`（云电脑 `relay.py :8770`，srv.us 固定隧道；App 内可在「房间设置」改地址，网页端用 `?relay=wss://...` 覆盖）
- 自启：云电脑上 `bash 云电脑/镜屏中继启动.sh`（起 `relay.py` + srv.us 隧道并自检）
- 画面通道：`dbt/scr/<通道>`；消息通道：`dbt/msg/<通道>`；远控：`dbt/ctl/<通道>`；回执：`dbt/ack/<通道>`
- 聊天记录落在本地 SQLite（`chat.db`），重启不丢

## 版本

| 版本 | 变更 |
| --- | --- |
| 1.0.0 | 抓屏 + MQTT 推送 |
| 1.1.0 | 720 宽、投影撤销回调、唤醒锁、断线看门狗 |
| 1.2.0 | 1080 宽 / JPEG 78 |
| 2.0.0 | 内置聊天：文字 + 图片，SQLite 持久化 |
| 2.1.0 | 应用名与图标，MQTT `connectComplete` 重订阅、连接看门狗 |
| 2.11.4 | GitHub 商店分页、网页端 MQTT 本地化、ANR 修复 |
| 2.11.5 | GitHub 浏览器登录超时自动重试；资料接口超时不再中断授权；新增 Token 登录兜底；修复退出账号未清 token |
| 2.11.6 | 网页端实时画面 + 反向远控：真人模式 / AI Agent 模式，支持点击、长按、滑动、返回/主页/多任务、输入文字；App 端「远控」开关 + 无障碍服务 |
| 2.11.7 | 抓屏固定 0.5 秒/帧、静止画面也持续重发不中断；抓屏/编码与 MQTT 网络线程分离；共享期间保持亮屏 |
| 2.11.8 | 网页端新增「直接指令」输入口与 1080P 原始画质全屏查看；App 支持按包名打开 APP（`open`）；拒绝锁屏/密码框/银行卡支付密码等高危远控 |
| 2.12.0 | 接入 Shizuku：App 顶部新增「ADB」授权按钮；远控开启时可从网页端 / AI Agent 执行 `sh` 安卓 Shell（UID 2000），回执带 stdout/stderr 与 exit code；网页端支持 `sh 命令` 直接指令、输出框与 `?mode=agent` 自动进入 AI Agent 模式 |
| 2.12.1 | 网页端新增「拖文件到手机」：电脑本机文件直接拖入/点选，经 MQTT 分块传输到 App，自动保存到公共 `Download/JingpingInbox/` 并回执真实路径，可接 `sh` 安装 APK；单文件上限 200MB |
| 2.12.2 | 远控状态心跳改非 retained，避免 App 被杀后网页端误判；新增 `--ez auto_remote true` 本机 intent 开关（无障碍已开时启动即开启远控），便于升级安装后自动恢复远控 / 文件接收 |
| 2.12.3 | 远控守护前台服务 KeepAliveService：远控期间保活心跳 / Shizuku Shell / 无障碍服务，降低被系统冻结概率（未单独发版，功能并入 3.0.0） |
| 3.0.0 | **去 MQTT**：新增 `relay/relay.py` WebSocket 中继 + `RelayClient`（OkHttp WebSocket）替换 Paho；网页端用 `assets/jp-relay.js` 替换 `mqtt.min.js`；默认走云电脑 `wss://…srv.us/ws`，协议与功能（实时画面、聊天、远控、sh、传文件、广场）保持兼容 |
| 3.0.1 | **TAIH 联动增强**：`MainActivity` 改 `singleTop`，镜屏已在运行时经 `onNewIntent` 也能收到 `auto_remote`；收到 `auto_remote`（含 `from_taih=true`）时 Toast 明确提示远控是否开启/无障碍是否就绪 |
| 3.1.0 | **远控双通道启动**：点「远控」先弹两个选项——「无障碍启动」走无障碍手势，必要时引导开启并返回自动启动；「ADB / Shizuku 启动」走 Shizuku shell，不依赖无障碍，支持 tap/swipe/key/text/open 与 sh 命令；`ctlstate` 增加 `via` / `a11y` / `ready` 字段 |
| 3.2.0 | **后台连接守护**：新增 `BackgroundCore` 独立持有 WebSocket 长连接、自动重连、心跳与远控执行，由 `KeepAliveService` 前台服务常驻；切到 DSH Go 等其它 App 或 Activity 被系统回收也不断连，远控状态持久化，回到前台自动同步 |
| 3.2.5 | **后台彻底加固**：`KeepAliveService` 改用 specialUse（Android 14+）/ dataSync 前台服务 + Partial WakeLock + WifiLock + 60 秒 Alarm 看门狗 + 开机/覆盖安装自启；`BackgroundCore` 增加网络变化回调重连、心跳半死连接检测（15 秒无成功发布强制重连）、失败退避、Shizuku Doze 白名单；Activity 销毁只清理自身聊天连接，不再影响后台远控 |
| 3.3.1 | **悬浮窗手动入口 + 后台核心自愈**：标题栏增加「悬浮」按钮可一键进入 PiP；60 秒看门狗同时检查 BackgroundCore 连接线程，线程死亡自动重启，不再出现服务活着但中继断掉 |
| 3.3.0 | **悬浮窗常驻**：自动画中画（PiP）悬浮窗，离开镜屏切到 DSH Go/桌面时自动缩为系统悬浮窗并保持前台；PiP 内显示「镜屏 · 远控在线/连接守护中」状态；分屏：Activity 声明 resizeableActivity=true；修复切后台断连（后台核心 + 前台服务已在真机验证） |

## 反向远控（2.11.6+）

在手机 App 顶部点「远控」→ 按提示开启系统无障碍里的「镜屏」→ 再点「远控」确认开启（按钮变红「远控中」）。再点一次立即关闭；换房间或改口令也会自动关闭。

网页端（`docs/chat.html`）连接同一个房间后：

- **实时画面**：订阅 `dbt/scr/<roomKey>`，显示抓屏帧
- **真人模式**：直接点按 / 长按 / 拖动画面，或点 返回 / 主页 / 多任务 / 输入文字
- **AI Agent 模式**：页面内可发 JSON 指令；外部 Agent 也可以直接向中继发 `dbt/ctl/<roomKey>` 的 JSON（`{"t":"pub","topic":"dbt/ctl/<roomKey>","d":"<指令 JSON 字符串>"}`）
- **直接指令（网页端）**：输入区可直接输入 APP 包名（如 `com.ss.android.ugc.aweme`）或 `打开 包名` 启动应用；还支持 `点 x y`、`长按 x y`、`滑 x1 y1 x2 y2 [毫秒]`、`上滑/下滑`、`返回/主页/多任务/通知`、`输入 文字`、`sh 命令`、JSON 指令
- **Shizuku ADB Shell（2.12.0+）**：手机安装并启动 Shizuku 后，在镜屏顶部点「ADB」授权；远控开启且非锁屏时，网页端 `sh <命令>` 或外部 Agent 发送 `{"s":"ctl","mode":"agent","a":"sh","cmd":"id"}`，App 以 shell（UID 2000）执行，回执附带 `out` 与 `code`
- **拖文件到手机（2.12.1+）**：远控开启时，把电脑上的文件拖进网页端「拖文件到手机」区域（或点击选择），网页按 32KB 分块经 `dbt/ctl/<roomKey>` 发送；App 拼接完成后写入公共 `Download/JingpingInbox/` 并通过 `dbt/ack/<roomKey>` 回执真实路径（`{"s":"ack","a":"file","ok":true,"id":"...","out":"/storage/emulated/0/Download/JingpingInbox/..."}`）。单文件上限 200MB；APK 保存后可直接 `sh pm install -r <路径>`
- **安全限制**：锁屏状态不执行远控；密码输入框拒绝文字输入；银行卡/支付密码/验证码等敏感指令直接拦截（返回 `ok:false` + `why`）

控制指令（QoS 1，不保留）：

```json
{"s":"ctl","id":"唯一id","mode":"human","a":"tap","x":0.5,"y":0.5}
{"s":"ctl","id":"唯一id","mode":"agent","a":"swipe","x1":0.5,"y1":0.8,"x2":0.5,"y2":0.2,"duration":300}
{"s":"ctl","id":"唯一id","mode":"agent","a":"long","x":0.5,"y":0.5,"duration":700}
{"s":"ctl","id":"唯一id","mode":"agent","a":"text","text":"你好"}
{"s":"ctl","id":"唯一id","mode":"agent","a":"key","key":"back"}
{"s":"ctl","id":"唯一id","mode":"agent","a":"open","pkg":"com.ss.android.ugc.aweme"}
{"s":"ctl","id":"唯一id","mode":"agent","a":"sh","cmd":"dumpsys window | grep mCurrentFocus","timeout":12000}
```

- 坐标 `x/y/x1/y1/x2/y2` 是 0~1 归一化屏幕坐标；`key` 支持 `back` / `home` / `recents` / `notifications`；`open` 的 `pkg` 是设备上已安装应用的包名
- App 端执行后向 `dbt/ack/<roomKey>` 回报 `{"s":"ack","id":"...","ok":true,"a":"tap","mode":"agent"}`
- App 通过 `dbt/ctlstate/<roomKey>`（retained）广播 `{"s":"ctlstate","on":true,"acc":true,"room":"..."}`
- 只有 App 端「远控中」且无障碍服务就绪时才执行；关闭后网页端立刻变为锁定

## 构建

```bash
./gradlew assembleDebug
```

需要 JDK 17、Android SDK 34。

## 说明

- 仅在授权后采集，前台通知常驻，可随时停止
- 画面帧经 wss 走自托管中继，敏感内容同样不要传
- 中继中继协议见 `relay/relay.py` 顶部注释；也可 `python3 relay/relay.py --port 8770` 自建
- 本项目仅为自用调试工具，请勿用于未经授权的设备
