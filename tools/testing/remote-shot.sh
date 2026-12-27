#!/bin/bash
# 用 Mac 上的 Chrome 无头渲染遥控页（取景 iframe = 手机视口）并量测触控尺寸：
#   tools/testing/remote-shot.sh pair|main <宽> <高> <输出前缀>     例：remote-shot.sh main 390 844 /tmp/ys-remote/main
# 先起接口桩：python3 tools/testing/remote-mock.py 18081 &   （端口可用 PORT=改）
# 输出 <前缀>.png（整窗 2×）、<前缀>-crop.png（手机视口）、量测摘要；任一触控目标 <44px 或文字溢出时退出码 2。
P=$1 W=$2 H=$3 O=$4
PORT=${PORT:-18081}
CHROME=${CHROME:-/Applications/Google Chrome.app/Contents/MacOS/Google Chrome}
PY=${PY:-python3}; $PY -c 'import PIL' 2>/dev/null || { echo '需要 python3 + Pillow（可用 PY=/path/to/python3 指定）' >&2; exit 1; }
URL="http://127.0.0.1:${PORT}/frame/${P}-${W}x${H}"
PROF=$(mktemp -d /tmp/ys-remote-profile-XXXX)   # 两次启动共用 profile 会静默失败，每次独立
M=/tmp/ys-remote-measure.json
rm -f "$M"
"$CHROME" --headless=new --hide-scrollbars --no-first-run --user-data-dir="$PROF" --force-device-scale-factor=2 \
  --window-size=$((W+40)),$((H+40)) --virtual-time-budget=9000 --screenshot="$O.png" "$URL" >/dev/null 2>&1
rm -rf "$PROF"
"$PY" - "$W" "$H" "$O" "$M" <<'PY'
import sys, json, os
from PIL import Image
W=int(sys.argv[1]); H=int(sys.argv[2]); O=sys.argv[3]; M=sys.argv[4]; s=2
im=Image.open(O+'.png')
x0=(im.size[0]-(12*2)*s-W*s)//2
im.crop((x0,12*s,x0+W*s,(12+H)*s)).save(O+'-crop.png')
if not os.path.exists(M): print('NO MEASURE（接口桩没收到量测：确认 remote-mock.py 在跑且 --virtual-time-budget 够用）'); sys.exit(1)
j=json.load(open(M))
small=[i for i in j['items'] if i[4]<44 or i[5]<44]; ov=[i for i in j['items'] if i[6]]
print('viewport %sx%s docH %s' % (j['vw'], j['vh'], j['docH']))
print('targets %d under44 %d overflow %d' % (len(j['items']), len(small), len(ov)))
for i in j['items']: print(('  SMALL ' if (i[4]<44 or i[5]<44) else '        ')+' '.join(str(x) for x in i[1:]))
sys.exit(2 if (small or ov) else 0)
PY
