#!/usr/bin/env python3
"""多音字审计：用 pypinyin 当参照，找出 ZipVoice 词典里读音可疑的词条 + 词典里没有的常见搭配（按单字读法拼出来的）。
用法：uv run --with pypinyin python tools/tts-eval/polyphone-audit.py 词1 词2 ... > /tmp/polyphone-audit.txt
输出：每行「词 | 词典读法 | pypinyin 读法」；词典没词条的词标注 fallback。"""
import sys
from pypinyin import pinyin, Style

LEX = 'models/zipvoice-distill-int8/lexicon.txt'
lex = {}
for line in open(LEX, encoding='utf-8'):
    p = line.rstrip('\n').split(' ')
    if len(p) >= 2: lex[p[0]] = p[1:]
single = {c: v for c, v in lex.items() if len(c) == 1}

def phones(py):
    return ' '.join(py[i][:-1] + py[i + 1] for i in range(0, len(py) - 1, 2))

def pypin(word):
    return ' '.join(x[0] for x in pinyin(word, style=Style.TONE3, neutral_tone_with_five=True))

def lexicon_reading(w):
    if w in lex: return phones(lex[w]), True
    parts = []
    for c in w:
        v = single.get(c)
        parts += v if v else ['?0', '?5']
    return phones(parts), False

POLY = set('干地得着了还重长行乐数教觉角差应便分种称传朝藏曾倒调斗恶发份缝更供冠好喝横会系济假强禁卷卡看空累量露落埋没模难宁片漂撇仆朴铺曲散扇少舍什盛识属宿遂汤提挑帖通吐屯瓦为委相屑血兴旋压咽要夜饮与屿晕载扎挣折正中轴著钻作坐做场车澄匙臭处揣栋肚龟观过哈汗合和虹划晃几监疆拉勒擂笼蔓蒙抹哪弄泡悄翘怯琴请区雀臊色沙衫稍石同托采参查')

def audit():
    rows = []
    for w, reading in lex.items():
        if len(w) < 2 or len(w) > 4: continue
        if not any(c in POLY for c in w): continue
        if any(not ('\u4e00' <= c <= '\u9fff') for c in w): continue
        ref = pypin(w)
        mine = phones(reading)
        if ref.replace('5', '') != mine.replace('5', '') and ref != mine:
            rows.append((w, mine, ref))
    return rows

if __name__ == '__main__':
    rows = audit()
    print('# 多音字词条读法与 pypinyin 不一致：', len(rows))
    for w, mine, ref in rows: print(w, '|', mine, '|', ref)
    if len(sys.argv) > 1:
        print('# 指定搭配')
        for w in sys.argv[1:]:
            mine, found = lexicon_reading(w)
            print(w, '|', mine, '' if found else '(fallback)', '|', pypin(w))