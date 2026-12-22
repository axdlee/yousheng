
#!/usr/bin/env python3
"""从 HF 官方 browser_poc_manifest.json 提炼 APK 内置资产 app/src/main/assets/tts/moss_voices.json
（tts_config / prompt_templates / generation_defaults / builtin_voices / text_samples）。
魔搭镜像上的 manifest 是旧版，所以模型包不含它，由这里固定进 APK。
用法：python3 tools/tts-eval/moss-asset-gen.py [manifest.json]
"""
import json, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("/tmp/moss/dl/browser_poc_manifest.json")
OUT = ROOT / "app/src/main/assets/tts/moss_voices.json"

KEEP = ["format_version", "tts_config", "prompt_templates", "generation_defaults", "builtin_voices", "text_samples"]

def main():
    m = json.load(SRC.open(encoding="utf-8"))
    slim = {k: m[k] for k in KEEP}
    slim["source"] = "OpenMOSS-Team/MOSS-TTS-Nano-100M-ONNX browser_poc_manifest.json (Apache-2.0)"
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(slim, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print("写入", OUT, OUT.stat().st_size, "B；内置音色", len(slim["builtin_voices"]))

if __name__ == "__main__":
    main()
