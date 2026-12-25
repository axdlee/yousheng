#!/usr/bin/env python3
"""有声小筑「模拟 LLM」：返回合法的解读式播讲稿 JSON。
用途：没有模型 Key 的环境（模拟器 / CI）跑通 App → LLM → 校验入库 的真实链路。仅测试，不进仓库产物。
运行：python3 tools/testing/mock-llm.py [端口]   设备侧 AI 设置填 http://127.0.0.1:<端口>（先 adb reverse tcp:<端口> tcp:<端口>）
请求体 stream:true 时回 OpenAI SSE 流（验证 ADR 0014 流式与 90 s 卡住检测）；YS_MOCK_STREAM_STALL_MS=120000 可让流在中途卡住。
可选环境变量：
  YS_MOCK_LOG=<path.jsonl>  记录每次生成请求的 categoryId/theme/count/lengthRange/长度/与历史 simhash 最小海明距离（验证换主题参数链路）
  YS_MOCK_FAIL_MODE=<none|bad_json|short|timeout>  模拟坏 JSON、超短被拒、超时
"""
import json
import os
import re
import random
import sys
import threading
import time
import zlib
from collections import deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

A = ["加班回家的夜里", "等孩子睡着的间隙", "周末清早的菜市场", "下班挤地铁的时候", "一个人吃晚饭时", "收拾工作台的午后", "失眠的凌晨三点", "下雨天堵在路上了", "搬家翻出旧箱子那天", "给窗台的花浇水时", "替爸妈换灯泡的傍晚", "火车开过隧道的一瞬", "在旧书店翻到折角的书页", "洗完头吹头发的片刻", "关店落锁回家的路上", "清晨菜摊冒热气的档口", "孩子睡熟后蹑手蹑脚倒水", "雨停后院子里的泥土味"]
B = ["那句诗", "这句词", "这段话", "这个画面", "那一句", "这行字", "那个词", "这句话", "半阙旧曲", "一则笔记", "一段闲谈", "那道旧痕", "一句叮嘱", "一副对联", "一件小事", "一段旋律"]
C = ["心里最软的那一处", "很多年前的自己", "小时候的外婆家", "刚入行时的那股劲", "某个再也回不去的夏天", "桌上那盏还没干的灯", "手机里很久没删的旧照片", "一句一直没说出口的谢谢", "母亲年轻时织的那件毛衣", "父亲默默修好的那把椅子", "第一次独自出远门的站台", "账本扉页上歪歪扭扭的字", "巷口那棵被砍掉的梧桐树", "压在箱底的一张老戏票", "那本翻了十几遍的旧字典", "冬天炉子上咕嘟的水声"]
D = ["你有没有过这种时候", "说真的", "你猜怎么着", "我常想", "后来才明白", "现在回头看", "很奇怪", "不知为什么", "有意思的是", "仔细一想", "倒不是矫情", "说来也巧", "说句实在话", "换个角度想", "想来想去", "你别说"]
E = ["日子是过出来的，不是想出来的", "慢一点也没关系，手上的活不会骗人", "把一件事做到自己心里过得去，就够了", "人到了某个年纪，才读懂从前跳过的那几行", "我们都在等一个不着急的晚上", "把手头这一件做好，明天自然有明天的活", "有些快乐很小，但它真的撑过很多难熬的日子", "灯亮着，就还有人愿意听你说下去", "人这一生，图的就是个心里踏实", "能陪家人好好吃一顿饭，就是顶好的福气", "不必事事都赶在前面，日子自有它的节气", "回头看那些难挨的坎，如今都成了闲谈", "温柔不是软弱，是历经世事后的体谅", "把普通的日子过出滋味，才是真本事", "偶尔停下来看看天，天空从来没催过人", "心安的地方，粗茶淡饭也有回甘"]

