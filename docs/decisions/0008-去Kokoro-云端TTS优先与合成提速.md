# ADR 0008 · 去 Kokoro、云端 TTS 优先与合成提速

- 状态：已定稿（代码完成、单测通过、模拟器云端链路验证；真机云端链路待复核）
- 日期：2026-12-19
- 关联：ADR 0006（内置 CosyVoice3）、ADR 0005（ASR 轻量优先）、docs/testing/云端TTS-接入与去Kokoro记录.md、用户指令 2026-12-19 13:08

## 背景

用户 2026-12-19 指令：Kokoro 效果太差且音色包占空间，去掉；允许使用者自己填云端 TTS 配置（硅基流动，有赠金；模型 FunAudioLLM/CosyVoice2-0.5B 与 fnlp/MOSS-TTSD-v0.5），可在应用内引导注册（邀请链接）；CosyVoice3「起手慢、合成慢」，要缓存/预合成/更好版本/多线程等提速手段；ASR 不再对比，现有 SenseVoice 够用即可；内置 ASR 可作备用、默认不加载；TTS 默认必须可用（内置或云端），否则核心能力不存在。用户强调「合成快点」优先于机器热表现。

## 实测与调研事实

1. **内置 CosyVoice3 在一加 Ace 3 上不是「冷态快、热态慢」**：拔电静置 20 分钟后（Thermal Status 0、电池 32.7°C）首段仍 RTF≈3–7，每段 5–8 s 音频需 20–24 s；持续负载 75 s 即 Status 2、数分钟内 Status 3（cpuss 80–95°C），降频后 RTF 7–14。它是单条素材就要算十几秒的量级，无法靠「冷态」解决。
2. **可用开关已到头**：CrispASR 的 `CRISPASR_COSYVOICE3_FLOW_STEPS` 默认 10，研究建议 6（已是我们默认）；Vulkan 在 Adreno 上不可用（活动记录 token 塌成静音、DeviceLost）；HF 只有 flow f16/q8_0；sherpa-onnx 无 CosyVoice；cosyvoice.cpp（OpenCL）无显著加速；唯一更快的是 Nian27/CosyVoice3-MNN（MNN + Adreno OpenCL，蒸馏 2 步热态 RTF 0.8–1.0，PSS 2.25 GB，仅 SM8850 验证，JNI 要重写 1–2 周），成本最高、收益仍不如云端。
3. **云端 TTS 接近实时**：硅基流动 `POST /v1/audio/speech`（OpenAI 兼容）CosyVoice2-0.5B 单请求 RTF≈0.1，8 个预设音色全部可用，克隆音色用 `voice/list` 返回的 `speech:...` uri 即可发声；MOSS-TTSD 的音色名未核实（全部 400 20047）。计费 ¥0.05/千字符，RPM 1000 / TPM 50000，429 为 "TPM limit reached"。智谱 TTS 模型名是 `glm-tts`（不是 cogtts），用户给的 GLM Key 对 TTS 返回 429 code 1113。
4. **多段串行请求会把云端优势吃掉**：一条素材按句切成 3–6 段、每段一次 HTTPS 往返，模拟器实测 rtf 0.26–0.39；并行（并发 3）后 0.14–0.16（16–19 s 音频 2.2–2.9 s 出稿）。
5. **ASR**：无同批三方对比，公开结论 Paraformer-zh ≥ SenseVoice-S ≈ X-ASR（差距 < 1 CER）；用户已试用 SenseVoice 满意。按需加载一次约 0.3–0.5 s、用完释放，常驻只会多占 ~230 MB 内存。

## 决策

