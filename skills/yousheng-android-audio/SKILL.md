---
name: yousheng-android-audio
description: 有声小筑的 Android 音频实现事实：Media3 MediaSessionService 双播放器（人声 SPEECH + 底乐 MUSIC）、音频焦点与闪避（ValueAnimator ramp）、按条目边界换队列、AudioTrack 级静音插入、试听播放器、ColorOS 下的并发结论与 POC-05 实测数据。改播放服务、混音、闪避、底乐、音频焦点或排查直播同机播放时读。
---

# Android 音频（yousheng-android-audio）

> 代码：`app/src/main/kotlin/com/yousheng/live/feature/playback/PlaybackService.kt`（唯一真相源）、`engine/tts/*`、`probe/audio/*`。实测数据来自 2026-12-18 一加 Ace 3 / ColorOS V16。

## 播放器拓扑
- 服务是 `MediaSessionService` + 前台服务类型 `mediaPlayback`（AndroidManifest 已声明；导出供 adb 驱动需 `android:permission="android.permission.DUMP"`）。
- 两个 ExoPlayer：**人声播放器** `USAGE_MEDIA + CONTENT_TYPE_SPEECH`，`handleAudioFocus = true`，`handleAudioBecomingNoisy = true`，`WAKE_MODE_LOCAL`；**底乐播放器** `USAGE_MEDIA + CONTENT_TYPE_MUSIC`，不处理焦点（由人声播放器统一持有焦点，底乐只做音量 ramp）。
- 播放单元是合成好的整条 wav（`AudioCache`，按 materialId+voiceId 缓存）；段内停顿 = 拼接 `ShortArray` 静音（`WavIo`，24 kHz 单声道），剧本 Pause 段与段落间停顿都这样插入，不交给模型。
- 试听（F-16）用独立 `MediaPlayer` 播 `cacheDir/preview`，不进队列、不抢焦点。

## 音频焦点与闪避
- 人声开始：`requestAudioFocus` 返回 `AUDIOFOCUS_REQUEST_GRANTED`，ColorOS 策略 `OBEY`；底乐目标音量 = 设置值 × 0.25（默认闪避深度）。
- 闪避用 `ValueAnimator`（`rampMusic(to, durationMs)`）：首次实现 `delay(16)` 循环在 ColorOS 上每步实际 ~45 ms，250 ms 目标拖到 731 ms；改 ValueAnimator 后待真机复测（POC-05 恢复段未验证：当时进程被我们自己的主线程合成 ANR 杀死）。
- 人声结束后底乐恢复 `ramp(目标, 600 ms)`；`MUSIC_ONLY` 与 `SILENCE` 走同一套音量，不改焦点。
- 实测时序：music_start → play_sample 请求焦点 granted → 255 ms 后开始压低。

## 直播同机播放（POC-01/02/06，真机待做）
- 目标：直播 App 持有录音时，本 App 的 mediaPlayback 播放仍可被直播采集（系统内录/麦克风外放两条路径分别验证）。
- 已知限制：Android 14+ 后台启动 microphone FGS 受限，仅 mediaPlayback 服务内 `AudioRecord.read` 返回 -3；录音必须由可见界面发起 microphone 类型 FGS（`PttMicService`）。`PttRecorder` 监听 `isClientSilenced` 判断麦克风被抢占。
- 结论未出前，语音控制默认关闭（设置页有说明），不虚假默认开启。

## 调试方法
- `adb logcat | grep YS/`（`RunLog.add` 环形 300 行 + `Log.i`，ColorOS 丢弃 `Log.d`）；标签：PLAYBACK / FOCUS / RAMP / TTS / PREVIEW / STAGE。
- 证据：`scripts/collect-probe.sh` 导出 `docs/testing/evidence/<时间>/`；音频文件用 `adb exec-out run-as com.yousheng.live.debug cat cache/probe/tts/<file> > x.wav`，用 SoX/FFmpeg 看峰值与时长。
- adb 驱动服务：`am start-foreground-service` + `ProbeCommands`（play_sample / music_start / set_repeat / synth_loop），锁屏时也能跑音频测试。

## 实测数据（2026-12-18）
- 样本 `sample_voice_1.wav` 14.16 s，底乐 `music_bed.mp3` 60 s；蓝牙 FreeBuds 5i 路由下 `ROUTE` 输出设备 isSink=true。
- 媒体音量曾为 0（`media volume --stream 3 --set 2` 恢复），排查无声先看音量。
