---
name: yousheng-ui-interaction
description: 有声小筑（YouSheng）的页面交互规则与走查铁律：含输入框的 AlertDialog 必须 imePadding + YsDialogProps 让位软键盘、返回键与未保存确认、一次性提示用 SharedFlow、破坏性操作先停播再动数据、开关行 / 说明按钮 / 无障碍语义、窄屏与大字号、触控目标与滚动流畅度、状态反馈与防抖、键盘流转、权限拒绝路径、进程重建草稿恢复、记录型列表分页，以及 v0.4.3–v0.4.5 各页（首页 / 素材 / 方案 / 栏目 / 语音控制 / 主播设定 / 知识库 / 克隆抽屉）的交互口径与 walk 脚本坑。改页面行为、加对话框 / 表单 / 提示、写或跑走查脚本前读；视觉与版式读 yousheng-ui-design。
---

# 有声小筑 UI 交互规范（yousheng-ui-interaction）

> 2026-12-24 从 `yousheng-ui-design` 拆出：那份只留视觉与版式，这份收所有「怎么响应、怎么回执、怎么防误触、脚本怎么找」的规则。条目按轮次追加，后面的覆盖前面的；与设计稿冲突时以这里最新一条实测为准。

## 铁律速查（最新口径，细节见后文对应小节）
- 一次性提示（toast / snackbar 类）一律 `MutableSharedFlow` + 页面 `LaunchedEffect(Unit) collect`；禁止 `StateFlow<String?> + consume()`（会在显示前自取消）。
- 含输入框的 `AlertDialog` 必须同时传 `modifier = Modifier.imePadding()` 与 `properties = YsDialogProps`（见末节）。
- 对话框与去 AI 设置框的按钮用 `YsConfirmDialog` / `feature.plan.TextAction`，不出现裸 M3 `TextButton`；成对按钮放不下用 `YsButtonRow` 自动上下叠放。
- 系统返回键 / 返回手势与顶栏箭头走同一条确认：有未保存修改先弹「放弃未保存的修改？」（`BackHandler(enabled = dirty)`，素材 / 方案 / 栏目 / 知识库 / 主播设定 / AI 设置）。
- 清理缓存 / 恢复备份 / 重置 / 删除：先停播、等应用级 AI 作业退出，再动文件或库；不可逆操作用 `YsSecondaryButton(danger = true)`，删除先确认。
- 破坏性与批量操作的回执走根级 snackbar（素材页 / 知识库 `vm.toast`），页面内不要再各弹一套。
- `ModalBottomSheet` 里收键盘：`keyboard` / `focusManager` 必须在内容 lambda 内取，先 `hide()` 再 `clearFocus()`。
- 开关行 `YsSwitchRow` 整行 `toggleable`、开关本体不响应点击；说明按钮 `YsHelpTip` 触控 44dp；输入框 label 写进语义（`YsField` / `LocalYsFieldDesc`），单行框回车 = 下一项、最后一个收键盘。
- 通知权限不在首页首次组合时请求，延后到用户点「开始」；权限被「不再询问」用 `rememberPermissionRequest` 的「去设置」直达应用信息页。
- 记录型长列表用 `LimitPager`（调大 LIMIT 重查，不用 OFFSET），汇总数字别拿已加载列表算。
- 走查脚本：`tap` 找不到会自动 seek（慢），重名入口用 `taplast=`，长按 = `swipe=x,y,x,y,900`，每段前 `am force-stop` 清残留对话框，长脚本分段跑；折叠区展开后目标常在底部先 `to_visible`。

---

## 交互全方位复审（2026-12-21）
- 通知权限不要在首页首次组合时请求；延后到用户明确点「开始」时，避免把系统弹窗变成首屏拦截。
- 首页音色选择器的「管理」应直达音色管理页，不要先落到「更多」根页。
- 说明问号的触控区可放大到 36dp，但语义角色必须是 `Role.Button`，contentDescription 使用「打开说明」。
- 清理缓存、恢复备份、重置数据属于破坏性操作：先停播，等待应用级 AI 作业退出，再改文件或数据库。
- 引导初始化未全部完成时，不允许进入完成页；WAITING/FAILED 必须留在当前步骤并提供重试。


## 素材页与知识库页交互约定（2026-12-22）

- 素材卡右列图标顺序：收藏 / 必播 / 播放（金色 PlayCircle）/ 合成语音（GraphicEq，有缓存灰）/ 屏蔽 / 删除；不再同时放「试听」和「播放」。
- 批量栏按钮横向可滚：播放所选 / 合成语音 / 改栏目 / 标签 / 删除所选或恢复 / 取消。合成对话框用 M3 `AlertDialog(title/text/confirmButton/dismissButton)`，confirmButton 内用 `Row + TextAction` 放两个动作，不要在 text 槽里写跨行嵌套 Composable。
- 筛选面板默认收起；栏目胶囊可多选；标签墙默认 12 个。
- 知识库页首行：状态胶囊 + 「?」+ 右侧「AI 快速添加」；对话框里 AI 按钮下方紧跟一行提示文字（页面级提示会被对话框遮住）。
- 自动化定位文案：播放、合成语音、重新合成语音、播放所选、全部重新合成 N 条、只补缺的 N 条、筛选、收起筛选、筛选 · N、展开全部 N 个、收起、AI 快速添加、AI 写成知识并加入、AI 融进这条。


## 交互闭环第三轮约定（2026-12-22，用户「主动点」反馈后补齐）

- **撤销令牌只给带逆命令的结果**：`CommandDispatcher.ok()` 在 `inverse == null` 时不返回 `undoToken`；切阶段 / 切方案 / 换音色 / 收藏 / 屏蔽 / 补货开关都有逆命令（`PlaybackControl.currentStageKey / currentPlanId / currentVoiceId` 提供回退值），跳过、停止、音量这类不可逆命令不带。首页 snackbar 的「撤销」、遥控网页「撤销上一步」只在有令牌时出现。
- **浮窗回 App**：面板标题点击与占麦态短按说话条都 `openApp`（首页指令框在首屏）；只有按住 ≥600 ms 才重试录音。「风格」按钮只在服务回 APPLIED 后才前进方案游标，成功文案由 `PlaybackLink.results` 统一给出，不先写。
- **遥控网页**：固定按钮之外三行下拉（直播阶段 / 方案 / 音色）来自 `/api/options`（需令牌），选中即发命令并回到占位项；开发调试用 `adb emu redir add tcp:8766:8765` 转发（服务只绑本机 IP，adb forward 不通）。
- **危险操作一律 `YsConfirmDialog`**（title / text / confirmLabel / onConfirm / onDismiss）：彻底删除、删音乐、删知识、删平台数据、删方案段、清空档案、删音色、清 Key、清日志、清播放记录；确认后必须有结果提示（snackbar 或行内文案）。
- **语音控制页六节不可再丢**（fe7d957 曾整段删掉）：播讲引擎与云端 TTS / 本地模型状态 + 导入 zip / 多音字卡 / 浮窗权限 / 麦克风权限与按住说话 / 离线 ASR / 录音能力检查。改这页前先 `git log -S'按住说话' -- 该文件`。
- **素材编辑页**底部固定「试听与合成」卡（试听 / 合成语音 / 立即播放，自动先保存）；AI 写稿不再按栏目限制。播放历史时间轴里有素材的事件行可点，弹层给 重播 / 收藏 / 本场不再播放 / 编辑素材（命令带 `materialId`）。


