#!/usr/bin/env python3
"""无障碍名称审计：读 uiautomator dump（walk.py 的 dump= 步骤落的 XML），
列出本应用里可点击但读不出名称的节点（自己和所有后代都没有 text / content-desc）。
用法：python3 tools/testing/a11y-audit.py <dump 目录或 xml> [--pkg com.yousheng.live] [--density 420] [--screen 1080x2400]
贴着屏幕边（被视口裁掉一半）的节点不计，同 touch-audit。
退出码：有名称缺失即 1。"""
import sys, glob, os, re
import xml.etree.ElementTree as ET

def main():
    args = sys.argv[1:]
    pkg = 'com.yousheng.live'
    density = 420.0
    screen = (1080, 2400)
    paths = []
    i = 0
    while i < len(args):
        a = args[i]
        if a == '--pkg': pkg = args[i + 1]; i += 2; continue
        if a == '--density': density = float(args[i + 1]); i += 2; continue
        if a == '--screen':
            w, h = args[i + 1].lower().split('x'); screen = (int(w), int(h)); i += 2; continue
        paths.append(a); i += 1
    files = []
    for p in paths:
        if os.path.isdir(p): files += sorted(glob.glob(os.path.join(p, '*.xml')))
        else: files.append(p)
    total = 0; missing = []
    for f in files:
        try:
            root = ET.parse(f).getroot()
        except Exception as e:
            print(f'PARSE_FAIL {f}: {e}'); continue
        page = os.path.basename(f)
        for n in root.iter('node'):
            if n.get('clickable') != 'true' and n.get('checkable') != 'true': continue
            # 只看本应用节点（debug 包名多一个 .debug 后缀），系统栏 / 输入法的不算
            if not (n.get('package') or '').startswith(pkg): continue
            def names(el):
                out = []
                if el.get('text'): out.append(el.get('text'))
                if el.get('content-desc'): out.append(el.get('content-desc'))
                for c in el: out += names(c)
                return out
            nm = names(n)
            total += 1
            if not nm:
                b = n.get('bounds') or ''
                m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', b)
                w = h = 0
                if not m: continue
                x1, y1, x2, y2 = map(int, m.groups())
                # 贴着屏幕边的多半是被滚动视口裁掉的半截节点（名称在被裁掉的那部分），同 touch-audit 的口径跳过
                if x1 <= 0 or y1 <= 0 or x2 >= screen[0] or y2 >= screen[1]: continue
                w = (x2 - x1) * 160 / density; h = (y2 - y1) * 160 / density
                kids = [c.get('class', '').split('.')[-1] for c in n.iter('node')][1:6]
                missing.append((page, n.get('class', '').split('.')[-1], w, h, b, kids))
    for page, cls, w, h, b, kids in missing:
        print(f'NO_NAME {page:28s} {cls:22s} {w:5.0f}x{h:3.0f}dp {b:26s} kids={kids}')
    print(f'clickable={total} no_name={len(missing)} files={len(files)}')
    sys.exit(1 if missing else 0)

if __name__ == '__main__':
    main()