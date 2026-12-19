
"""把 ZipVoice 其它精度/版本的样本行插进盲听页：紧挨同音色的 int8 行，便于 A/B。
用法：python3 tools/tts-eval/add_zipvoice_rows.py <variant> <label-suffix> <rtf-log>  （可多次：先 distill-fp32，再 original-fp32）"""
import re, sys, os, json
ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
variant, suffix, rtflog = sys.argv[1], sys.argv[2], sys.argv[3]
res = {}
for ln in open(rtflog, encoding="utf-8"):
    m = re.match(r'\s+(\S+)\s+(\w+)\s+dur=\s*([\d.]+)s wall=\s*([\d.]+)s rtf=([\d.]+)', ln)
    if m: res[(m.group(1), m.group(2))] = float(m.group(5))
p = os.path.join(ROOT, 'docs/testing/poc09-盲听.html')
src = open(p, encoding='utf-8').read()
assert variant not in src, 'already inserted'
out = []
for ln in src.split('\n'):
    out.append(ln)
    m = re.search(r'zipvoice/(leijun-1|news-female)-(\w+)\.wav', ln)
    if m and ('ZipVoice-Distill · ' + ('雷军' if m.group(1) == 'leijun-1' else '新闻女声')) in ln:
        voice, tid = m.group(1), m.group(2)
        f = os.path.join(ROOT, 'docs/testing/evidence/poc09/zipvoice', f'{variant}-{voice}-{tid}.wav')
        assert os.path.exists(f), f
        text = re.search(r'<td class="text">(.*?)</td>', ln).group(1)
        name = '雷军(男)' if voice == 'leijun-1' else '新闻女声'
        out.append(f'<tr><td>{suffix} · {name}</td><td class="text">{text}</td><td><audio controls preload="none" src="evidence/poc09/zipvoice/{variant}-{voice}-{tid}.wav"></audio></td><td>{res[(voice, tid)]:.3f}</td></tr>')
open(p, 'w', encoding='utf-8').write('\n'.join(out))
print('ok audio tags:', '\n'.join(out).count('<audio'))
