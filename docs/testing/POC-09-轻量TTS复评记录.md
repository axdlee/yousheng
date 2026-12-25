# POC-09 轻量本地 TTS 复评记录

> 背景：ADR 0009 已把 TTS 改为云端唯一（本地 CosyVoice3 在 Ace 3 上 RTF 3–7、+1 GB、75 s 触温控）。用户 2026-12-19 14:48 转发两份第三方调研（候选 Suxin-Light / Pocket TTS 中文拼音 / ZipVoice-Distill / Matcha / M5-TTS / CloneTTS NPU），要求「TTS 选型是重中之重，优先马上验证哪个合适」。本记录只写实测与核实的事实；最终定型等盲听 + 真机后出 ADR 0010。

## 1. Mac M4 实测（2026-12-19，4 线程，含分句与声码器）

评测脚本：`tools/tts-eval/eval.py`（sherpa-onnx 2.0.4：ZipVoice / Matcha）、`tools/tts-eval/candidates/eval_candidates.py`（Suxin-Light / Pocket 中文）、`tools/tts-eval/cer.py`（SenseVoice int8 回环字错率）。文本见 `tools/tts-eval/texts.py`（诗词解读 71 字 / 人生感悟 43 字 / 冷笑话 36 字 / 悬念故事 42 字）。样本在 `docs/testing/evidence/poc09/<engine>/`，盲听页 `docs/testing/poc09-盲听.html`（24 条）。

| 引擎 | 架构 / 音色 | 模型体积 | 加载 | RTF 范围 | 峰值 RSS | 回环 CER（诗词/感悟/笑话/故事） | 许可证 |
|---|---|---|---|---|---|---|---|
| Suxin-Light int8-excldec | Piper VITS 28.65M，Fun-CosyVoice3 蒸馏，SuxinVoc 解码；固定单音色，22.05 kHz | 67 MB | 0.93 s | **0.007–0.015** | 257 MB | 0 / 2.7 / 6.9 / 2.8 %（答→打、爬→趴、进→借） | MIT（权重+代码；英文 G2P 经 espeak-ng GPL-3，中文只用 pypinyin） |
| Matcha-icefall-zh-baker | Matcha-TTS + vocos 22k；固定女声 | 75 + 54 MB | 0.59 s | **0.018–0.024** | 323 MB | 3.3 / 0 / 0 / 0 % | Apache-2.0 |
| Pocket TTS 中文拼音版 int8 | FlowLM 6 层 + Mimi；零样本克隆（参考音频 ≤5 s），24 kHz | 195 + 39 MB | 0.43 s | **0.086–0.102** | 615 MB | 0 / 0 / 6.9 / 0 % | 代码 Apache-2.0，**模型 CC-BY-NC-4.0（商用需另谈）** |
| ZipVoice-Distill int8 | ZipVoice + vocos 24k；零样本克隆 | 109 + 26 MB | 0.7 s | 0.40–0.95 | ~650 MB | 雷军 0/0/0/0；新闻女声 0/0/0/0；新闻女声2 0/2.7/13.8/5.6 % | Apache-2.0 |
| M5-TTS「50M」 | — | **1.38 GB**（codec_decoder 457 + depth_frame 280 + text_embeddings 266 + codec_encoder 191 + backbone 122 MB） | 未测 | — | — | — | 未核 |

备注：
- 输出峰值 >0.891 已归一到 −1 dBFS（ZipVoice 原始峰值最高 1.73 会削波）。
- CER 含同音混淆（爬/趴、此/祖）可能是识别误差，需人耳复核；SenseVoice 模型 `models/downloads/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17`。
- 手机预估口径：M4 比 Ace 3（8 Gen 2）快约 2–4 倍 → Suxin ≈ 0.03–0.06、Matcha ≈ 0.05–0.1、Pocket 中文 ≈ 0.25–0.4、ZipVoice ≈ 1–2.5（Pixel 10 Pro 实测≈1.0、Termux ARM64 0.5–0.9 佐证）。
- 作者数据校准：Suxin 在 Cortex-A55 8 核 1.5 GHz 四线程 RTF 0.164；英文 Pocket-TTS-100M 在 Galaxy S23 Ultra（8 Gen 2）CPU 双线程 RTF 0.44–0.45、峰值 RSS 376 MiB、首包 130–147 ms（HF soniqo，英文固定音色、无克隆）。

