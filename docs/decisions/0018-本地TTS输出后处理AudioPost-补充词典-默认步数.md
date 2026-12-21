# 0018 本地 TTS 输出后处理 AudioPost、补充词典与默认步数

- 日期：2026-12-20
- 状态：已采纳（离线对比 + 单测；真机装机，听感待用户确认）

## 背景

用户（一加 Ace 3，本地 ZipVoice int8，克隆音色）反馈：①「声音突然低下来、越来越远、像离开话筒」；②「第二音色电磁音明显」；③「那得看你」的「得」读成 dé；④ 问步数 2 是否导致声音突然变小，以及我们的处理是否是噪音来源。

拉回手机 `files/audio` 的 6 个合成 WAV（旧链路：模型输出 → 峰值归一 0.891 → 写文件）逐段分析，结论：

- 问题全在**模型输出本身**，播放管线无关（`dumpsys media.audio_flinger` 我方 track Underruns=0）：一句话中间连续 1–2 s 掉到 −30…−40 dB（ai-4fd3bef8 seg02、ai-f7cf91f7 seg10、ai-173c4790 seg00）；
- 峰值归一让带尖峰的段整体偏轻：段间有效响度 −14…−31 dB，差 15 dB；
- 「第二音色电磁音」= 参考音频底噪被零样本克隆一起复刻：leijun-1（远山）参考是现场演讲录音，底噪 −42 dB，其合成段停顿里 −37…−50 dB；温言克隆（云端合成的干净参考）−89 dB，合成段 −120 dB；
- 步数对照（Mac，温言克隆，607 字 27 句）：2 步句内响度漂移 mean 2.5 / max 6.7 dB，4 步 1.6 / 4.2 dB，2 步略多但都在几 dB 量级，远小于真机原始输出里 20 dB 的下坠 → 步数不是「声音突然小」的主因；2 步 RTF 0.55、4 步 1.72（Mac）。

ZipVoice 引擎本身没有改动：sherpa-onnx AAR 2.0.4 原版（`app/libs/sherpa-onnx-2.0.4.aar`），只调用公开 API `OfflineTts.generate(text, prompt, ref, sr, speed, num_steps)`；模型文件 SHA256 与上游一致（`models/SHA256SUMS`）。我们做的全部在**引擎之外**：送引擎前的文本替换（多音字）、词典数据补充、引擎输出 PCM 的后处理、播放拼接时的静音间隔。

## 决策

1. **AudioPost 后处理链**（`engine/tts/AudioPost.kt`，替代原 `normalize()` 峰值归一）：去孤立毛刺（5 点中值）→ 20 ms 帧响度 → 门限 = min(max(底噪+12, −50), 响部−10) → **有声判定 = 电平高于门限 或 （周期性强 且 高于底噪+8）**：周期性用 8 kHz 降采样自相关（70–400 Hz，峰值比 >0.5）——模型输出里句中下坠到 −35 dB 的仍是浊音，只看电平会把它们当停顿、扩张器反而压得更小（v1 的真实缺陷，v2 修正）→ 按停顿切短语，短语响度向中位数靠（最多 +14 dB），短语内慢速自动增益（掉 8 dB 内补六成、掉更多补八成最多 16 dB，攻克 40 ms / 释放 250 ms）→ 非语音帧按扩张器压底噪（最多 −30 dB）→ 有效帧 RMS 归一 −18 dBFS → 0.86 以上软限幅 → 6 ms 淡入淡出。`AudioPost.VERSION = 2`。
2. **缓存规则版本 = PolyphoneFixer.VERSION × 100 + AudioPost.VERSION**（存 `Settings.pronVersion`），播放服务启动时不一致就作废全部音频缓存（当前 v402）。
3. **补充词典** `app/src/main/assets/tts/lexicon-extra.txt`（`tools/tts-eval/lexicon-extra-gen.py` 从模型词典单字条目生成，59 条）：「得」děi 在模型词典里没有任何单字读 d0 ei3，无法用同音字替换，改为补词条（那得/就得/还得/真得/可得 + 得看/得等/得去/得做/得花…）。`ZipVoiceTtsEngine.mergedLexicon()` 首次把模型 `lexicon.txt` + 补充词典合并写到 `files/zipvoice-lexicon-v<N>.txt` 并交给引擎（最长匹配，新词无冲突）。改补充词典要 `LEXICON_EXTRA_VERSION` +1。
4. **多音字规则 v4**：推倒/打倒/撞倒/弄倒/绊倒/翻倒/晕倒/压倒/颠倒/倒下 → 岛（ǎo 三声）；`PolyphoneFixer.VERSION = 4`。
5. **默认步数改 2**（`Settings.zipSteps` 默认与 `ZipVoiceTtsEngine.DEFAULT_STEPS`）：Ace 3 真机 2 步 0.75 倍实时、4 步 1.2–1.4 追不上播放；可懂度相同、音色相似度 0.92 vs 0.93，响度漂移由 AudioPost 兜住；已有设备保留用户自己选的值。**12-20 晚修订**：用户要求把默认步数改为 3（`SettingsRepository.zipSteps = 3`，语音控制页「3 步 · 均衡（默认）」，`ZipVoiceTtsEngine` 注释同步）；2/3/4 仍可切。

## 验证

- 单测：AudioPostTest 5 条 + AudioPostOfflineTest（/tmp/ys-fade 存在时跑真机 WAV）+ LexiconExtraTest 2 条 + PolyphoneFixerTest 新增 倒/选中/转转；全量 157 个 0 失败，lint 0 errors。
- 离线前后对比（中段 1 s 包络：中位−最小，6 个真机 WAV）：ai-4fd3bef8 dip max 18.4 → 7.3 dB、段间响度差 20.9 → 10.6；ai-f7cf91f7 13.9 → 8.0；ai-173c4790 21.6 → 9.4；ai-0cfb02e6（远山双音色、噪声参考）19.8 → 13.2。
- 词典：Mac 上用合并词典合成「那得看你 / 那得花不少钱 / 还得等三天」，输出与原词典不同（条目生效）；短音节 F0 曲线不足以判调，以用户试听为准。
- 真机（18:27，pid 12967）：`合并词典 68037 + 59 条`、`ZipVoice 就绪 steps=3`（用户自选）、`音频规则升级到 v402 作废缓存=4`，正常起播。

## 影响

- 「越来越远 / 突然变小」只能缓解不能根治：模型输出里 20 dB 的下坠补回 8 成，仍留 2–4 dB；噪声参考音色（远山示例）的底噪在停顿里被压低，但浊音期间的噪声压不掉 → 正式播讲用干净克隆（借云端预设）或切「自动（云端优先）」。
- AudioPost 不改采样率、纯 Kotlin，每 100 s 音频约 0.1–0.2 s（自相关已降到 8 kHz）。
- 已知限制：周期性判定对气声/耳语音可能误判为噪声（阈值 0.5 偏保守，目前未复现）；`declick` 阈值 max(0.1, 3.5×邻域) 不会碰正常辅音。