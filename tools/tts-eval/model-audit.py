#!/usr/bin/env python3
"""Mac 端模型可用性审计：用与手机逐字节相同的模型文件做 sherpa-onnx 合成，Paraformer 回识别算 CER，并算客观音质指标。

用法（仓库根目录）：uv run --with sherpa-onnx --with numpy python tools/tts-eval/model-audit.py
输出：docs/testing/evidence/<日期>/model-audit/*.wav + results.json
"""
import json, os, sys, time, wave, math, re
from pathlib import Path
import numpy as np
import sherpa_onnx

ROOT = Path(__file__).resolve().parents[2]
MODELS = ROOT / "models"
OUT = ROOT / "docs/testing/evidence" / time.strftime("%Y-%m-%d") / "model-audit"
OUT.mkdir(parents=True, exist_ok=True)
# 这版 pybind 构建的 OfflineTtsConfig 不暴露 num_threads/provider，线程数走 sherpa-onnx 默认；Mac 上的耗时本来也不代表手机
THREADS = "sherpa-onnx 默认"

TEXTS = [
    ("soak", "欢迎来到有声小筑。今天的葫芦里，装的是一首关于秋天的小诗。愿这只小葫芦，陪你慢慢过一个下午。"),
    ("long", "葫芦手作讲究的是慢工。选料要看皮质是否紧密，籽是否饱满；打磨的时候顺着纹路走，力道要匀，急不得。"),
    ("news", "今天的节目到这里就要结束了。感谢你的陪伴，我们明天晚上八点，不见不散。"),
]
PUNCT = re.compile(r"[\s，。！？、；：“”‘’（）,.!?;:\"'()-]")

def norm(s):
    return PUNCT.sub("", s)

def cer(ref, hyp):
    r, h = norm(ref), norm(hyp)
    # 标准编辑距离
    prev = list(range(len(h) + 1))
    for i, rc in enumerate(r, 1):
        cur = [i]
        for j, hc in enumerate(h, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (rc != hc)))
        prev = cur
    return prev[-1] / max(1, len(r)), r, h

def read_wav(path):
    with wave.open(str(path), "rb") as w:
        sr = w.getframerate()
        n = w.getnframes()
        raw = w.readframes(n)
        sw = w.getsampwidth()
        ch = w.getnchannels()
    x = np.frombuffer(raw, dtype=np.int16 if sw == 2 else np.int32).astype(np.float32)
    x /= 32768.0 if sw == 2 else 2147483648.0
    if w.getnchannels() > 1:
        x = x.reshape(-1, w.getnchannels()).mean(axis=1)
    return sr, x

def write_wav(path, sr, x):
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(sr)
        w.writeframes((np.clip(x, -1, 1) * 32767).astype(np.int16).tobytes())


def metrics(sr, x, wall_ms, chars):
    frame = int(sr * 0.02)
    n = len(x) // frame
    frames = x[: n * frame].reshape(n, frame) if n else x[:0]
    frms = np.sqrt((frames ** 2).mean(axis=1)) if n else np.array([0.0])
    db = 20 * np.log10(np.maximum(frms, 1e-6))
    dur = len(x) / sr
    peak = float(np.abs(x).max()) if len(x) else 0.0
    rms = float(np.sqrt((x ** 2).mean())) if len(x) else 0.0
    return {
        "sampleRate": sr, "durationSec": round(dur, 2), "wallMs": int(wall_ms), "rtf": round(wall_ms / 1000 / dur, 3) if dur else None,
        "peakDbfs": round(20 * math.log10(max(peak, 1e-6)), 1), "rmsDbfs": round(20 * math.log10(max(rms, 1e-6)), 1),
        "clipRatio": round(float((np.abs(x) >= 0.999).mean()), 5) if len(x) else None,
        "silenceRatio": round(float((db < -45).mean()), 3),
        "noiseFloorDb": round(float(np.percentile(db, 10)), 1),
        "charsPerSec": round(chars / dur, 2) if dur else None,
    }