## Navigation 3 的 ViewModel 作用域与 Flow 写法（2026-12-22，走查 139）
- `MainActivity` 的 `NavDisplay` 必须传 `entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator())`（navigation3 1.0.1：`rememberSceneSetupNavEntryDecorator` 是 internal、NavDisplay 自己加；`rememberSavedStateNavEntryDecorator` 不存在，叫 `rememberSaveableStateHolderNavEntryDecorator`）。不传时 `viewModel()` 全落到 Activity 作用域：全 App 每个页面类只有一个 VM，弹出也不清，恢复备份后素材页一直停在旧库数据。
- 页面 `viewModel(factory = X.factory())` 默认按导航条目隔离、随条目弹出清理；列表页与编辑页各自 `viewModel()` 就是两个实例——跨页共享状态只能走 Room Flow / Settings / 单例（AiJobRunner、PlaybackLink），不要靠「同一个 VM」。编辑页自己按 id 加载（`vm.open(planId)`）、自己收集 `vm.message` 显示 snackbar。
- 换库（恢复备份 / 重置数据）后仍保留 `key(resetEpoch) { NavDisplay(...) }` 与 `LaunchedEffect(resetEpoch)` 退回首页；恢复成功的提示用 `PlaybackLink.info` 在首页显示金色提示条（错误才用 `PlaybackLink.notice` 红条）。
- Lint `FlowOperatorInvokedInComposition` 是 error：`flow.map{}.distinctUntilChanged()` 必须包在 `remember { }` 里再 `collectAsState`，不能在 composable 里直接链式调用。
- 失败文案口径：AI 失败统一走 `LlmClient.friendly(e)`（401/404/429/5xx/连不上/超时），文案含「AI 设置」的页面给「去 AI 设置」直达；服务返回的 JSON / `Failed to connect` 原文不再直接显示给用户。


## 旋转、返回与未保存（2026-12-22 第六轮审计）
- 编辑页的表单不要放 `remember`：放 VM（StateFlow 或 VM 内缓存），VM 的 `open/load` 加「同一条已加载就不重载」守卫，旋转后修改不丢；VM 缓存只能在页面 `loaded` 之后写回，否则空白初值会先占住缓存、load 永远读不到库（栏目编辑页踩过）。
- 对话框/临时开关态用 `rememberSaveable`（boolean / String / Int? 可保存，`Set<String>` 需注意）；一次性动作（脚本导入、初始筛选）记「上一次处理过的值」而不是布尔标记，换了新值仍要处理。
- 有未保存修改的页面三处都要拦：顶栏箭头、`BackHandler(enabled = dirty)`（系统返回键与预测性返回手势）、以及 `dirty` 必须比对打开时的原稿（`original` / `initialForm`），不能「有内容就算改过」。
- 大字号 1.3× 回归：两格 tile 的标题要 `maxLines = 2` + `weight(1f)`，不能单行省略。


## 开关行、说明按钮与无障碍约定（2026-12-22 第七轮审计）
- `YsSwitchRow` 整行 `Modifier.toggleable(role = Switch)`，`YsSwitch` 本体传 `onCheckedChange = null` 只负责画；自己拼的开关行（如首页「自动补货」）照此写，点标题文字也能切换，读屏只有一个可点目标。
- `YsHelpTip` 触控区 44dp（视觉仍 18dp 小圆），contentDescription 自动为「说明：」+ 前 20 字，不要手写「打开说明」。
- 头部图标按钮视觉 36dp 时外包 48dp 盒（`Modifier.size(48.dp)` + `contentAlignment = Center`）；行内文字动作左右 padding ≥ 8dp 且带 `role = Role.Button`；滑杆 `Slider.semantics { contentDescription = label }`、行 `heightIn(min = 44.dp)`；`YsField` 自动把 label / password 写进语义，Key 字段用 `password = true` 即打码。
- 会切换状态的图标按钮 contentDescription 要随状态变（「展开高级 / 收起高级」）。


## 素材筛选面板与标题（2026-12-22，第九轮）

- 筛选面板顺序：来源 → 收藏/必播/未审核 → 作者（库里实际填过的，>1 个才显示）→ 情绪 → 时长（≤1 分钟 / 1–3 分钟 / >3 分钟）→ 使用时间（未播过 / 7 天内播过 / 30 天内播过）→ 标签（默认 12 个）。四组新筛选用 YsPill 多选，计入「筛选 · N」。
- 筛选生效时页标题写「筛选出 N 条 / 共 M 条」，否则用户看不出筛选有没有起作用。
- 语音控制页新增「底乐闪避」两滑杆与「接管提醒」秒数芯片；数据管理页「缓存上限」胶囊 1/2/4/8 GB/不限。


## 搜索框、排队动作与设置跳转（第十轮，2026-12-22）
- 列表页搜索框统一 @YsField(value, onValueChange, placeholder = "搜索<对象>")@，作为 LazyColumn 的第一个 item 放在胶囊行之前（音乐中心「搜索曲名或分类」、栏目管理「搜索栏目」）；过滤在 VM 侧做，清空即恢复。
- 排队执行的命令（AFTER_ITEM）给 snackbar 动作「立即<动作>」（apply=NOW）；分发器同一动作只留最新一条，不会在边界重复执行。
- 诊断页需要用户去系统设置才能解决的行用 @Item(..., alwaysFix = true) { startActivity(...) }@，按钮文案「去设置」，OPLUS 专有组件打不开时回退应用详情页。
- 首页库存卡「焕新」是四个胶囊（焕新 / 轻焕新 / 换主题 / 换一批），对应 REFRESH 的 REPLENISH / LIGHT / THEME / FRESH。


## 对话框按钮与大字号（第十二轮，2026-12-22）
1. 对话框动作一律 `CTextAction(label, onClick, danger / color)`：危险动作 `danger = true`，次要「取消」`color = MaterialTheme.colorScheme.onSurfaceVariant`；不要再写裸 `TextButton`。
2. 并排两个 YsSecondaryButton 的卡片用 `FlowRow(horizontalArrangement = spacedBy(10.dp), verticalArrangement = spacedBy(10.dp))`，按钮 `fill = false` + `Modifier.widthIn(min = 140.dp)`，不要给 weight：FlowRow 里带 weight 的子项仍被压成半行再省略（12-22 实测）；去掉 weight 后 1.0× 同行、1.3× 放不下整行换行，不会截成「重置全部…」。
3. 页首帮助不要只放一个「?」：用 `YsSectionLabel("小节名", help = …)`，与其它页小节标题同款。
4. 状态文字只出现一次：右侧已有「已就绪」就不在副标题再写一遍；名称与统计分两行（名称 onSurface，统计 bodySmall），大字号不拆词。
5. 今日 token 等大数用 `TextNormalizer.tokens(n)`（43.6 万 / 1.2 亿 / 千分位），输入框里仍用裸数字。
6. 时间范围同一天只写第二个时间；未结束的场次 PLAYING 叫「进行中」，暂停 / 接管叫「未结束」。


