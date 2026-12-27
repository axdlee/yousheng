---
name: yousheng-device-testing
description: 一加 Ace 3 真机调试流程（无线 adb、亮屏保活、探针 APK 安装与证据收集），以及已实测的 ColorOS 坑（Log.d 被丢弃、adb push 目录权限、256KiB logcat、Hans 冻结）。改动探针、跑 POC、收集证据或真机表现诡异时先读。
---

# 有声小筑 真机调试（一加 Ace 3 / Ace 3 Pro）

## 设备事实（2026-12-18 实测）
- 调试机：OnePlus PJE110，Android 16（API 36），SM8550，ColorOS OPLUS V16.0.0，无线 adb serial 形如 `<手机局域网 IP>:port`（每次连接端口会变，先 `adb devices -l`）。
- 所有 adb 命令必须 `-s <serial>`（同设备还有 mdns 传输会重复列出）。
- Debug 包 `com.yousheng.live.debug`；dsh-android 工具的 `serial` 参数同样要传。

## 步骤
1. 连接：`adb devices -l` 确认 `device` 状态；掉线用 `adb connect <ip:port>`。
2. 亮屏保活（UI 自动化前必做，熄屏后截图全黑、点击无效）：`adb shell input keyevent KEYCODE_WAKEUP` + `adb shell svc power stayon true`；测完 `svc power stayon false` 还原。
3. 构建安装：`SKIP_MODELS=1 scripts/build-install.sh <serial>`（已含 `logcat -G 16M`）；模型变了去掉 SKIP_MODELS。
4. 驱动与观测：优先用探针 adb 命令（`adb shell am start-foreground-service -n com.yousheng.live.debug/com.yousheng.live.probe.audio.ProbePlaybackService --es cmd <短名> ...`，短名见 ProbeCommands.SHORT）+ `adb logcat -v threadtime "YS/:V" "*:S"`，而不是点屏幕。UI 验证用 `android_ui_tree`/`android_tap_element`，不读截图。
5. 证据：`scripts/collect-probe.sh <serial>` 落到 `docs/testing/evidence/<日期>/`；WAV 在 `cache/probe/tts/`，导出 `adb exec-out run-as com.yousheng.live.debug cat cache/probe/tts/<f> > x.wav`。
6. 结论写回 `docs/testing/阶段00-真机测试记录.md`，脚本改动同步进本 skill。

## ColorOS 已验证的坑
| 现象 | 原因 | 处理 |
|---|---|---|
| 应用 `Log.d` 不进 logcat | 系统策略丢弃第三方 D 级日志 | 用 `Log.i`（ProbeLog 已改） |
| `adb push` 的模型目录 App 看不到（exists=false） | 目录属主 shell:ext_data_rw，FUSE 不放行 | push 后 `chmod -R a+rX`（push-models.sh 已含） |
| 日志证据几分钟就被冲掉 | ring buffer 仅 256 KiB | `adb logcat -G 16M`（重启失效），及时 collect |
| `run-as` 列 /storage/emulated/0/Android/data 报 Permission denied | runas_app 域限制 | 不能据此判断 App 可见性，以 App 自身日志为准 |
| 后台服务可能被冻结 | OplusHansManager（日志 unfreeze ... StartService scene） | POC-06 长跑用 `scripts/soak-monitor.sh` 观察 |
| `am start-foreground-service` 驱动服务 ~40s 后 ANR | 服务未在期限内 startForeground | 探针 adb 命令路径已先 startForeground(2001) |
| 熄屏后 Everything 失效 | Dozing | 见步骤 2 |

## 用户占用手机时
用户明确说要拿手机 → 停止一切 adb 操作，只构建与写文档（AGENTS.md 第 10 条）。\n

