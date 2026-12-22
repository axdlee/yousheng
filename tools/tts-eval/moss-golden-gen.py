
#!/usr/bin/env python3
"""生成 MOSS-TTS-Nano 分词器黄金向量（给 MossTokenizerTest 对照）：
app/src/test/resources/moss/tokenizer_golden.json + tokenizer.model 副本。
用法：uv run --with sentencepiece --with protobuf python tools/tts-eval/moss-golden-gen.py
"""
import json, shutil, sys
from pathlib import Path
import sentencepiece as spm

ROOT = Path(__file__).resolve().parents[2]
MODEL = Path("/tmp/moss/tokenizer.model")
MANIFEST = Path("/tmp/moss/dl/browser_poc_manifest.json")
OUT = ROOT / "app/src/test/resources/moss"

TEXTS = [
    "你好，世界！",
    "2024年他50岁。",
    "一二三四五六七八九十",
    "Hello world, this is a test.",
    "：引号“测试”和省略号……",
    "ｱｲｳｴｵ ｆｕｌｌ",
    "    多  空格\t制表\n换行   ",
    "😀 emoji 🎉",
    "",
    "   ",
    "，。！？",
    "2024年他50岁，卖25%，零下5℃，3.5万到4万，电话13812345678。",
    "「主播说：欢迎来到直播间。」——这是破折号……省略号",
    "The quick brown fox jumps over the lazy dog. AI、TTS 与 LLM 都是缩写。",
    "床前明月光，疑是地上霜。举头望明月，低头思故乡。",
    "今天给大家讲一个葫芦的手作故事：选料、打磨、上色，每一步都要耐心。先说说选料——皮质要厚，声音要沉；再说说打磨，从 240 目到 2000 目，一共七道。",
    "ABC",
    "a",
    "①②③㈠ⅠⅡ",
    "Žluťoučký kůň úpěl ďábelské ódy",
]

def main():
    if not MODEL.exists():
        sys.exit(f"缺 {MODEL}，先从 HF 下载 tokenizer.model")
    sp = spm.SentencePieceProcessor(model_file=str(MODEL))
    manifest = json.load(MANIFEST.open())
    for s in manifest["text_samples"]:
        ids = sp.encode(s["text"], out_type=int)
        assert ids == s["text_token_ids"], (s["id"], ids, s["text_token_ids"])
        print("manifest text_sample 与 sentencepiece 一致:", s["id"], len(ids))
    cases = []
    for t in TEXTS:
        cases.append({"text": t, "pieces": sp.encode(t, out_type=str), "ids": sp.encode(t, out_type=int)})
    for s in manifest["text_samples"]:
        cases.append({"text": s["text"], "pieces": sp.encode(s["text"], out_type=str), "ids": sp.encode(s["text"], out_type=int)})
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "tokenizer_golden.json").write_text(json.dumps(cases, ensure_ascii=False, indent=1), encoding="utf-8")
    shutil.copyfile(MODEL, OUT / "tokenizer.model")
    print("写入", OUT / "tokenizer_golden.json", len(cases), "条；tokenizer.model", (OUT / "tokenizer.model").stat().st_size, "B")

if __name__ == "__main__":
    main()
