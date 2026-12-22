#!/usr/bin/env python3
"""模拟器 / 真机页面走查器（仅 adb + uiautomator，无第三方依赖）。

用法：
  python3 tools/testing/walk.py --serial emulator-5554 --out docs/testing/evidence/<日期>/emu-walk --script tools/testing/pages.walk

脚本语法（每行一条，# 开头为注释）：
  tap=文案            点击 text 或 content-desc 等于「文案」的节点（找不到时退化为包含），必须当前可见
  tapxy=x,y           按坐标点击
  back                返回键
  key=KEYCODE_X       发一个按键（如 key=KEYCODE_BACK 收起键盘）
  type=ascii text     向当前聚焦的输入框打字（仅 ASCII，空格写 %s；先 tapxy 点进输入框）
  scroll              上滑一屏（540,1800 → 540,600）
  swipe=x1,y1,x2,y2[,ms]
  wait=ms             等待
  shot=名字           截图到 <out>/名字.png
  assert=文案         文案不在屏幕上则记一次失败（不中断）
  launch              启动主 Activity
结束后把每步结果与 logcat 里的 FATAL / E/YS / YS/ 行写进 <out>/summary.txt。
"""
import argparse, os, re, subprocess, sys, time

def adb(serial, *args, text=True, timeout=60):
    cmd = ["adb", "-s", serial, *args]
    # logcat 偶发非 UTF-8 字节（截断的多字节字符），不能让整个走查崩掉
    r = subprocess.run(cmd, capture_output=True, text=text, errors="replace" if text else None, timeout=timeout)
    return r.stdout if text else r.stdout

def dump(serial):
    # 先删旧文件：dump 失败时 cat 会读到上一页的残留，导致静默点错
    for _ in range(6):
        # 连续 dump 时上一个 uiautomator 实例还没注销，新的会报「already registered」崩掉：先清掉残留实例再等一下
        adb(serial, "shell", "pkill", "-f", "[c]ommands.uiautomator"); time.sleep(0.6)
        adb(serial, "shell", "rm", "-f", "/sdcard/walk.xml")
        adb(serial, "shell", "uiautomator", "dump", "/sdcard/walk.xml")
        xml = adb(serial, "exec-out", "cat", "/sdcard/walk.xml")
        if "</hierarchy>" in xml:
            return xml
        time.sleep(1)
    return ""

def screen(serial):
    # wm size 只给自然方向（横屏也是 1080x2400）；dumpsys window displays 的 cur=WxH 才是当前方向的像素尺寸
    out = adb(serial, "shell", "dumpsys", "window", "displays")
    m = re.search(r"\bcur=(\d+)x(\d+)", out)
    if m: return (int(m.group(1)), int(m.group(2)))
    out = adb(serial, "shell", "wm", "size").strip().splitlines()[-1]
    m = re.search(r"(\d+)x(\d+)", out)
    return (int(m.group(1)), int(m.group(2))) if m else (1080, 2400)

def focused(serial, pkg):
    for _ in range(12):
        w = adb(serial, "shell", "dumpsys", "window", "|", "grep", "mCurrentFocus")
        if pkg in w:
            return True
        time.sleep(1)
    return False

def ready(serial):
    # 窗口拿到焦点时 Compose 可能还没画出内容：等到出现带文字的节点
    for _ in range(10):
        if any(n["text"] or n["desc"] for n in nodes(dump(serial))):
            return True
        time.sleep(0.8)
    return False

def nodes(xml):
    out = []
    for m in re.finditer(r"<node [^>]*>", xml):
        n = m.group(0)
        g = lambda k: (re.search(k + r'="([^"]*)"', n) or [None, ""])[1]
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if not b:
            continue
        out.append({"text": g("text"), "desc": g("content-desc"), "cls": g("class").split(".")[-1],
                    "clickable": g("clickable") == "true",
                    "x": (int(b.group(1)) + int(b.group(3))) // 2, "y": (int(b.group(2)) + int(b.group(4))) // 2,
                    "w": int(b.group(3)) - int(b.group(1)), "h": int(b.group(4)) - int(b.group(2))})
    return out

