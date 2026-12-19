#!/usr/bin/env bash
# 收集探针证据到 docs/testing/evidence/<时间>/：设备信息、YS logcat、完整 logcat、meminfo、thermal、audio、media_session、服务、最新导出的探针 JSON。
# 用法: scripts/collect-probe.sh [serial]
set -euo pipefail
cd "$(dirname "$0")/.."
ADB=${ADB:-adb}
SERIAL="${1:-}"
if [ -n "$SERIAL" ]; then export ANDROID_SERIAL="$SERIAL"; fi
PKG="${PKG:-com.yousheng.live.debug}"
OUT="docs/testing/evidence/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$OUT"
{ echo "model=$($ADB shell getprop ro.product.market.name)"; echo "oplus=$($ADB shell getprop ro.build.version.oplusrom)"; echo "android=$($ADB shell getprop ro.build.version.release)"; } > "$OUT/device.txt"
# ColorOS 的 logcat 不支持带斜杠的 tag 前缀过滤（"YS/:V" 无效），必须 grep
$ADB logcat -d -v threadtime 2>/dev/null | grep -F "YS/" > "$OUT/logcat-ys.txt" || true
$ADB logcat -d -v threadtime > "$OUT/logcat-all.txt" || true
$ADB shell dumpsys meminfo "$PKG" > "$OUT/meminfo.txt" || true
$ADB shell dumpsys thermalservice > "$OUT/thermal.txt" || true
$ADB shell dumpsys audio > "$OUT/audio.txt" || true
$ADB shell dumpsys media_session > "$OUT/media_session.txt" || true
$ADB shell dumpsys activity services "$PKG" > "$OUT/services.txt" || true
LATEST=$($ADB shell "ls -t /sdcard/Android/data/$PKG/files/reports/ 2>/dev/null | head -1" | tr -d "\r")
if [ -n "$LATEST" ]; then $ADB pull "/sdcard/Android/data/$PKG/files/reports/$LATEST" "$OUT/" || true; fi
$ADB shell "ls -lt /sdcard/Android/data/$PKG/files/reports/ 2>/dev/null | head -5" || true
echo "证据目录: $OUT"; ls -la "$OUT"
