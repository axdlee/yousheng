#!/usr/bin/env python3
"""有声小筑「模拟云端 TTS」（仅本机测试用，不进 APK）：
用 macOS 自带 `say` 生成真实中文语音 WAV（24kHz / 单声道 / Int16），按文本+音色+语速 sha256 磁盘缓存。
用于模拟器跑通 PlaybackService → CloudTtsEngine → 合成入库 → ExoPlayer 真实播放 全链路。

运行：python3 tools/testing/mock-tts.py [端口，默认 8791]
  App 语音设置 → 云端好声音：baseUrl = http://127.0.0.1:8791/v1，先执行 adb reverse tcp:8791 tcp:8791
环境变量：
  YS_TTS_LOG=<path.jsonl>   记录每次合成请求（text 长度、是否命中缓存、耗时、时长 ms）
  YS_TTS_CACHE=<dir>        WAV 缓存目录（默认 /tmp/ys-mock-tts-cache）
  YS_TTS_VOICE=<name>       macOS say 的声音（默认 Tingting）
  YS_TTS_RATE=<wpm>         语速词/分（默认 170；可设大值加快出音）
  YS_TTS_FAIL_MODE=always   设置后恒返回 HTTP 500，用于验证云端 TTS 故障降级到本地引擎
  YS_TTS_CTRL_FILE=<path> 运行时慢响应控文件（默认 /tmp/ys-mock-tts-ctrl.json）：{"slowMatch":"子串","slowSec":秒} 命中文本在抢锁前 sleep（不占 _LOCK，不阻塞其它请求），用于验证慢合成期间跳过/插播不卡死
"""
import hashlib
import json
import os
import subprocess
import sys
import threading
import time
import wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CACHE_DIR = os.environ.get("YS_TTS_CACHE") or "/tmp/ys-mock-tts-cache"
os.makedirs(CACHE_DIR, exist_ok=True)
_LOCK = threading.Lock()
_LOG_LOCK = threading.Lock()


def log_req(obj: dict):
    path = os.environ.get("YS_TTS_LOG")
    if not path:
        return
    obj = dict(obj)
    obj["ts"] = round(time.time(), 3)
    with _LOG_LOCK:
        with open(path, "a", encoding="utf-8") as f:
            f.write(json.dumps(obj, ensure_ascii=False) + "\n")


class H(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        sys.stderr.write("[mock-tts] " + (fmt % args) + "\n")
        sys.stderr.flush()

    def _send(self, code: int, data: bytes, ctype: str):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def do_GET(self):
        if self.path.rstrip("/").endswith("/audio/voice/list"):
            self._send(200, b'{"result":[]}', "application/json; charset=utf-8")
            return
        self._send(200, b'{"ok":true}', "application/json; charset=utf-8")

    def do_POST(self):
        if not self.path.rstrip("/").endswith("/audio/speech"):
            self._send(404, b'{"error":"not found"}', "application/json")
            return
        if os.environ.get("YS_TTS_FAIL_MODE") == "always":
            self._send(500, json.dumps({"error": {"message": "mock tts forced failure"}}).encode("utf-8"), "application/json")
            return
        raw = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        t0 = time.time()
        try:
            body = json.loads(raw)
        except Exception:
            self._send(400, b'{"error":"bad json"}', "application/json")
            return
        text = (body.get("input") or "").strip()
        voice = str(body.get("voice") or "")
        model = str(body.get("model") or "")
        speed = float(body.get("speed") or 1.0)
        if not text:
            self._send(400, b'{"error":"empty input"}', "application/json")
            return
        # 请求到达先落一条 start 日志（在慢响应 sleep 之前），供测试观察「在途合成」
        log_req({"event": "start", "chars": len(text), "preview": text[:24]})
        ctrl_file = os.environ.get("YS_TTS_CTRL_FILE") or "/tmp/ys-mock-tts-ctrl.json"
        try:
            if os.path.exists(ctrl_file):
                with open(ctrl_file, "r", encoding="utf-8") as cf:
                    ctrl = json.loads(cf.read() or "{}")
                sm = str(ctrl.get("slowMatch") or "")
                ss = float(ctrl.get("slowSec") or 0)
                if sm and ss > 0 and sm in text:
                    time.sleep(min(ss, 60.0))
        except Exception as e:
            self.log_message("slow ctrl read failed: %s", e)
        voice_name = os.environ.get("YS_TTS_VOICE") or "Tingting"
        base_rate = float(os.environ.get("YS_TTS_RATE") or 170)
        rate = int(max(80, min(320, base_rate * max(0.5, min(2.0, speed)))))
        key = hashlib.sha256(f"{voice_name}|{rate}|{model}|{voice}|{text}".encode("utf-8")).hexdigest()
        wav_path = os.path.join(CACHE_DIR, key + ".wav")

        cached = os.path.exists(wav_path) and os.path.getsize(wav_path) > 44
        if not cached:
            with _LOCK:
                if not (os.path.exists(wav_path) and os.path.getsize(wav_path) > 44):
                    tmp = wav_path + f".{threading.get_ident()}.tmp.wav"
                    try:
                        subprocess.run(
                            ["say", "-v", voice_name, "-r", str(rate), "--file-format=WAVE", "--data-format=LEI16@24000", "-o", tmp],
                            input=text.encode("utf-8"), check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=120,
                        )
                        os.replace(tmp, wav_path)
                    except Exception as e:
                        if os.path.exists(tmp):
                            os.remove(tmp)
                        self.log_message("say failed: %s", e)
                        self._send(500, json.dumps({"error": str(e)}).encode("utf-8"), "application/json")
                        return
        try:
            with wave.open(wav_path, "rb") as wf:
                dur_ms = int(wf.getnframes() * 1000 / wf.getframerate())
        except Exception:
            dur_ms = 0
        data = open(wav_path, "rb").read()
        ms = int((time.time() - t0) * 1000)
        log_req({"chars": len(text), "voice": voice, "model": model, "speed": speed, "cache": cached, "durMs": dur_ms, "ms": ms, "preview": text[:24]})
        self.log_message("speech chars=%d cache=%s durMs=%d ms=%d", len(text), cached, dur_ms, ms)
        self._send(200, data, "audio/wav")


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8791
    Server(("127.0.0.1", port), H).serve_forever()
