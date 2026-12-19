# /// script
# requires-python = ">=3.10"
# dependencies = ["opencc-python-reimplemented==0.1.7"]
# ///
# 有声小筑 · 古典诗词素材包构建器（Mac 端内容工具，需求 F-10「开发机精选导入」）
# 从 chinese-poetry 数据集中筛选公版古典诗词，生成 App 可直接导入的 JSON 素材包（分块）。
# 用法：uv run tools/content/build-poetry-pack.py [--src .cache/chinese-poetry] [--out content/poetry] [--tang 2200] [--song 1000] [--extra 600] [--chunk 400]
# 筛选口径（2026-12-19 方向调整后，可调）：
#   1. 唐诗三百首 / 宋词三百首收录，但「入门必背、妇孺皆知」的名篇降权（静夜思、春晓、悯农……只在配额有余时才进包）；
#   2. 不限唐宋、不限短：唐诗绝句/律诗正文 20–200 字，宋词 ≤ 160 字（含长调），另收元曲小令、五代（花间集/南唐）、纳兰词、曹操诗、诗经；
#   3. 其余按搜索热度（rank/ 目录的百度/Google 计数）+ 名家作者加分排序；单作者上限 50 条，避免李白、杜甫等占满库存；
#   4. 繁体原文用 OpenCC 转简体作为朗读与显示文本（确定性转换，非 AI 改写），来源锁定在 sourceUrl，标签标注「繁转简」。
import argparse, glob, hashlib, json, math, os, re, sys, time
from opencc import OpenCC

REPO_URL = "https://github.com/chinese-poetry/chinese-poetry"
cc = OpenCC("t2s")
PUNCT = re.compile(r"[，。；：？！、·「」『』（）\s]")
FAMOUS_TANG = {"李白", "杜甫", "王维", "白居易", "李商隐", "杜牧", "孟浩然", "刘禹锡", "王昌龄", "韦应物", "柳宗元", "韩愈", "元稹", "温庭筠", "贾岛", "李贺", "张继", "崔颢", "王之涣", "孟郊", "罗隐", "陆龟蒙", "皮日休", "许浑", "郑谷", "韦庄", "张九龄", "常建", "祖咏", "刘长卿", "岑参", "高适", "王勃", "杨炯", "卢照邻", "骆宾王", "陈子昂", "贺知章", "张志和", "卢纶", "李益", "张籍", "王建", "皇甫松", "李绅", "杜荀鹤", "鱼玄机", "薛涛", "刘方平", "张泌", "韩翃"}
FAMOUS_SONG = {"苏轼", "李清照", "辛弃疾", "柳永", "晏殊", "欧阳修", "晏几道", "秦观", "陆游", "岳飞", "范仲淹", "张孝祥", "朱敦儒", "贺铸", "周邦彦", "姜夔", "张先", "黄庭坚", "宋祁", "叶梦得", "陈与义", "刘过", "刘克庄", "吴文英", "蒋捷", "张炎", "王沂孙", "史达祖", "卢祖皋", "晁补之", "毛滂", "谢逸", "李之仪", "舒亶", "严蕊", "戴复古", "刘辰翁", "文天祥", "林逋", "潘阆", "钱惟演", "万俟咏", "曹组", "苏庠", "陈克", "韩元吉", "袁去华", "陆淞", "程垓", "石孝友"}

def load_json(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)