## 2. 第三方项目核实（子代理只读调研，2026-12-19）

### CloneTTS（sipeter/CloneTTS）
- 闭源：仓库只有 README / CHANGELOG / docs（无 LICENSE），16 个 release 全是 APK（v0.9.2，225 MB）。只能作为 HTTP 服务被调用，不能二开。
- NPU 路线：致谢 Qualcomm AI Engine Direct SDK；按 SoC 架构下载预编译 context binary（.bin，四架构：8 Gen 2 / 8 Gen 3 / 8 Elite / 8 Elite Gen 5），超 bucket 上限回退 CPU → 即 QNN EP + 预编译 context，非 NNAPI（文档未明写，推断）。
- 内置 ZipVoice + Vocos 24 kHz（是否 Distill、sherpa-onnx 版本未说明）。
- HTTP API：默认端口 8080；`GET /api/tts?text=...&voice=<name>`，POST 支持 x-www-form-urlencoded / json；参数 speed 0.5–2.0、num_steps 默认 2（可 4/8）；另有 `/api/legado/default|all|?voice=|multirole`（阅读 App 兼容）；返回格式未写明。
- 性能工作台：设置 → 自定义试听与性能测速，显示 RTF / 后端 / 首包 / 总耗时 / 音频时长，强制不走缓存。
- 风险：「NPU 比 CPU 快约 2 倍」为开发者自述，无第三方同机功耗数据。

### HayaiTTS（HayaiApp/HayaiTTS）
- **GPL-3.0-or-later，代码不能复制进本项目**；可借鉴设计：EngineKey（voiceId + 桶 + nnapi + 线程 + maxNumSentences）LRU 缓存 2 个 OfflineTts、sid 调用前 clamp（JNI 越界会 SIGSEGV）、GenerationConfig 克隆调用、模型文件名候选解析。
- 栈：Kotlin 2.2 / Compose / Koin / Room / WorkManager；sherpa-onnx 以 vendored AAR 1.13.2 接入（四 ABI，含 libonnxruntime），无自写 JNI；provider 仅 cpu / nnapi，无 QNN。
- 模型清单（github.com/k2-fsa/sherpa-onnx/releases tts-models）：ZipVoice distill-int8 109 MB / fp32 478 MB / zipvoice-zh-en 635 MB；Pocket int8 98 / 168 MB（**英文**，kyutai 原版）；Kitten 27–157 MB；Supertonic-3 int8 129 MB（CC-BY-NC，**无中文**）。
- 后台：TextToSpeechService（系统 TTS），整段合成后 streamPcm，非真流式；无 MediaSession 前台播放。

### soniqo/Pocket-TTS-100M-ONNX-INT8
- 基于 kyutai/pocket-tts-without-voice-cloning，烘焙固定 alba 音色，**英文 only、不支持任意克隆**，对本项目无直接价值；其 S23 Ultra 数据可作 8 Gen 2 跑 Pocket 架构的预期校准。模型 CC-BY-4.0（署名 Alba MacKenna），导出代码 MIT。

## 3. 当前判断（待盲听与真机确认）
1. 速度/资源：Suxin-Light 与 Matcha 在 Mac 上比 ZipVoice 快 30–50 倍，内存 250–320 MB；若音质过关，Ace 3 上「本地实时 + 不抢直播资源」首次成为可能。Pocket 中文版居中（预估 0.25–0.4、600 MB），有克隆能力但 CC-BY-NC。ZipVoice CPU 仅勉强实时，NPU 路线只有闭源 CloneTTS 可验。
2. 定型流程：用户盲听（poc09-盲听评分表）→ 手机交回后把 1–2 个候选接进 `TtsEngine`（Suxin / Matcha / Pocket 均可走 sherpa-onnx AAR 或 onnxruntime，接入成本低）→ Ace 3 实测 RTF / 温度 / 直播并发 → ADR 0010。
3. 架构：云端 CosyVoice2 做高品质库存预生成（已接入）+ 本地轻量引擎做即时 / 救场 / 断网兜底的双引擎方案成立，本地引擎作为可选项回归，不改变「云端优先」。

