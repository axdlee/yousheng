#!/usr/bin/env python3
"""生僻字回环：ZipVoice 合成含生僻字的句子 → SenseVoice 识别 → CER / 拼音错误率 PER。
PER 低而 CER 高 = 读音正确只是 ASR 写成了同音字；PER 高才是 TTS 真读错/漏字。
用法：uv run --with sherpa-onnx --with numpy --with soundfile --with pypinyin python tools/tts-eval/rare_chars.py
"""
import os, sys, re, time
import numpy as np
import soundfile as sf
import sherpa_onnx
from pypinyin import lazy_pinyin

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
ZV = os.path.join(ROOT, "models", "zipvoice-distill-int8")
ASR = os.path.join(ROOT, "models", "downloads", "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17")
OUT = os.path.join(ROOT, "docs", "testing", "evidence", "2026-12-20", "rare-chars")

SENTENCES = [
    ("louxia", "山不在高，有仙则名；水不在深，有龙则灵。苔痕上阶绿，草色入帘青。"),
    ("cuan", "爨底下村的炊烟袅袅升起，暮色苍茫。"),
    ("taotie", "这是一场饕餮盛宴，觥筹交错，宾主尽欢。"),
    ("maodie", "耄耋之年的老人依然精神矍铄，谈笑风生。"),
    ("xiguang", "曦光初露，霁虹卧波，远山如黛。"),
    ("kuimen", "夔门天下雄，舰机轻轻过。"),
    ("yu", "他早年鬻字为生，笔耕不辍。"),
    ("yinyun", "湖面氤氲着薄雾，两人缱绻不去。"),
    ("weiyi", "山路逶迤，群山嵯峨，江水澎湃。"),
    ("lingyu", "身陷囹圄之人，仍有觊觎之心。"),
    ("pixiu", "门口的石貔貅威风凛凛，众人龃龉不断。"),
    ("chichu", "他独自在雨巷里彳亍，看鸥鹭翱翔。"),
    ("suoyu", "一蓑烟雨任平生，料峭春风吹酒醒。"),
    ("xiezhi", "古代法官戴獬豸冠，以示公正。"),
    ("quchi", "睡前不刷牙，容易长龋齿，翌日牙痛。"),
    ("nang", "他鼻子发齉，说话瓮声瓮气。"),
]

def norm(s):
    return re.sub(r"[^\w]", "", s)

def cer(ref, hyp):
    r, h = norm(ref), norm(hyp)
    if not r: return 1.0
    d = np.zeros((len(r) + 1, len(h) + 1), dtype=np.int32)
    d[:, 0] = np.arange(len(r) + 1); d[0, :] = np.arange(len(h) + 1)
    for i in range(1, len(r) + 1):
        for j in range(1, len(h) + 1):
            d[i, j] = min(d[i - 1, j] + 1, d[i, j - 1] + 1, d[i - 1, j - 1] + (r[i - 1] != h[j - 1]))
    return d[len(r), len(h)] / len(r)

def per(ref, hyp):
    return cer(" ".join(lazy_pinyin(norm(ref))), " ".join(lazy_pinyin(norm(hyp))))

def main():
    os.makedirs(OUT, exist_ok=True)
    lex_chars = set()
    for line in open(os.path.join(ZV, "lexicon.txt"), encoding="utf-8"):
        w = line.split()[0]
        if len(w) == 1: lex_chars.add(w)
    m = sherpa_onnx.OfflineTtsZipvoiceModelConfig(
        tokens=os.path.join(ZV, "tokens.txt"), encoder=os.path.join(ZV, "encoder.int8.onnx"), decoder=os.path.join(ZV, "decoder.int8.onnx"),
        vocoder=os.path.join(ZV, "vocos_24khz.onnx"), data_dir=os.path.join(ZV, "espeak-ng-data"), lexicon=os.path.join(ZV, "lexicon.txt"))
    tts = sherpa_onnx.OfflineTts(sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(zipvoice=m, num_threads=6, provider="cpu"), max_num_sentences=1, silence_scale=0.2))
    rec = sherpa_onnx.OfflineRecognizer.from_sense_voice(model=os.path.join(ASR, "model.int8.onnx"), tokens=os.path.join(ASR, "tokens.txt"), num_threads=4, use_itn=True, language="zh", debug=False)
    w, sr = sf.read(os.path.join(ZV, "test_wavs", "news-female.wav"), dtype="float32")
    if w.ndim > 1: w = w[:, 0]
    ref_text = "各位村民, 大家新年好! 近期, 湖北省武汉市等多个地区"
    print("| 句 | 词典外字 | 时长 | CER | PER | 识别结果 |"); print("|---|---|---|---|---|---|")
    for sid, text in SENTENCES:
        missing = [c for c in text if c not in lex_chars and not re.match(r"[，。；、！？,.!?\s]", c)]
        g = sherpa_onnx.GenerationConfig(); g.reference_audio = w; g.reference_sample_rate = sr; g.reference_text = ref_text; g.num_steps = 4; g.extra = {"min_char_in_sentence": "10"}
        t1 = time.time(); wav = tts.generate(text, config=g); wall = time.time() - t1
        s = np.asarray(wav.samples, dtype=np.float32)
        if not len(s): print(f"| {sid} | {' '.join(missing) or '—'} | 0 | 空音频 | | |"); continue
        sf.write(os.path.join(OUT, f"{sid}.wav"), s, wav.sample_rate, subtype="PCM_16")
        stream = rec.create_stream(); stream.accept_waveform(wav.sample_rate, s); rec.decode_stream(stream)
        hyp = stream.result.text
        c = cer(text, hyp); p = per(text, hyp)
        print(f"| {sid} | {' '.join(missing) or '—'} | {len(s)/wav.sample_rate:.1f}s | {c:.2f} | {p:.2f} | {hyp} |")

if __name__ == "__main__":
    main()