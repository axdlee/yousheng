
#!/usr/bin/env python3
"""ZipVoice 精度/版本对比（Mac 端，sherpa-onnx 2.0.4）。
用法：uv run --project tools/tts-eval python tools/tts-eval/eval_zipvoice_variants.py <variant> [threads]
  variant = distill-fp32（4 步） | original-fp32（8 步，原版非蒸馏）
输出：docs/testing/evidence/poc09/zipvoice/<variant>-<voice>-<tid>.wav + 终端表
"""
import sys, time, os, resource
import numpy as np
import soundfile as sf
import sherpa_onnx
sys.path.insert(0, os.path.dirname(__file__))
from texts import TEXTS

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
DL = os.path.join(ROOT, "models", "downloads", "poc09")
OUT = os.path.join(ROOT, "docs", "testing", "evidence", "poc09", "zipvoice")
os.makedirs(OUT, exist_ok=True)
VARIANTS = {
    "distill-fp32": ("sherpa-onnx-zipvoice-distill-fp32-zh-en-emilia", "encoder.onnx", "decoder.onnx", 4),
    "original-fp32": ("sherpa-onnx-zipvoice-zh-en-emilia", "encoder.onnx", "decoder.onnx", 8),
}

def rss_mb():
    return resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / (1024 * 1024)

def read_prompt(path):
    refs = {}
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        if line:
            wav, _, text = line.partition(" ")
            refs[os.path.basename(wav)] = text.strip()
    return refs

def main():
    variant = sys.argv[1]
    threads = int(sys.argv[2]) if len(sys.argv) > 2 else 4
    dname, enc, dec, steps = VARIANTS[variant]
    d = os.path.join(DL, dname)
    files = sorted(os.listdir(d))
    enc = enc if enc in files else [f for f in files if f.startswith("encoder")][0]
    dec = dec if dec in files else [f for f in files if f.startswith("decoder")][0]
    m = sherpa_onnx.OfflineTtsZipvoiceModelConfig(
        tokens=os.path.join(d, "tokens.txt"), encoder=os.path.join(d, enc), decoder=os.path.join(d, dec),
        vocoder=os.path.join(DL, "vocos_24khz.onnx"), data_dir=os.path.join(d, "espeak-ng-data"), lexicon=os.path.join(d, "lexicon.txt"))
    t0 = time.time()
    tts = sherpa_onnx.OfflineTts(sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(zipvoice=m, num_threads=threads, provider="cpu"), max_num_sentences=1, silence_scale=0.2))
    print(f"[{variant}] files={files} load={time.time()-t0:.2f}s steps={steps} threads={threads} rss_after_load={rss_mb():.0f}MB")
    refs = read_prompt(os.path.join(d, "test_wavs", "prompt.txt"))
    rows = []
    for v in ["leijun-1.wav", "news-female.wav"]:
        w, sr = sf.read(os.path.join(d, "test_wavs", v), dtype="float32")
        if w.ndim > 1: w = w[:, 0]
        for tid, text in TEXTS.items():
            g = sherpa_onnx.GenerationConfig()
            g.reference_audio = w; g.reference_sample_rate = sr; g.reference_text = refs.get(v, "")
            g.num_steps = steps; g.extra = {"min_char_in_sentence": "10"}
            t1 = time.time(); wav = tts.generate(text, config=g); wall = time.time() - t1
            if not len(wav.samples):
                print(f"  {v} {tid} 空音频"); continue
            dur = len(wav.samples) / wav.sample_rate
            s = np.asarray(wav.samples, dtype=np.float32); peak = float(np.max(np.abs(s)))
            if peak > 0.891: s = s * (0.891 / peak)
            sf.write(os.path.join(OUT, f"{variant}-{v[:-4]}-{tid}.wav"), s, wav.sample_rate, subtype="PCM_16")
            rows.append((v[:-4], tid, dur, wall, wall / dur, peak))
            print(f"  {v[:-4]:13s} {tid:7s} dur={dur:6.2f}s wall={wall:6.2f}s rtf={wall/dur:5.3f} peak={peak:.2f}")
    print(f"[{variant}] maxRSS={rss_mb():.0f}MB")

if __name__ == "__main__":
    main()