JOKE_CORE = [
    ("有人问怎么才能早睡，我说先把手机放到客厅。结果半夜我披着外套蹲在客厅，把手机抱了回来，说外面冷，它一个人害怕。", 52),
    ("邻居说他家孩子特别有毅力，练琴十年没间断。我去听了一下午才发现，十年里他每天只练一个音，还弹错了九年半。", 54),
    ("减肥第{{n}}天，我郑重宣布戒碳水。晚上路过包子铺，我跟老板说只要一个，老板问我猪肉的还是豆沙的，我说要两个，豆沙的算甜的，不算碳水。", 68),
    ("老公说他负责做饭我负责洗碗，分工特别公平。后来我才知道，他做饭只用一口锅，洗碗我要洗案板、菜刀、漏勺、四个碗和抽油烟机上的油。", 66),
    ("相亲对象问我平时有什么爱好，我说喜欢安静。他特别高兴，说他话特别多。现在结婚五年了，他在旁边说了五年，我在心里安静了五年。", 63),
    ("理发师问我这次想剪个什么风格，我说显年轻、显脸小、还要好打理。他点点头说懂了，然后给我围上围布开始拔白头发。", 55),
    ("老板开会问大家有什么意见尽管提，可以畅所欲言。小王站起来说了十分钟，老板边听边记，最后说：很好，散会，刚才提意见的小王留一下。", 66),
    ("我爸学用智能手机，问我怎么把字调大。我教他调好了，第二天他又找我，说字太大了，他把手机拿远一点就装不下了。", 53),
    ("健身房办了三年卡，我只去过一次，还是去洗澡的。教练发消息问我怎么不来了，我说不行，我一看见你就想起卡里的钱，心里有负罪感，不适合健身。", 69),
    ("我妈告诉我一个省钱妙招，说她看直播从来不买。我问她秘诀是什么，她说手机欠费了，上个月刚把流量套餐停了，只连楼下超市的网看别人家买菜。", 68),
]

RIDDLE_CORE = [
    ("先给大家出个谜语：说它小，它真能装下千军万马；说它大，睡觉时候又能塞进枕头底下。打一日常用品。大家先别急着翻答案，想想每天晚上睡觉离不开什么。揭晓答案：是梦，梦里能装下天大的场面，醒了却什么也带不走。", 90),
    ("出个有趣的字谜：左边是女，右边也是女，三个人凑在一起却不是众。猜一个字。提示一下，跟咱们过日子的喜事有关，逢年过节门上常贴着它。答案就是「囍」字，两个喜并排站，double 的欢喜。", 86),
    ("脑筋急转弯来了：什么东西越洗越脏，不洗反而没人嫌它脏？不是抹布，也不是衣服。提示一下，我们天天都接触它，写字画画离不开它。答案就是水，水洗东西把自己弄脏了。", 82),
    ("猜一种水果：红脸圆圆坐枝头，酸里藏着一点点甜，李白为它停过马，贵妃为它笑开颜。打一水果。提示一下，名字里带着个「枝」的谐音。答案就是荔枝，一骑红尘妃子笑，说的就是它。", 84),
]


def norm_len(s: str) -> int:
    return len(re.sub(r"[^\w\u4e00-\u9fff]", "", s))


def simhash64(text: str) -> int:
    """与 Kotlin TextNormalizer.simhash 完全一致：64 位 3-gram SimHash。"""
    t = re.sub(r"[^\w\u4e00-\u9fff]", "", text.lower())
    if len(t) < 3:
        return zlib.crc32(t.encode("utf-8"))
    weights = [0] * 64
    mask = (1 << 64) - 1
    base = 1125899906842597
    prime = 1099511628211
    for i in range(len(t) - 2):
        hv = base
        for ch in t[i:i + 3]:
            hv = ((hv ^ ord(ch)) * prime) & mask
        for b in range(64):
            if hv & (1 << b):
                weights[b] += 1
            else:
                weights[b] -= 1
    sig = 0
    for b in range(64):
        if weights[b] > 0:
            sig |= (1 << b)
    return sig


def hamming(a: int, b: int) -> int:
    return bin(a ^ b).count("1")


_SIGS = deque(maxlen=400)
_SIGS_LOCK = threading.Lock()
_LOG_LOCK = threading.Lock()


def append_log(obj: dict):
    path = os.environ.get("YS_MOCK_LOG")
    if not path:
        return
    obj = dict(obj)
    obj["ts"] = round(time.time(), 3)
    with _LOG_LOCK:
        with open(path, "a", encoding="utf-8") as f:
            f.write(json.dumps(obj, ensure_ascii=False) + "\n")