def load_rank(src, sub):
    rank = {}
    for p in glob.glob(os.path.join(src, "rank", sub, "*.json")):
        try:
            for r in load_json(p):
                key = (cc.convert(r.get("author", "")), cc.convert(r.get("title", "")))
                score = max(r.get("baidu", 0) or 0, (r.get("google", 0) or 0) // 20, (r.get("so360", 0) or 0) * 4, r.get("bing", 0) or 0)
                if score > rank.get(key, 0):
                    rank[key] = score
        except Exception as e:  # 个别排名文件损坏不影响整体
            print("rank 跳过", p, e, file=sys.stderr)
    return rank

def load_hundreds(path):
    if not os.path.isfile(path):
        return set()
    return {(cc.convert(x.get("author", "")), cc.convert(x.get("title", ""))) for x in load_json(path)}

def body_chars(paras):
    return sum(len(PUNCT.sub("", p)) for p in paras)

def tang_lines(paras):
    """按句读切分，返回非空句子（一句内含逗号时算两个半句）。"""
    return [s for p in paras for s in re.split(r"[，。；：？！]", p) if PUNCT.sub("", s)]

def is_tang_form(paras):
    """绝句/律诗：4 或 8 句，每句 5 或 7 字（允许一句内含逗号分成两个半句）。"""
    lines = tang_lines(paras)
    if len(lines) not in (4, 8):
        return False
    return {len(PUNCT.sub("", s)) for s in lines} <= {5, 7}

# 入门必背、过于耳熟能详的篇目：成年人观众早已听腻，降权到「只剩热度分」，配额紧张时不进包（用户口径：不讲静夜思）。
TOO_FAMOUS = {
    "静夜思", "春晓", "悯农", "锄禾", "咏鹅", "登鹳雀楼", "望庐山瀑布", "赠汪伦", "黄鹤楼送孟浩然之广陵", "早发白帝城",
    "回乡偶书", "咏柳", "凉州词", "出塞", "从军行", "芙蓉楼送辛渐", "九月九日忆山东兄弟", "相思", "鹿柴", "竹里馆",
    "送元二使安西", "别董大", "江雪", "游子吟", "枫桥夜泊", "山行", "清明", "江南春", "泊秦淮", "赤壁", "题西林壁",
    "饮湖上初晴后雨", "惠崇春江晚景", "元日", "泊船瓜洲", "梅花", "石灰吟", "竹石", "墨梅", "己亥杂诗", "村居", "所见",
    "小池", "池上", "村晚", "稚子弄冰", "四时田园杂兴", "晓出净慈寺送林子方", "宿新市徐公店", "示儿", "秋夜将晓出篱门迎凉有感",
    "夏日绝句", "题临安邸", "望天门山", "暮江吟", "忆江南", "寻隐者不遇", "江上渔者", "陶者", "蚕妇", "长歌行", "敕勒歌",
    "水调歌头", "念奴娇", "满江红", "虞美人", "声声慢", "如梦令", "一剪梅", "雨霖铃", "鹊桥仙", "青玉案", "醉花阴", "渔家傲",
}

def is_too_famous(title):
    t = PUNCT.sub("", title)
    return any(t.startswith(PUNCT.sub("", f)) or t == PUNCT.sub("", f) for f in TOO_FAMOUS)

def score(in_hundreds, famous, rank, too_famous=False):
    """三百首 > 名家 > 搜索热度（取对数，热度数据噪声大，只作同层内排序）。过于耳熟能详的篇目只保留热度分。"""
    if too_famous:
        return int(math.log10(rank + 1) * 1000)
    return (10_000_000 if in_hundreds else 0) + (1_000_000 if famous else 0) + int(math.log10(rank + 1) * 1000)

UNKNOWN = {"不详", "无名氏", "佚名", " anonymous", ""}

def keep(title, author, in_hundreds):
    """剔除残句与作者不可考的条目（除非入选三百首）。"""
    if in_hundreds:
        return True
    if title.strip() in {"句", "残句", "失题", "无题"} or title.endswith("句") and len(title) <= 2:
        return False
    return author not in UNKNOWN

def norm_title(t):
    return re.sub(r"[（(].*?[)）]", "", t).strip()

# 标签里的类别 → 数据集目录（factRefs 用）
SOURCE_DIR = {"唐诗": "全唐诗", "宋词": "宋词", "元曲": "元曲", "花间集": "五代诗词/huajianji", "南唐": "五代诗词/nantang", "纳兰词": "纳兰性德", "曹操诗": "曹操诗集", "诗经": "诗经"}
FAMOUS_YUAN = {"关汉卿", "马致远", "白朴", "郑光祖", "张养浩", "乔吉", "张可久", "王实甫", "贯云石", "徐再思", "卢挚", "姚燧"}

def make_entry(kind, form, title, author, paras, tags_extra, famous, too_famous=False):
    title, author = cc.convert(norm_title(title)), cc.convert(author)
    paras = [cc.convert(p.strip()) for p in paras if p.strip()]
    display = "\n".join(paras)
    speech = f"{title}，{author or '佚名'}。\n{display}"
    tags = [kind, form] + tags_extra + (["名家"] if famous else []) + (["耳熟能详"] if too_famous else []) + ["chinese-poetry", "繁转简"]
    if author:
        tags.append(author)
    return {
        "title": f"{title}·{author}" if author else title,
        "displayText": display,
        "speechText": speech,
        "categoryId": "poetry",
        "tags": tags,
        "origin": "CURATED",
        "author": author or None,
        "sourceUrl": REPO_URL,
        "rightsStatus": "public-domain",
        "factRefs": "chinese-poetry/" + SOURCE_DIR.get(kind, kind),
        "emotion": "宁静",
        "tone": "典雅沉静",
        "voiceHint": None,
        "musicHint": "古风轻音乐",
    }

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", default=".cache/chinese-poetry")
    ap.add_argument("--out", default="content/poetry")
    ap.add_argument("--tang", type=int, default=2200)
    ap.add_argument("--song", type=int, default=1000)
    ap.add_argument("--extra", type=int, default=600, help="唐宋以外来源（元曲/五代/纳兰/曹操/诗经）合计上限")
    ap.add_argument("--extra-per-source", type=int, default=150, help="唐宋以外每个来源的上限，避免单一来源占满")
    ap.add_argument("--chunk", type=int, default=400)
    ap.add_argument("--per-author", type=int, default=50)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    rank_t = load_rank(a.src, "poet")
    rank_c = load_rank(a.src, "ci")
    tang300 = load_hundreds(os.path.join(a.src, "全唐诗", "唐诗三百首.json"))
    song300 = load_hundreds(os.path.join(a.src, "宋词", "宋词三百首.json"))
    print(f"排名条目 唐诗 {len(rank_t)} 宋词 {len(rank_c)}；三百首 唐诗 {len(tang300)} 宋词 {len(song300)}")

    cand, seen = [], set()
    for p in sorted(glob.glob(os.path.join(a.src, "全唐诗", "poet.tang.*.json"))):
        for x in load_json(p):
            title, author, paras = x.get("title", ""), x.get("author", ""), x.get("paragraphs", [])
            if not paras or not is_tang_form(paras):
                continue
            n = body_chars(paras)
            if n < 20 or n > 200:
                continue
            t, au = cc.convert(norm_title(title)), cc.convert(author)
            if not keep(t, au, (au, t) in tang300):
                continue
            key = (t, au, n)
            if key in seen:
                continue
            seen.add(key)
            famous = is_too_famous(t)
            fame = score((au, t) in tang300, au in FAMOUS_TANG, rank_t.get((au, t), 0), famous)
            form = "绝句" if len(tang_lines(paras)) == 4 else "律诗"
            cand.append((fame, au, make_entry("唐诗", form, title, author, paras, [], au in FAMOUS_TANG, famous)))
    print(f"唐诗候选 {len(cand)}")
    for p in sorted(glob.glob(os.path.join(a.src, "宋词", "ci.song.*.json"))):
        for x in load_json(p):
            title, author, paras = x.get("title", "") or x.get("rhythmic", ""), x.get("author", ""), x.get("paragraphs", [])
            if not paras:
                continue
            n = body_chars(paras)
            if n > 160 or n < 16:
                continue
            t, au = cc.convert(norm_title(title)), cc.convert(author)
            if not keep(t, au, (au, t) in song300):
                continue
            key = (t, au, n)
            if key in seen:
                continue
            seen.add(key)
            famous = is_too_famous(t)
            fame = score((au, t) in song300, au in FAMOUS_SONG, rank_c.get((au, t), 0), famous)
            tune = cc.convert(x.get("rhythmic", "") or "")
            cand.append((fame, au, make_entry("宋词", tune or "小令", title, author, paras, ["长调" if n > 58 else "小令"], au in FAMOUS_SONG, famous)))
    # 唐宋以外：元曲小令、花间集/南唐、纳兰词、曹操诗、诗经（目录不存在则跳过，不报错）
    mask = 0
    p = os.path.join(a.src, "元曲", "yuanqu.json")
    if os.path.isfile(p):
        mask |= 1
        for x in load_json(p):
            paras = [q for q in x.get("paragraphs", []) if q.strip()]
            n = body_chars(paras)
            title, author = x.get("title", "") or "", x.get("author", "")
            # 套曲标题带「・宫调/曲牌」，正文长且多衬字，只收 20–160 字的小令
            # 剧曲里大量「同前 / 前腔」只是「同上一曲」的占位标题，朗读出来莫名其妙，整段跳过
            if n < 20 or n > 160 or "・" in title or cc.convert(norm_title(title)) in ("同前", "同前换头", "前腔", "前腔换头", "又", "又前腔"):
                continue
            t, au = cc.convert(norm_title(title)), cc.convert(author)
            if not keep(t, au, False):
                continue
            key = (t, au, n)
            if key in seen:
                continue
            seen.add(key)
            tune = cc.convert(title.split("/")[0])[:8] or "小令"
            cand.append((score(False, True, 0) if au in FAMOUS_YUAN else 500_000, au, make_entry("元曲", tune, title, author, paras, ["小令"], au in FAMOUS_YUAN)))
    for sub, kind in (("huajianji", "花间集"), ("nantang", "南唐")):
        files = sorted(glob.glob(os.path.join(a.src, "五代诗词", sub, "huajianji-[0-9]*-juan.json"))) if sub == "huajianji" else [os.path.join(a.src, "五代诗词", sub, "poetrys.json")]
        for p in files:
            if not os.path.isfile(p):
                continue
            mask |= 2
            for x in load_json(p):
                paras = [q for q in x.get("paragraphs", []) if q.strip()]
                n = body_chars(paras)
                if n < 16 or n > 160:
                    continue
                title = x.get("title", "") or x.get("rhythmic", "")
                author = x.get("author", "") or ""
                t, au = cc.convert(norm_title(title)), cc.convert(author)
                if not keep(t, au, True):
                    continue
                key = (t, au, n)
                if key in seen:
                    continue
                seen.add(key)
                cand.append((score(False, True, 0), au, make_entry(kind, cc.convert(x.get("rhythmic", "") or "词"), title, author, paras, ["五代"], True)))
    p = os.path.join(a.src, "纳兰性德", "纳兰性德诗集.json")
    if os.path.isfile(p):
        mask |= 4
        for x in load_json(p):
            paras = [q for q in x.get("para", []) if q.strip()]
            n = body_chars(paras)
            if n < 16 or n > 160:
                continue
            t = cc.convert(norm_title(x.get("title", "")))
            if not keep(t, "纳兰性德", True):
                continue
            key = (t, "纳兰性德", n)
            if key in seen:
                continue
            seen.add(key)
            cand.append((score(False, True, 0), "纳兰性德", make_entry("纳兰词", t.split("·")[0].strip() or "词", x.get("title", ""), "纳兰性德", paras, ["清代"], True)))
    p = os.path.join(a.src, "曹操诗集", "caocao.json")
    if os.path.isfile(p):
        mask |= 8
        for x in load_json(p):
            paras = [q for q in x.get("paragraphs", []) if q.strip()]
            n = body_chars(paras)
            if n < 20 or n > 200:
                continue
            t = cc.convert(norm_title(x.get("title", "")))
            if not keep(t, "曹操", True):
                continue
            key = (t, "曹操", n)
            if key in seen:
                continue
            seen.add(key)
            cand.append((score(False, True, 0), "曹操", make_entry("曹操诗", "乐府", x.get("title", ""), "曹操", paras, ["汉魏"], True)))
    p = os.path.join(a.src, "诗经", "shijing.json")
    if os.path.isfile(p):
        mask |= 16
        for x in load_json(p):
            paras = [q for q in x.get("content", []) if q.strip()]
            n = body_chars(paras)
            if n < 30 or n > 200:
                continue
            t = cc.convert(norm_title(x.get("title", "")))
            if not keep(t, "佚名", True):
                continue
            # 作者统一为「佚名」会撞单作者上限，去重与配额改按「诗经·章节」计
            au = "诗经·" + cc.convert(x.get("section", "") or x.get("chapter", "") or "国风")
            key = (t, au, n)
            if key in seen:
                continue
            seen.add(key)
            cand.append((score(False, True, 0), au, make_entry("诗经", cc.convert(x.get("chapter", "") or "国风"), x.get("title", ""), "佚名", paras, ["先秦"], True)))
    print(f"唐宋以外来源掩码 {mask}（1 元曲 2 五代 4 纳兰 8 曹操 16 诗经）")
    import collections
    print(f"候选合计 {len(cand)}", dict(collections.Counter(e["tags"][0] for _, _, e in cand)))
    cand.sort(key=lambda c: -c[0])
    picked, per_author, n_t, n_s = [], {}, 0, 0
    n_x, per_source = 0, {}
    for fame, au, e in cand:
        kind = e["tags"][0]
        is_song = kind == "宋词"
        is_extra = kind not in ("唐诗", "宋词")
        if per_author.get(au, 0) >= a.per_author:
            continue
        if is_extra and (n_x >= a.extra or per_source.get(kind, 0) >= a.extra_per_source):
            continue
        if is_song and n_s >= a.song:
            continue
        if kind == "唐诗" and n_t >= a.tang:
            continue
        picked.append(e)
        per_author[au] = per_author.get(au, 0) + 1
        if is_extra:
            n_x += 1
            per_source[kind] = per_source.get(kind, 0) + 1
        elif is_song:
            n_s += 1
        else:
            n_t += 1
    print(f"入选 唐诗 {n_t} 宋词 {n_s} 其他 {n_x}，作者 {len(per_author)} 位，耳熟能详降权 {sum(1 for e in picked if '耳熟能详' in e['tags'])} 条")
    for old in glob.glob(os.path.join(a.out, "poetry-*.json")) + [os.path.join(a.out, "SHA256SUMS"), os.path.join(a.out, "MANIFEST.json")]:
        if os.path.isfile(old):
            os.remove(old)
    files, sums = [], []
    for i in range(0, len(picked), a.chunk):
        name = f"poetry-{i // a.chunk + 1:03d}.json"
        text = json.dumps({"exportedAt": int(time.time() * 1000), "materials": picked[i:i + a.chunk]}, ensure_ascii=False, indent=1)
        with open(os.path.join(a.out, name), "w", encoding="utf-8") as f:
            f.write(text)
        files.append(name)
        sums.append(f"{hashlib.sha256(text.encode('utf-8')).hexdigest()}  {name}")
    with open(os.path.join(a.out, "SHA256SUMS"), "w", encoding="utf-8") as f:
        f.write("\n".join(sums) + "\n")
    manifest = {"generatedAt": time.strftime("%Y-%m-%d %H:%M:%S"), "source": REPO_URL, "total": len(picked), "tang": n_t, "song": n_s, "extra": n_x,
                "chunkSize": a.chunk, "perAuthorCap": a.per_author, "files": files,
                "criteria": ["唐诗三百首/宋词三百首优先，入门必背名篇降权（耳熟能详标签）", "搜索热度 rank/ + 名家加分", "绝句/律诗 20–200 字，宋词 ≤ 160 字（含长调）", "另收元曲小令/花间集/南唐/纳兰词/曹操诗/诗经，合计 ≤ " + str(a.extra), "单作者 ≤ 50 条", "OpenCC t2s 繁转简"]}
    with open(os.path.join(a.out, "MANIFEST.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1)
    print(json.dumps(manifest, ensure_ascii=False))

if __name__ == "__main__":
    main()