## 可读性与输入效率（第十三轮，2026-12-22）
1. 大卡（渐变底）上的次要文字用 HeroMuted `#E2DBCD`（最亮处 3.59 / 中段 5.22 / 深处 8.09）；新加文字色先按 WCAG 公式在渐变最亮 / 中段 / 最深三点各算一次，低于 4.5 不上。
2. 数值输入一律给 `keyboardType`（整数 Number、小数 Decimal）；YsField 聚焦会自动转金描边，页面里不要再包一层。
3. 密码 / 关键单行框给 `imeAction = Done` 并在 KeyboardActions 里 `clearFocus()`，让用户不滚屏就能看到「保存」；有「执行 / 发送」按钮的单行框（如首页指令栏）给 YsField `onSubmit`，回车即执行并收键盘，不要让用户再点按钮。
4. 测输入体验前把模拟器 IME 切回 LatinIME（ADBKeyboard 没有数字键盘与 ✓ 键），测完切回 ADBKeyboard 方便 input text。


## 窄屏与大字号（第十四轮，2026-12-23）
1. 成对按钮（主 / 次、复制 / 生成、清理 / 重置）一律用 `YsButtonRow(left, right)`，不要手写 Row + weight：等效宽度不够时它自动上下叠成整行，不会出现「使用并…」。
2. 胶囊文字可能长的（带括号说明的引擎名）用 `YsPill(fit = YsPillFit.Wrap)`；短但必须完整的（CosyVoice2 / MOSS-TTSD 这类目标芯片）用 `YsPillFit.Keep`，让 FlowRow 整枚换行而不是压扁。
3. 两列网格（更多页 TileGrid）在等效宽度 = screenWidthDp / fontScale < 380dp 时改单列；每格文字宽度不足 100dp 就会出孤字。
4. 列表右下有悬浮钮的页面，滚动容器底部留白 ≥ 96dp（YsScrollColumn bottomSpace / LazyColumn contentPadding.bottom）。
5. 命令回执（PlaybackLink.results）只由 MainActivity 根级 snackbar 提示，页面 VM 不要再把 send 的回执 emit 一次。**铁律：MainActivity 把回执画在 `PlaybackLink.snackbar` 上，页面骨架必须用 `YsScaffold`（或手动 `YsSnackbarStack { SnackbarHost(local) }`）**——首页曾用裸 `androidx.compose.material3.Scaffold` + `snackbarHost = { SnackbarHost(snackbar) }`，导致 `PlaybackLink.snackbar` 从未被组合，首页指令栏、历史胶囊、音量滑杆、焕新/换主题与插播边界的所有执行/失败回执全部静默吞掉（2026-12-25 模拟器实测发现；修复后 uiautomator 必须能搜到结果文案，不能只查 logcat，因为 snackbar 不写 logcat）。
6. 胶囊容器不要用裸 Row：三枚以上放不下的用 FlowRow（Keep 芯片整枚换行）；弹层 / 卡片里的成对按钮同样用 YsButtonRow。7. YsRow 右侧状态字在等效宽度不足时自动移到副标题下，不要在页面里手改。8. 验收时除 1.0× 外，再跑 `wm density 480`（360dp）× 1.3×：python3 tools/testing/walk.py 同一脚本；首页底栏用 taplast=方案 / taplast=素材。


## 触控目标与流畅度（第十五轮，2026-12-23）
1. 可点击元素按最小边 44dp 验收：YsIconButton 48dp、TextAction heightIn 44、YsHelpTip 44、胶囊高 44；不要用裸 Icon + clickable（实际触控 = 图标尺寸）。
2. 量化用 `python3 tools/testing/touch-audit.py <dump 目录> --density 420`（配 pages.walk 的 `dump=` 步骤）；uiautomator 的 bounds 是被祖先裁切后的可见 bounds，贴屏边 / 被列表视口裁掉的半截节点不算。
3. 列表滚动基线用 `python3 tools/testing/jank.py emulator-5554 --label 页名`：p90 > 32ms 或 janky > 10% 再查；模拟器数字只做页面间比较。
4. 横屏不是目标场景：只定向截图确认不崩、底栏在；不跑全页脚本（入口都要滚动查找，极慢）。


## 状态反馈与操作防抖（第十六轮，2026-12-23）
1. 调 AI 的入口函数第一行就查忙碌标志（`if (busy.value) return@launch`），不要等第一个挂起调用返回再置位：`llmConfig()` 这类挂起函数返回前按钮还是可点的。
2. 按钮忙碌态要同时改文案（「编排中…」「AI 正在填…」「生成中…」）并 disabled，用户点完立刻看到变化；用 uiautomator 验证时 0.4 s 内旧文案应已消失。
3. BottomSheet 里的「开始 / 生成」加一次性 `fired` 守卫：面板收起动画期间还能再点一次。
4. 用手势（`pointerInput + detectTapGestures`）实现点击的容器必须补 `semantics`（onClick / onLongClick + role），否则 TalkBack 没有可点动作、触控审计也看不见。
5. 离线反馈要有出路：错误文案走 `LlmClient.friendly`，含「网络错误」与原始原因，用户输入不清空。模拟器上断网要去掉 `adb reverse`（`svc wifi disable` 对 loopback 不生效）。
6. 连点实测方法：mock LLM 设 `YS_MOCK_DELAY_MS=6000`，两次 `input tap` 间隔约 150 ms，数 mock 日志里的 POST 行。


## 无障碍与键盘流转（第十七轮，2026-12-23）
1. 可点击 / 可勾选节点必须自带 text 或 contentDescription（复选框用「必播：标题」「选中：标题」格式）。验收：走查脚本每页加 `dump=名`，再跑 `python3 tools/testing/a11y-audit.py <目录>`，no_name 必须为 0。
2. 输入框的读屏名来自 YsField 的 label / placeholder，InField 包裹的字段自动带标签；uiautomator 里 EditText 自身 content-desc 为空、名称在子节点上，是 Compose 1.10 的节点结构，不是缺陷。
3. 单行框键盘回车 = 下一项（最后一个收键盘），需要回车提交的传 onSubmit；多行框回车 = 换行。分隔符列表字段（顿号 / 逗号分隔再 split）必须 singleLine = true，否则回车 / TAB 会被解析吃掉、看起来像没反应。
4. 对外文案不说 TTS / RTF 行话：用「播讲引擎」「实时率 RTF」；设置页语境的「云端 TTS」「今日 token」可留。入口名 = 页面标题（「遥控配对」）。
5. TalkBack 朗读顺序只能在真机听；模拟器开 TalkBack 后 walk 会失效（settings delete secure enabled_accessibility_services 关掉）。


