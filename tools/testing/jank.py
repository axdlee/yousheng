#!/usr/bin/env python3
"""滚动掉帧基线：重置 gfxinfo → 连续 Fling → 读回 janky 比例与分位数。

用法：python3 tools/testing/jank.py <serial> [--pkg com.yousheng.live.debug] [--swipes 6] [--pause 0.8] [--label 素材页]
前提：App 已停在要测的页面、列表够长（Fling 期间一直有内容可滚）。坐标按 1080×2400 竖屏。
模拟器的数字只用于页面之间横向比较，不代表真机（真机用 android-profiler / Perfetto）。
"""
import argparse, re, subprocess, time

def adb(serial, *args):
    return subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, errors="replace").stdout

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("serial"); ap.add_argument("--pkg", default="com.yousheng.live.debug"); ap.add_argument("--swipes", type=int, default=6); ap.add_argument("--pause", type=float, default=0.8); ap.add_argument("--label", default="")
    a = ap.parse_args()
    adb(a.serial, "shell", "dumpsys", "gfxinfo", a.pkg, "reset")
    for i in range(a.swipes):
        # 先向上滚 5 次、再向下滚 1 次回到顶部附近，避免把列表滚空
        if i == a.swipes - 1: adb(a.serial, "shell", "input", "swipe", "540", "600", "540", "2000", "120")
        else: adb(a.serial, "shell", "input", "swipe", "540", "1900", "540", "300", "120")
        time.sleep(a.pause)
    out = adb(a.serial, "shell", "dumpsys", "gfxinfo", a.pkg)
    g = lambda k: (re.search(k + r":\s*([0-9.]+)", out) or [0, ""])[1]
    jp = (re.search(r"Janky frames:\s*\d+ \(([0-9.]+)%\)", out) or [0, ""])[1]
    print("%s total=%s janky=%s%% p50=%sms p90=%sms p95=%sms p99=%sms deadline_missed=%s" % (a.label or a.pkg, g("Total frames rendered"), jp, g("50th percentile"), g("90th percentile"), g("95th percentile"), g("99th percentile"), g("Number Frame deadline missed")))

if __name__ == "__main__": main()
