#!/usr/bin/env bash
# 读取连接设备的型号/系统/SoC/OPLUS 版本、温控与内存状态。
# 用法: scripts/device-info.sh [serial]   PKG 默认 com.yousheng.live.debug
set -euo pipefail
ADB=${ADB:-adb}
SERIAL="${1:-}"
if [ -n "$SERIAL" ]; then export ANDROID_SERIAL="$SERIAL"; fi
pkg="${PKG:-com.yousheng.live.debug}"
echo "型号:      $($ADB shell getprop ro.product.market.name | tr -d "\r")"
echo "codename:  $($ADB shell getprop ro.product.model | tr -d "\r")"
echo "Android:   $($ADB shell getprop ro.build.version.release | tr -d "\r") (API $($ADB shell getprop ro.build.version.sdk | tr -d "\r"))"
echo "SoC:       $($ADB shell getprop ro.soc.manufacturer | tr -d "\r") $($ADB shell getprop ro.soc.model | tr -d "\r")"
echo "OPLUS:     $($ADB shell getprop ro.build.version.oplusrom | tr -d "\r")"
echo "display:   $($ADB shell getprop ro.build.display.id | tr -d "\r")"
echo "ABI:       $($ADB shell getprop ro.product.cpu.abi | tr -d "\r")"
echo "--- meminfo ($pkg)"
$ADB shell dumpsys meminfo "$pkg" 2>/dev/null | grep -E "TOTAL PSS|TOTAL RSS|Graphics|Native Heap|Dalvik Heap" || true
echo "--- thermal"
$ADB shell dumpsys thermalservice 2>/dev/null | head -40 || true
echo "--- battery"
$ADB shell dumpsys battery | grep -E "temperature|level|status" || true
