import json, pathlib, shutil, re
root=pathlib.Path('models/downloads/poc09/suxin-light')
out=pathlib.Path('models/suxin-light')
out.mkdir(parents=True, exist_ok=True)
source_model=root/'zh_en-suxin-light.int8-excldec.onnx'
source_json=root/'zh_en-suxin-light.int8-excldec.onnx.json'
if not source_model.exists(): source_model=out/'model.int8.onnx'
if not source_json.exists(): source_json=out/'model.int8.onnx.json'
meta=json.loads(source_json.read_text())
mapping=meta['phoneme_id_map']
with (out/'tokens.txt').open('w') as f:
    for token, ids in mapping.items(): f.write(f'{token}\t{ids[0]}\n')
src=pathlib.Path('models/zipvoice-distill-int8/lexicon.txt')
with (src.open() as inp, (out/'lexicon.txt').open('w') as f):
    for line in inp:
        parts=line.strip().split()
        if not parts: continue
        phones=[]
        for p in parts[1:]:
            m=re.fullmatch(r'(.*?)([0-5])', p)
            phones.extend([m.group(1),m.group(2)]) if m and m.group(2) != '0' else phones.append(m.group(1) if m else p)
        f.write(parts[0]+' '+' '.join(phones)+'\n')
if source_model != out/'model.int8.onnx': shutil.copy2(source_model, out/'model.int8.onnx')
if source_json != out/'model.int8.onnx.json': shutil.copy2(source_json, out/'model.int8.onnx.json')