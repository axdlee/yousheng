# ADR 0006 · TTS 内置：CosyVoice3 0.5B RL 经 CrispASR C 运行时 + JNI

- 状态：已定稿（运行时与模型）；音质与 RTF 待 Ace 3 真机复核
- 日期：2026-12-19
- 关联：ADR 0002（端侧模型选型）、ADR 0004（TTS 表现力优先与 VoiceBag 复用——本 ADR 取代其「VoiceBag 为主力」的结论）、需求文档 V1.2

## 背景

用户（2026-12-19）明确：不再依赖 VoiceBag，TTS 必须内置进 App、只选一种、不考虑低端手机；并给出另一 AI 的对比建议（Ming-3.0-TTS 0.5B vs Fun-CosyVoice3-0.5B-2512 RL，推荐后者）。此前 VoiceBag 方案的问题：AGPL 独立 App、HTTP 本地服务、模型与音色都由第三方 App 管理，用户觉得音质「太烂」且链路不可控。

## 调研事实（2026-12-19，源码核对）

| 运行时 | 许可证 | Android 构建 | 结论 |
|---|---|---|---|
| CrispStrobe/CrispASR | MIT | build-android.sh（NDK+CMake）、examples/crispasr.android.java JNI 示例；含 RL 权重适配、预烘焙音色库、convert-cosyvoice3-voices-to-gguf.py | **选用** |
| 0xShug0/audio.cpp | Apache-2.0 | 支持 CosyVoice3 + Ming3，Vulkan 仅桌面，无 Android 文档 | 备选（Ming3 路线） |
| Lourdle/cosyvoice.cpp | MIT | 仅 OpenCL，Adreno 无加速，无 RL 版 | 不选 |

- 模型：HF `cstr/cosyvoice3-0.5b-2512-GGUF`（Fun-CosyVoice3 权重 Apache-2.0）：llm-rl-q4_k 383.9 MB + flow-q8_0 360.8 MB + hift-f16 41.6 MB + voices 0.67 MB ≈ 787 MB；WAV 克隆才需要 s3tok-f16 484 MB + campplus 14 MB。预烘焙音色不加载 S3 tokenizer/CAMPPlus（省约 475 MiB）。
- 限制：三个运行时都不带 pynini/FST 文本正则化（数字、单位、英文读法须由 Kotlin TextNormalizer 前置）；CosyVoice3 后端**不支持 instruct**（CrispASR 的 set_instruct 只对 qwen3_tts/omnivoice 生效），情感只能靠正文标点、语气词与音色；预烘焙库只有 zero_shot 与 fleurs-zh 两个中文女声，更多中文音色需用转换脚本离线烘焙进 voices.gguf。
- Adreno 上 Vulkan/OpenCL 路线有 DeviceLost/FP16 噪声/RTF 5.11 的公开失败记录（Nian27/CosyVoice3-MNN），因此只用 CPU（ggml-cpu）。
- 唯一公开的 Android 实测（CosyVoice3-MNN，8 Elite 5 代）：热态 RTF 0.79–0.96、PSS 约 2.25 GB；CrispASR 自身无手机端数据，需 Ace 3 真机实测。

## 决策

1. **TTS 主力 = 内置 CosyVoice3 0.5B 2512 RL**：CrispASR 编为 `libcrispasr.so`（arm64-v8a，NDK 27，API 31，CPU，CRISPASR_AMR=OFF），自写 JNI 桥 `libys_tts.so`（native/ys-tts/ys_tts.c → `CosyNative`），由 `CosyVoiceTtsEngine` 实现 `TtsEngine`。构建入口 `scripts/build-native.sh`。
2. **引擎优先级**：auto = CosyVoice3 → Kokoro 兜底；cosyvoice = 只用内置；kokoro / voicebag 保留为显式选项（VoiceBag 代码保留但不再是主力）。CosyVoice3 加载失败或单条合成失败进入 5 分钟冷却（COSY_COOLDOWN_MS），auto 模式期间直接用 Kokoro，不影响当前播放。
3. **合成策略**：CRISPASR_COSYVOICE3_FLOW_STEPS=6（上游文档的感知甜点，−19% 墙钟）；按终止标点切块（≤120 字）逐块合成，块间 120 ms 静音；float32 → int16 时留 1 dB 余量；输出 24 kHz 单声道。后续接 `crispasr_session_synthesize_streaming` 做按句流水线播放以降低首包延迟。
4. **音色**：预烘焙 8 音色入库为内置音色（id 前缀 `cv3-`），中文先只有「小筑 · 沅君（zero_shot）」「小筑 · 清越（fleurs-zh）」；多音色方案用 `models/convert-cosyvoice3-voices-to-gguf.py` 把可商用中文女声/男声（AISHELL/zhvoice 等 CC 数据）离线烘焙进 voices.gguf，不在运行时加载克隆编码器。
5. **文本正则化前置**：TextNormalizer 在进入引擎前把数字/单位/英文缩写改写为汉字读法（运行时无正则化）。
6. **VoiceBag 降级**：ADR 0004 的「VoiceBag 为主力」作废；VoiceBagHttpTtsEngine 保留为可选适配器（用户显式选择才用）。

## 验证

- 2026-12-19 模拟器（YouSheng_Phone，arm64 API 36）：库加载成功，backend=cosyvoice3-tts，open 462 ms（mmap），加载后 PSS 377 MB；9 字 2720 ms 音频 wall 15.2 s（RTF 5.6，模拟器数值不代表手机），24 字 7120 ms 音频 wall 21.7 s（RTF 3.05），合成后 PSS 1.02–1.15 GB，thermal 0。证据：docs/testing/evidence/2026-12-19/cosy/。
- 待 Ace 3 真机：RTF（目标 <0.6 热态）、PSS、温度、音质盲听、4 小时稳定性。