## 副机遥控网页（第十八轮，2026-12-23）
1. 遥控页是 `RemoteControlServer.kt` 里的 PAGE 常量（唯一不在 Compose 里的界面），配色 / 圆角 / 字体与 App 同一套深夜书斋：bg #0E0E10、surface #19191C、金 #C9A86A、字 #F2EFE9、次要 #A19C93、红 #D9635B；标题宋体栈，分组用金色竖条 h2。
2. 触控 ≥ 44px：按钮最小 48px 高，下拉用 appearance:none 的 select 竖排 48px 并自绘箭头；输入框写 min-width:0（flex 行里 width:100% 会把同级按钮挤出屏幕）；禁 emoji 当图标，用内联 SVG 线稿（stroke 1.8–2、round）。
3. 原始字符串约束：页面里不能出现 `$` 和三连引号（JS 用字符串拼接代替模板字符串）。
4. 验收：`python3 tools/testing/remote-mock.py 18081 &` 后 `tools/testing/remote-shot.sh main 390 844 <前缀>` 与 `pair 360 800`，看 targets / under44 / overflow 三行；真实链路在模拟器「遥控配对」页开服务后 `adb emu redir add tcp:18765:8765` 再 curl。


## 权限拒绝路径与系统界面闭环（第十九轮，2026-12-23）
- 请求权限一律用 `YsPermissions.rememberPermissionRequest(permission, label)`，不要直接 `rememberLauncherForActivityResult`：系统「不再询问」时它会弹「需要「label」权限」对话框，「去设置」直达应用信息页；onResult 的 systemFixed=true 时页面不要再出 snackbar（会叠加）。
- 按钮文案：首次「去授权」，固定拒绝后对话框里只放「取消 / 去设置」；说明文字要写出影响面（如「媒体卡片不受影响，只影响 AI 生成进度通知」）。
- 浮窗 / 通知等 App 外入口发现问题时要能一键回到对应页面：深链 `am start … --es openRoute voice-settings`，页面参数 focusMic 控制滚到目标段（BringIntoViewRequester 只贴底边，用 onGloballyPositioned + animateScrollTo）。
- 诊断页这类「状态 + 修复」行整行可点，修复入口走同一个权限组件。
- 后台作业的「全部取消」必须在 1–2 s 内撤掉通知、停前台服务、收起页面胶囊：runner 先标记取消并 stop() 再 join；云端请求用 `LlmClient` 的可取消 await，不要在业务层再包一层阻塞等待。


## 进程重建、系统返回与长文本（第二十轮，2026-12-23）
- 编辑页的草稿不能只放 ViewModel：进程被系统回收再回来 VM 会重新从库加载，未保存的修改静默丢失。写法：VM 加 `savedState: SavedStateHandle? = null` 参数（factory 用 `createSavedStateHandle()`），字段一改就 `EditorDraft.encode` 进 savedState（key 按 id / 新建态区分），保存 / 撤销成功后 remove；打开时把草稿套在库记录上（`draft.applyTo(loaded)`），`original` 仍是库记录，这样 dirty 比对与「放弃未保存的修改？」照常工作。页内表单（主播设定）用 `rememberSaveable` 存 JSON，离开页面即放弃。
- 弹层（ModalBottomSheet / Dialog）不要写在 LazyColumn 的 item 里：列表滚走后 item 被回收，状态置位了却没有组合，点了没反应。把弹层放到列表外的 Box 里，列表只负责把目标传出来。
- 页内二级视图（复盘、多选态、筛选面板）要接管系统返回：`BackHandler(enabled = 有二级状态) { 先退一级 }`，与顶栏箭头行为一致；首次引导没有上一级时返回 = 退出，不要拦截。复现进程死亡不要用 always_finish_activities（对已退到后台的 Activity 无效），用 HOME + `am kill` + `am start`。
- AI 等待态、浮层、悬浮条不得盖住主操作按钮：首页放进 HeroCard（标题与进度之间，`YsAiWorking` 可带 modifier），不要在导航栏上方悬浮；方案 / 素材 / 更多根页目前仍是底部悬浮（会盖 FAB 下半，待统一进页面骨架）。
- 每个有约束的文本位都要有 `maxLines` + `ellipsize`（Compose 默认 Text 会省略，经典 View 的 TextView 要显式 `ellipsize = END`）；对外文案不说 TTS / RTF 这类行话（写「实际朗读的内容」）。
- 点播（PLAY_MATERIALS）在待命 / 恢复暂停 / 播放中三种状态下都必须排第一：`startSession(planId, playFirst)` 在推进前登记插播，已有会话时登记成插播并立即恢复播放；不要依赖 advance 协程「稍后」检查插播队列。


## 克隆抽屉体验与 ModalBottomSheet 收键盘（2026-12-24 实测铁律）
- **ModalBottomSheet 是独立 Dialog 窗口**：`LocalSoftwareKeyboardController.current` 和 `LocalFocusManager.current` 必须在 `ModalBottomSheet { ... }` 内容 lambda 内取（声明本地函数/LaunchedEffect 也在其内或把实例传进去）。在 Sheet 外取到的是外层 Activity 窗口的实例——`clearFocus()`/`hide()` 对抽屉里的 YsField 无效（金描边还在、键盘不收）；只有在 `rec=true` 把输入框移出组合时键盘才顺带收掉，英文校验失败等不收输入框的分支就露馅。
- 收起键盘顺序：先 `keyboard?.hide()` 再 `focusManager.clearFocus()`。点「开始录音」（含英文/空文本/未配 Key 报错分支）、「用这个文件导入本机 / 云端」都要先收键盘，否则报错红卡或录音提词卡被键盘挡住半截。
- **先本地校验再弹系统权限**：英文参考句、空参考文本、云端未配 Key 必须在 `startRecording` 里先判完写 `notice` 返回，不要先弹麦克风权限框录完才告诉用户文本不合格。英文参考错误卡带「填回示例句」一键自救；切换目标（存本机↔云端）或重新选文件用 `dismissedTick = actionTick` 清掉已收起的旧报错，不残留红卡。
- **录音权限拒绝内联展示**：麦克风被拒（含系统不再询问后）不要叠 AlertDialog 盖住抽屉，抽屉内显示内联红卡「没有麦克风权限，暂时录不了音：允许后再点「开始录音」，或改用下方「选音频文件」。」；系统「不再询问」的「去设置」引导交给 `rememberPermissionRequest`。
- **一个动作只给一处结果反馈**：试听统一走 `PlaybackLink` 全局单条提示（不要 VM 自己再弹一个 PreviewDialog 同时服务又发 snackbar——这就是「点一次试听弹两次窗」的根因；非阻塞提示展示几秒自动消失，不要挡住下一次点击）。导入成功副文案里的按钮名要与界面实际按钮一致（按钮叫「试听效果」，提示别写「点「试听」」造成歧义；完成卡标题「「X」已经会你的声音了」）。

