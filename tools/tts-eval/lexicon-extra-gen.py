import re, sys, json
LEX = "models/zipvoice-distill-int8/lexicon.txt"
single = {}
for line in open(LEX, encoding="utf-8"):
    parts = line.split()
    if len(parts) == 3 and len(parts[0]) == 1:
        single[parts[0]] = parts[1] + " " + parts[2]
# 「得」= děi：没有单字读 d0 ei3 的同音字，只能补词条
BEFORE = "那 就 还 真 可 非 必 总"
AFTER = "看 等 去 做 花 用 先 靠 走 问 学 改 试 买 带 穿 吃 喝 住 坐 开 说 讲 认 记 管 懂 会 要 算 想 找 给 拿 让 从 把 往 向 费 经 受 忍 熬 跑 站 留 回 来 算 记 慢 早 多 费"
DEI = "d0 ei3"
out, miss = [], []
for ch in BEFORE:
    if ch in single: out.append((ch + "得", single[ch] + " " + DEI))
    else: miss.append(ch)
for ch in dict.fromkeys(AFTER):
    if ch in single: out.append(("得" + ch, DEI + " " + single[ch]))
    else: miss.append(ch)
with open("app/src/main/assets/tts/lexicon-extra.txt", "w", encoding="utf-8") as f:
    f.write("# 有声小筑补充词典：ZipVoice lexicon.txt 里没有的词（d0 ei3 = děi），由 tools/tts-eval/lexicon-extra-gen.py 生成，勿手改\n")
    for w, p in out: f.write(w + " " + p + "\n")
print(len(out), "entries; missing chars:", "".join(miss))
