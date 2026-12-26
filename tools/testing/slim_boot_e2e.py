#!/usr/bin/env python3
"""瘦身包无模型引导全链路 E2E v2（debug 包 / emulator-5554）。
铁律：adb 一律 -s emulator-5554；到语音控制页先回顶；CloudTtsSheet 保存后点「取消」关，绝不盲 BACK；输入前禁 Gboard。"""
import subprocess, time, json, os, sys, re
HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, HERE)
from e2e_lib import adb, ui_root, all_labels, find_node, tap_label, tap_scroll, db, logcat_grep, read_tts_log, PKG, SER

ACT = f"{PKG}/com.yousheng.live.MainActivity"

def sheet_open():
    """「云端好声音」弹层是否真的在屏上：精确匹配标题且节点在屏幕范围内（首页下方未进视口的说明文字不含精确标题）"""
    for el in find_node(ui_root(), "云端好声音", True):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", el.attrib.get("bounds", ""))
        if m and int(m.group(3)) > 0 and int(m.group(1)) < 1080 and int(m.group(4)) > 0 and int(m.group(2)) < 2400:
            return True
    return False
# 用法：python3 tools/testing/slim_boot_e2e.py [YYYY-MM-DD]；证据与 results.json 落 docs/testing/evidence/<日期>/slim-e2e-v2/
DATE = sys.argv[1] if len(sys.argv) > 1 else time.strftime("%Y-%m-%d")
EV = os.path.join(REPO, "docs/testing/evidence", DATE, "slim-e2e-v2")
os.makedirs(EV, exist_ok=True)
RESULTS = []
T0 = time.time()
GBOARD = "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"

def log(msg):
    print(f"[{time.time()-T0:7.1f}s] {msg}", flush=True)

def shot(name):
    with open(f"{EV}/{name}.png", "wb") as f:
        subprocess.run(["adb", "-s", SER, "exec-out", "screencap", "-p"], stdout=f, timeout=30)
    log(f"截图 {name}")

def runas(cmd):
    return adb("shell", f"run-as {PKG} sh -c '{cmd}'").strip()

def scroll_top(n=8):
    for _ in range(n):
        adb("shell", "input", "swipe", "540", "650", "540", "1950", "300")
        time.sleep(0.25)
    time.sleep(0.8)

def start_app(*extra):
    adb("shell", "am", "start", "-n", ACT, *extra)
    time.sleep(3.5)

def restart_home():
    adb("shell", "am", "force-stop", PKG)
    time.sleep(1.2)
    start_app()

def _varint(b, j):
    shift = 0; ln = 0
    while True:
        c = b[j]; j += 1
        ln |= (c & 0x7F) << shift
        if not c & 0x80: break
        shift += 7
    return ln, j

def pref_bytes():
    return subprocess.run(["adb", "-s", SER, "exec-out", "run-as", PKG, "cat", "files/datastore/settings.preferences_pb"], capture_output=True, timeout=20).stdout

def pref_str(key):
    b = pref_bytes()
    i = b.find(key.encode())
    if i < 0: return None
    j = i + len(key)
    if b[j] != 0x12: return f"<unexpected tag {b[j]:#x}>"
    _, j = _varint(b, j + 1)
    if b[j] == 0x2A:
        ln, j = _varint(b, j + 1)
        return b[j:j+ln].decode("utf-8", "replace")
    return f"<non-string {b[j]:#x}>"

def has_key():
    v = pref_str("cloud_tts_api_key_enc")
    return v not in (None, "")

def wait_log_count(pattern, base, timeout):
    deadline = time.time() + timeout
    while time.time() < deadline:
        lines = logcat_grep(pattern)
        if len(lines) > base: return lines
        time.sleep(2)
    return logcat_grep(pattern)

def tts_lines():
    return len(read_tts_log())

def tap_desc(target, timeout_ms=15000):
    root = ui_root()
    cands = [el for el in root.iter() if el.attrib.get("content-desc") == target]
    assert cands, f"找不到 desc {target!r}; 可见: {all_labels(root)[:40]}"
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", cands[0].attrib["bounds"])
    x = (int(m.group(1)) + int(m.group(3))) // 2; y = (int(m.group(2)) + int(m.group(4))) // 2
    adb("shell", "input", "tap", str(x), str(y))
    return (x, y)