1. **删除 Kokoro**：`KokoroTtsAdapter` 删除，种子不再导入 Kokoro 音色，启动时清理 `voice_profiles` 里的 kokoro 行，`Settings.voiceId` 为 kokoro id 时视为未选；本地与手机上的 Kokoro 模型删除，`fetch-models.sh` / `push-models.sh` 去掉 Kokoro。阶段 00 探针里的 Kokoro 页保留作历史（模型不在即显示缺失）。
2. **新增云端 TTS 引擎 `CloudTtsEngine`**（OpenAI 兼容 `/audio/speech` + `/audio/voice/list`，wav 校验后落盘；多段并行时每次调用独立连接，`cancel()` 按代次断开全部在途连接）。配置 `CloudTtsConfig(baseUrl, apiKey, model, voice, speed)`，Key 经 Keystore 加密存 DataStore，只存在于内存；服务商预设硅基流动（`https://api.siliconflow.cn/v1`），模型 CosyVoice2-0.5B / MOSS-TTSD，音色 = 预设 8 个 + 使用者克隆音色；设置页提供注册引导链接与「试听 / 拉取克隆音色」。
3. **引擎选择（auto）改为云端优先**：已配置云端 → 云端；未配置 → 内置 CosyVoice3；内置缺模型 / 加载失败 / 合成故障冷却（5 分钟）/ 机身过热（Status ≥ 3）→ 云端；云端合成失败 → 60 秒冷却并回退内置；两者都不可用则本条不合成并记日志。`cosyvoice` = 仅内置，`cloud` = 仅云端，`voicebag` 保留可选。
4. **云端多段并行合成**：`synthesizeWith` 对 `CloudTtsEngine` 的分段并发请求（`CLOUD_SYNTH_CONCURRENCY = 3`）再按序拼接；内置引擎保持顺序合成以维持「按段流水线起播」。流式（stream=true）暂不启用：整条拼接需要完整 wav，并行后 2–3 s 已出整条。
5. **提速手段的层级**（写进播放策略，不改需求）：库存预合成（30 分钟库存，温控 ≥ MODERATE 暂停）+ 按条缓存 + 按段流水线起播（内置）+ 云端并行（已配置时）+ 热态温控退让到云端。内置 CosyVoice3 仍保留为无网/未配置云端时的唯一离线来源。
6. **ASR 口径**：保留 SenseVoice（不换模型、不再对比）；`keepAsrLoaded` 默认 false、悬浮窗不再预加载，首次按住说话时加载、用完释放。首页文字指令栏直接接受系统输入法的语音转文字，作为最省资源的指令入口；内置 ASR 服务于悬浮窗按住说话（无键盘场景）与热词/指令词表。

## 后果

- 配置了云端 TTS 后，一条 15–20 s 的播讲稿 2–3 s 出稿，直播中「等待合成」基本消失；内置 CosyVoice3 退居离线兜底，其 RTF/温控问题不再是主路径瓶颈。
- 依赖网络与第三方计费（¥0.05/千字符，约等于每小时播讲几毛钱）；TPM 50000 对并发 3 足够。Key 只存在使用者设备，不进备份、不进仓库。
- 删除 Kokoro 后离线质量取决于 CosyVoice3；无网且机身热时直播会出现等待，这是已知限制，记录在测试记录中。
- 不做：MNN 运行时移植（成本 1–2 周且仅一款 SoC 验证）、流式首包（需求被并行整条覆盖）。

## 验证

- 单测：`./gradlew testDebugUnitTest` 通过（含 SoundScriptRenderer 对无能力引擎的渲染）。
- 模拟器（emulator-5554，云端 Key 仅存模拟器 DataStore）：引擎就绪 engine=cloud loadMs≈0.1–0.6 s；鹿柴 15.8 s / 6.2 s（串行）、如梦令 19.2 s / 2.9 s、小池 16.3 s / 2.6 s、登鹳雀楼 17.5 s / 2.4 s、夜宿山寺 14.7 s / 2.2 s（并行，rtf 0.14–0.16）；克隆音色 quanjie 发声正常；修复两处流式 WAV 长度解析崩溃。
- 待真机复核：云端链路在一加 Ace 3 上的实际出稿时延与弱网表现（docs/testing/真机验证清单.md）。