---


## 小窗 / 分屏布局与等待条归位（第二十一轮，2026-12-23）
- 根页页头只用 `YsBrandHeader`，动作按钮走它的 `actions` 槽（不要在外面另包 Row）：< 320dp 时它自动变两行——标题独占一行只与印章同行，动作 + 问候语第二行；标题文本本身要短（素材页窄时去掉条数，条数并进问候语）。
- 小窗 / 分屏判定用 `LocalConfiguration.current.screenWidthDp / screenHeightDp`（Activity 的 Configuration 随自由窗口变化，最小 220×411dp）。悬浮钮用 `YsFab`（屏高 < 560dp 或宽 < 320dp 时自动变 56dp 圆钮）；固定多列的工具格用 `FlowRow`（maxItemsInEachRow 按宽度切 4 / 2 列）。
- `YsRow` 有两档窄：原有 narrow（状态字下移）与 tight（(宽 − 188) / 字号 < 100：「?」挪到标题下、尾部箭头不画）。新行控件不要在标题旁再塞固定宽度元素。
- AI 等待态不再悬浮：`YsScaffold` 的顶栏槽自带 `YsAiWorking`（有顶栏画顶栏下，根页画状态栏下），内容靠 `padding.calculateTopPadding()` 整体下移；新页面不要再自己画等待条，也不要回到 MainActivity 悬浮层。首页例外（HeroCard 内）。
- 验证小窗：`adb shell settings put global enable_freeform_support 1` → `am start --windowingMode 5 -n …` → `am task resize <taskId> l t r b`（taskId 看 `dumpsys activity activities`）；uiautomator 在小窗里坐标就是屏幕坐标；测完 `am force-stop` + `enable_freeform_support 0`，再普通 `am start` 回全屏。

---


## 直播中首页（第二十三轮，2026-12-23）
- 开播后（phase 不是 IDLE / STOPPED）首屏是状态大卡，「开播前准备」卡排到状态卡之后；待命态准备卡仍在最前（它是下一步指引）。
- 只有状态大卡读 positionMs；其他卡片拿 `snap.copy(positionMs = 0)`，内容不变就跳过重组；服务 ticker 1 s 一次。
- 验收：播讲中首页 jank.py 掉帧应接近待命基线（模拟器 5% 左右；1 Hz 重组下 7–9% 可接受，真机另测）。

---


## 表单、弹层与提示的交互铁律（v0.4.3 全应用走查，2026-12-24）
详细实测见 `docs/testing/全应用UI交互优化与实测-2026-12-24.md`。
- **一次性提示只能用 `MutableSharedFlow` + 页面 `LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }`**。`StateFlow<String?> + consume()` 会在 `showSnackbar` 真正显示前把 key 置空、让 `LaunchedEffect(msg)` 自取消——音乐中心所有提示因此从未显示过（AGENTS 硬性约定 14）。
- 内联反馈统一用 `YsInlineBanner`（`YsBannerTone = Error / Success / Progress / Info`，可带动作与关闭）；表单超范围**不要静默夹取**，保存时按 `AiFormRules` 出红卡写清「项名 + 合法范围 + 当前值」；有未保存修改时返回先弹 `YsConfirmDialog`「放弃未保存的修改？」。
- 等待态要说明「在做什么、会不会动现有数据、能不能取消」：云端试听合成中显示字数与已等秒数并给「取消」；恢复备份预检显示「不会改动当前数据」；失败文案给下一步出路（`CloudTtsErrorText`、`LlmClient.friendly`），并把 Key 字面值脱敏。
- 以 `stateIn` / Flow 为数据源的弹层，输入框 `remember` 必须以**已保存配置**为 key（`remember(savedCfg.baseUrl)`），否则首帧空占位会被当成初值，重开面板再保存就把自定义值写回默认（v0.4.3 真 Bug）。
- 底部抽屉里放列表：`weight(1f, fill = false).heightIn(max = …)` + `navigationBarsPadding()`，键盘弹起时只在剩余空间滚动；标题行给「取消」（先收键盘）；空态必须给出路（「去拉取」「清空搜索」）。
- 不可逆操作（恢复备份 / 重置 / 删除）先预检再确认：确认框写清**会动什么、不动什么**，危险动作用 `YsSecondaryButton(danger = true)`。

### uiautomator 脚本注意
- `ModalBottomSheet` 内容只能向上滑浏览，手指向下滑会关闭抽屉；关闭后 dump 里只剩底层页面节点。
- `TextView` 子节点不带禁用语义；父节点的 `enabled` 对 Compose `Button(enabled=false)` 也**不可靠**（v0.4.4 栏目页顶栏「保存」灰显但 dump 仍 `enabled=true`），禁用态一律行为验证：点后仍在原页 = 生效；抽屉里弹出输入法后底部按钮会上移，先 `close_ime()` 再定位；长错误横幅会把主按钮顶出可视区，先小幅上滑。
- 快速滑动（350 ms）后的 dump 位置会漂移，统一 800–900 ms 慢滑；`run_code` 单次 120 s 上限，设备脚本一律 `run_in_background` + `job_output`；`walk.py` 运行期间不得并发任何 uiautomator 操作（`UiAutomationService already registered`），且启动前先把 App 复位到首页（停在二级页会让首页入口两步 MISS）。

---


## 内容主链路三页的交互口径与脚本铁律（v0.4.4，2026-12-24 实测）
- 栏目管理：说明收进「?」；搜索无结果给空态「没有名字含「xx」的栏目。」；AI 建议卡放列表**之前**（等待卡「AI 正在按主播档案与现有栏目想新点子…」+ 骨架条「AI 正在建议新栏目 · N 秒」），每条「加入栏目」加入后提示并从卡里移除，卡头「收起」。
- 栏目表单校验走纯函数 `feature/plan/CategoryFormRules.validate(name, defaultLength)`：栏目名 <2 字红横幅拦、>6 字只提示；默认长度必须 `下限-上限` 且下限 < 上限；顶栏「保存」`enabled = !busy && canSave && dirty`，有错时点保存不离开页面；编辑页删除先弹「删除栏目「X」？」（标题带「？」）。
- 素材卡：「屏蔽 / 移入回收站」收进「更多操作」菜单；元信息带语音状态（待讲解 / 语音已合成 / 未合成语音）；多选态**不画**新建 FAB（宽胶囊会盖住卡片右下按钮）；回收站是视图，顶栏「返回素材库」+ `BackHandler` 回素材库；选中栏目胶囊后新建素材，编辑页预填该栏目（`MaterialEditorRoute.defaultCategoryId`）。
- 方案页：「一句话创建节目」默认折叠成一行，有草案 / 正在编排自动展开，按钮「用这句话编排」；方案卡按钮四态（使用并播放 / 当前条结束后切换 / 正在播放这份方案 / 正在使用（已暂停））；编辑器「一句话重排这份方案」折叠 + 「AI 重排」，段操作叫「…这一段」（与栏目管理页的「编辑栏目」区分）；复制 / 删除方案给 toast 回执。
- `YsScaffold` 顶栏槽的夜色遮罩用 `Modifier.drawBehind` 叠画（状态栏 + 56dp + 6/12dp 渐变），**不占布局高度**；`drawBehind` 来自 `androidx.compose.ui.draw`，不要再 import `androidx.compose.ui.graphics.drawBehind`（Unresolved reference）。
- 脚本：snackbar 文案含目标名时用 `n.text == name` 不要 `has(name)`；列表末行「删除」可能贴屏底点不到，先 swipe；**Gboard 弹出时 `input swipe` 会变成滑行输入**（往输入框里打进「 GT」），先 `close_ime()`（弹出时 BACK 只收键盘）再滚动 / 返回；起 mock 前先 `lsof -i :PORT` 看是不是旧进程占着。


