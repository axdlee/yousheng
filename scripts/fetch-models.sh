#!/usr/bin/env bash
# 下载阶段 00 所需模型与运行库（版本锁定，sha256 记录到 models/SHA256SUMS）。
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p models/downloads
cd models/downloads
fetch() { [ -f "$2" ] || curl -L --fail --retry 3 -o "$2" "$1"; }
# int8 量化版：fp32 在 Ace 3 上 2 线程 RTF≈1.17（慢于实时），需要对比量化版的 RTF 与音质
fetch https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2 sense-voice-int8.tar.bz2
# POC-08 另外两个候选（ADR 0005）：X-ASR Zipformer 流式 int8（480 ms，Transducer 支持热词）与 Paraformer 小模型（包内含 model.int8.onnx）
fetch https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-int8-2026-06-05.tar.bz2 x-asr-480ms-int8.tar.bz2
fetch https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2 paraformer-zh-small.tar.bz2
[ -d sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17 ] || tar xjf sense-voice-int8.tar.bz2
[ -d sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-int8-2026-06-05 ] || tar xjf x-asr-480ms-int8.tar.bz2
[ -d sherpa-onnx-paraformer-zh-small-2024-03-09 ] || tar xjf paraformer-zh-small.tar.bz2
# 与上次记录比对而不是覆写：换过文件必须人工确认后再更新记录（第九轮审计；ModelDownloadCatalog 硬编码同一组值）
if [ -f ../SHA256SUMS ]; then
  shasum -a 256 -c ../SHA256SUMS || { echo "sha256 与 models/SHA256SUMS 不一致：确认来源无误后删除该文件重新生成" >&2; exit 1; }
else
  shasum -a 256 *.tar.bz2 > ../SHA256SUMS
fi
[ -f ../../app/libs/sherpa-onnx-2.0.4.aar ] || echo "注意: 缺 app/libs/sherpa-onnx-2.0.4.aar，请从 sherpa-onnx v2.0.4 release 下载"
cat ../SHA256SUMS

# ---- POC-09 轻量本地 TTS 候选（ADR 0010 候选）：Matcha-Baker 中文固定女声 + ZipVoice distill int8 零样本克隆 ----
# 两者都需另下声码器：Matcha 22 kHz 用 vocos-22khz-univ，ZipVoice 24 kHz 用 vocos_24khz
P9=../downloads/poc09
mkdir -p "$P9"
TTS_BASE=https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models
VOC_BASE=https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models
[ -d "$P9/matcha-icefall-zh-baker" ] || { curl -sL -o "$P9/matcha-icefall-zh-baker.tar.bz2" "$TTS_BASE/matcha-icefall-zh-baker.tar.bz2" && tar xjf "$P9/matcha-icefall-zh-baker.tar.bz2" -C "$P9"; }
[ -d "$P9/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia" ] || { curl -sL -o "$P9/zipvoice-distill-int8.tar.bz2" "$TTS_BASE/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia.tar.bz2" && tar xjf "$P9/zipvoice-distill-int8.tar.bz2" -C "$P9"; }
[ -f "$P9/vocos-22khz-univ.onnx" ] || curl -sL -o "$P9/vocos-22khz-univ.onnx" "$VOC_BASE/vocos-22khz-univ.onnx"
[ -f "$P9/vocos_24khz.onnx" ] || curl -sL -o "$P9/vocos_24khz.onnx" "$VOC_BASE/vocos_24khz.onnx"
(cd "$P9" && shasum -a 256 vocos-22khz-univ.onnx vocos_24khz.onnx matcha-icefall-zh-baker/*.onnx sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/*.onnx > ../../SHA256SUMS.poc09 && cat ../../SHA256SUMS.poc09)

# ---- 主力本地 TTS：ZipVoice-Distill INT8（ADR 0010）----
# App 的 ZipVoiceTtsEngine 读固定目录 models/zipvoice-distill-int8：模型包本体 + 24k Vocos 声码器放在同一目录
ZV=../zipvoice-distill-int8
if [ ! -f "$ZV/vocos_24khz.onnx" ] || [ ! -f "$ZV/decoder.int8.onnx" ]; then
  rm -rf "$ZV" && mkdir -p "$ZV"
  cp -R "$P9/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/." "$ZV/"
  cp "$P9/vocos_24khz.onnx" "$ZV/"
  (cd "$ZV" && shasum -a 256 *.onnx lexicon.txt tokens.txt > ../../SHA256SUMS.zipvoice && cat ../../SHA256SUMS.zipvoice)
fi
du -sh "$ZV"

# ---- 参考音频降噪（ADR 0024）：DPDFNet2 48 kHz，导入克隆参考且停顿底噪偏高时跑一次（10.6 MB，Apache-2.0，sherpa-onnx 官方发布）----
DN=../dpdfnet2-48k
mkdir -p "$DN"
fetch https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/dpdfnet2_48khz_hr.onnx "$DN/dpdfnet2_48khz_hr.onnx"
if [ -f ../SHA256SUMS.dpdfnet ]; then
  (cd "$DN" && shasum -a 256 -c ../SHA256SUMS.dpdfnet) || { echo "sha256 与 models/SHA256SUMS.dpdfnet 不一致：确认来源无误后删除该文件重新生成" >&2; exit 1; }
else
  (cd "$DN" && shasum -a 256 dpdfnet2_48khz_hr.onnx > ../SHA256SUMS.dpdfnet && cat ../SHA256SUMS.dpdfnet)
fi
du -sh "$DN"