## 4. 探针接入（2026-12-19 15:14，模拟器功能验证通过）
- 入口：更多 → 阶段 00 探针 → TTS 页。Kokoro 探针引擎已删除，替换为 `probe/tts/Poc09TtsEngine.kt`（sherpa-onnx AAR 2.0.4 `OfflineTts`）：模型芯片 Matcha-Baker（固定女声）/ ZipVoice distill int8（克隆，音色 = test_wavs/prompt.txt 三条参考），线程 1/2/4，ZipVoice 步数 2/4/8，日志含 RTF / PSS / 温控余量 / 各核频率，合成文件在 `cache/probe/tts/`。模型在 `models/downloads/poc09/`（338 MB），`scripts/fetch-models.sh` 下载并写 `models/SHA256SUMS.poc09`，`scripts/push-models.sh` 推到 `files/models/poc09/`。探针 soak 循环新增 `model` 参数（matcha / zipvoice）。
- **坑：sherpa-onnx ≥ 1.12.30 的 Kotlin 回调语义与 C API 相反**——`generateWithCallback` / `generateWithConfigAndCallback` 的 lambda `(FloatArray) -> Int` **返回 0 = 停止，返回 1 = 继续**（源码 offline-tts-matcha-impl.h：`should_continue = callback(...)`）。沿用旧写法 `{ if (cancel) 1 else 0 }` 会只合成第一句（46 字 → 1.71 s，回识别只剩「欢迎来到有声小筑」），Mac Python 不受影响。已改为 `{ _ -> if (cancelRequested) 0 else 1 }`。
- 模拟器（YouSheng_Phone，M4 宿主 ARM64，仅作功能验证，不作真机数据）：Matcha 4 线程加载 1.2–1.6 s、PSS 357 MB、46 字 → 8.71 s 音频 wall 0.48–0.68 s（rtf 0.064–0.078）；ZipVoice 4 步加载 2.3 s、PSS 462→682 MB、同文本 10.36 s 音频 wall 9.6 s（rtf 0.93）。同硬件下 Matcha 比 ZipVoice 快约 12 倍，与 Mac 比例一致。
- 模拟器回识别（SenseVoice）：Matcha 输出全文正确（「欢迎烙有声小筑…」1 字错）。

## 5. 用户盲听结果与设备数据（2026-12-19 15:20，用户反馈）
- 用户盲听排序：**ZipVoice distill（雷军音色最佳，「几乎像真人」）> Pocket TTS 中文（情感/真实感略差但可用）> Suxin-Light > Matcha-zh（最差）**。
- 用户在一加 Ace 3 自测 CloneTTS APK（ZipVoice + Vocos，NPU 路线）：**RTF ≈ 0.5–0.6，首字延迟 ≈ 1.6–2 s**，音质低于 Pocket、约等于 Matcha-zh。
- 推论：① Matcha-zh 淘汰；② 用户唯一满意的本地音质是 ZipVoice 级，但其在 Ace 3 上即使走 NPU 也只是「勉强实时」（20 s 语音要算 10–12 s），内存 ~650–700 MB；App 内可用路径只有 sherpa-onnx CPU（预估 RTF ≈ 1），只适合预合成、不适合即时出声，且与直播抢 CPU。③ Ming-3.0-TTS（0.5B，Q8 1.74 GB，内存 > 2 GB，比 CosyVoice3 更慢）不再评估（用户 15:23 同意「更大更占资源就算了」）。