def tap_field(sub, text=None):
    root = ui_root()
    eds = [el for el in root.iter() if el.attrib.get("class", "").endswith("EditText")]
    # Compose 把 YsField 的标签 / 占位文字放在 EditText 的子节点上，EditText 自身的 text / content-desc 可能为空：连子节点一起找
    def own(el): return el.attrib.get("content-desc", "") + el.attrib.get("text", "") + "".join(c.attrib.get("content-desc", "") + c.attrib.get("text", "") for c in el.iter())
    cands = [el for el in eds if sub in own(el)]
    assert cands, f"找不到输入框 {sub!r}; EditTexts: {[(e.attrib.get('content-desc'), e.attrib.get('text')) for e in eds][:8]}"
    el = cands[0]
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", el.attrib["bounds"])
    x = (int(m.group(1)) + int(m.group(3))) // 2; y = (int(m.group(2)) + int(m.group(4))) // 2
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(0.8)
    if text:
        adb("shell", "input", "text", text)
        time.sleep(0.8)
    return el

def phase(name, fn):
    t = time.time()
    try:
        info = fn() or {}
        RESULTS.append(dict(phase=name, ok=True, secs=round(time.time()-t, 1), **info))
        log(f"PASS {name} {json.dumps(info, ensure_ascii=False)[:500]}")
    except Exception as e:
        RESULTS.append(dict(phase=name, ok=False, secs=round(time.time()-t, 1), error=str(e)[:900]))
        try: shot(f"{name}-FAIL")
        except Exception: pass
        log(f"FAIL {name}: {e}")
        return False
    return True

NEED = ["encoder.int8.onnx", "decoder.int8.onnx", "vocos_24khz.onnx", "lexicon.txt", "tokens.txt"]

def prep():
    adb("shell", "am", "force-stop", PKG)
    out = runas("mkdir -p files/.slim-bak && cd files && for d in zipvoice-distill-int8 suxin-light; do if [ -d models/$d ]; then mv models/$d .slim-bak/$d; fi; done; echo models:; ls models; echo bak:; ls .slim-bak")
    log(out)
    assert "zipvoice-distill-int8" not in out.split("bak:")[0], "ZipVoice 未隐藏"
    assert not has_key(), "DataStore 里仍有云端 Key，需先清"
    start_voice = pref_str("voice_id")  # run4 已把 voice_id 切到本地；这里只记录起始值，不再要求是 cloud-bella
    return dict(models_hidden=True, voice_id=start_voice)

def phase_a():
    start_app()
    labels = all_labels()
    shot("A1-home-no-model")
    assert any("下载本地离线声音" in t for t in labels), f"首页无下载引导卡: {labels[:50]}"
    assert not any("本地模型就绪" in t for t in labels), "首页出现假就绪"
    # 库存卡在引导卡 / 开播前准备卡下方，需向下滚
    stock = [t for t in labels if "播讲引擎" in t]
    for _ in range(6):
        if stock: break
        adb("shell", "input", "swipe", "540", "1650", "540", "800", "350"); time.sleep(0.7)
        stock = [t for t in all_labels() if "播讲引擎" in t]
    assert stock and "未配置" in stock[0], f"库存卡引擎状态异常: {stock}"
    adb("shell", "am", "start", "-n", ACT, "--es", "openRoute", "voice-settings")
    time.sleep(3)
    scroll_top()
    labels2 = all_labels()
    shot("A2-voice-settings-no-model")
    assert any("下载本地离线声音" in t for t in labels2), f"语音控制页无下载引导: {labels2[:60]}"
    assert not any("本地模型就绪" in t for t in labels2), "语音控制页假就绪"
    # 方式二在首屏下方，需向下滚
    cfg_btn = []
    for _ in range(4):
        cfg_btn = [t for t in all_labels() if "配置在线 TTS" in t]
        if cfg_btn: break
        adb("shell", "input", "swipe", "540", "1650", "540", "800", "350"); time.sleep(0.7)
    shot("A3-voice-settings-way2")
    assert cfg_btn, "无「配置在线 TTS（填 Key）」按钮"
    return dict(home_stock=stock[0], voice_cfg_btn=cfg_btn[0])

def phase_b():
    scroll_top(3)
    tap_scroll("下载本地离线声音", 3)
    time.sleep(1)
    btn = "下载本地离线声音（约 N MB）"
    tts_before = tts_lines()
    time.sleep(4)
    shot("B1-download-started")
    labels = all_labels()
    dl_state = [t for t in labels if "下载" in t or "MB" in t or "%" in t][:6]
    log(f"下载态: {dl_state}")
    deadline = time.time() + 420
    zv = 0; ready = False; last_ls = ""
    while time.time() < deadline:
        zv = db("select count(*) from voice_profiles where id like 'zv:%'")[0][0]
        last_ls = runas("ls -la files/models/zipvoice-distill-int8 2>/dev/null")
        ready = all(n in last_ls for n in NEED)
        if zv > 0 and ready:
            time.sleep(3)
            if runas("ls -la files/models/zipvoice-distill-int8 2>/dev/null") == last_ls: break
        time.sleep(4)
    log(f"zv rows={zv} ready={ready}\n{last_ls}")
    shot("B2-after-download")
    assert ready, "必需文件不齐"
    assert zv > 0, "voice_profiles 没有 zv: 行"
    time.sleep(2)
    scroll_top(3)
    labels = all_labels()
    shot("B3-voice-settings-ready")
    assert any("ZipVoice 本地模型就绪" in t for t in labels), f"页面未显示就绪: {labels[:60]}"
    vid = pref_str("voice_id"); eng = pref_str("tts_engine")
    assert vid and vid.startswith("zv:"), f"voice_id 未切到本地: {vid}"
    rows = db("select id, displayName from voice_profiles")
    return dict(btn=btn, dl_state=dl_state, voice_id=vid, tts_engine=eng, zv_rows=zv, profiles=[r[0] for r in rows][:8], tts_req_delta=tts_lines()-tts_before)

