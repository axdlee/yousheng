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
- CSV 列头：title,displayText,speechText,categoryId,tags,author,sourceUrl,emotion,tone（也认中文列名 标题/正文/标签）。TXT：空行分块，首行「标题：」或「# 」作标题。- CSV 自 2026-12-22 起多 3 列：`origin`（USER / AI / IMPORT…，忽略大小写）、`voiceHint`、`musicHint`；导入时栏目 id 在本机不存在的素材归「未分类」（必要时自动建该栏目），不再挂着悬空 id。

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


## 讲解篇幅规格与「简注不播」（2026-12-20，用户要求：诗词不能只读原文）
- `engine/ai/ContentSpec.kt`：每个栏目有 `Spec(minChars, maxChars, playableMinChars)`。诗词 poetry / 典故 history / 文化 gourd-culture / 审美 aesthetics = 700–1200 字（直播最少 300）；手艺 gourd-craft、craft、感悟 thoughts、怀旧 nostalgia、晚安 warm、职场 work-story = 500–900（最少 250）；对话 dialogue 450–900（50）；笑话 150–350（40）；谜语 80–200（30）；其余 400–800（60）。`interpretive` = 需要讲解的栏目集合（上面前两类）。
- **简注**：`ContentSpec.isSketch(m)` = `speechText.trim().length < playableMinChars`。简注不进直播候选池（PlaybackService 候选池过滤，`pinned` 的人工精选放行），库存目标也不靠它凑数；补货时发现该栏目还有「未讲解的简注」会触发讲解式改写。
- **已讲解** 标记：源条目 tag 加「已讲解」，产物 tag 加「解读」；两者任一存在就不再出现在「待讲解」里。改写入口有两个：素材页 AI 卡「AI 写成节目稿」（范围 = 某栏目或全库讲解类栏目，条数 1/2/4，风格取主播知识库里已确认的解读风格，产物按「自动审核入库」开关进 APPROVED 或 UNREVIEWED）；编辑页 AI 行（单条起草，`ContentDirector.draftFrom` 不入库，保留 id/来源/审核状态，原文进显示原文、节目稿进正文，点保存才生效）。
- 节目稿长度由 `ContentGenerator` 按 `rangeOf(categoryId)` 校验：normalize 后字数不在区间、含禁题、sha256 与已有重复、simhash 海明 ≤3 的近似稿都会被丢弃；只是偏短的会交给 `expandPrompt` 扩写一次。模型稿子偏短时先看日志里丢弃原因，不要放宽区间。
- `ContentSpecTest` 固定了篇幅区间、简注判定、pinned 放行和「已讲解/解读 不再算待讲解」；改口径先改测试。

## 无 Key 时跑真实生成链路：模拟 LLM（tools/testing/mock-llm.py）
- Mac 上 `(nohup python3 tools/testing/mock-llm.py 8787 > /tmp/mock-llm.log 2>&1 &)`（Python 3.14 首次启动慢，等 1–2 s 再 curl），`adb -s emulator-5554 reverse tcp:8787 tcp:8787`；App 的 AI 设置填 Base URL `http://127.0.0.1:8787`、主模型 `mock-explain`、不填 Key。App 只对 127.0.0.1 / localhost 放行明文（network_security_config.xml），10.0.2.2 会被拦，所以必须 adb reverse。
- 模拟服务实现 OpenAI `/v1/chat/completions`：从最后一条 user 消息里取 `{"request":{sourceTitle,sourceText,categoryId,count}}`，回 1–4 条合规 item（标题「原题·聊聊」、显示原文 = 原正文、正文按栏目篇幅 785–803 字 / 540 字、tags [解读]、factClaims、soundScript），字数保证过校验。它只能验证链路（提示词拼装 → 请求 → 解析 → 校验 → 入库 → 计数），稿子文案无意义，不代表真实模型质量。
- 已跑通：编辑页单条（如梦令 → 785 字，保存后待讲解 58→57）与素材库批量（每个栏目 2 条 → 已写成 20 条，待讲解 57→37，产物在「未审核」）。模拟器素材库里留着这 20 条模拟稿，走查时不要当真实内容。
- 模拟器当前 AI 配置指向 mock；要测真实模型改 Base URL / 模型 / Key 即可，不用时 `pkill -f mock-llm.py`。
- 决策记录：`docs/decisions/0011-简注不播与栏目篇幅规格.md`；PRD 逐项状态见 `docs/testing/功能覆盖矩阵.md`。

## 栏目规则（2026-12-20，ADR 0012）