### 5.1 云端 CosyVoice2 对照样本（2026-12-19 15:29）
- 盲听页已补 44 条云端样本（`docs/testing/evidence/poc09/cloud/`，22 MB）：预设 8 音色 + 用 ZipVoice 同一份雷军参考音频上传的克隆音色 `leijun` + 账号里已有的 quanjie / dong1；每段文本 11 行，排在本地候选之后。脚本 `tools/tts-eval/cloud_synth.py`（上传 + 合成，Key 读 `/tmp/sf.key`）。
- 硅基流动 API 事实：预设音色必须写成 `FunAudioLLM/CosyVoice2-0.5B:alex`（模型前缀 + 冒号 + 名字），裸 `alex` 返回 400 `20047 Invalid voice`——App 的 `CloudTtsEngine` 一直是正确写法；上传克隆走 `POST /v1/uploads/audio/voice`（multipart：model / customName / text / file），返回 `speech:<name>:<账号段>:<随机段>` 形式的 uri，`/v1/audio/voice/create` 不存在。响应 wav 24 kHz 单声道，头部长度字段是 0xFFFFFFFF，时长按文件字节数算。
- 云端实测（Mac 发请求，4 并发）：预设 8 音色 RTF 0.09–0.19（8–20 s 音频等 0.8–1.9 s）；雷军克隆 RTF 0.15–0.40（等 2.5–3.5 s）；quanjie / dong1 RTF 0.12–0.26。不占手机 CPU / 内存。
- 对照方法：盲听页里「ZipVoice-Distill · 雷军」与「云端 CosyVoice2 · 雷军」用的是同一段参考音频和同一句参考文本，可直接比较本地与云端的克隆相似度与自然度。

### 5.2 用户决定：押注 ZipVoice-Distill INT8（2026-12-19 15:41）
- 用户转发另一 AI 的分析并采纳其结论（m07788 / m07848）：用户盲听认可的就是 **INT8 蒸馏版**，应以 ZipVoice-Distill INT8 为主引擎、Pocket 中文 INT8 仅备用、Suxin / Matcha / Kokoro / CosyVoice3 停止投入；预合成场景 RTF 1.0 可接受（4 小时直播 30% 播讲、50% 新合成 = 36 分钟新语音，RTF 1.0 → 36 分钟推理）；优化优先级：参考特征预计算 / 参考文本编码缓存 / Session 复用 / INT8 ARM 算子 / 线程与核调度（P0），参考音频长度 / Vocos / QNN-NPU（P1），4 步降 2 步（P2，音质风险高）。给 DSH 的 11 条约束：①完整保留盲听所用权重/参考/声码器/参数作为音质基准；②优先 sherpa-onnx 原生 Android ARM64；③分析可复用中间结果并缓存；④Encoder/Decoder/Vocoder 分别 profile；⑤检查 ORT ARM INT8 算子（NEON/DotProd/I8MM）是否启用；⑥测 1/2/4 线程选综合资源最低配置；⑦研究 QNN/HTP（SM8550/SM8650），不允许静默回退仍宣称 NPU；⑧默认保持盲听通过的步数，不得擅自降步数或再量化；⑨库存管理/提前合成/缓存复用/动态温控/低负载补货；⑩不追求首音延迟；⑪Pocket 暂不投入。原则：音质优先、低资源、直播稳定，不允许退化成 Kokoro/Matcha 听感；雷军音色只作基准，正式直播用授权音色。
- 我方事实核查（源码 + 实测）：
  - 盲听基准 = sherpa-onnx-zipvoice-distill-int8-zh-en-emilia（encoder.int8 5.6 MB + decoder.int8 124.7 MB）+ vocos_24khz.onnx 54 MB，sherpa-onnx 2.0.4，num_steps=4，参考 leijun-1.wav（6.06 s，24 kHz）+ prompt.txt 文本；即用户认可的是 INT8 蒸馏版，与转发文一致。
  - sherpa-onnx Issue #3439（2026-03-29，open）：Pixel 10 Pro CPU-only distill int8 RTF≈1.0；维护者确认「预计算并缓存说话人嵌入可行，参考 PocketTTS 处理，欢迎贡献」→ 2.0.4 **尚未实现**；该项目开发者称移动 GPU 缺底层指令只能 CPU。
  - 源码 offline-tts-zipvoice-impl.h：prompt_tokens / prompt_features 在一次 Generate 内只算一次、各句复用；参考编码固定开销实测 ≈0.5–0.6 s/次（Ace 3 估约 1 s）。对「一条素材一次 Generate」的预合成价值小 → 参考特征缓存降为 P2；真正耗时在解码器 flow steps。
  - 参考音频截到 3 s 后对齐变差、语速异常（需人工裁剪对齐的短参考），ZipVoice README 建议单说话人 <3 s 但要保证文本严格对齐。
  - NPU/QNN：CloneTTS 为闭源 APK、按 SoC 预编译 context binary；sherpa-onnx 无 QNN EP；自研链路成本高且不可复现 → 本轮不投入，另案记录。
