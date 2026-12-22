#!/usr/bin/env bash
# POC-01/02 辅助采样：adb 启动后台播讲后，每 5s 记录播放器状态/录音配置/焦点/温控，供开直播时对照。
# 用法: scripts/poc01-live.sh [serial] [seconds=180]   （期间由人打开抖音/视频号开直播）
set -uo pipefail
cd "$(dirname "$0")/.."
ADB=${ADB:-adb}
SERIAL="${1:-}"
if [ -n "$SERIAL" ]; then export ANDROID_SERIAL="$SERIAL"; fi
SECS="${2:-180}"
PKG="com.yousheng.live.debug"
SVC="$PKG/com.yousheng.live.probe.audio.ProbePlaybackService"
OUT="${3:-docs/testing/evidence/$(date +%Y-%m-%d)/poc01-live-$(date +%H%M%S).csv}"
mkdir -p "$(dirname "$OUT")"
$ADB logcat -c 2>/dev/null || true
echo "time,session_state,our_player_state,active_recordings,focus,headroom,battery_c" > "$OUT"
$ADB shell am start-foreground-service -n "$SVC" --es cmd set_repeat --ez repeat true >/dev/null 2>&1
$ADB shell am start-foreground-service -n "$SVC" --es cmd play_sample --ei index 0 >/dev/null 2>&1
# 启动失败（未装 debug 包 / 锁屏）不能静默采样出一份全空的 CSV
$ADB shell "dumpsys activity services $PKG" 2>/dev/null | grep -q ProbePlaybackService || { echo "后台播讲服务没起来（未装 debug 包 / 系统拒绝），先看 logcat" >&2; exit 1; }
echo "后台播讲已启动，采样 $SECS 秒 → $OUT；现在去开直播。"
end=$(( $(date +%s) + SECS ))
while [ "$(date +%s)" -lt "$end" ]; do
  audio=$($ADB shell dumpsys audio 2>/dev/null)
  sess=$(echo "$audio" | grep -A 8 "package=$PKG" | grep -m1 -o "state=PlaybackState {state=[0-9]*" | grep -o "[0-9]*$" || true)
  ply=$(echo "$audio" | awk "/players:/,0" | grep -A 3 "$PKG" | grep -m1 -oE "state:(started|paused|idle|stopped|undetermined|released)" | cut -d: -f2 || true)
  rec=$(echo "$audio" | grep -ciE "^\s*(uid|piid).*active|AudioRecordingConfiguration" || true)
  recsrc=$(echo "$audio" | grep -A 8 -i "recording configurations" | grep -oE "source:[A-Z_/]*|client.*package:[a-zA-Z0-9_.]*" | tr "\n" " " | tr -d "\r")
  focus=$(echo "$audio" | grep -m1 -oE "focus stack.*|focus owner.*" | tr -d "\r" || true)
  head=$($ADB shell dumpsys thermalservice | awk -F": " "/Thermal Headroom/{print \$2; exit}" | tr -d "\r")
  bat=$($ADB shell dumpsys battery | awk -F": " "/temperature/{print \$2; exit}" | tr -d "\r")
  echo "$(date +%H:%M:%S),${sess:-?},${ply:-?},\"${recsrc//,/;}\",\"${focus//,/;}\",$head,$bat" >> "$OUT"
  sleep 5
done
$ADB shell am start-foreground-service -n "$SVC" --es cmd stop >/dev/null 2>&1
# ColorOS 的 logcat 不支持带斜杠的 tag 前缀过滤，必须 grep
$ADB logcat -d -v threadtime 2>/dev/null | grep -F "YS/" > "${OUT%.csv}-logcat.txt" || true
echo "已停止播讲。证据：$OUT 与 ${OUT%.csv}-logcat.txt"