---


## 语音控制 / 主播设定 / 知识库的交互口径与脚本铁律（v0.4.5，2026-12-24 实测）
- 语音控制页分三档：常用（播讲引擎短胶囊 + 一行动态说明、云端 TTS / 音色管理入口行）、按需（本地模型分节 + 按需下载一行 + 「下载源」折叠）、专家（「高级合成选项」折叠：过热保护 / 线程 2–8 / 步数 3–4）。胶囊标签不写括号解释，解释进一行动态说明或「?」。可选引擎（Suxin / Matcha / MOSS）缺失用中性色「未安装 · 可选备用」，只有主引擎 ZipVoice 缺失才红。
- 折叠卡固定写法（与方案页一致）：收起 = `YsCard { YsRow(title, icon, subtitle = 当前值摘要, onClick = { open = true }, help) }`；展开 = 卡头 `Row { Text(标题, weight(1f)); TextAction("收起") }` + 原内容；状态 `rememberSaveable`。副标题要写**当前值**（「过热保护 宽松 · 4 线程 · 3 步」），不是功能描述。
- 状态文字与按钮不放在同一个 Row 里各占 weight（离线 ASR 的「未加载」曾把三颗按钮挤成「导…」「预…」）：状态独占一行，按钮 Row 各 `weight(1f)` 铺满。
- 主播设定：顶栏「保存」`enabled = !busy && rules.canSave && dirty`（`dirty = form != profile.normalized()`）；「有未保存的修改」横幅必须是内容**第一项**（放在卡底部 7 个字段之后，改首屏字段时看不见）；`BackHandler(enabled = dirty)` 与顶栏返回都先弹「放弃未保存的修改？」；主播名 / 阶段名不 `take(n)` 截断，走 `ProfileFormRules.validate(name, stages)`（≤12 / ≤8，超长红横幅 + 禁用保存）；删除阶段先确认。
- 知识库：回执一律 `KnowledgeViewModel.toast`（MutableSharedFlow）→ 根级 snackbar；「AI 快速添加」= `vm.new(focusAi = true)`，对话框用 `FocusRequester` 聚焦口述框并清 `focusAi`；分类筛选胶囊只在 ≥2 个分类时显示（全部 + 条目里出现过的分类，`rememberSaveable`）；空库 `YsEmptyGuide`（新增 / AI 快速添加）、筛选空态 `YsEmpty`；对话框 dirty 时返回 / 取消先弹「放弃未保存的修改？」；新建按标题去重（追加到同名条目并提示重新确认，编辑不去重）。
- 脚本：折叠区展开后目标常在折叠区**底部**（测速 / 步数 / 说明行），断言前 `to_visible`；收起钮在卡头，收起前先 `to_visible(卡标题)` 再点；带 `help` 的 YsRow / YsSectionLabel 文本会拼进内联「?」（「语音指令示例?」），匹配用子串 / startswith；量按钮宽度看可点击父容器 bounds（Text 节点宽度天然不等）；`uiautomator dump` 在对话框开合 / 输入法切换瞬间会挂 20 s，`ys_ui.dump` 已捕获 TimeoutExpired 重试 3 次；长脚本按段运行（`UX_SECTIONS=K python3 /tmp/run_ijk.py`）；`field_value_fast()` 返回节点，比对要 `.text`；重跑前先删上一轮留下的测试条目，否则同名走「追加」分支、snackbar 文案不同。


---

## 表单对话框与软键盘让位（v0.4.5 补丁，2026-12-24 模拟器实测）
- **含输入框的 `AlertDialog` 必须同时传** `modifier = Modifier.imePadding()` 与 `properties = YsDialogProps`（`ui/components/Ys.kt` 的共享常量 = `DialogProperties(decorFitsSystemWindows = false)`）。根因：默认 `decorFitsSystemWindows = true` 时窗口被系统裁到键盘之上，但 M3 对话框内容按固定高度测量、不随窗口缩小，底部「取消 / 保存」停在键盘下面；只加 `imePadding` 不改 decorFits 也没用——窗口已被裁开，内容量到的 ime inset 为 0。
- 全 App 7 处已改：知识库新增 / 编辑、录入平台数据、编辑这一段、批量标签、屏蔽原因、音乐导入预检、编辑音色。整页级输入区用页面根 `imePadding()`（MainActivity 根 Box / ModelPicker / CloudTtsSheet / VoiceProfileScreen / Onboarding 已有），对话框不走那条。
- 无键盘态 `decorFitsSystemWindows = false` 不改变对话框位置（修前修后 bounds 逐像素一致），不会钻到系统栏下；内容超高靠 M3 对话框自带滚动。
- 验收口径：聚焦输入框让键盘弹出后，`uiautomator dump` 里「取消 / 确认」的 bounds 必须整体在键盘顶边之上（模拟器 1080×2400 density 420 键盘顶 ≈1519 px，修后按钮 1331–1418）。记录：`docs/testing/表单对话框键盘遮挡修复-2026-12-24.md`。
- 走查坑：`walk.py` 的 `launch` 只是 `am start`、不关上次残留的对话框，残留态下每个找不到的 `tap` 要 seek 7 屏（≈40 s），一段能空转 3 分钟——每段前先 `adb shell am force-stop com.yousheng.live.debug`；键盘顶边用 Pillow 从底向上扫亮行（App 深色、键盘浅色 >170）。

