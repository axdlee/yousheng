# uv run --with piper-tts==1.9.2 --with pypinyin==0.55.0 --with cmudict scripts/build-suxin-runtime-assets.py
import re, shutil, sys
from pathlib import Path
import cmudict
from piper_tts.phonemize_espeak import EspeakPhonemizer

models = Path(__file__).resolve().parents[1] / "models"
src = models / "downloads/poc09/suxin-light"
sys.path.insert(0, str(src / "suxin_tts"))
from mixed_frontend import MixedFrontend

out = models / "suxin-light"
out.mkdir(exist_ok=True)
name = "zh_en-suxin-light.int8-excldec"
frontend = MixedFrontend(src, name)
table = frontend.phoneme_id_map
english = EspeakPhonemizer()
with (out / "tokens.txt").open("w") as f:
    for token, ids in table.items():
        assert len(ids) == 1
        print(token, ids[0], sep="\t", file=f)

# 构建时运行官方前端，手机只查表；不把 Python、eSpeak 运行库打进应用。
with (out / "lexicon.txt").open("w") as f:
    for line in (models / "zipvoice-distill-int8/lexicon.txt").open():
        word = line.split()[0]
        phones = frontend._zh_phonemes(word)
        if len(phones) == 3 * len(word) and all(p in table for p in phones):
            print(word, *phones, file=f)
    for word in sorted(set(cmudict.words()) | set("abcdefghijklmnopqrstuvwxyz")):
        if not re.fullmatch("[a-z]+", word):
            continue
        phones = [p for sent in english.phonemize("en-us", word) for p in sent if p in table and p.strip()]
        if phones:
            print(word, *phones, file=f)
for ext in (".onnx", ".onnx.json"):
    shutil.copy2(src / (name + ext), out / ("model.int8" + ext))
