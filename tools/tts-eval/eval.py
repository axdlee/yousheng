#!/usr/bin/env python3
"""POC-09 轻量 TTS 评测（Mac 端，sherpa-onnx 与 App 内 AAR 同一运行时）。
用法：uv run tools/tts-eval/eval.py <engine> [num_threads]
  engine = zipvoice | matcha
输出：docs/testing/evidence/poc09/<engine>/<voice>-<text-id>.wav + 终端 Markdown 表
"""
import sys, time, os, resource, math
import numpy as np
import soundfile as sf
import sherpa_onnx

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
DL = os.path.join(ROOT, "models", "downloads", "poc09")
OUT = os.path.join(ROOT, "docs", "testing", "evidence", "poc09")
os.makedirs(OUT, exist_ok=True)

from texts import TEXTS  # noqa: E402

def rss_mb():
    return resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / (1024 * 1024)

def read_prompt(path):
    refs = {}
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        if not line:
            continue
        wav, _, text = line.partition(" ")   # prompt.txt 格式：文件名 空格 参考文本
        refs[os.path.basename(wav)] = text.strip()
    return refs

def build_zipvoice(threads):
    d = os.path.join(DL, "sherpa-onnx-zipvoice-distill-int8-zh-en-emilia")
    m = sherpa_onnx.OfflineTtsZipvoiceModelConfig(
        tokens=os.path.join(d, "tokens.txt"),
        encoder=os.path.join(d, "encoder.int8.onnx"),
        decoder=os.path.join(d, "decoder.int8.onnx"),
        vocoder=os.path.join(DL, "vocos_24khz.onnx"),
        data_dir=os.path.join(d, "espeak-ng-data"),
        lexicon=os.path.join(d, "lexicon.txt"),
    )
    cfg = sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(zipvoice=m, num_threads=threads, provider="cpu"), max_num_sentences=1, silence_scale=0.2)
    return d, sherpa_onnx.OfflineTts(cfg)

def build_matcha(threads):
    d = os.path.join(DL, "matcha-icefall-zh-baker")
    m = sherpa_onnx.OfflineTtsMatchaModelConfig(
        acoustic_model=os.path.join(d, "model-steps-3.onnx"),
        vocoder=os.path.join(DL, "vocos-22khz-univ.onnx"),
        tokens=os.path.join(d, "tokens.txt"),
        lexicon=os.path.join(d, "lexicon.txt"),
        dict_dir=os.path.join(d, "dict"),
    )
    cfg = sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(matcha=m, num_threads=threads, provider="cpu"), max_num_sentences=1)
    return d, sherpa_onnx.OfflineTts(cfg)

def main():
    engine = sys.argv[1] if len(sys.argv) > 1 else "zipvoice"
    threads = int(sys.argv[2]) if len(sys.argv) > 2 else 4
    out = os.path.join(OUT, engine)
    os.makedirs(out, exist_ok=True)
    t0 = time.time()
    if engine == "zipvoice":
        d, tts = build_zipvoice(threads)
    else:
        d, tts = build_matcha(threads)
    load_s = time.time() - t0
    rss0 = rss_mb()
    print(f"[{engine}] load {load_s:.2f}s sampleRate={tts.sample_rate} numSpeakers={tts.num_speakers} threads={threads} rss_after_load={rss0:.0f}MB")
    rows = []
    if engine == "zipvoice":
        refs = read_prompt(os.path.join(d, "test_wavs", "prompt.txt"))
        voices = ["leijun-1.wav", "news-female.wav", "news-female-2.wav"]
        for v in voices:
            w, sr = sf.read(os.path.join(d, "test_wavs", v), dtype="float32")
            if w.ndim > 1:
                w = w[:, 0]
            for tid, text in TEXTS.items():
                gen = sherpa_onnx.GenerationConfig()
                gen.reference_audio = w
                gen.reference_sample_rate = sr
                gen.reference_text = refs.get(v, "")
                gen.num_steps = 4
                gen.extra = {"min_char_in_sentence": "10"}
                t1 = time.time()
                wav = tts.generate(text, config=gen)
                wall = time.time() - t1
                if len(wav.samples) == 0:
                    print(f"  {v[:-4]:14s} {tid:7s} 生成失败（空音频）"); rows.append((v, tid, 0, wall, 0, 0)); continue
                dur = len(wav.samples) / wav.sample_rate
                path = os.path.join(out, f"{v[:-4]}-{tid}.wav")
                peak = float(np.max(np.abs(np.asarray(wav.samples)))) if len(wav.samples) else 0.0
                # 原始输出峰值常 >1.0（会削波）：写文件前统一归一到 -1 dBFS，试听只评音色与表达
                samples = np.asarray(wav.samples, dtype=np.float32)
                out_samples = samples * (0.891 / peak) if peak > 0.891 else samples
                sf.write(path, out_samples, wav.sample_rate, subtype="PCM_16")
                rows.append((v, tid, dur, wall, wall / dur if dur else 0, peak))
                print(f"  {v[:-4]:14s} {tid:7s} dur={dur:6.2f}s wall={wall:6.2f}s rtf={wall/dur:5.3f} peak={peak:.2f}")
    else:
        sid = 0
        for tid, text in TEXTS.items():
            t1 = time.time()
            wav = tts.generate(text, sid=sid, speed=1.0)
            wall = time.time() - t1
            dur = len(wav.samples) / wav.sample_rate
            path = os.path.join(out, f"baker-{tid}.wav")
            sf.write(path, wav.samples, wav.sample_rate, subtype="PCM_16")
            rows.append(("baker", tid, dur, wall, wall / dur if dur else 0, float(np.max(np.abs(wav.samples)))))
            print(f"  baker {tid:7s} dur={dur:6.2f}s wall={wall:6.2f}s rtf={wall/dur:5.3f}")
    rss1 = rss_mb()
    print(f"[{engine}] maxRSS={rss1:.0f}MB")
    print("\n| 音色 | 文本 | 时长 s | 耗时 s | RTF(Mac M4 {th}线程) |".format(th=threads))
    print("|---|---|---|---|---|")
    for r in rows:
        print(f"| {r[0]} | {r[1]} | {r[2]:.2f} | {r[3]:.2f} | {r[4]:.3f} |")

if __name__ == "__main__":
    main()
