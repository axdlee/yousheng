# 有声小筑 E2E 公共库（模拟器 debug 包 uiautomator / run-as / mock-tts 日志读取）；配套 slim_boot_e2e.py
import subprocess, time, sqlite3, os, re, xml.etree.ElementTree as ET

SER = "emulator-5554"
PKG = "com.yousheng.live.debug"

def sh(args, timeout=30):
    r = subprocess.run(args, capture_output=True, text=True, timeout=timeout)
    return r.stdout

def adb(*args, timeout=30):
    return sh(["adb", "-s", SER] + list(args), timeout=timeout)

def ui_root():
    out = adb("exec-out", "uiautomator", "dump", "/dev/tty", timeout=20)
    i = out.find("<?xml")
    j = out.rfind("</hierarchy>")
    if i < 0 or j < 0:
        raise RuntimeError("bad uiautomator: " + out[:200])
    return ET.fromstring(out[i:j + 12])

def texts(root=None):
    root = root or ui_root()
    return [el.attrib.get("text", "") for el in root.iter() if el.attrib.get("text")]

def all_labels(root=None):
    root = root or ui_root()
    out = []
    for el in root.iter():
        t = el.attrib.get("text") or el.attrib.get("content-desc")
        if t: out.append(t)
    return out

def find_node(root, target, exact=True):
    cands = []
    for el in root.iter():
        for k in ("text", "content-desc"):
            v = el.attrib.get(k, "")
            if (v == target) if exact else (target in v):
                cands.append(el)
                break
    return cands

def tap_label(target, exact=True, timeout_ms=15000):
    deadline = time.time() + timeout_ms / 1000
    while True:
        root = ui_root()
        cands = find_node(root, target, exact)
        if not cands and exact:
            cands = find_node(root, target, False)
        if cands:
            pmap = {c: p for p in root.iter() for c in p}
            el = cands[0]
            node = el
            while node is not None and node.attrib.get("clickable") != "true":
                node = pmap.get(node)
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", el.attrib["bounds"])
            x = (int(m.group(1)) + int(m.group(3))) // 2
            y = (int(m.group(2)) + int(m.group(4))) // 2
            adb("shell", "input", "tap", str(x), str(y))
            return (x, y)
        if time.time() > deadline:
            vis = [t for t in all_labels(root) if t][:40]
            raise RuntimeError(f"tap_label 找不到 {target!r}；当前可见: {vis}")
        time.sleep(0.8)

def scroll_down():
    adb("shell", "input", "swipe", "540", "1650", "540", "800", "350")
    time.sleep(0.6)

def tap_scroll(target, max_swipes=8):
    for _ in range(max_swipes + 1):
        root = ui_root()
        if find_node(root, target, True) or find_node(root, target, False):
            return tap_label(target)
        scroll_down()
    raise RuntimeError(f"滚动后仍找不到 {target!r}；当前: {all_labels()[:40]}")

def db(sql):
    os.makedirs("/tmp/ys-e2e-snap", exist_ok=True)
    adb("shell", f"run-as {PKG} sh -c 'mkdir -p files/.dbsnap && rm -f files/.dbsnap/* && cp databases/yousheng.db databases/yousheng.db-wal databases/yousheng.db-shm files/.dbsnap/'")
    for ext in ("", "-wal", "-shm"):
        out = subprocess.run(["adb", "-s", SER, "exec-out", "run-as", PKG, "cat", f"files/.dbsnap/yousheng.db{ext}"], capture_output=True, timeout=20)
        open(f"/tmp/ys-e2e-snap/yousheng.db{ext}", "wb").write(out.stdout)
    con = sqlite3.connect("file:/tmp/ys-e2e-snap/yousheng.db?mode=ro", uri=True)
    try:
        return con.execute(sql).fetchall()
    finally:
        con.close()

def logcat_grep(pattern):
    txt = open("/tmp/ys-e2e-logcat.txt", encoding="utf-8", errors="replace").read() if os.path.exists("/tmp/ys-e2e-logcat.txt") else ""
    rx = re.compile(pattern)
    return [l for l in txt.splitlines() if rx.search(l)]

def read_tts_log():
    import json
    p = "/tmp/ys-mock-tts.jsonl"
    if not os.path.exists(p): return []
    return [json.loads(l) for l in open(p, encoding="utf-8") if l.strip()]

def read_llm_log():
    import json
    p = "/tmp/ys-mock-llm.jsonl"
    if not os.path.exists(p): return []
    return [json.loads(l) for l in open(p, encoding="utf-8") if l.strip()]
