---
name: yousheng-coloros
description: ColorOS（一加 Ace 3 / Ace 3 Pro，Android 16）上后台运行、前台服务、悬浮窗、权限与保活的实测结论。设计保活、通知、悬浮窗、自启动或排查被杀/被冻时读。
---

# ColorOS 适配（有声小筑）

## 已验证
- **麦克风（Android 14+ while-in-use）**：仅 mediaPlayback 类型的后台前台服务里 AudioRecord.read 立即返回 -3（2026-12-19 01:24 实测）。后台录音必须「应用在前台时启动 + FGS 类型含 microphone」；Media3 的 startForeground 只带 mediaPlayback 类型，所以麦克风要用独立服务 `ProbeMicService`（foregroundServiceType="microphone"），由前台 Activity 发起启动。真机验证待解锁。
- 手机有锁屏凭据时 adb 无法解锁，UI 自动化必须等用户解锁；锁屏 + 灭屏 + 未充电条件下前台服务播放与周期合成持续正常（POC-06 长跑进行中）。
- 前台服务 `mediaPlayback` + Media3 MediaSessionService 可在后台持续播放（探针 pid 27350 后台播放正常，直到被我们自己的 ANR 杀死）。
- `android:exported="true" android:permission="android.permission.DUMP"` 的服务可被 adb `am start-foreground-service` 驱动，同应用 MediaController 不受影响。
- 存在 Hans 冻结框架（OplusHansManager），服务被 startService 场景会 unfreeze；长时间后台需用 `scripts/soak-monitor.sh` 观察是否被冻（POC-06 待测）。
- 日志：第三方 `Log.d` 被丢弃，用 `Log.i`；logcat 默认 256 KiB。
- `svc power stayon true` 可阻止熄屏，重启或 `stayon false` 还原。

## 待验证（阶段 00 / 04）
- 锁屏 + 后台 4 小时连续播放是否被冻/被杀（POC-06）。
- 自启动/后台权限对前台服务的影响：ColorOS「应用信息 → 电池 → 允许后台运行」「自启动」手动开关需在正式机确认。
- 悬浮窗（SYSTEM_ALERT_WINDOW）在直播 App 前台时的层级与「按住说话」是否抢焦点（POC-02）。
- 通知栏媒体控制是否被 ColorOS 折叠；是否需要「重要通知」才能常驻。\n

## 麦克风并发（POC-02 真机实测，2026-12-19，一加 Ace 3 / ColorOS 16 / 抖音直播）
- 抖音开视频直播（LiveBroadcastActivity）后独占麦克风：本应用此时按住说话，`AudioRecord.read` 不报错但返回全零（`PttRecorder.silenced=true`），系统层把第二个录音方静音；直播间声音不受任何影响（无断音、无杂音）。
- 直播结束后同一操作正常识别（「继续播放」成功）。反向（本应用先占麦、抖音后开直播）未测。
- 策略：直播中语音不可用是系统限制，不是 bug；浮窗在静音态显示「直播占麦中 · 按住重试」，用户改用浮窗按钮 / 系统媒体卡片 / 副机遥控 / 文字指令。不要为了抢麦去申请 `AUDIO_SETTINGS` 或改音频源，会伤直播。
- 抖音直播全程不申请音频焦点（只在开屏短视频申请一次）；本应用每条素材条目边界的 abandon→request 焦点不影响直播声音（POC-01 通过）。
