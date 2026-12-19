#!/usr/bin/env bash
# 构建 Debug APK、覆盖安装（保留数据）、推送模型、启动。
# 用法: scripts/build-install.sh [serial]   SKIP_MODELS=1 跳过模型推送
set -euo pipefail
cd "$(dirname "$0")/.."
ADB=${ADB:-adb}
SERIAL="${1:-}"
if [ -n "$SERIAL" ]; then export ANDROID_SERIAL="$SERIAL"; fi
PKG="com.yousheng.live.debug"
./gradlew assembleDebug
APK=$(ls -t app/build/outputs/apk/debug/*.apk | head -1)
echo "安装 $APK"
$ADB install -r "$APK"
if [ "${SKIP_MODELS:-0}" != "1" ]; then scripts/push-models.sh "$SERIAL"; fi
$ADB logcat -G 16M 2>/dev/null || true   # 默认 ring buffer 仅 256 KiB，证据易被冲掉
$ADB shell am start -n $PKG/com.yousheng.live.MainActivity
echo "已启动。日志: $ADB logcat | grep YS/"
