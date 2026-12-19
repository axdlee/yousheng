import re, sys
# 用法：adb logcat -d -v time | grep -F "YS/" | python3 scripts/yslog.py [起始时间 HH:MM:SS] [过滤正则（匹配「标签 正文」）]
# 输出：时间 标签 正文（去掉 I/YS/ 前缀与 pid）
start = sys.argv[1] if len(sys.argv) > 1 else ""
flt = re.compile(sys.argv[2]) if len(sys.argv) > 2 else None
for line in sys.stdin:
    m = re.match(r"^\d{2}-\d{2} (\d\d:\d\d:\d\d\.\d{3}) +[A-Z]/\S*?/?YS/(\S+) +\(\s*\d+\): (.*)$", line)
    if not m: continue
    t, tag, msg = m.groups()
    if t < start: continue
    if flt and not flt.search(tag + " " + msg): continue
    print(t, tag, msg[:240])