- PRD 第 130 行「每个分类可定义…」落在 `Category` 实体的 10 个字段：purpose / defaultLength / tone / pace / voiceHint / musicHint / originalRatio / factRule / forbidden / example（Room v7，`MIGRATION_6_7`）。**空串 = 沿用引擎按栏目类型的默认值**。
- 入口：节目编排页头「栏目」→ `CategoryListScreen` / `CategoryEditScreen`（`feature/plan/`）。内置栏目可改规则不可删；自定义栏目下还有素材时不能删（先批量「改栏目」移走）。「AI 补全规则」= `CreativeAssistant.categoryRule`，只覆盖当前为空的字段，点保存才落库。
- 读取方：`ContentDirector` 组 `GenerationRequest` 时 `lengthRange = rule.defaultLength`（空则 `ContentSpec.rangeOf(categoryId)`），`tone` 进 styles，`forbidden` 按顿号 / 逗号拆进 forbiddenTopics，其余并成「栏目规则（用户定义）」一条进 knowledgeFacts；`PlaybackService.prefetchBedMusic` 在方案段没写 musicHint 时回退栏目的 musicHint。
- `defaultLength` 用「500-900」区间字串，与 `GenerationRequest.lengthRange` / `ContentSpec` 同格式；解析失败 `ContentGenerator` 回退 `ContentSpec`。
- AI 建议新栏目（`CategoryDraft`）顺带给 purpose / tone / example / music，入库时写进新栏目；mock-llm 有 `category_rule` 分支（`请给出这个栏目的规则`）。

## 生成后台作业与取消语义（2026-12-20，用户要求「耗时长的生成要能后台跑」）
- 创作室生成 / 改写、素材页整库「AI 写成节目稿」、首次引导初始化都走 `engine/ai/AiJobRunner.submit(tag, label) { … }`：进程级作用域，页面退出 / 切后台不中断；运行期间 `feature/ai/AiJobService`（dataSync 前台服务）挂通知「AI 正在…」+「全部取消」；作业清空自动停服务并补「AI 任务完成」通知。播放服务补货不走它（本就在服务作用域）。
- 同一 tag 重复提交会取消上一个；页面忙态 = 页面内短操作 ∨ `AiJobRunner.tasks` 非空（StudioViewModel.busy / MaterialViewModel.aiBusy 已合并）。
- 取消：`cancelAll()` 把作业表「生成中」标 CANCELLED「已取消」、取消协程、**立刻**停服务撤通知；正在飞的 HTTP 打断不了，返回后被丢弃。
- 坑：`runCatching` 会吞 `CancellationException`——作业循环里调用模型必须显式 `catch (c: CancellationException) { throw c }`（ContentDirector.rewrite / ContentGenerator 扩写已改），否则「取消」会记成「失败」；`ContentGenerator` 文件里有自己的 `data class Result`，`kotlin.Result` 要写全名。
- 验证方法：`YS_MOCK_DELAY_MS=30000` 起 mock-llm → 开始生成 → Home → `dumpsys activity services com.yousheng.live.debug | grep AiJobService` 看 `isForeground=true types=0x1`；通知 IMPORTANCE_LOW 是折叠态，「全部取消」要先点行尾箭头展开（坐标约 964,1218）再 `uitap tap=全部取消`。

## 改写短稿保留（2026-12-20，ADR 0013）

- 篇幅区间（ContentSpec，讲解类 700–1200 字）是写稿目标，不是硬校验：`ContentGenerator.parse` 只拒绝低于栏目可播下限（简注阈值）或超上限的条目；只是篇幅不足、其余校验都过的条目交给扩写一次，**不记拒绝**。
- 扩写失败（超时 / 截断 / 无效 JSON）或扩写稿没过校验 → 保留原稿入库，日志 `expand:<栏目> 扩写失败，保留原稿：…`；扩写 `maxOutputTokens` 8000（整条 JSON 含 segments + 声音剧本，正文会再带一遍，4000 真机截断）。
- 真机 12-20 12:30–13:10 的改写作业「拒绝 1–3 条」全是「长度 574–699 字超出 700–1200」或「过短且扩写失败：模型返回的不是有效 JSON」，这是旧口径。

## LLM 流式输出与生成预算（2026-12-20，ADR 0014）