def phase_c():
    adb("shell", "am", "force-stop", PKG)
    runas("rm -rf files/audio/*")
    time.sleep(1)
    restart_home()
    tts_before = tts_lines()
    base_play = len(logcat_grep(r"YS/PLAY.*开始播讲"))
    tap_desc("开始")
    log("已点开始，等本地 ZipVoice 合成…")
    time.sleep(20)
    shot("C1-synthesizing")
    plays = wait_log_count(r"YS/PLAY.*开始播讲", base_play, 300)
    assert len(plays) > base_play, f"本地合成后未开始播讲; YS/TTS 尾: {logcat_grep('YS/TTS')[-6:]}"
    time.sleep(6)
    shot("C2-local-playing")
    labels = all_labels()
    status = [t for t in labels if "播讲" in t or "合成" in t][:5]
    synth_logs = logcat_grep(r"YS/(TTS|ZIP|SYNTH)")[-6:]
    tap_desc("停止")
    time.sleep(2)
    delta = tts_lines() - tts_before
    assert delta == 0, f"本地播放期间 mock-tts 有 {delta} 条新请求"
    return dict(play_log=plays[-1][:260], status=status, synth_logs=[l[:200] for l in synth_logs], tts_req_delta=delta,
                cached_wavs=len([f for f in runas("ls files/audio 2>/dev/null").split() if f.endswith(".wav")]))

def phase_d():
    adb("shell", "am", "force-stop", PKG)
    out = runas("cd files && mv models/zipvoice-distill-int8 .slim-bak/zipvoice-distill-int8-dl && rm -rf audio/* && echo models:; ls models; echo bak:; ls .slim-bak")
    log(out)
    assert "zipvoice-distill-int8" not in out.split("bak:")[0], "模型未隐藏"
    assert not has_key(), "仍有云端 Key"
    restart_home()
    base = len(logcat_grep("TTS 不可用，底乐垫场"))
    tap_desc("开始")
    lines = wait_log_count("TTS 不可用，底乐垫场", base, 180)
    shot("D1-fallback-music-only")
    assert len(lines) > base, f"未进入垫场; YS/TTS 尾: {logcat_grep('YS/TTS')[-6:]}"
    labels = all_labels()
    assert any("播讲引擎暂不可用" in t for t in labels), f"首页未显示垫场状态: {[t for t in labels if '播讲' in t][:6]}"
    assert any("下载本地离线声音" in t for t in labels) and any("配置在线 TTS" in t for t in labels), "首页无引导卡"
    zv = db("select count(*) from voice_profiles where id like 'zv:%'")[0][0]
    pid = adb("shell", "pidof", PKG).strip()
    return dict(fallback_log=lines[-1][:320], zv_rows_after_restart=zv, pid=pid, voice_id=pref_str("voice_id"))