## 2026-12-19 补充（锁屏与 adb 驱动）
- 手机设了锁屏凭据（`locksettings get-disabled` = false）时 adb 无法解锁：上滑 / `wm dismiss-keyguard` / KEYCODE_MENU 都无效，唤醒后约 10 s 自动灭屏；未充电时 `svc power stayon true` 无效，可改 `settings put system screen_off_timeout 1800000`（原值 30000，测完恢复）。需要 UI 的验证只能等用户解锁。
- 锁屏期间用 `am start-foreground-service -n com.yousheng.live.debug/com.yousheng.live.probe.audio.ProbePlaybackService --es cmd <短名> --ei/--es/--ez/--el <参数>` 驱动服务；参数白名单在 onStartCommand（index/path/source/policy/volume/repeat/count/threads/sid/gapMs/variant）。进程若在灭屏时被 `am start` 拉起会卡住（ServiceRecord app=null、无 YS 日志），`am force-stop` 后重发即可。
- `play_sample --ei index N` 的 N 是播放列表起始下标（0=三段约 44.7 s），不是单段编号；带音乐播放「变慢」是误判。
- logcat 过滤：`logcat -d "YS/:V" "*:S"` 无效（tag 含斜杠），必须 `logcat -d | grep -F "YS/"`；`logcat -G 16M` 重启失效。
- 夜间外放测试先把媒体音量设 0（`cmd media_session volume --stream 3 --set 0`，原值 10）。
- POC-06 长跑采样 `scripts/soak-monitor.sh`：ColorOS 的 `dumpsys thermalservice` 没有 Thermal Headroom 字段，播讲位置取 `dumpsys media_session` 的 `position=`（首个，勿取 buffered position），播放态匹配 `state=PLAYING`。
## 模拟器文字输入（2026-12-19 实测）
- 模拟器 `YouSheng_Phone` 上 AdbIME 广播（`ADB_INPUT_TEXT` / `ADB_INPUT_B64`）即使 `ime set` 后也不向 Compose 输入框提交文字，不要在这条路上重试。
- 可用：`adb shell input text 'abc%sdef'`（空格写成 `%s`，仅 ASCII）；多行输入框变高后按钮会下移，先 dump 再按新坐标点。
- 中文输入链路（提示词、档案、知识库）在模拟器上验证时改用英文/拼音句子验证流程是否跑通，中文质量留到真机手动输入或让用户输入。


## 无线调试 serial 形态（2026-12-19）
- ColorOS 无线调试有时只以 mDNS 形态出现：`adb devices -l` 显示 `adb-<设备序列号>-XXXXXX (2)._adb-tls-connect._tcp`（含空格和括号），拿不到 ip:port。所有 adb 命令必须 `adb -s "$S"`（加引号）；脚本统一用 `export ANDROID_SERIAL="$SERIAL"`。
- dsh-android 的 android_tap_element / android_find_text 不认这种 serial，改用自写 uiautomator 解析（dump /dev/tty，按 text/content-desc 找坐标后 `input tap`）。
- 手机上显示浮窗后：`dumpsys window windows | grep com.yousheng.live.debug` 会多出一个 TYPE_APPLICATION_OVERLAY 窗口；uiautomator dump 看不到浮窗（含浮球），只能截图。

## adb 反向端口与模拟服务（2026-12-20）
- 模拟器访问 Mac 上的服务：`adb -s emulator-5554 reverse tcp:8787 tcp:8787`，App 里填 `http://127.0.0.1:8787`。模拟器重启后 reverse 会丢，要重做。
- 要往输入框打字但不想被软键盘顶布局：`adb shell ime disable com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME`，此时 `input text` 仍可用且页面不滚；用完 `ime enable` + `ime set` 恢复。键盘弹出时按 BACK 只收键盘，但偶尔会直接退出页面丢失未保存输入，输入完先点保存再返回。
- 冷启动（am start / monkey）不 force-stop 时会回到上次停留页；走查脚本要回首页就连按返回或先 `am force-stop`。
- `tap=待讲解` 这类子串匹配会先命中 AI 卡副标题「全库 N 条待讲解」（打开面板）；要点筛选胶囊就上滑一次后用完整文案「待讲解 N」或坐标 (396,1566)。

## 模拟器文字输入（2026-12-20）
- Gboard 弹「Try out your stylus」促销层后，`input text` / KEYCODE / AdbIME 广播全部到不了 Compose 输入框，Cancel 无效，BACK 直接退出 App。
- 解法：`adb -s emulator-5554 shell ime disable com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME`，无软键盘后硬键直达焦点字段：`input tap x y` 再 `input text 'a%sb'`（仅 ASCII，%s = 空格）；测完 `ime enable` + `ime set` 恢复。
- `uiautomator dump` 的 EditText `text` 即 Compose 输入值；引导流程完整走法见 docs/testing/首次引导-实现记录.md §4。
## 慢 mock 与通知栏自动化（2026-12-20）
- `YS_MOCK_DELAY_MS=30000 nohup python3 tools/testing/mock-llm.py 8787 &` 让每次模型调用延迟 30 s，用来验证统一等待态横幅、后台作业通知、取消链路；测完记得不带延迟重启。
- 通知栏：`cmd statusbar expand-notifications` 后 `uiautomator dump` 只列展开态的通知；IMPORTANCE_LOW 通知要先 `input tap 964 1218`（行尾箭头）展开，再用 `/tmp/uitap.py tap=全部取消`；用完 `cmd statusbar collapse`。
- 验证服务与通知用 `dumpsys activity services <pkg> | grep -E 'AiJobService|isForeground='`、`dumpsys notification --noredact | grep -E 'android.text=String \(AI|id=2005|id=2006'`；作业状态拉库 `run-as … cat databases/yousheng.db(-wal)` 后 `sqlite3 … select status,message from generation_jobs`。
- Python 内联脚本里正则别用 raw 字符串配双反斜杠（`r'\\d+'` 匹配不到数字），写成文件再执行。