- **决定（ADR 0010）**：本地 ZipVoice-Distill INT8 主引擎 + 云端 CosyVoice2 兜底（本地失败 / 模型缺失 / 温控 ≥2 且云端已配置）+ 底乐垫场；`ttsEngine = auto | zipvoice | cloud`。
- 评分表第 9 行「ZipVoice 原版-FP32 · 雷军（非蒸馏，8 步）」已决定不测（用户 15:38 指示不再研究 FP32 / 原版），仅保留行作说明。

### 5.3 真机数据：一加 Ace 3（SM8550，2026-12-19 17:06–17:21，Android 16 / ColorOS 16.0.5）
- 环境起始 Thermal Status 1、电池 28 °C；测试后最热温区 54–46 °C、Thermal Status 仍为 1。探针 TTS 页（Poc09TtsEngine，模型同 App 引擎，参考音频 news-female 6 s，文本 46 字，num_steps=4，输出 10.5–10.8 s）：

| 线程 | 加载 | 合成 wall | RTF | 合成后 PSS | 采样 CPU 频率 (MHz) |
|---|---|---|---|---|---|
| 1 | 1639 ms | 30654 ms | 2.91 | 729 MB | 1459×3 / 2323×4 / 864 |
| 2 | 2415 ms | 22235 ms | 2.07 | 725 MB | 787×3 / 1920×4 / 864 |
| 4 | 2565 ms | 13712 ms | **1.27** | 726 MB | 556×3 / 1920×4 / 864 |
| 6 | 1680 ms | 14769 ms | 1.37 | 726 MB | 672/1459/1459 / 2457×4 / 864 |

- 结论：**4 线程最优（RTF 1.27）**，6 线程无增益（1.37），1 线程 2.9 不可用；内存固定 ~725 MB（加载后 480–510 MB）。与第三方数据对照：Pixel 10 Pro CPU-only ≈1.0、用户自测 CloneTTS（NPU）0.5–0.6——CPU 路径比 NPU 慢约 2 倍，与预期一致。
- App 内实测（引擎 auto，4 线程，与播放并发）：`登高·杜甫` 14.09 s 音频 / 24.1 s → rtf 1.71；`无题·李商隐` 12.66 s / 22.9 s → rtf 1.81；PSS 781 MB。并发播放 + 补货时 RTF 退到 1.7–1.8，意味着库存补货速度约为播放消耗的 55%，长时间直播需靠库存目标（30 分钟）与云端兜底。
- 云端兜底在真机已自动触发（机身温控采样 ≥2 时云端优先）：`引擎就绪 engine=cloud model=FunAudioLLM/CosyVoice2-0.5B`，rtf 0.10–0.15，Key 由 Debug 包的 adb 入口写入（`am start … --es cloudApiKey/--es llmApiKey`，见 MainActivity.applyDebugKeyIntent），未在 UI 手输（真机 Wetype 中文输入法会吃字母）。
- 真机试听链路：语音页「小雅」试听 → ZipVoice 就绪 1.75 s → cache/preview 3.84 s wav；PSS 742 MB。
- 待办：8 线程未测（6 线程已无增益，预期不升反降）；直播 App 并发与 4 小时温控表现待长跑（poc06 清单）。

## 6. 待办
- [x] 用户盲听打分（本地候选，2026-12-19 15:20）
- [x] 用户决定：ZipVoice-Distill INT8 主引擎（ADR 0010，2026-12-19 15:41）
- [ ] 接入 `ZipVoiceTtsEngine`（engine/tts）：模型目录 `models/zipvoice-distill-int8`、用户参考音色导入、失败/温控回退云端、模拟器验证
- [ ] 用户盲听云端 CosyVoice2 对照样本（重点「云端雷军 vs ZipVoice 雷军」），决定兜底顺序是否对调
- [ ] 手机交回：探针 TTS 页实测 ZipVoice 1/2/4 线程 RTF / 累计 CPU 时间 / PSS / 温度（指令 ⑥），记录到本文 §5.3；真机复核 App 内合成链路
- [ ] P2：参考特征预计算缓存（仅当真机数据显示参考编码占比显著时再做）
- [ ] 另案：QNN/HTP 可行性研究（不随本 POC）
