#!/usr/bin/env python3
"""有声小筑「模拟 LLM」：返回合法的解读式播讲稿 JSON。
用途：没有模型 Key 的环境（模拟器 / CI）跑通 App → LLM → 校验入库 的真实链路。仅测试，不进仓库产物。
运行：python3 tools/testing/mock-llm.py [端口]   设备侧 AI 设置填 http://127.0.0.1:<端口>（先 adb reverse tcp:<端口> tcp:<端口>）
请求体 stream:true 时回 OpenAI SSE 流（验证 ADR 0014 流式与 90 s 卡住检测）；YS_MOCK_STREAM_STALL_MS=120000 可让流在中途卡住。
"""
import json
import os
import re
import random
import sys
import time
import zlib
from http.server import BaseHTTPRequestHandler, HTTPServer

A = ["加班回家的夜里", "等孩子睡着的间隙", "周末清早的菜市场", "下班挤地铁的时候", "一个人吃晚饭时", "收拾工作台的午后", "失眠的凌晨三点", "下雨天堵在路上了"]
B = ["那句诗", "这句词", "这段话", "这个画面", "那一句", "这行字", "那个词", "这句话"]
C = ["心里最软的那一处", "很多年前的自己", "小时候的外婆家", "刚入行时的那股劲", "某个再也回不去的夏天", "桌上那盏还没干的灯", "手机里很久没删的旧照片", "一句一直没说出口的谢谢"]
D = ["你有没有过这种时候", "说真的", "你猜怎么着", "我常想", "后来才明白", "现在回头看", "很奇怪", "不知为什么"]
E = ["日子是过出来的，不是想出来的", "慢一点也没关系，手上的活不会骗人", "把一件事做到自己心里过得去，就够了", "人到了某个年纪，才读懂从前跳过的那几行", "我们都在等一个不着急的晚上", "把手头这一件做好，明天自然有明天的活", "有些快乐很小，但它真的撑过很多难熬的日子", "灯亮着，就还有人愿意听你说下去"]


def speech(seed: str, target: int) -> str:
    """按种子生成 target 字左右的口语稿：同一底稿结果稳定，不同底稿之间用词组合不同，过得了近似去重。"""
    r = random.Random(zlib.crc32(seed.encode("utf-8")))
    out, n = [], 0
    # YS_MOCK_DIALOGUE=1：稿子开头放一句叙事对白（某某说：“…”），验证播放时引号对白走「对话第二音色」（DialogueSplitter）
    if os.environ.get("YS_MOCK_DIALOGUE"):
        d = "隔壁的老周凑过来看了一眼，说：" + r.choice(["“你这手艺，比上个月强多了。”", "“今晚这盏灯，比哪天都亮。”", "“慢一点没关系，线走直了就行。”"])
        out.append(d)
        n += len([c for c in d if c not in "，。“”"])
    while n < target:
        s = r.choice(D) + "，" + r.choice(A) + "，" + r.choice(B) + "总会让我想起" + r.choice(C) + "。" + r.choice(E) + "。"
        out.append(s)
        n += len([c for c in s if c not in "，。"])
    return "".join(out)