def find(ns, label, last=False):
    # last=True 取最后一个精确匹配：抽屉/弹层叠在页面之上时，文档顺序里它排在被遮住的页面节点后面
    exact = [n for n in ns if n["w"] > 0 and (n["text"] == label or n["desc"] == label)]
    if exact:
        return exact[-1] if last else exact[0]
    part = [n for n in ns if n["w"] > 0 and (label in n["text"] or label in n["desc"])]
    return part[0] if len(part) == 1 else None

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--script", required=True)
    ap.add_argument("--pkg", default="com.yousheng.live.debug")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    adb(a.serial, "logcat", "-c")
    log, fails, opt_opened = [], 0, [False]
    def run(line):
        nonlocal fails
        line = line.strip()
        if not line or line.startswith("#"):
            return
        cmd, _, arg = line.partition("=")
        try:
            if cmd == "launch":
                adb(a.serial, "shell", "am", "start", "-n", a.pkg + "/com.yousheng.live.MainActivity")
                # 刚安装完的冷启动可能超过 2.5 s：等到本应用真正拿到前台再继续
                if not ready(a.serial):
                    log.append("FAIL  launch 应用未进入前台"); fails += 1
                # 首次启动（或 pm clear 后）系统弹通知权限框：自动点 Allow，否则后面每一步都 MISS
                for _ in range(2):
                    n = find(nodes(dump(a.serial)), "Allow")
                    if not n:
                        break
                    adb(a.serial, "shell", "input", "tap", str(n["x"]), str(n["y"])); time.sleep(1.2)
                    log.append("ok    launch 自动允许通知权限")
                    ready(a.serial)
                time.sleep(0.6)
            elif cmd in ("tap", "taplast", "tapopt"):
                n = None
                for _ in range(3):  # 页面过渡中可能还没画完，隔 1.5 s 再找，最多 3 次
                    n = find(nodes(dump(a.serial)), arg, last=(cmd == "taplast"))
                    if n:
                        break
                    time.sleep(1.5)
                if not n:
                    # 大字号 / 窄屏下入口可能要滚动才看得到：先往下找 3 屏，再回到顶部找 4 屏（第十四轮 360dp + 1.3× 走查）
                    def seek(y0, y1, times):
                        # 滚动后要等惯性停稳再找；找到后再确认一次坐标没变，否则点在滑动中的条目上会被当成「停住列表」
                        for _ in range(times):
                            adb(a.serial, "shell", "input", "swipe", "540", y0, "540", y1, "300"); time.sleep(1.5)
                            m = find(nodes(dump(a.serial)), arg, last=(cmd == "taplast"))
                            if m:
                                time.sleep(0.6)
                                m2 = find(nodes(dump(a.serial)), arg, last=(cmd == "taplast"))
                                return m2 or m
                        return None
                    n = seek("1800", "600", 3) or seek("600", "1800", 4)
                    if n:
                        log.append("ok    seek " + arg)
                if not n:
                    # tapopt：可选入口（如 release 包没有的 debug 探针页），找不到只记 skip，不算失败
                    if cmd == "tapopt":
                        opt_opened[0] = False; log.append("skip  tapopt " + arg); return
                    log.append("MISS  " + cmd + " " + arg); fails += 1; return
                opt_opened[0] = (cmd == "tapopt")
                adb(a.serial, "shell", "input", "tap", str(n["x"]), str(n["y"])); time.sleep(0.9)
                log.append("ok    %s %s @%d,%d (%s)" % (cmd, arg, n["x"], n["y"], n["cls"]))
            elif cmd == "tapxy":
                x, y = arg.split(","); adb(a.serial, "shell", "input", "tap", x, y); time.sleep(0.9); log.append("ok    tapxy " + arg)
            elif cmd == "backopt":
                # 只在上一步 tapopt 真的打开了一个页面时才返回
                if opt_opened[0]:
                    adb(a.serial, "shell", "input", "keyevent", "KEYCODE_BACK"); time.sleep(0.9); log.append("ok    backopt")
                else:
                    log.append("skip  backopt")
                opt_opened[0] = False
            elif cmd == "back":
                adb(a.serial, "shell", "input", "keyevent", "KEYCODE_BACK"); time.sleep(0.9); log.append("ok    back")
            elif cmd == "key":
                adb(a.serial, "shell", "input", "keyevent", arg); time.sleep(0.6); log.append("ok    key " + arg)
            elif cmd == "type":
                # 向当前聚焦的输入框打字（仅 ASCII；空格写 %s）。模拟器需先 ime disable Gboard，否则促销层会吞掉输入
                adb(a.serial, "shell", "input", "text", arg); time.sleep(0.6); log.append("ok    type " + arg)
            elif cmd == "scroll":
                # 按真实分辨率算起止点（横屏 2400×1080 时固定竖屏坐标会划到屏外，等于没滚）
                sw, sh = screen(a.serial)
                adb(a.serial, "shell", "input", "swipe", str(sw // 2), str(int(sh * 0.75)), str(sw // 2), str(int(sh * 0.25)), "300"); time.sleep(0.7); log.append("ok    scroll")
            elif cmd == "swipe":
                p = arg.split(","); adb(a.serial, "shell", "input", "swipe", *p[:4], p[4] if len(p) > 4 else "300"); time.sleep(0.7); log.append("ok    swipe " + arg)
            elif cmd == "wait":
                time.sleep(int(arg) / 1000.0); log.append("ok    wait " + arg)
            elif cmd == "dump":
                # 落一份 uiautomator XML 供 tools/testing/touch-audit.py 量触控尺寸（页面停稳后再落）
                xml = dump(a.serial)
                with open(os.path.join(a.out, arg + ".xml"), "w", encoding="utf-8") as f:
                    f.write(xml)
                log.append(("ok    dump " if xml else "FAIL  dump ") + arg)
                if not xml: fails += 1
            elif cmd == "shot":
                png = adb(a.serial, "exec-out", "screencap", "-p", text=False)
                with open(os.path.join(a.out, arg + ".png"), "wb") as f:
                    f.write(png)
                log.append("ok    shot " + arg)
            elif cmd == "assert":
                ok = find(nodes(dump(a.serial)), arg) is not None
                log.append(("ok    " if ok else "FAIL  ") + "assert " + arg)
                if not ok:
                    fails += 1
            else:
                log.append("??    " + line)
        except Exception as e:  # 单步失败不中断整轮
            log.append("ERR   %s: %s" % (line, e)); fails += 1
    for line in open(a.script, encoding="utf-8"):
        run(line)
    time.sleep(0.5)
    cat = adb(a.serial, "logcat", "-d")
    bad = [l for l in cat.splitlines() if ("FATAL" in l or "YS/" in l or ("E/" in l and a.pkg in l)) and "YS/" not in l or "FATAL" in l]
    errs = [l for l in cat.splitlines() if "FATAL" in l or (re.search(r"\bE/", l) and a.pkg.split(".")[-1] in l)]
    ys = [l for l in cat.splitlines() if "YS/" in l]
    with open(os.path.join(a.out, "summary.txt"), "w", encoding="utf-8") as f:
        f.write("serial=%s pkg=%s fails=%d\n" % (a.serial, a.pkg, fails))
        f.write("\n".join(log) + "\n")
        f.write("\n== logcat FATAL / E ==\n" + "\n".join(errs[-60:]) + "\n")
        f.write("\n== YS/ (tail) ==\n" + "\n".join(ys[-40:]) + "\n")
    print("\n".join(log))
    # fatal 只数本应用的崩溃：uiautomator 自己会反复报「UiAutomationService already registered」，那是测试工具的问题
    lines = cat.splitlines(); own = 0
    for i, l in enumerate(lines):
        if "FATAL EXCEPTION" in l and any(("Process: " + a.pkg) in x for x in lines[i:i + 10]): own += 1
    print("fails=%d  fatal=%d  ys=%d" % (fails, own, len(ys)))
    sys.exit(1 if fails else 0)

if __name__ == "__main__":
    main()