## 音色卡片操作行与云端复制交互（2026-12-25 实测）
- **音色卡操作行每行最多 3 颗等宽芯片**：`actions.chunked(3)` 逐行 `Row(spacedBy 8.dp)` + `weight(1f)`，末行不足 3 颗用 `Spacer(Modifier.weight(1f))` 补齐列宽。不要塞进一行——云端副本有 6 颗（试听/设为主音色/复制/编辑/删除/禁用）时 411 dp 屏每颗只剩 ~45 dp，「设为主音色」末字直接被裁（03-cloud-preset-copy.png 实证）；改两行后列宽与 3 颗时一致。
- **云端音色复制 / 删除 / 编辑口径**：内置预设（`builtin=true` 且非克隆本体）只显示「禁用」不显示「删除」；「复制」生成 `builtin=false` 的副本（云端卡标注「预设副本」并保留 `原名 X`），副本能删且弹窗明说「只删本地这一份」，删除只调本地清理不调服务商删除接口；服务商同步克隆本体（`isCloudCloneOriginal`）可删且连远端一起删（`staleCloudIds` 只清理服务端已不存在的 `builtin=true` 行，绝不清副本）。云端音色「编辑」不显示「情绪预设 / 朗读指令」（引擎不支持，写了是假功能），保存必须保留 `params`（`model:speaker` 或 `speech:...` URI）只改名字/标签/语速。
- **脚本点击与超时铁律**：① `YsRow` 带 `help` 时标题与内联「?」合成一个可点击 Text（语义合并），点行中心（x≈540）正好落进「?」热区弹出帮助浮层而不进页面——点 `YsRow` 一律左偏（`x = b[0] + 120~160`）。② `TextAction` 的 `clickable` 在外层 `Box`、文字节点本身 `clickable=false`，脚本必须沿父链找 clickable 祖先再点中心。③ **run_code 外层硬超时为 120 s（传 timeoutMs 无效）**：超时清理会连子进程组一起杀掉。长走查脚本用 Python `subprocess.Popen([...], stdin=DEVNULL, stdout=f, stderr=STDOUT, start_new_session=True)` 起独立会话进程并立即返回（macOS 无 `setsid` 命令，`nohup &` 同进程组照样被杀），后续每次短调用 `tail` 轮询日志直到 `SUMMARY`。④ 量键盘顶边不要信 `dumpsys window windows` 的 `InputMethod` frame（常报全屏 `[0,63][1080,2400]`），用截图 Pillow 扫亮键盘行最准；模拟器没装 AdbIME 时中文输入别用 `ADB_INPUT_B64` 广播（静默丢字），英文/ASCII 直接 `input text`（`CLEAR` 用 `input keyevent 123` + 一串 `67`）。

## 首页「接下来」/方案胶囊/焕新回执口径与指令自动化三坑（2026-12-25 实测）

- **首页「接下来」卡**：直接消费 `homeSnap.upcoming`（`List<UpcomingItem>`），标题 `即将播放 · N 条`，副标 `栏目 · 已就绪/待合成`（插播另标 `插播`）；只有待播插播显示「从队列移除」。不要再从 `queueDao().observeBySession` 过滤 PENDING。
- **方案胶囊不叠假回执**：点方案胶囊只在 `id != homeSnap.planId` 时发 `SET_PRESET(AFTER_ITEM, quiet=true)`（`setPlan` 会立即换方案且不打断当前条）；仅当返回 `QUEUED` 时本地弹带「立即切换」动作的 snackbar，其余结果交给 `PlaybackLink.emitResult(res)` 走全局回执。
- **焕新状态看专用字段**：ContentCard 读 `snap.refreshStatus` / `snap.refreshBusy`（有「取消准备新内容」按钮），**禁止**用 `status.contains("准备")` 猜测是否正在焕新；手动焕新完成由服务 `PlaybackLink.emitResult` 发全局回执。首页库存卡「焕新」只是标题文本（不可点），真正可点的三个胶囊是 `轻焕新` / `换主题` / `换一批`。
- **全局 snackbar 行为**：`MainActivity` 收集 `PlaybackLink.results` 调 `showSnackbar(..., duration = Short)`（约 4s 且**顺序挂起**）；有 `undoToken` 时带「撤销」action，点击走 `PlaybackLink.undo` 并再 emit 一次撤销结果。连续两条回执（如入队 QUEUED + 跨边界结果）后一条会晚几秒才显示或顶掉前一条的「撤销」，自动化断言以 DB / 状态 / logcat 交叉为准。
- **指令自动化三大坑（实测踩过）**：
  1. 测试输入法（context-registered receiver）广播**不能加 `-n` 组件名**（送不到 receiver，`result=0` 静默丢字），用 `am broadcast -a YS_IME_TEXT --es text '...'` 与 `YS_IME_CLEAR`，且**先点击聚焦 EditText** 再发广播。
  2. 测「暂停后发『继续播放』恢复」时，导航辅助函数**绝不能**发现非 PLAYING 就顺手点「继续」（会污染被测状态造成假 PASS），只做 BACK / 切 Tab 回首页。
  3. `I/YS/Float: 命令结果` 由 `FloatingWindow` 只要浮窗显示着（悬浮球或面板，`show()` 里收集 `PlaybackLink.results`）就打，浮窗隐藏时不打；`I/YS/PLAY`（`条目处理开始`/`开始播讲`/`边界执行指令结果`）与 `I/YS/DEBUG`（`结果 <STATUS> <msg>`）不依赖浮窗，最稳定。阶段胶囊用精确集合匹配（`{'待命','播讲中','音乐时间','留白','准备中','已暂停','人工接管中','只听音乐','已结束'}`），不要用子串（`statusText` 也含「只听音乐」）。


## 播放历史「时间轴」与「本场不再播放」口径（2026-12-25）
- **两级页面结构**：「更多」→ TileGrid「播放历史」进的是**会话卡列表**（`planName · 播放中/暂停/已结束`），**列表页没有时间轴**；点会话卡 `vm.select(s.id)` 才进二级页**「会话复盘」**（顶栏「列表」返回），里面才有 `YsSectionLabel("时间轴")` 和 `EventRow`。脚本查「时间轴」前必须先点会话卡。
- **时间轴必须最新在前**：`observeBySession` 用 `ORDER BY at DESC, rowid DESC`，`buildHistoryDetail` 内 `sortedByDescending { it.at }`（纯函数便于 JVM 测 `PreferenceStageClosureTest`）。此前升序 + 首屏 `take(40)` 导致长会话刚点收藏/刚跳过要点十几次「显示更多」才看得到。`typeLabel` 含 `UNFAVORITE -> 取消收藏`。
- **事件行弹层 4 行 `YsRow`**（`materialId != null` 才可点，行内只有时间胶囊+素材名）：重播这条（副标「立即结束当前内容并播这条」，走 `filterPlayableTargets` 只放行 APPROVED 未删；未审核弹「请先在素材页审核通过再排进直播；只想听效果可用「试听」」，不假装开播）/ 收藏或取消收藏（发 `FAVORITE_CURRENT` 带 `materialId`+`value`，写 `FAVORITE`/`UNFAVORITE` 事件关联当前 session，供调度收藏优先与偏好统计）/ 本场不再播放（发 `BLOCK_CURRENT` 带 `sessionOnly='true'`，**只写 `SESSION_SKIP` 事件与本场 `sessionExcludedIds`，不写永久 `blocked_materials`**，回执「已设为「本场不再播放」（下一场自动恢复）」，带撤销逆命令 `RESTORE_SESSION_MATERIAL`）/ 编辑素材。
- **点 snackbar「撤销」的脚本铁律**：`MainActivity` 串行消费 `PlaybackLink.results` 弹 `SnackbarDuration.Short`（约 4s 即消失，且前一个 snackbar 没关后一个要排队）。点「撤销」前**禁止先跑多次 `L.db`（每次 1–3s）**——发完 `QUEUED` 直接连续 dump uiautomator 找 `text=='撤销'` 立即 tap；键盘弹起时窗口压缩，底栏/弹层 y 坐标会大幅上移，**绝不用 `cy > 2100` 之类硬编码 y 过滤**（历史事件行在 `cy≈2017` 都会被误过滤）。