## release 包内置模型验证与拉库坑（2026-12-20）

- 装release 包到模拟器：`adb install -r dist/yousheng-*.apk` → `am start -n com.yousheng.live/.MainActivity`，首启约 7 s 后 logcat 有 `YS/Model 内置模型释放完成`；覆盖安装后再启动应是 `内置模型已就位：373 个文件`。release 包不能 run-as，walk 要加 `--pkg com.yousheng.live`，首启先 tapxy 540,1180 点通知权限 Allow。
- 拉 Room 库看最新写入：主 db 和 `-wal` 要一起 `exec-out run-as … cat` 到同一个本地目录（同名 -wal），否则只看到旧数据；列名是 `reviewStatus / speechText / createdAt`（驼峰，不是 snake_case）。
- mock-llm 的 soundScript 必须带全文（真实模型把整篇写进 segments），只给「开场」会让播放器只念两个字；同一 seed 的稿子会被去重拒绝（「与已有内容近似」），换 seed 再生成。


## 模拟器无输入法与 pm clear（2026-12-20）
- `settings get secure default_input_method` 为 null 时 `input text` 直接进焦点框、没有键盘；要填多个 EditText 用 `tools/testing/fill.py <serial> --from N text1 text2 …`（每填一个重新 dump，只认 class=android.widget.EditText）。`input text` 不能带逗号，空格写 %s。
- `pm clear` 会连 /sdcard/Android/data/<pkg>/files/ 一起清：本地模型要重推 `adb push models/zipvoice-distill-int8 /sdcard/Android/data/com.yousheng.live.debug/files/models/` + `chmod -R a+rX`；浮窗权限 `appops set <pkg> SYSTEM_ALERT_WINDOW allow`；首启通知权限弹窗点 Allow（540,1283 附近）。
- 节点工具：`python3 /tmp/nodes.py <serial>`（'text|desc' cls C [x1,y1][x2,y2]）、`python3 /tmp/tapn.py <label> [first|last|n]`（点第 n 个匹配，默认最后一个）；uiautomator 不列屏幕外节点（w=0 被过滤），ModalBottomSheet 用 KEYCODE_BACK 会直接关闭。

## 第二轮全方位审计（2026-12-21）
- 模拟器全页回归前先 `adb -s emulator-5554 shell am force-stop com.yousheng.live.debug`，否则 `am start` 会恢复上次任务栈，导致入口误报 MISS。
- 审计结果：pages.walk 22 页在清理任务栈后 `fails=0 fatal=0`；冷启动 1769/776/779 ms，空闲 PSS 约 140 MB。
- 证据目录：`docs/testing/evidence/2026-12-21/audit2/`；报告：`docs/testing/全方位审计-2026-12-21.md`。
- 真机结论不能由模拟器替代：POC-06 四小时、POC-01b 录屏内录及阶段 02–05 最终听感仍需用户方便时交回设备。

## StrictMode 与媒体键验证（2026-12-22）
- debug 包 `YouShengApp` 开 StrictMode（penaltyLog）。统计：`adb logcat -d | grep -E 'StrictMode.*(policy violation)' | sort | uniq -c`；定位我方栈帧：`grep -A14 'StrictMode' | grep com.yousheng`。基线：冷启动 6 s 内 0 条。
- 首帧主线程 IO 的两个常见来源：Keystore 解密写在 `SettingsRepository` 的 Flow `map` 里（已 `flowOn(IO)`）、模型目录 stat 写在 `remember {}` 里（已改 `produceState` / `rememberLocalReadiness` + `withContext(IO)`）。新页面别再在 composition 里同步读盘。
- 媒体卡片/耳机键：`adb shell cmd media_session dispatch pause` / `play`；状态用 `dumpsys media_session | grep -oE 'state=[A-Z]+\([0-9]\)'`（PAUSED(2)/PLAYING(3)）。
- `android.media.AUDIO_BECOMING_NOISY` 是受保护广播，shell 发会 `Permission Denial … uid=2000`。
- `logcat -s YS/PLAY:` 这类带空优先级的 tag 过滤会报 Invalid filter expression；用 `logcat -d | grep -F 'YS/'`。

## 备份恢复的只读陷阱（2026-12-22 第七轮审计）
- 对备份快照跑 `PRAGMA integrity_check` 必须用 `OPEN_READWRITE` 打开：库里有 FTS4 表，integrity_check 校验倒排索引要写 shadow 表，只读打开会报「unable to validate the inverted index for FTS4 table … attempt to write a readonly database」。第五轮 D2 用只读打开，导致 12-22 12:30 起所有恢复都失败 —— 当时只做了代码审阅没在模拟器跑往返。教训：恢复/重置这类破坏性路径每次改动都要在模拟器做一次「备份 → 恢复 → 计数核对」。
- 恢复往返脚本（模拟器）：数据管理 → 备份到文件（SAF 保存页 SAVE 在 (927,2274)，重名先改名）→ 从文件恢复 → 确定 → 选 Downloads 里刚生成的 zip → 看页面「已恢复（schema N）」+ 素材库计数；`run-as … ls databases/` 不应残留 .bak/.tmp。

