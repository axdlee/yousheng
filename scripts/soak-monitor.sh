#!/usr/bin/env bash
# POC-06 长跑采样：每 60s 记录一次播放状态/PSS/温控/电池温度/电量/播讲进度到 CSV，直到到达时长（分钟）或 Ctrl-C。
# 注意：ColorOS 的 dumpsys thermalservice 没有 Thermal Headroom 字段，温控余量以 App 日志（getThermalHeadroom）为准。
# 用法: scripts/soak-monitor.sh [serial] [minutes=240] [out=docs/testing/evidence/<date>/soak.csv]
set -euo pipefail
cd "$(dirname "$0")/.."
ADB=${ADB:-adb}
SERIAL="${1:-}"
if [ -n "$SERIAL" ]; then export ANDROID_SERIAL="$SERIAL"; fi
MINUTES="${2:-240}"
OUT="${3:-docs/testing/evidence/$(date +%Y-%m-%d)/soak.csv}"
PKG="com.yousheng.live.debug"
mkdir -p "$(dirname "$OUT")"
[ -f "$OUT" ] || echo "time,pid,pss_kb,playing,headroom,battery_temp_c,thermal_status,batt_pct,speech_pos" > "$OUT"
end=$(( $(date +%s) + MINUTES * 60 ))
echo "采样 $MINUTES 分钟 → $OUT"
while [ "$(date +%s)" -lt "$end" ]; do
  pid=$(adb_pid=$($ADB shell pidof -s $PKG 2>/dev/null | tr -d "\r") ; echo "${adb_pid:-dead}")
  pss=""; [ "$pid" != "dead" ] && pss=$($ADB shell dumpsys meminfo $PKG | awk '/^ *TOTAL PSS:/{print $3}' | tr -d "\r")
  status=$($ADB shell dumpsys thermalservice | awk '/Thermal Status/{print $NF; exit}' | tr -d "\r")
  btemp=$($ADB shell dumpsys battery | awk -F': ' '/temperature/{print $2; exit}' | tr -d "\r")
  playing=$($ADB shell dumpsys media_session | grep -A 20 "$PKG" | grep -c "state=PLAYING" || true)
  focus=$($ADB shell dumpsys window | awk -F'[ =}]' '/mCurrentFocus/{print $NF}' | tr -d "\r")
  pct=$($ADB shell dumpsys battery | awk -F': ' '/level/{print $2; exit}' | tr -d "\r")
  # 播讲会话位置：循环播放时应持续推进；长期不变即说明被冻结或停摆
  pos=$($ADB shell dumpsys media_session 2>/dev/null | grep -A 12 "package=$PKG" | grep -oE "position=[0-9]+" | head -1 | cut -d= -f2 | tr -d "\r")
  echo "$(date +%H:%M:%S),$pid,$pss,$playing,$btemp,$status,$pct,${pos:-}" >> "$OUT"
  sleep 60
done
echo "完成：$OUT"