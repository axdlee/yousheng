#!/usr/bin/env python3
"""按顺序往屏幕上的输入框打字（仅 ASCII），每填一个都重新 dump（输入框长高后坐标会变）。
用法：fill.py <serial> --from N text1 text2 ...  N 为起始输入框序号（0 起）"""
import re, subprocess, sys, time
S = sys.argv[1]; start = int(sys.argv[3]) if sys.argv[2] == "--from" else 0; texts = sys.argv[4:] if sys.argv[2] == "--from" else sys.argv[2:]
def adb(*a):
    return subprocess.run(["adb", "-s", S, *a], capture_output=True, text=True, errors="replace").stdout
for i, t in enumerate(texts):
    xml = adb("exec-out", "uiautomator", "dump", "/dev/tty")
    nodes = [n for n in re.findall(r"<node [^>]*>", xml) if 'class="android.widget.EditText"' in n]
    if start + i >= len(nodes): print("NO edittext", start + i); break
    n = nodes[start + i]
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    x = (int(b.group(1)) + int(b.group(3))) // 2; y = (int(b.group(2)) + int(b.group(4))) // 2
    adb("shell", "input", "tap", str(x), str(y)); time.sleep(0.5)
    adb("shell", "input", "text", t.replace(" ", "%s")); time.sleep(0.4)
    print("typed", t, "@", x, y)
