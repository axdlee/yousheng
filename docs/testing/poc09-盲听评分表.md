# POC-09 轻量 TTS 盲听评分表

试听页：`docs/testing/poc09-盲听.html`（双击用浏览器打开）。每条 1–5 分：**自然度**（像不像真人）、**感情**（有没有情绪、是不是在「念」）、**准确**（断句/多音字/漏字）。写一句总感受。

| 引擎 / 音色 | 诗词解读 | 人生感悟 | 冷笑话 | 悬念故事 | 一句感受 |
|---|---|---|---|---|---|
| ZipVoice-Distill · 雷军(男，克隆) **INT8，4 步** | | | | | |
| ZipVoice-Distill-FP32 · 雷军(男，4 步) | | | | | 与上一行只差精度：听得出差别吗？ |
| ZipVoice 原版-FP32 · 雷军(男，非蒸馏，8 步) | | | | | 理论上音质上限最高、最慢 |
| ZipVoice-Distill · 新闻女声(克隆) **INT8，4 步** | | | | | |
| ZipVoice-Distill-FP32 · 新闻女声(4 步) | | | | | |
| ZipVoice-Distill · 新闻女声2(克隆) | | | | | |
| Matcha-zh · baker(固定女声) | | | | | |
| Suxin-Light · 默认(固定，28.65M) | | | | | |
| Pocket TTS 中文拼音 · Vivian(克隆，100M) | | | | | |
| **云端 CosyVoice2 · 雷军(同一参考音频克隆)** | | | | | |
| 云端 CosyVoice2 · alex 沉稳男(预设) | | | | | |
| 云端 CosyVoice2 · charles 磁性男(预设) | | | | | |
| 云端 CosyVoice2 · benjamin 低沉男(预设) | | | | | |
| 云端 CosyVoice2 · david 欢快男(预设) | | | | | |
| 云端 CosyVoice2 · anna 沉稳女(预设) | | | | | |
| 云端 CosyVoice2 · claire 温柔女(预设) | | | | | |
| 云端 CosyVoice2 · bella 激情女(预设) | | | | | |
| 云端 CosyVoice2 · diana 欢快女(预设) | | | | | |
| 云端 CosyVoice2 · quanjie(你账号里的自定义克隆) | | | | | |
| 云端 CosyVoice2 · dong1(你账号里的自定义克隆) | | | | | |
| （手机自测）CloneTTS APK · ZipVoice NPU 模式 | | | | | |
| （手机自测）MOSS-TTS-Nano APK | | | | | |

## Mac M4 实测（2026-12-19，4 线程，含分句与声码器；RTF 越低越快，1.0 = 实时）

| 引擎 | 模型体积 | 加载 | RTF 范围 | 峰值 RSS | 回环 CER（SenseVoice） | 许可证 |
|---|---|---|---|---|---|---|
| ZipVoice-Distill INT8（+vocos 24k，sherpa-onnx） | 109 MB + 26 MB | 0.7 s | 0.40–0.95 | ~650 MB | 雷军 0/0/0/0；新闻女声 0/0/0/0；新闻女声2 0/2.7/13.8/5.6 % | Apache-2.0（模型） |
| Matcha-icefall-zh-baker（+vocos 22k，sherpa-onnx） | 75 MB + 54 MB | 0.59 s | **0.018–0.024** | 323 MB | 3.3/0/0/0 % | Apache-2.0 |
| Suxin-Light int8-excldec（Piper VITS，自带前端） | 67 MB | 0.93 s | **0.007–0.015** | 257 MB | 0/2.7/6.9/2.8 % | MIT（权重+代码；英文 G2P 经 espeak-ng GPL-3，中文只用 pypinyin） |
| Pocket TTS 中文拼音 int8（FlowLM + Mimi，魔搭） | 195 MB + 39 MB | 0.43 s | **0.086–0.102** | 615 MB | 0/0/6.9/0 % | 代码 Apache-2.0，**模型 CC-BY-NC-4.0（非商用）** |

## 云端 CosyVoice2 实测（2026-12-19，硅基流动 FunAudioLLM/CosyVoice2-0.5B，Mac 发请求，4 并发）

| 音色 | 类型 | RTF 范围（含网络） | 一段 8–20 s 音频的等待 | 备注 |
|---|---|---|---|---|
| alex / benjamin / charles / david / anna / bella / claire / diana | 系统预设 | 0.09–0.19 | 0.8–1.9 s | voice 写法必须带模型前缀 `FunAudioLLM/CosyVoice2-0.5B:alex` |
| leijun | 上传克隆（同 ZipVoice 的雷军参考音频 + 原文） | 0.15–0.40 | 2.5–3.5 s | 克隆音色比预设慢，但仍是秒级 |
| quanjie / dong1 | 你账号里已有的克隆音色 | 0.12–0.26 | 0.9–5.1 s | App 里已能选到 |

云端不占手机 CPU/内存，弱网或 429 时 App 进入 45 s 冷并用底乐垫场（见 ADR 0008/0009）。

CER 口径：用 SenseVoice int8 识别合成音与原文比对的字错率（含同音混淆，如「爬/趴」可能是识别误差，需人耳复核）。顺序为 诗词/感悟/笑话/故事。

推断：M4 比 Ace 3（8 Gen 2）快约 2–4 倍 → 手机预估 RTF：Suxin ≈ 0.03–0.06、Matcha ≈ 0.05–0.1、Pocket ≈ 0.25–0.4、ZipVoice ≈ 1–2.5（Pixel 10 Pro 实测约 1.0 佐证）。

M5-TTS「50M」未测：ONNX 仓库实际 1.38 GB（codec_decoder 457 MB + depth_frame 280 MB + text_embeddings 266 MB + codec_encoder 191 MB + backbone 122 MB），不是轻量方案。