def parse_range(length_range: str, category: str) -> tuple[int, int]:
    m = re.search(r"(\d+)\s*[-–~]\s*(\d+)", length_range or "")
    if m:
        return int(m.group(1)), int(m.group(2))
    deep = {"poetry", "history", "gourd-culture", "aesthetics"}
    medium = {"craft", "thoughts", "nostalgia", "warm", "gourd-craft", "work-story"}
    if category in deep:
        return 700, 1200
    if category in medium:
        return 500, 900
    if category == "dialogue":
        return 450, 900
    if category == "jokes":
        return 150, 350
    if category == "riddles":
        return 80, 200
    return 400, 800


def _story_text(r: random.Random, theme: str, target: int, lo: int, hi: int) -> str:
    out = []
    n = 0
    if theme:
        openers = [
            f"今天咱们就围绕「{theme}」这个主题，好好聊一聊。",
            f"提起「{theme}」，可能每个人心里都有不一样的画面，今晚咱们换个角度来聊聊。",
            f"聊到「{theme}」，我最近倒是有一些挺实在的感触，想跟你慢慢说一说。",
        ]
        s0 = r.choice(openers)
        out.append(s0)
        n += norm_len(s0)
    attempts = 0
    while (n < target or (lo and n < lo + 14)) and attempts < 200 and (not hi or n < hi - 6):
        attempts += 1
        theme_part = f"说到{theme}，" if (theme and r.random() < 0.22) else ""
        s = theme_part + r.choice(D) + "，" + r.choice(A) + "，" + r.choice(B) + "总会让我想起" + r.choice(C) + "。" + r.choice(E) + "。"
        out.append(s)
        n += norm_len(s)
    text = "".join(out)
    if lo and n < lo:
        # 极窄区间兜底：补一段短句到区间内
        pads = ["这一点说起来简单，真正落到每天的日常里，却需要耐心和一点温柔。", "愿你听完这一段，心里能多一分安定，也能把眼前的日子过得更有滋味。"]
        for p in pads:
            if n >= lo + 8 or (hi and n + norm_len(p) > hi):
                break
            out.append(p)
            n += norm_len(p)
    return "".join(out)


def _joke_text(r: random.Random, theme: str, lo: int, hi: int, seq: int) -> str:
    out = []
    n = 0
    if theme and theme != "笑话":
        s0 = f"今天咱们来个「{theme}」专场，保证都是新鲜的段子，笑一笑十年少。"
        out.append(s0)
        n += norm_len(s0)
    idxs = list(range(len(JOKE_CORE)))
    r.shuffle(idxs)
    k = 0
    while (n < lo + 25 or len(out) < 2) and (not hi or n + 75 <= hi) and k < len(idxs):
        body, _ = JOKE_CORE[idxs[k]]
        k += 1
        s = body.replace("{{n}}", str(3 + (seq % 27)))
        out.append(s)
        n += norm_len(s)
    return "".join(out)


def _riddle_text(r: random.Random, theme: str, lo: int, hi: int, seq: int) -> str:
    out = []
    n = 0
    idxs = list(range(len(RIDDLE_CORE)))
    r.shuffle(idxs)
    k = 0
    while (n < lo + 12 or len(out) < 1) and (not hi or n + 70 <= hi) and k < len(idxs):
        s = RIDDLE_CORE[idxs[k]][0]
        k += 1
        out.append(s)
        n += norm_len(s)
    # 谜面若超出 hi 则尽量截到上一个句号（仍须 >= lo）
    if hi and n > hi and out:
        joined = "".join(out)
        cut = joined.rfind("。")
        if cut > 0 and norm_len(joined[:cut + 1]) >= lo:
            return joined[:cut + 1]
    return "".join(out)