class H(BaseHTTPRequestHandler):
    _stalled = False

    def log_message(self, fmt, *args):
        sys.stderr.write("[mock-llm] " + (fmt % args) + "\n")

    def _sse(self, body: dict):
        # OpenAI 流式（ADR 0014 验证用）：正文切成 4 块 delta，末块带 usage，再 [DONE]。
        # YS_MOCK_STREAM_STALL_MS=120000：发完第 2 块后停住，模拟服务端卡住 → App 应在 90 s 读超时后报「网络错误（已收到 N 字后中断）」并重试
        content = body["choices"][0]["message"]["content"]
        model = body.get("model") or "mock"
        # 按 4 段连续切块（不是跨步切片），拼回来必须等于原文
        n = len(content)
        pieces = [content[i * n // 4:(i + 1) * n // 4] for i in range(4)]
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        stall = float(os.environ.get("YS_MOCK_STREAM_STALL_MS") or 0)
        # YS_MOCK_STREAM_STALL_ONCE=1：只卡第一次请求，重试那次正常 → 验证 App 的 90 s 卡住检测 + 重试成功
        if os.environ.get("YS_MOCK_STREAM_STALL_ONCE") and H._stalled:
            stall = 0
        for i, piece in enumerate(pieces):
            if i == 2 and stall > 0:
                H._stalled = True
                self.log_message("stream stall %.0f ms", stall)
                time.sleep(stall / 1000.0)
            chunk = {"id": "mock", "object": "chat.completion.chunk", "model": model, "choices": [{"index": 0, "delta": {"content": piece}, "finish_reason": None}]}
            self.wfile.write(("data: " + json.dumps(chunk, ensure_ascii=False) + "\n\n").encode("utf-8"))
            self.wfile.flush()
            time.sleep(0.05)
        usage = body.get("usage") or {}
        last = {"id": "mock", "object": "chat.completion.chunk", "model": model, "choices": [{"index": 0, "delta": {}, "finish_reason": "stop"}],
                "usage": {"prompt_tokens": usage.get("prompt_tokens", 0), "completion_tokens": usage.get("completion_tokens", 0), "total_tokens": usage.get("total_tokens", 0)}}
        self.wfile.write(("data: " + json.dumps(last) + "\n\ndata: [DONE]\n\n").encode("utf-8"))
        self.wfile.flush()
        self.log_message("stream done pieces=%d", len(pieces))

    def _json(self, code: int, body: dict):
        if getattr(self, "_stream", False) and code == 200 and "choices" in body and not getattr(self, "_anthropic", False):
            self._sse(body)
            return
        # Anthropic Messages 格式：把 OpenAI 形状的回复包回 content[].text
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
        self.wfile.write(data)

    def do_GET(self):
        if self.path.rstrip("/").endswith("/models"):
            self.log_message("models")
            self._json(200, {"object": "list", "data": [{"id": "mock-explain-1"}, {"id": "mock-flash"}]})
            return
        self._json(200, {"ok": True, "model": "mock-explain-1"})

    def do_POST(self):
        raw = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        # 模拟真实云端耗时（验证后台作业 / 统一等待态用）：YS_MOCK_DELAY_MS=8000 启动
        delay = float(os.environ.get("YS_MOCK_DELAY_MS") or 0)
        if delay > 0:
            time.sleep(delay / 1000.0)
        self._stream = False
        try:
            req = json.loads(raw)
            self._stream = bool(req.get("stream"))
        except Exception:
            self._json(400, {"error": {"message": "bad json"}})
            return
        # Anthropic Messages 请求：system 在顶层、只有 user/assistant → 转成 OpenAI 形状走同一套分支
        self._anthropic = self.path.rstrip("/").endswith("/messages")
        if self._anthropic:
            src = req
            msgs = [{"role": "system", "content": src.get("system") or ""}] if src.get("system") else []
            msgs += [m for m in src.get("messages", []) if m.get("role") in ("user", "assistant")]
            req = {"model": src.get("model"), "messages": msgs}
        user = ""
        for m in reversed(req.get("messages", [])):
            if m.get("role") == "user":
                user = m.get("content") or ""
                break
        # 方案编排（PlanGenerator）：系统提示含「编排一张节目方案」，用户提示含「可用栏目：」列表 → 回 3 段方案
        system = ""
        for m in req.get("messages", []):
            if m.get("role") == "system":
                system = m.get("content") or ""
                break
        if "请给出今天的主题" in user:
            self.log_message("today_theme")
            self._json(200, {"id": "mock", "model": req.get("model") or "mock", "choices": [{"index": 0, "message": {"role": "assistant", "content": json.dumps({"theme": "年末收尾：把这一年做过的东西摆一摆", "reason": "快到年底，观众也在复盘，容易有共鸣", "goal": "听完想把自己今年的作品也整理一下"}, ensure_ascii=False)}}], "usage": {"prompt_tokens": 500, "completion_tokens": 80, "total_tokens": 580}})
            return

        if "请建议 3 个不与已有栏目重复的新栏目" in user:
            self.log_message("suggest_categories")
            cats = [
                {"name": "夜话手记", "description": "夜深时的一段手记，写给还没睡的人", "style": "慢而轻，像灯下聊天", "purpose": "让人听完心里松一点", "tone": "温柔、不说教", "example": "今晚想跟你聊一件很小的事。", "music": "轻音乐"},
                {"name": "老行当", "description": "一门老手艺背后的讲究与人", "style": "叙事、带点好奇", "purpose": "长点见识，也记住手艺人的名字", "tone": "平实、有温度", "example": "这门手艺，现在会的人不多了。", "music": "古风"},
                {"name": "一问一答", "description": "观众常问的问题，一条讲透一个", "style": "直接、有条理", "purpose": "听完就能用上", "tone": "亲切、耐心", "example": "有人问我，刚开始该从哪儿下手？", "music": "轻音乐"},
            ]
            self._json(200, {"id": "mock", "model": req.get("model") or "mock", "choices": [{"index": 0, "message": {"role": "assistant", "content": json.dumps({"categories": cats}, ensure_ascii=False)}}], "usage": {"prompt_tokens": 500, "completion_tokens": 300, "total_tokens": 800}})
            return

        if "知识库助理" in system:
            self.log_message("knowledge_draft")
            self._json(200, {"id": "mock", "model": req.get("model") or "mock", "choices": [{"index": 0, "message": {"role": "assistant", "content": json.dumps({"title": "葫芦烙画怕温度太高", "content": "我做了八年葫芦烙画，最怕新手把温度调太高，葫芦会焦。我的做法是先在边角试一下温度，再往主体上烙。", "category": "method"}, ensure_ascii=False)}}], "usage": {"prompt_tokens": 300, "completion_tokens": 90, "total_tokens": 390}})
            return
        if "请给出这个栏目的规则" in user:
            self.log_message("category_rule")
            self._json(200, {"id": "mock", "model": req.get("model") or "mock", "choices": [{"index": 0, "message": {"role": "assistant", "content": json.dumps({"purpose": "让观众听完能带走一个能用上的小常识", "defaultLength": "500-900", "tone": "像老朋友聊天，温和不说教", "pace": "中速", "voiceHint": "偏暖的中音，不端着", "musicHint": "轻音乐", "originalRatio": "八成自己写，两成引用出处", "factRule": "讲不清就说要查，不编数字和承诺", "forbidden": "医疗建议、贬低同行", "example": "今天这个事，好多人第一步就做错了。"}, ensure_ascii=False)}}], "usage": {"prompt_tokens": 600, "completion_tokens": 120, "total_tokens": 720}})
            return

        if "编排一张节目方案" in system or "可用栏目：" in user:

            cats = re.findall(r"- ([\w-]+)：(.+)", user)
            picks = cats[:3] or [("story", "故事")]
            segs = [{"categoryId": cid, "unit": "COUNT", "value": 3, "gapSeconds": 5, "orderMode": "SMART"} for cid, _ in picks]
            self.log_message("plan_generate picks=%s", [c for c, _ in picks])
            self._json(200, {"id": "mock", "model": req.get("model") or "mock", "choices": [{"index": 0, "message": {"role": "assistant", "content": json.dumps({"name": "轻松故事档", "description": "按一句话生成的模拟方案", "segments": segs}, ensure_ascii=False)}}], "usage": {"prompt_tokens": 600, "completion_tokens": 200, "total_tokens": 800}})
            return
        src_title, src_text, category, count = "未命名", "", "poetry", 1
        try:
            u = json.loads(user)
            r = u.get("request") or u.get("item") or {}
            src_title = r.get("sourceTitle") or src_title
            src_text = r.get("sourceText") or ""
            category = r.get("categoryId") or category
            count = int(r.get("count") or 1)
        except Exception:
            pass
        # 长度跟栏目规格走：诗词 700–1200，其余给 520–560 字（落在 500–900 内）
        target = 760 if category in ("poetry", "history", "gourd-culture", "aesthetics") else 540
        items = []
        for i in range(max(1, min(count, 4))):
            sp = speech(src_title + "#" + str(i) + ("#d2" if os.environ.get("YS_MOCK_DIALOGUE") else ""), target)
            items.append({
                "title": src_title + "·聊聊" + ("" if i == 0 else str(i + 1)),
                "displayText": src_text or src_title,
                # 对白模式换种子：否则与库里旧稿近似，会被去重拒绝
                "speechText": sp,
                "tags": ["解读"],
                "emotion": "温暖",
                "estimatedSeconds": target // 4,
                "segments": [],
                "factClaims": ["原作：" + src_title],
                "soundScript": {"categoryId": category, "voiceProfileId": "", "delivery": {"emotion": "温暖", "intensity": 0.6, "style": "", "pace": 1.0},
                                # 声音剧本带全文（真实模型会把整篇写进 segments；只给「开场」会让播放器只读两个字）
                                "segments": [{"type": "speech", "text": sp, "emotion": None, "emphasis": [], "paralinguistic": None}]},
            })
        self.log_message("chat category=%s count=%s source=%s", category, count, src_title)
        self._json(200, {"id": "mock", "model": req.get("model") or "mock", "choices": [{"index": 0, "message": {"role": "assistant", "content": json.dumps({"schemaVersion": 1, "items": items}, ensure_ascii=False)}, "finish_reason": "stop"}],
                         "usage": {"prompt_tokens": 900, "completion_tokens": 1000, "total_tokens": 1900}})


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8787
    HTTPServer(("127.0.0.1", port), H).serve_forever()