## 无模型引导卡与 CloudTtsSheet 的脚本铁律（2026-12-25 模拟器 E2E 实测）
- 首页库存卡在首屏下方，「播讲引擎 未配置 / 已就绪 · 音色 X」要向下滚动查找；首页引导卡按钮「下载本地离线声音（约 N MB）」「配置在线 TTS（填 Key）」是可点按钮，「方式二 · 配置在线 TTS」只是标题文字（点它不开弹层）。
- 语音控制页 `am start --es openRoute voice-settings` 会置 focusMic 把页滚到底，到达后先 `input swipe 540 650 540 1950` 回顶 8 次；引导卡挂在引擎卡下方，「方式二」首屏外要再向下滚。
- `CloudTtsSheet`「保存并使用」**从首页引导卡打开时会自动关闭**（保存成功 → 引擎就绪 → 引导卡卸载 → 弹层随之消失，成功横幅一闪而过），从语音控制 / AI 设置打开则保留并显示「已保存并立即生效」横幅。脚本保存后先轮询「云端好声音」是否消失（≤10 s），仍在才点「取消」，绝不盲 BACK。
- Compose 的 `YsField` 把 label / placeholder 放在 EditText 子节点，`uiautomator` 看 EditText 自身是 `('', '')`：`tap_field` 要连子节点的 text / content-desc 一起找（Key 框 desc「硅基流动 API Key」）；「接口地址 / 高级设置」折叠先点开再读 URL；输入 ASCII 前 `ime disable` Gboard，测完 `ime enable` + `ime set` 恢复。
- 首页「停止」是顶部主卡的图标按钮（content-desc「停止」），引导卡卸载后列表上移、主卡滚出视口不被组合，`tap_desc("停止")` 前先 `scroll_top`；判断弹层是否打开用精确标题 + 屏内 bounds（`sheet_open()`），首页视口外的说明文字也含「云端好声音」子串。
- 固化脚本：`python3 tools/testing/slim_boot_e2e.py [YYYY-MM-DD]`（公共库 `tools/testing/e2e_lib.py`；无模型引导 → 应用内下载 → 本地开播 → 无模型垫场 → 运行中配云端恢复 → 清 Key 全链路，证据落 `docs/testing/evidence/<日期>/slim-e2e-v2/results.json`，全 PASS 约 233 s；mock-tts 需 `YS_TTS_LOG=/tmp/ys-mock-tts.jsonl` 计请求）。
- 应用内下载：点「下载本地离线声音」后 45 s 左右「正在测速选下载源…」，模拟器约 75–85 s 五件套落盘（decoder 124.7 MB / encoder 5.6 MB / vocos 54.2 MB / lexicon 1.7 MB / tokens 2.5 KB），页面随即显示「ZipVoice 本地模型就绪 · zipvoice-distill-int8」且引导卡收起；`voice_profiles` 查询列名是 `displayName`（不是 `name`）。

## 中文文案口径：不用直译腔（2026-12-26 用户指出卡片右侧「去」字后全仓盘查）
- **行尾入口不写孤立单字「去」**（英文 Go 的直译）。整行可点的待办行右侧放 `Icons.Rounded.ChevronRight`（18dp、tint GoldPrimary，`HomeScreen.kt` `SetupRow`），动作说明留在副标题。「去 + 明确目的地」（去 AI 设置 / 去设置 / 去授权 / 去填 Key / 去素材库）是自然中文，保留；独立按钮用「动词 + 宾语」：配置播讲声音、注册并获取 Key。
- **手机上不写「点击」**，写「点」「点一下」（`PlaybackService` 恢复态「上次播讲已恢复，点一下继续」）；浮窗写「点这里打开 App 打字」不写「点我去 App」。
- **路径不写「A → B → C」**（网页 / 英文惯例）：界面文字写「请到「应用信息」的「权限」里打开」「可在音色管理里点「克隆一个音色」，再选「借云端好声音」」；语音回执（会被 TTS 读出来）写「可以到更多页的音色管理里试听后选用」「进方案页点编辑，里面有语速」，绝不能带「→」。「原文→替换」这类读音映射里的箭头不在此列。
- **英文术语统一中文**：LLM 地址一律「接口地址」（AI 设置 `Lab`、`AiFormRules` 校验与 `changedLabels`、`AiSettingsViewModel`、`LlmClient.friendly` 与 `CLEARTEXT_HINT`；`AiFormRulesTest` / `LlmFriendlyErrorTest` 断言同步改成「接口地址」）。「API Key / Key」「TTS」「zip」是行业通用词，保留。
- **不写公式与 SaaS 腔**：空态说明「方案 = 一组栏目的播放顺序」改「一份方案就是一整晚的播出顺序：先播哪个栏目、后播哪个」；引导末页按钮「完成，开始使用」改「完成」。「记得…」类提醒可用但别连用。
- **保留项**：`LocalCommandParser` 的「好的，…」是语音回执口语；`SeedData` 对话里的「您 / 呢 / 吧」是节目内容；`PolyphoneFixer` 的「干→赣」是读音替换。
- **改「去设置」要同步** `app/src/androidTest/.../CloneFlowInstrumentedTest.kt`（`visibleText("去设置", 1500)` 识别权限固定拒绝确认框）；`tools/testing/pages.walk` 与 `slim_boot_e2e.py` 不依赖任何「去 X」文案。
- **模拟器复现首页「开播前准备」卡缺项态**：`am force-stop` 后 `run-as com.yousheng.live.debug sh -c 'mv files/models/zipvoice-distill-int8{,.off} && mv files/models/suxin-light{,.off}'`，启动后向下滚到「开播前准备」截图（证据 `docs/testing/evidence/2026-12-26/copy-fix/home_setup_card_missing.png`），测完 mv 回再启动。主播名 / 主模型 / 接口地址都有非空校验，清空后保存会被拒（「主播名不能为空」），别走改表单的路。当前模拟器 `ADBKeyboard` 虽已安装（`com.android.adbkeyboard/.AdbIME` 可 enable / set）但 `ADB_INPUT_TEXT` / `ADB_INPUT_B64` / `ADB_EDITOR_TEXT` 广播均 `result=0` 不入字，中文回填只能靠 force-stop 丢弃未保存草稿；误开过的 AdbIME 要 `ime disable` 并 `ime set` 回 Gboard。
