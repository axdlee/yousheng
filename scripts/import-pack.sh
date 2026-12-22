#!/usr/bin/env bash
# 把素材包推送到手机并触发 App 自动导入（App 进入素材页后自动执行，结果看 logcat 的 YS/IMPORT）。
# 用法: scripts/import-pack.sh [serial] <json 文件> [debug|release]
#   例: scripts/import-pack.sh 192.168.1.23:38803 content/poetry/poetry-001.json
set -euo pipefail
cd "$(dirname "$0")/.."
ADB=${ADB:-adb}
SERIAL="${1:-}"; FILE="${2:-}"; VARIANT="${3:-debug}"
if [ -z "$FILE" ] || [ ! -f "$FILE" ]; then echo "用法: $0 [serial] <json 文件> [debug|release]" >&2; exit 2; fi
if [ -n "$SERIAL" ]; then export ANDROID_SERIAL="$SERIAL"; fi
if [ "$VARIANT" = "release" ]; then PKG=com.yousheng.live; else PKG=com.yousheng.live.debug; fi
# autoImport 只在 BuildConfig.DEBUG 读取（MainActivity），release 包会静默忽略
if [ "$VARIANT" = "release" ]; then echo "release 包不读 autoImport，请用 VARIANT=debug 推送素材包" >&2; exit 2; fi
DIR=/sdcard/Android/data/$PKG/files/imports
$ADB shell mkdir -p "$DIR"
$ADB push "$FILE" "$DIR/" >/dev/null
# ColorOS 下 adb push 生成的目录属 shell 用户且应用不可读，必须放开读权限（见 yousheng-device-testing 技能）
$ADB shell chmod -R a+rX /sdcard/Android/data/$PKG/files/imports
NAME=$(basename "$FILE")
echo "推入 ${DIR}/${NAME}，触发自动导入…"
$ADB logcat -c
$ADB shell am start -n $PKG/com.yousheng.live.MainActivity --es autoImport "imports/$NAME" >/dev/null
# 等待 YS/IMPORT 结果（最多 60 s）
for i in $(seq 1 60); do
  if $ADB logcat -d 2>/dev/null | grep -q "YS/IMPORT"; then break; fi
  sleep 1
done
$ADB logcat -d -v time 2>/dev/null | grep "YS/IMPORT" | sed 's/^[0-9-]* //' | cut -c1-220 || true
