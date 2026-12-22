#!/usr/bin/env python3
"""触控目标审计：读 walk.py 落下的 uiautomator dump（dump=<名> 步骤），列出可点击但任一边 < 44dp 的节点。

用法：python3 tools/testing/touch-audit.py <目录> [--density 420] [--min 44] [--pkg com.yousheng.live.debug]
uiautomator 的 bounds 是像素，dp = px × 160 / density；只统计本应用包的节点（系统状态栏 / 导航条不算）。
Compose 会把无文字的小图标按钮的 contentDescription 放在同一节点；若可点击节点本身没有文字，就取子节点的文字 / 描述作标签。
"""
import argparse, glob, os, re, sys
import xml.etree.ElementTree as ET

def label(n):
    t = (n.get("text") or "").strip(); d = (n.get("content-desc") or "").strip()
    if t or d: return (t or d)[:30]
    for c in n.iter("node"):
        t = (c.get("text") or "").strip(); d = (c.get("content-desc") or "").strip()
        if t or d: return (t or d)[:30]
    return ""

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("dir"); ap.add_argument("--density", type=int, default=420); ap.add_argument("--min", type=int, default=44); ap.add_argument("--pkg", default="com.yousheng.live.debug"); ap.add_argument("--screen", default="1080x2400", help="屏幕像素，贴边的节点是列表被视口裁掉一部分，不算")
    a = ap.parse_args(); k = 160.0 / a.density; sw, sh = map(int, a.screen.split("x"))
    total = 0; small = []
    for f in sorted(glob.glob(os.path.join(a.dir, "*.xml"))):
        page = os.path.splitext(os.path.basename(f))[0]
        try: root = ET.parse(f).getroot()
        except Exception as e: print("skip", f, e); continue
        parent = {c: p for p in root.iter() for c in p}
        def clipped(n):
            # 任一边与某个祖先的边重合 = 被这个祖先（列表视口 / 卡片）裁掉了一截，量到的不是真实尺寸
            b = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", "")); x1, y1, x2, y2 = map(int, b.groups())
            p = parent.get(n)
            while p is not None and parent.get(p) is not None:
                pb = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", p.get("bounds", ""))
                if pb:
                    a1, b1, a2, b2 = map(int, pb.groups())
                    edge = (a1 == x1 and a1 > 0) or (b1 == y1 and b1 > 0) or (a2 == x2 and a2 < sw) or (b2 == y2 and b2 < sh)
                    inside = (x1 < a1 < x2) or (y1 < b1 < y2) or (x1 < a2 < x2) or (y1 < b2 < y2)   # 祖先的边从节点中间穿过 = 被裁掉一截
                    if edge or inside: return True
                p = parent.get(p)
            return False
        for n in root.iter("node"):
            if n.get("clickable") != "true" or n.get("package") != a.pkg: continue
            b = n.get("bounds", ""); import re
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b)
            if not m: continue
            x1, y1, x2, y2 = map(int, m.groups()); w = (x2 - x1) * k; h = (y2 - y1) * k
            if x2 <= x1 or y2 <= y1: continue
            if x1 <= 0 or y1 <= 0 or x2 >= sw or y2 >= sh: continue   # 贴屏边 = 被视口裁掉的半截节点
            total += 1
            if (w < a.min - 0.5 or h < a.min - 0.5) and not clipped(n): small.append((page, label(n) or "(无标签)", round(w), round(h)))
    print("clickable=%d small(<%ddp)=%d" % (total, a.min, len(small)))
    seen = set()
    for page, lab, w, h in small:
        key = (page, lab)
        if key in seen: continue
        seen.add(key); print("%-16s %4d×%-4ddp  %s" % (page, w, h, lab))

if __name__ == "__main__": main()