- `LlmClient.chat` 一律走 SSE 流式：`Accept: text/event-stream`、请求体 `stream:true`（OpenAI 另带 `stream_options.include_usage`），`StreamAccumulator` 双协议累积 delta；HTTP `readTimeout` = 90 s 只做**卡住检测**（有字节就不超时），连续 90 s 无字节 → `网络错误：…（已收到 N 字后中断）`，retryable。真机依据：非流式时服务端 4 分钟不出字也要等 245 s 读超时才发现。
- 预算下限（`ContentGenerator`）：生成超时 ≥ 480 s；`max_tokens` = max(配置, 1000 + 4200×条数)，上限 32 000；扩写 12 000；截断自动翻倍不变。日志 `in=/out=` 的 completion tokens 来自流末块 usage（无 usage 时按正文长度估算）。
- 流式累积为空时退回整段 JSON 解析，所以 mock-llm（非流式）与假实现单测都不受影响；要模拟「服务端卡住」用 `YS_MOCK_DELAY_MS` + 中途断连。
- 「扩写稿未通过校验，保留原稿：」后面一定有原因（「扩写后仍只有 N 字（栏目下限 X）」/ 再次拒绝原因 / 「模型没返回可用条目」），为空说明是旧包。

## 双主持稿、时间词与截断 JSON（2026-12-20，ADR 0017）
- `GenerationRequest.duoHost`（配置了对话第二音色即 true）：提示词要求 segments 每段带 speaker「主播 / 搭档」、两人自然交替（讲解类搭档只接话 3–6 次）。播放侧「搭档」固定第二音色，换角色间隙 ≥600 ms × 停顿倍率。实测 glm-5.3-flash 会把正文放进 segments、speechText 偏短，属已知。
- 稿子会被缓存反复播出，所以：提示词禁止具体钟点/日期/相对时间；`TimeMention.soften` 生成后抹掉「下午三点多，」这类句首钟点（body 必须含时段词才抹，「三点建议」不误伤）；调度时 `TimeMention.mismatches` 把时段不符（DAY 5–13 / AFTERNOON 13–18 / NIGHT）的稿排后但不停播，缓存键不变。
- 截断 JSON：`LlmClient.JsonSalvage` 保留完整 item 闭合括号；模型自报 length/max_tokens 且无可救 → max_tokens 翻倍重试（≤32000）；模型自报 stop 却没闭合不重试；失败全文落盘 `files/ai-failures/<时间>-<purpose>.txt`（`LlmFailureSink.dump`，YouShengApp 设置）。严格解析仍失败则逐条宽松恢复。
- 新栏目规则/风格/档案只影响写稿，不影响缓存；改稿子、改语速、改读法规则版本才作废缓存。


## 首启去种子化与栏目可管理（2026-12-20，ADR 0019）
- `SeedData` 不再自动入库：`AppGraph.ensureSeeded` → `SamplePackUpgrade.cleanupLegacySeeds`（一次性：seed- 素材软删进回收站、builtin/旧 id 方案删除、剩余方案未引用的内置栏目删除、当前方案被删清空、`sampleUpgradeDone=true`）。示例内容只在首页空库「放入示例内容」/ 栏目页空态「放入示例栏目」/ 方案页空态「导入示例方案」时导入，三处都 `SeedData.importInto + LocalCommandParser.loadLexicon`。
- 本地指令引擎词表从库读：`LocalCommandParser.loadLexicon(db)`（`dbPlans`/`dbCats` 优先，SeedData 兜底），`MainActivity.onResume` 刷新；改方案/栏目名后不用重启。
- 栏目删除级联（`CategoryViewModel.delete`）：素材 `softDeleteAll` 进回收站 → 遍历方案 `PlanCodec.decodeSegments` 去掉该栏目段，段删光就删方案 → `categoryDao.deleteAny`（内置也可删）→ 当前方案被删 `setPlan("")` → 提示「N 条素材进了回收站，M 个方案已删除，K 个方案去掉了这个栏目的段」。
- 单栏目 AI 写稿：`CategoryViewModel.aiWrite(c, n, style)` 与 `MaterialViewModel.aiWriteNew(categoryId, n, style)` 都 `AiJobRunner.submit` + `ContentDirector.refresh(MANUAL, categoryId, null, null, n, config, style, autoReview)`，退出页面不中断。
- 预合成 `CommandAction.PRE_SYNTH`（仅 UI）：`PlaybackControl.preSynthesize(ids)` → `startPreSynth()` 队列 ≤60 条、已有缓存跳过、PTT 按住等、过热且本地优先暂停，结果 `PlaybackLink.emitResult("presynth:…")`；预合成进行中 `preSynthing` 计入 `live()`，否则待命态会被判死。
- 引导：`OnboardingRoute(start)` 可跳到 INIT 步重跑；`finish()` 不再放示例包；INIT 产物 `autoReview=true` 直接入库；首页 `libraryEmpty` 即显示引导卡。

