# Mac 端内容工具

把外部数据集加工成有声小筑可直接导入的素材包（需求 F-10「开发机精选导入」：名篇、短句、出处明确，不盲目塞满）。

## 古典诗词素材包

```bash
# 1. 稀疏克隆 chinese-poetry（约 160 MB，只取 全唐诗 / 宋词 / rank）
mkdir -p .cache && git clone --depth 1 --filter=blob:none --sparse https://github.com/chinese-poetry/chinese-poetry.git .cache/chinese-poetry
(cd .cache/chinese-poetry && git sparse-checkout init --no-cone && git sparse-checkout set "全唐诗/*" "宋词/*" "rank/*" "唐诗三百首/*")
# 2026-12-19 起另收唐宋以外来源（可选，缺目录会自动跳过）：
(cd .cache/chinese-poetry && git sparse-checkout add "元曲/*" "五代诗词/*" "纳兰性德/*" "曹操诗集/*" "诗经/*")

# 2. 生成素材包（uv 自动装 opencc-python-reimplemented）
uv run tools/content/build-poetry-pack.py            # 默认 唐诗 2200 + 宋词 1000 + 其他 569（单来源 ≤ 150），每包 400 条
uv run tools/content/build-poetry-pack.py --tang 1500 --song 800 --extra 400 --chunk 500

# 3. 推送到手机并自动导入（App 进入素材页后执行，结果看 logcat YS/IMPORT）
scripts/import-pack.sh 192.168.1.23:38803 content/poetry/poetry-001.json
```

产物：`content/poetry/poetry-NNN.json`（App 导入格式：`{exportedAt, materials[]}`）、`MANIFEST.json`（数量与筛选口径）、`SHA256SUMS`。

### 筛选口径
1. 《唐诗三百首》《宋词三百首》优先收录（数据集自带清单，以作者+标题匹配），但「入门必背、妇孺皆知」的名篇（静夜思、春晓、悯农、水调歌头·明月几时有……脚本 `TOO_FAMOUS`）降权到只剩热度分——2026-12-19 口径：观众是成年人，不讲小学生的诗。
2. 其余按热度排序：`rank/` 目录的百度/Google/360/Bing 搜索计数取对数，名家作者列表加分；热度噪声大，只在同层内排序。
3. **不限唐宋、不限短**：唐诗绝句/律诗正文 20–200 字；宋词 ≤ 160 字（含长调，标签「长调」）；另收元曲小令（20–160 字、排除带「・」的套曲）、花间集、南唐二主词、纳兰词、曹操诗、诗经——合计 ≤ `--extra`（默认 600），单来源 ≤ `--extra-per-source`（默认 150）。
4. 单作者上限 50 条（诗经按章节计）；剔除残句与作者不可考（不详 / 无名氏 / 佚名）的条目（诗经除外，作者统一「佚名」）。
5. 繁体原文经 OpenCC t2s 转简体作为显示与朗读文本（确定性转换，非 AI 改写）；来源锁定 `sourceUrl`，标签「繁转简」。原文不改写，赏析/仿作留给阶段 03 的语音导演并明确标注。

### 条目字段
| 字段 | 取值 |
|---|---|
| title | 题名·作者 |
| displayText | 原文段落（换行分隔） |
| speechText | 题名，作者。+ 原文（播讲时先报题名与作者，换行处留白） |
| categoryId | poetry（内置栏目「诗词」） |
| tags | 唐诗/宋词、绝句/律诗/词牌、名家、小令、chinese-poetry、繁转简、作者 |
| origin / rightsStatus | CURATED / public-domain |
| emotion / tone / musicHint | 宁静 / 典雅沉静 / 古风轻音乐 |

### 导入行为
- 导入时 origin 为 CURATED/USER 的条目直接标记为已审核（DAO 只取 APPROVED 条目进库存），AI 生成素材仍需人工审核。
- 自动导入会跳过与库内哈希相同的条目（与素材页「跳过重复」一致）。
- ColorOS 下 adb push 的目录应用不可读，脚本已 `chmod -R a+rX`。

## 待扩展
- 笑话 / 猜谜 / 谜语 / 成语典故等栏目的公版数据源筛选（需先确认来源与授权）。
- 导入后的库存统计与栏目占比检查脚本。
