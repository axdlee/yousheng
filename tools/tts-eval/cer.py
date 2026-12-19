#!/usr/bin/env python3
"""POC-09 回环 CER：用 SenseVoice int8 识别各引擎合成音，与原文比对（客观「读错/漏字」指标）。
用法：uv run --project tools/tts-eval python tools/tts-eval/cer.py [engine ...]
"""
import sys, os, re, glob
import numpy as np
import soundfile as sf
import sherpa_onnx

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
ASR = os.path.join(ROOT, "models", "downloads", "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17")
EVID = os.path.join(ROOT, "docs", "testing", "evidence", "poc09")

sys.path.insert(0, os.path.dirname(__file__))
from eval import TEXTS  # noqa: E402

def norm(s):
    return re.sub(r"[^\w]", "", s)

def cer(ref, hyp):
    r, h = norm(ref), norm(hyp)
    if not r:
        return 1.0
    d = np.zeros((len(r) + 1, len(h) + 1), dtype=np.int32)
    d[:, 0] = np.arange(len(r) + 1); d[0, :] = np.arange(len(h) + 1)
    for i in range(1, len(r) + 1):
        for j in range(1, len(h) + 1):
            d[i, j] = min(d[i - 1, j] + 1, d[i, j - 1] + 1, d[i - 1, j - 1] + (r[i - 1] != h[j - 1]))
    return d[len(r), len(h)] / len(r)

def resample_to_16k(x, sr):
    if sr == 16000:
        return x
    t = np.arange(int(len(x) * 16000 / sr)) * (sr / 16000)
    return np.interp(t, np.arange(len(x)), x).astype(np.float32)

def main():
    engines = sys.argv[1:] or ["zipvoice", "matcha"]
    rec = sherpa_onnx.OfflineRecognizer.from_sense_voice(
        model=os.path.join(ASR, "model.int8.onnx"), tokens=os.path.join(ASR, "tokens.txt"),
        num_threads=4, use_itn=True, language="zh", debug=False)
    print("| 引擎 / 音色 | 文本 | CER | 识别结果（前 60 字） |")
    print("|---|---|---|---|")
    for eng in engines:
        for path in sorted(glob.glob(os.path.join(EVID, eng, "*.wav"))):
            base = os.path.basename(path)[:-4]
            voice, tid = base.rsplit("-", 1)
            x, sr = sf.read(path, dtype="float32")
            if x.ndim > 1:
                x = x[:, 0]
            s = rec.create_stream()
            s.accept_waveform(16000, resample_to_16k(x, sr))
            rec.decode_stream(s)
            text = s.result.text.strip()
            c = cer(TEXTS[tid], text)
            print(f"| {eng}/{voice} | {tid} | {c*100:.1f}% | {text[:60]} |")

if __name__ == "__main__":
    main()