## AI 就近接入与创作室收敛（2026-12-21）
- 创作室 `StudioScreen` 只留：生成内容 + 「更多 AI 能力」三行链接（一句话创建节目→`PlanListRoute` / AI 写成节目稿→`MaterialListRoute` / AI 建议新栏目→`CategoryListRoute`）+ 作品故事；不要再往创作室加 改写/生成方案/风格扩展 卡。
- 栏目管理页头「AI 建议」：`CategoryViewModel.suggest()` → `CreativeAssistant.suggestCategories` → `suggestions` 卡逐条「加入栏目」（`Category(id = cat-uuid8, sortOrder = 90, builtin = false, purpose/tone/example/musicHint 来自 CategoryDraft)`）。
- 知识库「一句话口述 → AI 帮我写成一条知识」：`KnowledgeViewModel.draftKnowledge`（purpose `knowledge_draft`，回填 title/content/category，保存才入库）。
- **新增任何 AI 入口都要 `onCall = { logs += it }` 收集 `AiCallLog` 并在 finally 里 insert**，否则不进「最近调用」和今日 token 用量。
- 方案编辑器页顶「一句话重排这份方案」（PlanViewModel.rearrange，可撤销/保存）；mock-llm.py 已有 suggest_categories / knowledge_draft 分支。

## 简注兜底（2026-12-21）

- `PlaybackService.loadPool` 过滤简注后，**过滤后为空但原本有素材的栏目会把简注放回来**：示例包全是「原文 + 一句话」简注（craft 38–57 字 < 250、诗词 < 300），全挡会让点灯直接掉进「只听音乐」，用户以为播放坏了。
- 写了讲解稿后正式稿优先（调度器 `readyAudio` / 篇幅优先），简注自然被挤出；日志 `YS/POOL 简注不播 count=N 放行为空栏目兜底=M`。
- 空库点灯不再静默：`startSession` 找不到方案时向 `PlaybackLink.results` 发 `FAILED` 回执「还没有节目方案：先在首页放入示例内容，或到 AI 创作室建一个节目」，浮窗消息区与首页 snackbar 都显示。

## 素材库与知识库的操作口径（2026-12-22，用户 m22774 反馈后补齐）

- **点播**：卡片「播放」/ 批量栏「播放所选」→ `CommandAction.PLAY_MATERIALS`（仅 UI）→ `PlaybackService.playMaterials`：无会话先 `startSession(null)`，有会话 `insertItems(ids, now=true)` 立即结束当前条后播，一次 ≤60 条。
- **合成 / 重新合成**：卡片「合成语音」有缓存时走 `preSynthesize(ids, force=true)`（先删该素材音频缓存）；批量「合成语音」弹对话框「全部重新合成 N 条」/「只补缺的 N 条」；回执「正在重新合成：N 条」/「已加入预合成：N 条」，结果看 `YS/PRESYNTH: 预合成结束 总计/新合成/已有跳过/失败`。
- **筛选**：栏目胶囊多选（`MaterialFilter.categoryIds`，「全部」= 集合为空），标签墙默认 12 个 + 展开/收起（选中标签始终可见），筛选面板默认收起（按钮「筛选 · N」）。「AI 写成节目稿 / AI 写新内容」的范围跟随多选栏目。
- **回执只弹一次**：页面不要再自己 `PlaybackLink.results.collect` 弹 snackbar，MainActivity 根级已统一显示。
- **知识库 AI**：页首「AI 快速添加」= 新增对话框；新增时口述 →「AI 写成知识并加入」直接入库（待确认，不进提示词）；编辑时口述 →「AI 融进这条」= `draftKnowledge(sentence, existing=item)` 融进原条目只回填不保存。口述/风格描述草稿存 VM（`draftLine/styleDesc`），跳去 AI 设置再回来不丢；提示显示在对话框内（页面顶部的 message 行被对话框遮住）。
- **同标题去重**：新建时 `dao.byTitle` 命中已有条目 → 并进该条：内容相同不重复建；已确认旧条目内容不同 → 新内容追加在原文后并取消确认（需重新确认）；编辑已有条目不去重（避免改名写到别的条目上）。

## 数据层口径（2026-12-22 第五轮审计）
- 导出 JSON 带库内状态：reviewStatus / favorite / pinned / playCount / lastPlayedAt / createdAt；旧文件没有这些字段按缺省。
- `parseJson` 不再吞异常：坏文件由外层 VM 给「导入失败：…」具体原因。
- `normalizedHash` 唯一索引覆盖回收站行：保存/导入前 `byHashAny`，撞回收站行先 hardDelete，撞活着的行丢弃。
- `hardDelete` 先删 `audio_cache` 对应 wav 与缓存行，再删库行/FTS。
- 备份恢复前真打开备份库跑 `PRAGMA integrity_check`；旧库先改名 `.bak`，拷贝失败回滚。
- 保留策略：command_log / ai_call_log / play_events 留 90 天；plan_revisions 每方案 20 个；90 天前已结束的会话连同 queue_items 一起删。
