#!/bin/bash
# POC-09 候选模型下载：Suxin-Light（HF）、Pocket TTS 中文拼音 int8（魔搭）
# 第九轮审计：set -euo pipefail + curl --fail（403/404 的 HTML 不能存成 .onnx，下次 -s 就跳过了）+ 变量全部加引号
set -euo pipefail
cd "$(dirname "$0")/.."
D=models/downloads/poc09
mkdir -p "$D/suxin-light" "$D/pocket-zh"
# Suxin-Light
for f in zh_en-suxin-light.int8-excldec.onnx zh_en-suxin-light.int8-excldec.onnx.json configuration.json infer.py README.md LICENSE \
         suxin_tts/__init__.py suxin_tts/cli.py suxin_tts/mixed_frontend.py suxin_tts/synthesizer.py examples/zh.wav; do
  mkdir -p "$D/suxin-light/$(dirname "$f")"
  [ -s "$D/suxin-light/$f" ] || curl -L --fail --retry 3 --max-time 600 "https://huggingface.co/TEQUILA123/suxin-light/resolve/main/$f" -o "$D/suxin-light/$f"
done
# Pocket TTS 中文拼音（魔搭）
MS=https://www.modelscope.cn/api/v1/models/dengcunqin/pocket-tts-zh-en-pinyin/repo?Revision=master
for f in step_onnx_int8/step_model.onnx step_onnx_int8/step_encoder.onnx step_onnx_int8/step_config.json tokens.txt chn_jpn_yue_eng_ko_spectok.bpe.model demo.py step_runtime.py Vivian.wav configuration.json README.md; do
  mkdir -p "$D/pocket-zh/$(dirname "$f")"
  [ -s "$D/pocket-zh/$f" ] || curl -L --fail --retry 3 --max-time 900 "$MS&FilePath=$f" -o "$D/pocket-zh/$f"
done
ls -la "$D/suxin-light" "$D/pocket-zh" "$D/pocket-zh/step_onnx_int8"