def make_item(req: dict, i: int, seq: int) -> tuple[dict, int]:
    category = req.get("categoryId") or "poetry"
    theme = (req.get("theme") or "").strip()
    lo, hi = parse_range(req.get("lengthRange") or "", category)
    target = (lo + hi) // 2
    best = None
    best_min_h = -1
    with _SIGS_LOCK:
        seen = list(_SIGS)
    for attempt in range(40):
        seed = f"{theme}|{category}|{time.time_ns()}|{seq}|{i}|{attempt}"
        r = random.Random(zlib.crc32(seed.encode("utf-8")))
        if category == "jokes":
            sp = _joke_text(r, theme, lo, hi, seq + i + attempt)
        elif category == "riddles":
            sp = _riddle_text(r, theme, lo, hi, seq + i + attempt)
        else:
            sp = _story_text(r, theme, target, lo, hi)
        if os.environ.get("YS_MOCK_DIALOGUE"):
            sp = "隔壁的老周凑过来看了一眼，说：“你这手艺，比上个月强多了。”" + sp
        L = norm_len(sp)
        sig = simhash64(sp)
        mh = min((hamming(sig, s) for s in seen), default=64)
        # 长度必须落在 [lo, hi]（留 2 字余量给 App 的 normalize 差异）且相似度距离尽量大
        len_ok = (lo <= L <= hi)
        score = mh + (100 if len_ok else -200)
        if best is None or score > best[0]:
            best = (score, sp, sig, mh, L)
        if len_ok and mh > 4 and mh >= 8:
            break
        if len_ok and mh > 4 and attempt >= 20:
            break
    _, sp, sig, mh, L = best
    with _SIGS_LOCK:
        _SIGS.append(sig)
    if category == "jokes":
        title = (f"{theme}·冷笑话" if theme and theme != "笑话" else "今晚冷笑话") + f"第{(seq + i) % 900 + 1}则"
    elif category == "riddles":
        title = f"睡前猜一猜·第{(seq + i) % 900 + 1}题"
    else:
        title = (f"{theme}·夜话" if theme else (req.get("sourceTitle") or "灯下闲聊")) + f"·第{(seq + i) % 900 + 1}篇"
    if req.get("sourceTitle") and not theme:
        title = req["sourceTitle"] + f"·聊聊{seq % 100}"
    item = {
        "title": title,
        "displayText": req.get("sourceText") or title,
        "speechText": sp,
        "tags": ["模拟生成"] + ([theme] if theme else []),
        "emotion": "温暖",
        "estimatedSeconds": max(10, L // 4),
        "segments": [],
        "factClaims": [],
        "soundScript": {"categoryId": category, "voiceProfileId": "", "delivery": {"emotion": "温暖", "intensity": 0.6, "style": "", "pace": 1.0},
                        "segments": [{"type": "speech", "text": sp, "emotion": None, "emphasis": [], "paralinguistic": None}]},
    }
    return item, mh


class H(BaseHTTPRequestHandler):
    _stalled = False
    _seq = 0
    _seq_lock = threading.Lock()

    def log_message(self, fmt, *args):
        sys.stderr.write("[mock-llm] " + (fmt % args) + "\n")
        sys.stderr.flush()

    def _sse(self, body: dict):
        content = body["choices"][0]["message"]["content"]
        model = body.get("model") or "mock"
        n = len(content)
        pieces = [content[i * n // 4:(i + 1) * n // 4] for i in range(4)]
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Connection", "close")
        self.end_headers()
        self.close_connection = True
        stall = float(os.environ.get("YS_MOCK_STREAM_STALL_MS") or 0)
        if os.environ.get("YS_MOCK_STREAM_STALL_ONCE") and H._stalled:
            stall = 0
        for i, piece in enumerate(pieces):
            if i == 2 and stall > 0:
                H._stalled = True
                self.log_message("stream stall %.0f ms", stall)
                time.sleep(stall / 1000.0)
            chunk = {"id": "mock", "object": "chat.completion.chunk", "model": model, "choices": [{"index": 0, "delta": {"content": piece}, "finish_reason": None}]}
            try:
                self.wfile.write(("data: " + json.dumps(chunk, ensure_ascii=False) + "\n\n").encode("utf-8"))
                self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError):
                self.log_message("client closed stream early (cancel)")
                return
            time.sleep(0.05)
        usage = body.get("usage") or {}
        last = {"id": "mock", "object": "chat.completion.chunk", "model": model, "choices": [{"index": 0, "delta": {}, "finish_reason": "stop"}],
                "usage": {"prompt_tokens": usage.get("prompt_tokens", 0), "completion_tokens": usage.get("completion_tokens", 0), "total_tokens": usage.get("total_tokens", 0)}}
        try:
            self.wfile.write(("data: " + json.dumps(last) + "\n\ndata: [DONE]\n\n").encode("utf-8"))
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError):
            return
        self.log_message("stream done pieces=%d", len(pieces))

    def _json(self, code: int, body: dict):
        if getattr(self, "_stream", False) and code == 200 and "choices" in body and not getattr(self, "_anthropic", False):
            self._sse(body)
            return
        if getattr(self, "_anthropic", False) and code == 200 and "choices" in body:
            usage = body.get("usage") or {}
            body = {
                "id": "msg_mock", "type": "message", "role": "assistant", "model": body.get("model") or "mock",
                "content": [{"type": "text", "text": body["choices"][0]["message"]["content"]}],
                "stop_reason": "end_turn",
                "usage": {"input_tokens": usage.get("prompt_tokens", 0), "output_tokens": usage.get("completion_tokens", 0)},
            }
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def do_GET(self):
        if self.path.rstrip("/").endswith("/models"):
            self._json(200, {"object": "list", "data": [{"id": "mock-explain-1"}, {"id": "mock-flash"}]})
            return
        self._json(200, {"ok": True, "model": "mock-explain-1"})

    def do_POST(self):
        raw = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        delay = float(os.environ.get("YS_MOCK_DELAY_MS") or 0)
        if delay > 0:
            time.sleep(delay / 1000.0)
        self._stream = False
        self._anthropic = False
        try:
            req = json.loads(raw)
            self._stream = bool(req.get("stream"))
        except Exception:
            self._json(400, {"error": {"message": "bad json"}})
            return
        self._anthropic = self.path.rstrip("/").endswith("/messages")
        if self._anthropic:
            src = req
            msgs = [{"role": "system", "content": src.get("system") or ""}] if src.get("system") else []
            msgs += [m for m in src.get("messages", []) if m.get("role") in ("user", "assistant")]
            req = {"model": src.get("model"), "messages": msgs, "stream": src.get("stream")}
        user = ""
        for m in reversed(req.get("messages", [])):
            if m.get("role") == "user":
                user = m.get("content") or ""
                break
        system = ""
        for m in req.get("messages", []):
            if m.get("role") == "system":
                system = m.get("content") or ""
                break

        def reply_obj(payload: dict, tok: int = 1000):
            self._json(200, {"id": "mock", "model": req.get("model") or "mock",
                             "choices": [{"index": 0, "message": {"role": "assistant", "content": json.dumps(payload, ensure_ascii=False)}, "finish_reason": "stop"}],
                             "usage": {"prompt_tokens": 900, "completion_tokens": tok, "total_tokens": 900 + tok}})

        if "请给出今天的主题" in user:
            reply_obj({"theme": "年末收尾：把这一年做过的东西摆一摆", "reason": "快到年底，观众也在复盘，容易有共鸣", "goal": "听完想把自己今年的作品也整理一下"}, 80)
            return
        if "请建议 3 个不与已有栏目重复的新栏目" in user:
            cats = [
                {"name": "夜话手记", "description": "夜深时的一段手记，写给还没睡的人", "style": "慢而轻，像灯下聊天", "purpose": "让人听完心里松一点", "tone": "温柔、不说教", "example": "今晚想跟你聊一件很小的事。", "music": "轻音乐"},
                {"name": "老行当", "description": "一门老手艺背后的讲究与人", "style": "叙事、带点好奇", "purpose": "长点见识，也记住手艺人的名字", "tone": "平实、有温度", "example": "这门手艺，现在会的人不多了。", "music": "古风"},
                {"name": "一问一答", "description": "观众常问的问题，一条讲透一个", "style": "直接、有条理", "purpose": "听完就能用上", "tone": "亲切、耐心", "example": "有人问我，刚开始该从哪儿下手？", "music": "轻音乐"},
            ]
            reply_obj({"categories": cats}, 300)
            return
        if "知识库助理" in system:
            reply_obj({"title": "葫芦烙画怕温度太高", "content": "我做了八年葫芦烙画，最怕新手把温度调太高，葫芦会焦。我的做法是先在边角试一下温度，再往主体上烙。", "category": "method"}, 90)
            return
        if "请给出这个栏目的规则" in user:
            reply_obj({"purpose": "让观众听完能带走一个能用上的小常识", "defaultLength": "500-900", "tone": "像老朋友聊天，温和不说教", "pace": "中速", "voiceHint": "偏暖的中音，不端着", "musicHint": "轻音乐", "originalRatio": "八成自己写，两成引用出处", "factRule": "讲不清就说要查，不编数字和承诺", "forbidden": "医疗建议、贬低同行", "example": "今天这个事，好多人第一步就做错了。"}, 120)
            return
        if "编排一张节目方案" in system or "可用栏目：" in user:
            cats = re.findall(r"- ([\w-]+)：(.+)", user)
            picks = cats[:3] or [("story", "故事")]
            segs = [{"categoryId": cid, "unit": "COUNT", "value": 3, "gapSeconds": 2, "orderMode": "SMART"} for cid, _ in picks]
            reply_obj({"name": "轻松故事档", "description": "按一句话生成的模拟方案", "segments": segs}, 200)
            return

        # 生成 / 扩写 / 改稿 JSON 模式
        try:
            u = json.loads(user)
        except Exception:
            u = {}
        fail_mode = os.environ.get("YS_MOCK_FAIL_MODE") or "none"
        if fail_mode == "timeout":
            time.sleep(30)

        with H._seq_lock:
            H._seq += 1
            seq = H._seq

        if u.get("item") and isinstance(u["item"], dict):
            it = u["item"]
            old_sp = it.get("speechText") or ""
            category = "thoughts"
            lo, hi = parse_range(req.get("lengthRange") or "", category)
            extra = _story_text(random.Random(time.time_ns()), "", max(lo + 40, norm_len(old_sp) + 80), lo, hi)
            sp = old_sp + extra
            L = norm_len(sp)
            sig = simhash64(sp)
            with _SIGS_LOCK:
                mh = min((hamming(sig, s) for s in _SIGS), default=64)
                _SIGS.append(sig)
            one = dict(it)
            one["speechText"] = sp
            one["soundScript"] = {"categoryId": category, "voiceProfileId": "", "delivery": {"emotion": "温暖", "intensity": 0.6, "style": "", "pace": 1.0},
                                  "segments": [{"type": "speech", "text": sp, "emotion": None, "emphasis": [], "paralinguistic": None}]}
            append_log({"kind": "expand", "normLen": L, "minHamming": mh})
            self.log_message("expand normLen=%d minHamming=%d", L, mh)
            reply_obj({"schemaVersion": 1, "items": [one]})
            return

        r = u.get("request") or {}
        category = r.get("categoryId") or "poetry"
        count = int(r.get("count") or 3)  # GenerationRequest.count 默认 3
        theme = (r.get("theme") or "").strip()
        lr = r.get("lengthRange") or ""
        lo, hi = parse_range(lr, category)
        items = []
        mhs = []
        lens = []
        for i in range(max(1, min(count, 4))):
            item, mh = make_item(r, i, seq * 10)
            if fail_mode == "bad_json":
                # 直接输出非 JSON 文本（SSE 模式下也走 _sse 发非 JSON content）
                append_log({"kind": "generate", "categoryId": category, "theme": theme, "failMode": fail_mode})
                self._json(200, {"id": "mock", "model": req.get("model") or "mock",
                                 "choices": [{"index": 0, "message": {"role": "assistant", "content": "抱歉，这次没写好"}, "finish_reason": "stop"}],
                                 "usage": {"prompt_tokens": 100, "completion_tokens": 20, "total_tokens": 120}})
                return
            if fail_mode == "short":
                sp = "太短了。"
                item["speechText"] = sp
                item["soundScript"]["segments"][0]["text"] = sp
            items.append(item)
            mhs.append(mh)
            lens.append(norm_len(item["speechText"]))
        sys_has_theme = (theme in system) if theme else None
        append_log({"kind": "generate", "categoryId": category, "theme": theme, "count": count,
                    "produced": len(items), "lengthRange": [lo, hi], "lengths": lens,
                    "minHamming": min(mhs) if mhs else 64, "systemHasTheme": sys_has_theme,
                    "stream": self._stream, "duoHost": bool(r.get("duoHost"))})
        self.log_message("generate cat=%s theme=%r n=%d lens=%s minH=%s sysTheme=%s stream=%s",
                         category, theme, len(items), lens, min(mhs) if mhs else 64, sys_has_theme, self._stream)
        reply_obj({"schemaVersion": 1, "items": items})


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 and not sys.argv[1].startswith("-") else 8787
    Server(("127.0.0.1", port), H).serve_forever()
