# 有声小筑（YouSheng）

家庭自用的 Android「AI 主播」：离线 TTS 播讲 + 背景音乐闪避 + 本地语音指令，支持在直播时作为同机声源。

- 需求文档：`docs/有声小筑.产品需求与技术实施方案 V1.1.docx`
- 协作约定与工程说明：[AGENTS.md](AGENTS.md)
- 决策记录：`docs/decisions/`　测试记录：`docs/testing/`

## 快速开始
```bash
scripts/fetch-models.sh && scripts/build-install.sh   # 首次
SKIP_MODELS=1 scripts/build-install.sh               # 日常
```
要求：Android Studio（JBR 21）、adb、一加 Ace 3 / Ace 3 Pro（已开启 USB 调试）。