## 并发构建与 release 走查（2026-12-22 第八轮审计）
- 同一工程被两个 DSH 会话同时 `./gradlew` 时，dex 合并产物可能被写坏：APK 装上即崩 `ClassNotFoundException: com.yousheng.live.YouShengApp`（exit-info reason=4）。装机前先校验：python zipfile 遍历 `classes*.dex` 搜 `b'YouShengApp'`（`grep -c` 对二进制不可靠）；坏了就删 `app/build/intermediates/{dex,merge*}Debug` 与 `outputs/apk/debug` 单独重建。
- 验证前先 `adb shell dumpsys package <pkg> | grep lastUpdateTime`，确认在跑的是刚装的包（另一会话也会往同一台模拟器装包）。
- release 包走查：`walk.py --pkg com.yousheng.live`；`pages.walk` 里 debug 专属页（阶段 00 探针）用 `tapopt=` / `backopt=`，找不到只记 skip。

## 探针在 debug 源集（2026-12-22，第九轮）

- 阶段 00 探针页面/服务/探针引擎在 `app/src/debug/kotlin/.../probe/`，release 清单与 dex 都不含；main 只留 `YsDebug.probeScreen` 注入点，debug 清单的 `probe.ProbeApp` 继承 `YouShengApp` 注入。走查脚本用 `tapopt=阶段 00 探针`（release 记 skip）。核对方法：`python3 -c` 用 zipfile 扫 release APK 各 `classes*.dex` 搜 `com/yousheng/live/probe/`（grep -c 对二进制按行计数不可靠）；清单用 `aapt2 dump xmltree`。
- 正式代码共用的 ProbeLog/SystemMonitor/DeviceInfo 在 `core/diag`，WavIo 在 `engine/audio`，ModelStore 在 `engine/model`——写探针时 import 这些路径。
- 并发会话坑：另一个 DSH 会话可能同时在同一模拟器装包/停在某页（exit-info PACKAGE UPDATED 不是你触发的），验证前先 `dumpsys package` 看 lastUpdateTime；UI 自动化前先 `dumpsys window | grep mCurrentFocus` 确认在预期页面。
- 截图用 `adb exec-out screencap -p`（`adb shell exec-out` 不存在）；`uiautomator dump /sdcard/ys.xml` + `shell cat` 比 `exec-out dump /dev/tty` 稳。

## 并发会话与前台包核对（第十轮，2026-12-22）
- 模拟器上同时装着 debug（com.yousheng.live.debug）与 release（com.yousheng.live），另一个 DSH 会话会把 release 包切到前台：判断「新 UI 没出现」之前先 @adb shell dumpsys window | grep mCurrentFocus@ 看包名，再看 @dumpsys package <pkg> | grep lastUpdateTime@；改用 @am start -n com.yousheng.live.debug/com.yousheng.live.MainActivity@ 回到 debug 包再验证。
- 探针页入口：更多 → 设置组最末「阶段 00 探针」（@YsDebug.entries@ 生成，只在 debug 包；release 走查用 @tapopt=阶段 00 探针@ 记 skip）。
- 辅助脚本（/tmp，丢了按注释重写）：@taptext.sh <serial> <文案> [s]@（dump 后点第一个匹配，s = 子串）、@findnode.py <文案> [s]@（只打印坐标）、@pull.sh <serial>@（run-as 拉 yousheng.db + -wal + -shm 到 /tmp/r10db 并打印 play_events / sessions / queue 概览）、@dexcheck.py <apk>@（统计 dex 里某字符串命中数）。
- 库核对口径：@play_events.reason@ 新事件应有 SkipReason 值；@sessions.state@ 在暂停 / 继续 / 接管后分别 PAUSED / PLAYING / TAKEOVER（persistState）。


## 模拟器验证不了、必须真机的项（第十一轮）

- 系统时间回拨 / 前跳：模拟器 @adb shell date@ 需要 root（google_apis_playstore 镜像不行），真机也要 root；只能用代码审读 + 单测覆盖（单调钟、coerceAtLeast、清理基准），真机有条件再验。
- 存储写满：往 /data 写满会影响同机其它会话，不在模拟器做；真机专项验证时先备份。
- 并发会话正在改的文件（本轮是 @ModelDownloadManager@ / @MossTtsEngine@ 新引擎）：编译红了先看该文件 mtime 是否在几分钟内，等它绿了再跑门禁，不要去改别人的半成品。