def main():
    zipdir = MODELS / "zipvoice-distill-int8"
    poc = MODELS / "downloads/poc09"
    matcha = poc / "matcha-icefall-zh-baker"
    para = MODELS / "downloads/sherpa-onnx-paraformer-zh-small-2024-03-09"
    results = {"threads": THREADS, "sherpaOnnx": sherpa_onnx.__version__, "items": []}

    # 回识别器（与手机 ASR 主引擎同一个 Paraformer-Small int8）
    rec = sherpa_onnx.OfflineRecognizer.from_paraformer(
        paraformer=str(para / "model.int8.onnx"),
        tokens=str(para / "tokens.txt"), num_threads=2, provider="cpu")

    def run(name, tts, text, synth, ref_text=None):
        t0 = time.perf_counter()
        audio = synth()
        wall = (time.perf_counter() - t0) * 1000
        x = np.asarray(audio.samples, dtype=np.float32)
        sr = int(audio.sample_rate)
        wav = OUT / f"{name}.wav"
        write_wav(wav, sr, x)
        stream = rec.create_stream()
        stream.accept_waveform(sr, x)
        rec.decode_stream(stream)
        hyp = stream.result.text
        c, r, h = cer(text, hyp)
        m = metrics(sr, x, wall, len(norm(text)))
        m.update({"name": name, "chars": len(norm(text)), "hyp": hyp, "cer": round(c, 3)})
        print(json.dumps(m, ensure_ascii=False))
        results["items"].append(m)

    # ---- ZipVoice distill int8（零样本克隆，参考 = 模型包 test_wavs/leijun-1.wav）----
    psr, px = read_wav(zipdir / "test_wavs/leijun-1.wav")
    prompt_text = "那还是36年前, 1987年. 我呢考上了武汉大学的计算机系."
    for steps in (3, 4):
        tts = sherpa_onnx.OfflineTts(
            sherpa_onnx.OfflineTtsConfig(
                model=sherpa_onnx.OfflineTtsModelConfig(
                    zipvoice=sherpa_onnx.OfflineTtsZipvoiceModelConfig(
                        tokens=str(zipdir / "tokens.txt"), encoder=str(zipdir / "encoder.int8.onnx"),
                        decoder=str(zipdir / "decoder.int8.onnx"), vocoder=str(zipdir / "vocos_24khz.onnx"),
                        lexicon=str(zipdir / "lexicon.txt"))),
                max_num_sentences=1))
        print(f"zipvoice steps={steps} sampleRate={tts.sample_rate} speakers={tts.num_speakers}")
        for key, text in TEXTS:
            run(f"zipvoice_s{steps}_{key}", tts, text, lambda: tts.generate(text, prompt_text=prompt_text, prompt_samples=px, sample_rate=psr, speed=1.0, num_steps=steps))
        del tts

    # ---- Matcha-Baker（固定中文女声，需 dict + fst 规则）----
    rule_fsts = ",".join(str(matcha / f) for f in ("phone.fst", "date.fst", "number.fst"))
    tts = sherpa_onnx.OfflineTts(
        sherpa_onnx.OfflineTtsConfig(
            model=sherpa_onnx.OfflineTtsModelConfig(
                matcha=sherpa_onnx.OfflineTtsMatchaModelConfig(
                    acoustic_model=str(matcha / "model-steps-3.onnx"), vocoder=str(poc / "vocos-22khz-univ.onnx"),
                    lexicon=str(matcha / "lexicon.txt"), tokens=str(matcha / "tokens.txt"), dict_dir=str(matcha / "dict"))),
            rule_fsts=rule_fsts, max_num_sentences=1))
    print(f"matcha sampleRate={tts.sample_rate} speakers={tts.num_speakers}")
    for key, text in TEXTS:
        run(f"matcha_{key}", tts, text, lambda: tts.generate(text, sid=0, speed=1.0))

    (OUT / "results.json").write_text(json.dumps(results, ensure_ascii=False, indent=1))
    print("OUT", OUT)

if __name__ == "__main__":
    main()