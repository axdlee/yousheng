#!/usr/bin/env bash
# 把本地模型推送到手机应用的模型目录（外部私有目录，应用 ModelStore 会自动识别）。
# 用法: scripts/push-models.sh [serial]   PKG 默认 com.yousheng.live.debug
set -euo pipefail
cd "$(dirname "$0")/.."
ADB=${ADB:-adb}
SERIAL="${1:-}"
if [ -n "$SERIAL" ]; then export ANDROID_SERIAL="$SERIAL"; fi
PKG="${PKG:-com.yousheng.live.debug}"
SV="models/downloads/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17"
[ -d "$SV" ] || { echo "缺少 ${SV}，先运行 scripts/fetch-models.sh"; exit 1; }
DEST="/sdcard/Android/data/$PKG/files/models"
echo "目标: $DEST"
$ADB shell "mkdir -p $DEST"
$ADB push "$SV" "$DEST/"
# POC-08 候选：Paraformer 小模型 int8（82 MB）、X-ASR 480 ms 流式 int8（175 MB）；目录名与 ModelStore.PARAFORMER_DIR / XASR_DIR 一致
PF="models/downloads/sherpa-onnx-paraformer-zh-small-2024-03-09"
XA="models/downloads/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-int8-2026-06-05"
[ -d "$PF" ] && $ADB push "$PF" "$DEST/" || echo "缺少 $PF（可选，POC-08）"
[ -d "$XA" ] && $ADB push "$XA" "$DEST/" || echo "缺少 $XA（可选，POC-08）"
# ColorOS 的 FUSE 层以 App uid 访问下层目录时不带补充组，adb 推送产生的 drwxrws--- 目录对 App 不可见（exists=false），
# 必须放开 other 的读/执行位，否则 App 内 ModelStore 会报模型缺失。
# POC-09 轻量 TTS 候选（可选）
P9="models/downloads/poc09"
if [ -d "$P9/matcha-icefall-zh-baker" ] || [ -d "$P9/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia" ]; then
  $ADB shell "mkdir -p $DEST/poc09"
  for d in matcha-icefall-zh-baker sherpa-onnx-zipvoice-distill-int8-zh-en-emilia; do
    [ -d "$P9/$d" ] && $ADB push "$P9/$d" "$DEST/poc09/" || true
  done
  for v in vocos-22khz-univ.onnx vocos_24khz.onnx; do
    [ -f "$P9/$v" ] && $ADB push "$P9/$v" "$DEST/poc09/" || true
  done
else
  echo "缺少 $P9（可选，POC-09）"
fi
# 主力本地 TTS（ADR 0010）：固定目录名 zipvoice-distill-int8，App 的 ZipVoiceTtsEngine 直接读
if [ -d "models/zipvoice-distill-int8" ]; then
  $ADB push "models/zipvoice-distill-int8" "$DEST/"
else
  echo "缺少 models/zipvoice-distill-int8（主力 TTS，先跑 scripts/fetch-models.sh）"
fi
SX="models/suxin-light"
if [ -d "$SX" ]; then
  $ADB push "$SX" "$DEST/"
else
  echo "缺少 $SX（可选：本地兜底引擎 Suxin-Light）"
fi
# 参考音频降噪（ADR 0024，可选）：导入克隆参考且底噪偏高时用
DN="models/dpdfnet2-48k"
if [ -d "$DN" ]; then
  $ADB push "$DN" "$DEST/"
else
  echo "缺少 $DN（可选：参考音频降噪，先跑 scripts/fetch-models.sh）"
fi
$ADB shell "chmod -R a+rX $DEST"
$ADB shell "du -sh $DEST/*; ls -ld $DEST/*"
echo "完成。打开 App「更多 → 语音 / 浮窗」应显示本地模型状态（ZipVoice-Distill / Suxin-Light）；debug 包「更多 → 阶段 00 探针」设备页显示 Paraformer、X-ASR、POC-09 候选状态。"