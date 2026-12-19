#!/usr/bin/env python3
"""POC-09 候选轻量 TTS 评测（Mac 端）：Suxin-Light（Piper VITS int8）、Pocket TTS 中文拼音版（FlowLM int8 + Mimi）。
用法：uv run --project tools/tts-eval/candidates python tools/tts-eval/candidates/eval_candidates.py <suxin|pocket> [threads]
输出：docs/testing/evidence/poc09/<engine>/<voice>-<text-id>.wav + 终端 Markdown 行（与 eval.py 同口径：峰值归一到 -1 dBFS）
"""
import sys, os, time, math, resource
import numpy as np
import soundfile as sf

ROOT = os.path.join(os.path.dirname(__file__), "..", "..", "..")
DL = os.path.join(ROOT, "models", "downloads", "poc09")
OUT = os.path.join(ROOT, "docs", "testing", "evidence", "poc09")
sys.path.insert(0, os.path.join(ROOT, "tools", "tts-eval"))
from texts import TEXTS  # noqa: E402

def rss_mb():
    return resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / (1024 * 1024)

def save(path, audio, sr):
    audio = np.asarray(audio, dtype=np.float32)
    peak = float(np.max(np.abs(audio))) if len(audio) else 0.0
    if peak > 0.891:
        audio = audio * (0.891 / peak)
    sf.write(path, audio, sr)
    return peak

def run_suxin(threads):
    d = os.path.join(DL, "suxin-light")
    sys.path.insert(0, d)
    from suxin_tts.synthesizer import SuxinTTS, SuxinTTSConfig
    t0 = time.time()
    tts = SuxinTTS.from_pretrained(d, intra_op_num_threads=threads)
    load_s = time.time() - t0
    print(f"[suxin] load {load_s:.2f}s sampleRate={tts.sample_rate} threads={threads} rss_after_load={rss_mb():.0f}MB")
    out = os.path.join(OUT, "suxin"); os.makedirs(out, exist_ok=True)
    rows = []
    for tid, text in TEXTS.items():
        t1 = time.time()
        audio = tts.synthesize_long(text)
        wall = time.time() - t1
        audio = np.asarray(audio, dtype=np.float32)
        dur = len(audio) / tts.sample_rate
        peak = save(os.path.join(out, f"default-{tid}.wav"), audio, tts.sample_rate)
        rows.append((f"suxin/default", tid, dur, wall, wall / dur if dur else 0, peak))
        print(f"| suxin/default | {tid} | {dur:.2f}s | {wall:.2f}s | {wall / dur if dur else 0:.3f} | {peak:.2f} | {rss_mb():.0f} MB |", flush=True)
    return rows

def run_pocket(threads, ref="Vivian.wav"):
    d = os.path.join(DL, "pocket-zh")
    sys.path.insert(0, d)
    import demo as pd
    from step_runtime import StepRuntime
    t0 = time.time()
    tok = pd.PinyinTokenizer(os.path.join(d, "tokens.txt"), os.path.join(d, "chn_jpn_yue_eng_ko_spectok.bpe.model"))
    ref_audio = pd.load_reference(os.path.join(d, ref))
    rt = StepRuntime(os.path.join(d, "step_onnx_int8"), intra_op_num_threads=threads)
    load_s = time.time() - t0
    print(f"[pocket] load {load_s:.2f}s sampleRate={rt.sample_rate} threads={threads} rss_after_load={rss_mb():.0f}MB")
    out = os.path.join(OUT, "pocket-zh"); os.makedirs(out, exist_ok=True)
    voice = ref[:-4]
    for tid, text in TEXTS.items():
        surfaces = tok.tokenize(text)
        ids = [tok.id_of_surface[s] for s in surfaces if s in tok.id_of_surface]
        cfg = rt.config
        max_frames = math.ceil((len(ids) / cfg.tokens_per_second_estimate + cfg.gen_seconds_padding) * cfg.frame_rate)
        t1 = time.time()
        audio = rt.synthesize(ids, ref_audio, max_frames=max_frames)
        wall = time.time() - t1
        audio = np.asarray(audio, dtype=np.float32)
        dur = len(audio) / rt.sample_rate
        peak = save(os.path.join(out, f"{voice}-{tid}.wav"), audio, rt.sample_rate)
        print(f"| pocket-zh/{voice} | {tid} | {dur:.2f}s | {wall:.2f}s | {wall / dur if dur else 0:.3f} | {peak:.2f} | {rss_mb():.0f} MB | {len(ids)} tok |", flush=True)

def main():
    engine = sys.argv[1] if len(sys.argv) > 1 else "suxin"
    threads = int(sys.argv[2]) if len(sys.argv) > 2 else 4
    if engine == "suxin":
        run_suxin(threads)
    else:
        run_pocket(threads)

if __name__ == "__main__":
    main()
