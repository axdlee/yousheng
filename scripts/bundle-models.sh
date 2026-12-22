#!/usr/bin/env bash
# 把「必须」的本地模型放进 app/bundled-models/models/，release 构建会把这个目录当 assets 打进 APK（ADR 0016，用户 12-20：装上就能用，不再单独导入）。
# 用 APFS clonefile（cp -c）从 models/ 克隆，不占额外磁盘；SenseVoice 只是回退模型，不打包。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DST="$ROOT/app/bundled-models/models"
ZV="$ROOT/models/zipvoice-distill-int8"
SX="$ROOT/models/suxin-light"
PF="$ROOT/models/downloads/sherpa-onnx-paraformer-zh-small-2024-03-09"

clone() { # clone <源文件> <目标文件>
  cp -c "$1" "$2" 2>/dev/null || cp "$1" "$2"
}

[ -f "$ZV/decoder.int8.onnx" ] || { echo "缺 $ZV，先跑 scripts/fetch-models.sh" >&2; exit 1; }
[ -f "$SX/model.int8.onnx" ] || { echo "缺 $SX/model.int8.onnx，先运行 scripts/build-suxin-runtime-assets.py" >&2; exit 1; }
[ -f "$PF/model.int8.onnx" ] || { echo "缺 $PF，先跑 scripts/fetch-models.sh" >&2; exit 1; }

rm -rf "$DST"
mkdir -p "$DST/zipvoice-distill-int8" "$DST/suxin-light" "$DST/sherpa-onnx-paraformer-zh-small-2024-03-09/test_wavs"

# ZipVoice：整目录（含 espeak-ng-data 英文音素数据与 3 条示例参考音频 = 「模型自带示例」音色）
(cd "$ZV" && find . -type f | sort) | while read -r f; do
  mkdir -p "$DST/zipvoice-distill-int8/$(dirname "$f")"
  clone "$ZV/$f" "$DST/zipvoice-distill-int8/$f"
done

# Suxin-Light：轻量本地备用 TTS，只携带运行时必需文件
for f in model.int8.onnx tokens.txt lexicon.txt; do clone "$SX/$f" "$DST/suxin-light/$f"; done

# Paraformer：只要模型、token 与示例音频（README / config.yaml / 脚本不带）
for f in model.int8.onnx tokens.txt; do clone "$PF/$f" "$DST/sherpa-onnx-paraformer-zh-small-2024-03-09/$f"; done
find "$PF/test_wavs" -type f -name '*.wav' | sort | while read -r w; do clone "$w" "$DST/sherpa-onnx-paraformer-zh-small-2024-03-09/test_wavs/$(basename "$w")"; done

# 与 models/SHA256SUMS（下载阶段记录）核对模型权重，防止半截文件被打包
if [ -f "$ROOT/models/SHA256SUMS.zipvoice" ]; then
  (cd "$DST/zipvoice-distill-int8" && while read -r sum f; do
     [ -f "$f" ] && { echo "$sum  $f" | shasum -a 256 -c - >/dev/null || { echo "校验失败：$f" >&2; exit 1; }; }
   done < "$ROOT/models/SHA256SUMS.zipvoice")
  echo "ZipVoice 权重 sha256 与 models/SHA256SUMS.zipvoice 一致"
fi
# Suxin-Light 权重同样核对（第九轮审计：此前只校验 ZipVoice）
if [ -f "$ROOT/models/SHA256SUMS.suxin" ]; then
  (cd "$DST/suxin-light" && shasum -a 256 -c "$ROOT/models/SHA256SUMS.suxin") || { echo "Suxin-Light 权重 sha256 与 models/SHA256SUMS.suxin 不一致" >&2; exit 1; }
  echo "Suxin-Light 权重 sha256 与 models/SHA256SUMS.suxin 一致"
fi

echo "内置模型目录：$DST"
du -sh "$DST"/*
echo "文件数：$(find "$DST" -type f | wc -l | tr -d ' ')"
