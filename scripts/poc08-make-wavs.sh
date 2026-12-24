#!/usr/bin/env bash
# POC-08 样本集：用 macOS 中文语音把 app/src/test/resources/poc08/command-set.json 合成为 16 kHz 单声道 wav，
# 输出到 models/downloads/poc08/<id>.wav + commands.json（探针 ASR 页「三模型对比」读取该目录）。
# 说明：这是机器口播的预演集；真人口令 100–200 条仍需主播实录后替换（PRD 口径）。
# 用法：scripts/poc08-make-wavs.sh [voice]   （默认 Tingting，不存在则取第一个 zh_CN 语音）
# 注意：macOS 自带 bash 3.2 会把紧跟变量名的高位字节并入变量名，所有变量必须写成 ${VAR}。
set -euo pipefail
cd "$(dirname "$0")/.."
VOICE="${1:-Tingting}"
if ! say -v "${VOICE}" "测试" >/dev/null 2>&1; then
  VOICE="$(say -v '?' | grep zh_CN | head -1 | awk '{print $1}')"
  echo "未找到默认语音，改用 ${VOICE}"
fi
OUT=models/downloads/poc08
# 指令集语料随仓库入库（CommandSetBenchmarkTest 读同一份），不在被 .gitignore 忽略的 docs/testing 下
SET=app/src/test/resources/poc08/command-set.json
mkdir -p "${OUT}" tmp/poc08
rm -f "${OUT}"/*.wav
N="$(jq '.items | length' "${SET}")"
echo "合成 ${N} 条（语音 ${VOICE}）到 ${OUT}"
jq -c '.items[]' "${SET}" | while read -r item; do
  id="$(echo "${item}" | jq -r .id)"
  text="$(echo "${item}" | jq -r .text)"
  say -v "${VOICE}" -o "tmp/poc08/${id}.aiff" "${text}"
  ffmpeg -loglevel error -y -i "tmp/poc08/${id}.aiff" -ac 1 -ar 16000 -sample_fmt s16 "${OUT}/${id}.wav"
done
jq '[.items[] | {id, text, expected}]' "${SET}" > "${OUT}/commands.json"
ls "${OUT}"/*.wav | wc -l
echo "完成。推送：adb push ${OUT} /sdcard/Android/data/com.yousheng.live.debug/files/models/poc08/ 然后 chmod -R a+rX"
