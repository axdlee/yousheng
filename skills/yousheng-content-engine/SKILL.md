---
name: yousheng-content-engine
description: 有声小筑的素材生成与内容引擎：Mac 端 chinese-poetry 诗词筛选打包（build-poetry-pack.py）、App 素材包 JSON 格式与自动导入链路、审核状态与库存口径、新鲜度/去重规则。做素材包、改导入格式、调筛选口径、写节目调度或去重逻辑前读。
---

# 内容引擎（有声小筑）

## 数据流
外部数据集 → Mac 工具筛选 → `content/<类别>/pack-NNN.json` → `scripts/import-pack.sh` 推到手机 → App 素材页自动导入（跳过重复）→ Room materials + FTS → ProgramScheduler 按栏目库存调度。

## App 素材包格式（MaterialRepository.parseJson）
```json
{"exportedAt": 1730000000000, "materials": [{"title": "江雪·柳宗元", "displayText": "千山鸟飞绝…", "speechText": "江雪，柳宗元。\n千山鸟飞绝…", "categoryId": "poetry", "tags": ["唐诗","绝句"], "origin": "CURATED", "author": "柳宗元", "sourceUrl": "…", "rightsStatus": "public-domain", "factRefs": "…", "emotion": "宁静", "tone": "典雅沉静", "voiceHint": null, "musicHint": "古风轻音乐", "segments": null}]}
```
- id 不随包走：导入时 `draft()` 重新生成；去重靠 `normalizedHash = sha256(normalize(title+body))`，近似重复靠 SimHash（汉明 ≤ 3）。
- origin：CURATED / AI / USER / AI_COMMENTARY。导入时 CURATED、USER 直接 APPROVED，AI 保持 UNREVIEWED（DAO 只查 APPROVED）。
- CSV 列头：title,displayText,speechText,categoryId,tags,author,sourceUrl,emotion,tone（也认中文列名 标题/正文/标签）。TXT：空行分块，首行「标题：」或「# 」作标题。

## 诗词包筛选口径（build-poetry-pack.py）
2026-12-19 口径（用户：不限唐宋、不限短、不讲妇孺皆知的名篇）：三百首优先但入门必背名篇（`TOO_FAMOUS`：静夜思/春晓/悯农/水调歌头…）降权到只剩热度分，当前一条不进包；名家 > 热度对数；绝句/律诗 20–200 字、宋词 ≤ 160 字（含长调）；另收元曲小令、花间集、南唐、纳兰词、曹操诗、诗经（合计 ≤ `--extra` 600，单来源 ≤ `--extra-per-source` 150）。单作者 ≤ 50（诗经按章节）；剔除残句与作者不详；OpenCC t2s 繁转简。当前 3769 条 / 148 位作者（唐诗 2200、宋词 1000、花间集 150、南唐 45、纳兰词 50、曹操诗 24、诗经 150、元曲 150），10 个包 poetry-001..010。数据集在 `.cache/chinese-poetry`（git 稀疏克隆，需含 全唐诗/宋词/rank/唐诗三百首 + 元曲/五代诗词/纳兰性德/曹操诗集/诗经，文件在仓库根目录而非 json/ 下）。
素材包只给「原文 + 出处」；解读式播讲稿由 App 内云端 LLM 按风格/人设生成（见 yousheng-local-ai 的声音剧本协议与「解读式播讲」提示词），诗词筛选不负责赏析。

## 自动导入链路
`am start -n com.yousheng.live.debug/com.yousheng.live.MainActivity --es autoImport imports/<文件>` → MainActivity 导航到素材页 → `MaterialViewModel.importAuto` 读 `getExternalFilesDir/imports/<文件>` → 解析 → 跳过重复入库 → `ProbeLog("IMPORT", ...)`（logcat 过滤 `grep "YS/IMPORT"`）。

## 调度与新鲜度（F-08/F-09，ProgramScheduler）
库存目标按栏目 30 分钟；新鲜 = 从未完整/部分播放过；库存不足时放宽历史冷却而不生成伪事实，并显示实际比例。真实诗词原文锁定，AI 只生成赏析/仿作并标注。

## 调用方式
- 生成包：`uv run tools/content/build-poetry-pack.py`
- 导入：`scripts/import-pack.sh <serial> content/poetry/poetry-001.json`
- 验证：`adb logcat -d | grep "YS/IMPORT"`；素材页栏目「诗词」计数应增加。
\n## 主播档案与提示词拼装（2026-12-19，ADR 0007）\n- （name/topics/background/specialties/tone/audience/avoid/stages）是主题与人设的单一真相源；默认 topics=["葫芦手作"]，用户可在「主播设定」页改或让 AI 一句话填写。\n- 生成提示词拼装顺序（）：profile.personaBlock() → 知识库 category=persona 的已确认条目 → styles → knowledgeFacts → forbiddenTopics； 携带主题， 用 topics 生成「与主题自然关联时用比喻带过去」的指令，不再写死葫芦。\n- 直播阶段：（空则回落 CraftStage 选材/制作/展示/包装）；每条 StageRule(key,label,categories,note) 决定阶段切换时栏目比重调整与留白（ 用 制作|手作|干活|实操 判定）。\n- AI 一键起草（）：draftFromSentence 返回档案字段 + 建议栏目 + 知识库初稿 + 风格初稿 + 节目主题；draftStyles / draftKnowledge / planThemeOf。产物入库口径：知识库条目 confirmed=false（用户核对后才进提示词）、风格 category=style、方案 builtin=false。\n- 知识库分类标签（通用）：style 解读风格 / story 经历·背景 / method 方法·过程 / craft 专业知识 / product 产品·参数·价格 / faq 观众常问 / persona 人设·语言风格 / forbidden 不提的话题 / other。\n- 禁止在逻辑、示例、占位里写死任何主题词；默认别名（Lexicon 的「葫芦课堂」等）只对应种子方案/栏目 id。\n

## 云端 LLM 生成口径（2026-12-19 实测）
- 默认模型 **glm-5.3-flash**（智谱编码套餐端点 https://open.bigmodel.cn/api/coding/paas/v4，用户口径；glm-5.4 思考慢、常 50–60 s 且把 max_tokens 吃光导致正文为空）。AI 设置页预设已固定为 5.3-flash；Key 只存设备 Keystore，测试 Key 只放 Mac /tmp，禁止写进仓库。
- 时延预期：3 条解读式稿 flash 约 12–40 s；补货日志看到 `generate:<cat> fail … timeout` 是模型慢于超时，不是断网（超时下限已设 240 s）。
- 模型输出不可信：`factClaims[]` 常被写成对象数组，`ContentGenerator.parse` 严格失败后会逐条宽松恢复（日志「严格解析失败已逐条宽松恢复 items=n/m」），不要为此改提示词大改结构；条数不足（只给 1 条）时提示词已强调「恰好 N 条」，仍不足就再点一次生成。
- 僵尸作业：进程被杀后 GENERATING 作业会在下次启动被 `failStaleJobs` 标成 FAILED「可点重试」，不要手工改库。
- 「AI 生成后自动审核入库」开关在 AI 设置页与创作室页各有一个入口，同一个值；关着时产物停在「待审核」区，直播池只用 APPROVED。

