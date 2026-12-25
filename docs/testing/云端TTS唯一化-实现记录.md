# 云端 TTS 唯一化 · 实现记录（2026-12-19）

对应 ADR 0009。本文记录代码改动、模拟器验证与已知问题。

## 1. 代码改动

- `feature/playback/PlaybackService.kt`（1559 → 1397 行）：删除 `ensureEngine()` 的 voicebag / cosyvoice / auto 分支、`appendSpeechPart()` 与流水线分段逻辑、`streamPending`、`syncCosyVoices()` / `syncVoiceBagVoices()`；新增 `cloudEngine()`（冷却判断 → 未配置返回 null → 复用 → 创建并 `fetchCustomVoices`）、`lastSynthError` / `cloudBridgeCount` / `cloudLastFault`；`synthesizeMaterial()` 失败时若引擎在本次调用内记录了故障（`lastFaultAt >= t0`）则进入 45 s 冷却并释放引擎；`startItem` 合成失败走 `control.musicOnly(minutes)` 底乐垫场（1–5 分钟递增）。
- `engine/tts/CloudTtsEngine.kt`：新增 `lastFaultAt` / `lastFault`（取消不算故障）；设置选定音色的显示名优先取克隆音色列表里的名字。
- `engine/tts/TtsEngine.kt`：接口保留，注释更新。
- `core/data/SettingsRepository.kt`：删除 `ttsEngine` / `ttsThreads` / `ttsVariant` / `voicebagPort` 及其读写方法；`BackupManager.kt` 保留旧字段形状（写出 0 / ""，恢复不再调用）。
- `feature/settings/VoiceSettingsScreen.kt`：删除「播讲引擎」卡与 VoiceBag 端口 / 线程数；「云端 TTS」成为第一卡，说明改为「云端 TTS 是唯一播讲引擎（本地引擎已移除）…」。
- `feature/home/HomeScreen.kt`：内容卡文案「云端 TTS 已配置 / 未配置」。
- `engine/ai/LlmClient.kt`：`chat()` / `chatJson()` 新增 `maxOutputTokens` 覆盖参数；`ContentGenerator` 解读式长稿按条数放宽输出上限（600 + 1600 × 条数），修复 glm-5.4 返回被 2048/4000 token 截断导致的「非法 JSON」。
- 已删除：`app/src/main/jniLibs/`（25 MB）、`native/CrispASR`（1.7 GB，来源 CrispStrobe/CrispASR commit 351662c）、`native/ys-tts`、`scripts/build-native.sh`、`scripts/poc07-voicebag.sh`、`models/cosyvoice3`（750 MB）与 `SHA256SUMS.cosyvoice3`；源码归档 `docs/archive/local-tts-removed-2026-12-19.tar.gz`。 `scripts/fetch-models.sh` / `push-models.sh` 去掉 CosyVoice3 段。

## 2. 构建与单测

- `./gradlew assembleDebug` 通过；`./gradlew testDebugUnitTest` 85/85 通过；APK 127.6 MB。

## 3. 模拟器验证（emulator-5554，硅基流动 Key 存于设备 Keystore）

| 场景 | 结果 |
|---|---|
| 点「开始」 | 引擎就绪 engine=cloud model=FunAudioLLM/CosyVoice2-0.5B loadMs=615 → 合成完成 江雪 16203 ms wall 2096 rtf=0.13 → 开始播讲，连续两条正常 |
| 断网 + 下一条 | `云端 TTS 合成失败，进入冷却 error=Unable to resolve host "api.siliconflow.cn" cooldownMs=45000` → `云端 TTS 不可用，底乐垫场 minutes=1 streak=1` → `只听音乐 minutes=1`，首页显示垫场提示 |
| 恢复网络、垫场结束 | 60 s 后 `段落计时结束 kind=MUSIC` → `播完 durationMs=60000 kind=MUSIC` → `进入栏目` 继续调度（后续为计划内「静享手作 4 分钟」留白段） |
| 首页状态 | 服务创建后 `publish()`，首页显示「云端 TTS 已配置 · 音色 …」（此前因快照未刷新一直显示未配置） |

## 4. 顺带修复的 Bug

1. **垫场 / 留白 / 计划内音乐段永不自动结束**：`startPhaseTimer` 的协程里直接调用 `finishItem()`，而 `finishItem` 第一步 `phaseTimer?.cancel()` 取消的正是当前协程，后续 `withContext` 全部静默取消（无日志、无崩溃）。修复：调用前 `phaseTimer = null`。
2. 云端配置变更后首页快照不刷新：`onCreate` 的 settings 收集里 `cloudCfg` 赋值后补 `publish()`。
3. 垫场提示文案被提前返回吞掉：`currentItem?.id != item.id` 校验移到成功分支前。

## 5. 已知问题 / 待办

- 真机（Ace 3）复核云端链路出稿时延、弱网 / 429 表现（timeline `pivot-cloud-device`，需用户交回手机）。
- 模拟器 Wi-Fi 重连后 LLM 调用首次报 `网络错误：timeout`，重试后恢复；属网络切换抖动，暂不处理。
- 补货（预合成）失败会每 20 s 重试 LLM，若长期失败需在诊断页可见（已有 REFRESH 失败日志）。