def phase_e():
    pid0 = adb("shell", "pidof", PKG).strip()
    tts_before = tts_lines()
    base_ready = len(logcat_grep("结束底乐垫场恢复播讲"))
    base_play = len(logcat_grep(r"YS/PLAY.*开始播讲"))
    adb("shell", "ime", "disable", GBOARD)
    scroll_top(2)
    tap_scroll("配置在线 TTS（填 Key）", max_swipes=5)
    time.sleep(1.5)
    labels = all_labels(); shot("E1-cloud-sheet")
    assert any("云端好声音" in t for t in labels), f"云端弹层未打开: {labels[:40]}"
    tap_field("硅基流动 API Key", "mockkey123")
    tap_label("接口地址", False); time.sleep(1)
    shot("E2-cloud-sheet-filled")
    urls = [el.attrib.get("text") for el in ui_root().iter() if el.attrib.get("class", "").endswith("EditText") and "http" in el.attrib.get("text", "")]
    tap_label("保存并使用", True)
    time.sleep(3)
    shot("E3-cloud-sheet-saved")
    toast = [t for t in all_labels() if "保存" in t or "生效" in t][:4]
    # 从首页引导卡打开时，保存成功 → 引擎就绪 → 引导卡卸载 → 弹层随之关闭；等它消失，10 s 后还在才点取消
    t0 = time.time()
    while time.time() - t0 < 10 and sheet_open():
        time.sleep(0.8)
    sheet_still_open = sheet_open()
    if sheet_still_open:
        tap_label("取消", True)
    time.sleep(1.5)
    assert has_key(), "Key 未写入 DataStore"
    vid = pref_str("voice_id")
    lines = wait_log_count("结束底乐垫场恢复播讲", base_ready, 60)
    assert len(lines) > base_ready, f"未结束垫场; YS/TTS 尾: {logcat_grep('YS/TTS')[-6:]}"
    plays = wait_log_count(r"YS/PLAY.*开始播讲", base_play, 240)
    assert len(plays) > base_play, f"恢复后未开始播讲; YS/TTS 尾: {logcat_grep('YS/TTS')[-6:]}"
    time.sleep(5)
    shot("E4-resumed-cloud")
    pid1 = adb("shell", "pidof", PKG).strip()
    delta = tts_lines() - tts_before
    assert pid0 and pid0 == pid1, f"进程变了 {pid0}->{pid1}"
    assert delta > 0, "mock-tts 没有新请求"
    labels = all_labels()
    assert not any("播讲引擎暂不可用" in t for t in labels), "仍显示垫场状态"
    status = [t for t in labels if "播讲" in t][:4]
    # 「停止」是首页顶部主卡的图标按钮（content-desc），引导卡卸载后列表上移、主卡已滚出视口，先回顶再点
    scroll_top(3)
    tap_desc("停止")
    time.sleep(2)
    return dict(pid=pid1, voice_id=vid, tts_req_delta=delta, leave_log=lines[-1][:320], play_log=plays[-1][:260], toast=toast, urls=urls, status=status)

def cleanup():
    info = {}
    adb("shell", "am", "force-stop", PKG)
    # 清 Key：走真实 UI（语音控制页顶部「云端 TTS 设置」→ 清除已保存 Key → 确认）
    try:
        if not has_key():
            info["key_cleared_by_ui"] = "n/a（本来就没有 Key）"
            raise StopIteration
        start_app()
        adb("shell", "am", "start", "-n", ACT, "--es", "openRoute", "voice-settings")
        time.sleep(3)
        scroll_top()
        tap_label("云端 TTS 设置", False)
        time.sleep(1.5)
        tap_label("清除已保存 Key", False)
        time.sleep(1)
        tap_label("清除 Key", True)
        time.sleep(2)
        if sheet_open(): tap_label("取消", True)
        info["key_cleared_by_ui"] = not has_key()
    except StopIteration:
        pass
    except Exception as e:
        info["clear_key_error"] = str(e)[:300]
        try: shot("F-clear-key-FAIL")
        except Exception: pass
    adb("shell", "am", "force-stop", PKG)
    info["models"] = runas("cd files && rm -rf models/zipvoice-distill-int8 && if [ -d .slim-bak/zipvoice-distill-int8 ]; then mv .slim-bak/zipvoice-distill-int8 models/; fi && if [ -d .slim-bak/suxin-light ]; then mv .slim-bak/suxin-light models/; fi && rm -rf .slim-bak .dbsnap && ls models").replace("\n", " ")
    adb("shell", "ime", "enable", GBOARD)
    adb("shell", "ime", "set", GBOARD)
    info["ime"] = adb("shell", "settings", "get", "secure", "default_input_method").strip()
    info["key_present_after"] = has_key()
    info["voice_id_after"] = pref_str("voice_id")
    info["tts_engine_after"] = pref_str("tts_engine")
    return info

def main():
    adb("logcat", "-c")
    lc = subprocess.Popen(["adb", "-s", SER, "logcat", "-v", "time"], stdout=open("/tmp/ys-e2e-logcat.txt", "w"), stderr=subprocess.DEVNULL)
    try:
        dev = adb("devices").strip().splitlines()
        log(f"adb devices: {dev}")
        ok = True
        for name, fn in [("prep", prep), ("A-无模型引导", phase_a), ("B-应用内下载", phase_b), ("C-本地开播", phase_c), ("D-无模型垫场", phase_d), ("E-运行中配云端", phase_e)]:
            if not phase(name, fn):
                ok = False
                if name in ("prep", "A-无模型引导", "B-应用内下载"): break
    finally:
        try: phase("F-清理", cleanup)
        except Exception as e: log(f"cleanup 崩溃: {e}")
        lc.terminate()
        json.dump(dict(results=RESULTS, total_secs=round(time.time()-T0, 1)), open(f"{EV}/results.json", "w"), ensure_ascii=False, indent=1)
        log(f"DONE all_ok={ok} results={EV}/results.json")

if __name__ == "__main__":
    main()
