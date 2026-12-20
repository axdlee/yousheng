# 多音字规则生成器：候选搭配 → 对照 ZipVoice 词典 → 只给读法会错的生成替换规则（替换字的词典读法必须等于目标读法）
# 用法：uv run --with pypinyin python tools/tts-eval/polyphone-gen.py < candidates.txt > rules.kt
import sys, collections
from pypinyin import pinyin, Style
lex = {}
for line in open('models/zipvoice-distill-int8/lexicon.txt', encoding='utf-8'):
    p = line.rstrip('\n').split(' ')
    if len(p) >= 2: lex[p[0]] = p[1:]
single = {c: v for c, v in lex.items() if len(c) == 1}
freq = collections.Counter()
for w in lex:
    for c in w: freq[c] += 1
def phones(py): return ' '.join(py[i][:-1] + py[i+1] for i in range(0, len(py)-1, 2))
def zp(w):
    if w in lex: return phones(lex[w]).split()
    out = []
    for c in w:
        v = single.get(c)
        if not v: return None
        out += v
    return phones(out).split()
def same(a, b):
    if a == b: return True
    if a.rstrip('12345') != b.rstrip('12345'): return False
    sa, sb = a[-1], b[-1]
    if sa == '5' or sb == '5': return True  # 轻声/本调都接受
    if a.startswith('yi') or a.startswith('bu'): return True  # 一/不变调
    return False
def pypin(w): return [x[0] for x in pinyin(w, style=Style.TONE3, neutral_tone_with_five=True)]
subs_cache = {}
def substitutes(target):
    if target not in subs_cache:
        subs_cache[target] = sorted([c for c, v in single.items() if phones(v) == target], key=lambda c: -freq[c])
    return subs_cache[target]
def build(w, target):
    out = []
    for i, c in enumerate(w):
        t = target[i]
        v = single.get(c)
        if v and phones(v) == t: out.append(c); continue
        for s in substitutes(t):
            if s == c: continue
            out.append(s); break
        else: return None
    return ''.join(out)
import re
SYL = re.compile(r'^[a-z]+[1-5]$')
lines = []
for raw in sys.stdin:
    toks = raw.split('#')[0].split()
    cur = None
    for t in toks:
        if '=' in t:
            cur = t; lines.append(cur)
        elif cur is not None and SYL.match(t):
            lines[-1] = cur + ' ' + t; cur = lines[-1]
        elif t:
            cur = None; lines.append(t)
print('// 自动生成：tools/tts-eval/polyphone-gen.py；只列词典读法会错的搭配')
ok = bad = 0
for line in lines:
    w, _, tgt = line.partition('=')
    w = w.strip(); tgt = tgt.strip()
    if not all('\u4e00' <= c <= '\u9fff' for c in w): continue
    target = tgt.split() if tgt else pypin(w)
    if len(target) != len(w): print('// 跳过（音节数不符）', w, target); continue
    z = zp(w)
    if z is not None and len(z) == len(target) and all(same(a, b) for a, b in zip(z, target)):
        ok += 1; continue
    rep = build(w, target)
    if rep is None or zp(rep) is None or not all(a == b or (a.rstrip('12345') == b.rstrip('12345')) for a, b in zip(zp(rep), target)) or rep in lex:
        bad += 1; print('// 无法生成', w, 'zip=' + ' '.join(z or ['OOV']), '目标=' + ' '.join(target)); continue
    print(f'Rule("{w}", "{rep}"),  // 目标 {" ".join(target)} / 词典原读 {" ".join(z or ["OOV"])}')
print(f'// 词典已正确 {ok} 条，无法生成 {bad} 条')