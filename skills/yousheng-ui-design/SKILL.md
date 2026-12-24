---
name: yousheng-ui-design
description: 有声小筑（YouSheng）的 UI 视觉规范与 Compose 版式约定：「深夜书斋」深色主题（近黑底 + 乌木表面 + 香槟金 + 宋体标题）、共享组件库 Ys.kt（YsScaffold/YsCard/YsRows/YsRow/YsPill/YsField…）、底部四根页、首页大卡信息层级、说明文字按需「?」、悬浮窗与音色页版式、设计稿 design/*.html 的用法与对照、Navigation 3 路由与 ViewModel factory 写法。新建页面、改布局或做视觉验收前读；对话框 / 键盘 / 返回确认 / 提示回执 / 破坏性操作 / 走查脚本等行为规则读 yousheng-ui-interaction。
---

# 有声小筑 UI 设计规范（yousheng-ui-design）

> 来源：2026-12-19 用户方向调整——「以 dsh 设计工作台 + GPT Image 按产品背景生成的效果图为准，不用 PRD 的视觉推荐」。设计稿在 `design/`（`tokens.css` / `app.css` / 每屏一个 HTML），效果图与插画由 GPT Image 2.5 生成（`design/assets/`）。实现前先读对应屏的 HTML 源码，照结构做。

## 视觉基调：深夜书斋
- 夜里陪说话、直播不刺眼、OLED 省电：背景 **#0E0E10**（`NightBg`），表面 **#19191C**（`Surface`），二级表面 **#242428**，正文 **#F2EFE9**，弱字 **#A19C93**，发丝线白 7%（`LineSubtle`），危险 **#D9635B**。
- 金色只给两件事：**灯芯与关键操作**（`GoldPrimary` #C9A86A，墨字 `GoldInk` #17140E）与 **烛光状态点**（`CandleAccent` #E8B86B）。其它一律灰阶，不出现第二种彩色。
- 标题用宋体（`res/font/ys_serif.otf`，Noto Serif SC 子集；`Type.kt` 里 display/headline/titleLarge 已挂 `YsSerif`），正文系统黑体。字号只用 12 / 14 / 16 / 20 / 24 / 30 / 34。
- 圆角：小图标底 12、卡片 14、大卡 28、按钮与芯片全圆。触控 ≥ 44dp；一屏最多两层表面（页面底 + 卡片），不卡片套卡片；不用投影分层，靠表面色差 + 1px 发丝线。
- 主题固定深色（`YouShengTheme` 无 darkTheme 参数），系统栏透明且 `windowLightStatusBar=false`（`res/values/themes.xml`）。


## 共享组件库 `ui/components/Ys.kt`（全 App 统一，新页面只用这些）
- `YsScaffold(title, onBack?, actions, bottomBar, snackbarHost, floatingActionButton, showTopBar=true)`：顶栏 56dp（返回 40dp 圆钮 + 居中宋体 24sp 标题 + 右侧动作）+ `YsBackground`。根页用 `showTopBar=false` + `YsBrandHeader(name, greeting)`（宋体金字名 + 问候 + 34dp 印章灯图标），并传 `bottomBar = { YsNavigationBar(RootTab.X) { tab -> … } }`（参考 `MoreScreen.kt`）。
- `YsScrollColumn(padding)`：20dp 左右、顶部 10dp、行距 14dp、底部留 72dp 给导航栏。LazyColumn 页面自己 `contentPadding(start/end = 20.dp, bottom = 72.dp)`。
- `YsCard { }`：14dp 圆角、表面色、发丝线描边、内边距 18dp、行距 10dp；卡片标题 `Text(style = YsCardTitleStyle())`（宋体 20sp）。
- `YsSectionLabel(text, more?, onMore?)`：3×12dp 金竖条 + 12sp 字距灰字；右侧可带金色动作。
- `YsRows { YsRow(title, icon?, subtitle?, value?, onClick?, enabled?, showChevron, trailing?) … }`：列表卡片，行 ≥64dp，左 40dp 圆角图标底（二级表面 + 金色线稿图标），行间发丝分隔。
- `YsPill(text, selected, onClick, icon?, enabled?, modifier, soft)`：44dp 胶囊芯片，未选中表面色 + 发丝线，选中金底墨字，`soft` 金 14% 底金字（只做强调不可点时用）。`YsStatusPill(text, live)`：26dp 状态胶囊，live = 金 14% 底 + 烛光点。
- 按钮：`YsPrimaryButton(text, onClick, enabled, icon?, modifier, fill=true)` 48dp 金胶囊；`YsSecondaryButton(…, fill=false)` 48dp 幽灵钮（白 18% 描边）；`YsIconButton` 40dp 卡片角标；并排用 `Row + weight(1f) + spacedBy(10.dp)`。
- `YsSwitchRow(title, subtitle?, checked, onChange, enabled)` 金色开关；`YsSliderRow(icon, label, value, onChange, onChangeFinished)` 44px 标签 + 3dp 金轨 + 18dp 白滑块 + 44px 百分比；`YsField(value, onValueChange, placeholder, modifier, enabled, singleLine, maxLines, trailing)` 48dp 胶囊输入框；`YsEmpty(text, title?)` 宋体标题空态。
- 图标统一 `Icons.Outlined.*` 线稿（首页与导航的「灯」用 `LampIcon`）；形状常量 `YsShape.Card/Pill/Hero/Tile`；首页大卡渐变 `HeroBrush`；插画 `drawable-nodpi/hero_gourd.png`（左缘 DstIn 渐隐）。
- 反馈：一次性提示走 `Snackbar`；危险操作必须 `AlertDialog` 确认（标题宋体、按钮「删除」红 / 「取消」金）；进行中状态用 `YsStatusPill` 或状态文本，不伪造进度。
- 日常界面不出现 API / 模型编号（只在「AI 设置」「语音 / 浮窗」「诊断」出现）；文件选择一律 SAF。


## 导航（Navigation 3）与根页
- `MainActivity.kt`：`@Serializable data object XxxRoute : NavKey` → `rememberNavBackStack(HomeRoute)` + `NavDisplay(onBack = { backStack.removeLastOrNull() })` + `entry<XxxRoute> { XxxScreen(onBack = …) }`。新页面三步：加 Route、加 entry、「更多」页加入口。
- 根页 `RootTab`：陪伴(HomeRoute) / 方案(PlanListRoute) / 素材(MaterialListRoute) / 更多(MoreRoute)。根页之间切换一律 `switchRootTab(backStack, tab)`（栈底始终 HomeRoute，返回键回首页）；二级页压栈带返回。
- 「更多」四组：内容（AI 创作室 / 主播知识库 / 播放历史 / 音乐中心）、声音（音色管理 / 语音 / 浮窗）、直播（智能偏好 / 遥控）、设置（AI 设置 / 运行诊断 / 数据管理 / 阶段 00 探针）。


## ViewModel 约定
- 每个 feature 包一个 `XxxViewModel` + `companion object { fun factory(...) = viewModelFactory { initializer { … } } }`；页面 `vm = viewModel(factory = XxxViewModel.factory())`。
- 状态用 `StateFlow`（`stateIn(viewModelScope, WhileSubscribed(5_000), 初值)`）；一次性消息用 `MutableSharedFlow<String>(extraBufferCapacity = 4)`。
- Compose 里挂起调用用 `rememberCoroutineScope()` + `withContext(Dispatchers.IO)`；VM 不持有需要 UI 的 Context。
- 坑：属性名不能与函数同名；`collectAsState()` 得到的是 val；两个 @Composable 重载各自带注解；M3 的 Slider thumb/track lambda 与 TopAppBar 要 `@OptIn(ExperimentalMaterial3Api::class)`。


## 首页信息层级（F-18，照 `design/home.html`）
品牌页头「有声小筑」+ 时段问候（早上好/中午好/下午好/晚上好/夜深了 + 「，今天想怎么播」）→ **「小品」卡**（2026-12-19 二稿，不再用径向光晕/出血插画：Surface 实色 + 1px 发丝边 + YsShape.Media 20dp；头部 Row = 96dp 纸灯封面（hero_lantern 取右上主体，ContentScale.Crop/TopEnd，金线 35% 收边）+ 右列 [状态胶囊 待命/播讲中/合成中/已暂停/人工接管中/只听音乐/留白/已结束 + 方案名 labelSmall] [宋体标题 headlineSmall #F2EFE9，待命「点灯，开始播讲」] [meta = 作者·栏目 · 「第 x/y 段」 · 音色名，bodySmall #B9B2A6]；状态行只在不同于标题/副标题/恢复提示时出现（#E8D9B8）；3dp 金进度线 + 11dp 金点（ProgressTrack）+ 时间；控制行 SpaceAround：46dp 幽灵钮 下一条 / **68dp 实心金灯钮**（#F1D7A2→#D2AE69→#9A7739 径向 + 内高光，图标 26dp 墨色，播放/暂停/开始/继续）/ 46dp 幽灵钮 停止）→ 快捷胶囊行（只听音乐 5 分钟 / 留白 5 分钟 / 下一条 / 收藏 / 不再播放）→ 对我说（YsField + 「执行」）→ 音量卡（人声 / 底乐）→ 自动补货卡（开关 + 库存/引擎/音色）→ 方案芯片 → 手作阶段芯片 → 救场卡（救场一句 / 话题卡）→ 主音色 / 对话第二音色芯片。
- 文字规则：待命时大卡标题「点灯，开始播讲」；有未正常结束的会话时大卡底部提示「上次播讲未正常结束，点「开始」从上次位置继续」。
- 空态一律用 `YsEmptyGuide`（图标底 + 标题 + 一句说明 + 最多两个按钮），不要只放一行「暂无数据」；「更多」页三组：内容（AI 创作室 / 主播知识库 / 播放历史 / 音乐中心）/ 直播（主播设定 / 音色管理 / 语音控制 / 智能偏好 / 遥控）/ 设置（AI 设置 / 运行诊断 / 数据管理 / 使用引导；「阶段 00 探针」只在 debug 包含 `BuildConfig.DEBUG`，release 设置组 4 格），与 more.html 同步。
- 系统媒体卡片/锁屏封面：所有 MediaItem 的 MediaMetadata 带 `setArtworkUri(android.resource://<pkg>/<R.drawable.ys_media_art>)`（512² 纸灯封面，背景纯 #0E0E10，GPT Image 生成后用 runtime python 压平背景）；标题 = 素材标题，artist = 「有声小筑 · 栏目 · 音色」。
- 自动化定位依赖的 contentDescription / text：`开始` / `继续` / `暂停`（灯钮）、`下一条`、`停止`、`返回`、底部 `陪伴`/`方案`/`素材`/`更多`、「更多」页各入口名（`AI 创作室`/`主播知识库`/`音色管理`/`语音控制`…）；改文案要同步 `docs/testing/真机验证清单.md`。


## 实测与验收
- 模拟器 YouSheng_Phone（1080×2400，420dpi）截图在 `design/preview/`（home-v4.png 等）；首页首屏 = 页头 + 大卡 + 胶囊 + 指令 + 音量卡，与 home.html 一致；「更多」两列格子与 more.html 一致。
- 验收方法：`adb -s emulator-5554 exec-out screencap -p > design/preview/<page>.png`，缩到 1200 宽（`sips -Z 1200`）再看；对照设计稿逐屏核对结构，不抠像素。
- 待办：二级页按设计稿重做后逐页截图；字号放大 1.3× 复测；真机 Ace 3 复核状态栏/导航栏与 ColorOS 媒体通知配色。
\n## 主播设定页与去葫芦化（2026-12-19，ADR 0007）\n- 入口：更多 → 直播 → 「主播设定」（）。结构：未配 AI 提示卡 → 「一句话介绍自己」卡（YsField 多行 + 「AI 帮我填」+ 建议栏目 YsPill(soft)）→ 「主播档案」卡（带 label 的 YsField：主播名/直播主题（逗号分隔）/产品、背景介绍/特长/拿手话题/语气与风格/观众是谁/不要提到的 + 「保存档案」+「恢复默认（葫芦手作）」+ personaBlock 预览）→ 「AI 帮你准备内容」卡（生成知识库初稿 / 生成解读风格 / 一键编排节目方案，结果用 YsRows/YsRow + 入库按钮）→ busy 时 YsStatusPill。\n- 自动化定位文案：「AI 帮我填」「保存档案」「恢复默认（葫芦手作）」「生成知识库初稿」「生成解读风格」「一键编排节目方案」。\n- 多行输入统一用 （YsShape.Card），不要再用 OutlinedTextField。\n- 图标与插画不得与具体主题（葫芦）绑定：应用图标 = 金线纸灯 + 声波弧（design/assets/app-icon-v2.png → mipmap/ic_launcher*.png + ic_launcher_foreground.png，底色 #0E0E10）；首页插画 = drawable-nodpi/hero_lantern.png（纸灯/云/月，720×773，左缘与底部渐隐，HomeScreen 用 DstIn 再渐隐）。换图流程：GPT Image 生成 1024 底 #0E0E10 → runtime python 按与底色差抠图（<22 透明、22–70 线性）→ sips 缩放。\n- 方案页日期统一 （模拟器 locale 为英文，默认 DateFormat 会显示 11/15/23 6:13 AM）。\n


## 语音 / 浮窗页定位文案补充（2026-12-19）
- 「播讲引擎」卡：引擎胶囊 自动（本地优先）/ 只用本地 ZipVoice / 只用云端；状态行「本地模型就绪 · zipvoice-distill-int8」或「本地模型缺失 · …」；参考音色行内 文本 / 试听 / 删除（测试参考只有 试听）。
- 导入区：名字（label「名字」）、参考文本（label「参考文本」）、按钮「录 12 秒导入」↔「停止并导入」、「选音频文件」；状态文案「录音中…」「录音几乎无声…」「已导入「X」」。自动化用这些文案定位，不要改字。


## 悬浮窗（design/float.html，经典 View，不经 Compose）
- 浮窗用 `feature/overlay/FloatingWindow.kt` 的经典 View 实现，色板与 `ui/theme` 相同（常量 INK/GOLD/NIGHT/SURFACE/TEXT/MUTED/LINE），改动先改 `design/float.html` 再同步代码。
- 浮球：外圈 6dp 光晕（金 14%）+ 56dp 灯芯；播放中金色渐变 + 墨色灯图标，待命乌木底 + 金线灯图标，录音/识别中朱红 + 麦克风图标；可拖动吸边，单击展开，长按按住说话，拖到底部隐藏。
- 面板：宽 ≤340dp，surface 底 + 1px 白 18% 描边，20dp 圆角；头部宋体标题（16sp）+ 说明（12sp 灰）+ 状态胶囊（直播中金 / 暂停中 / 待命）+ 32dp 收起钮；主行 56dp 金圆播放钮 + 「下一条」「我要说」胶囊（44dp，图标 18dp + 13sp）；次行 4 枚小胶囊 40dp（风格 / 纯音乐 / 底乐 / 焕新）；按住说话条 48dp（金 14% 底 + 金描边，录音中红）；最底一行命令结果 12sp 金。
- 图标一律用 `res/drawable/ys_ic_*.xml`（lamp / play / pause / next / mic / sparkle / palette / music_note / volume / close，白色线稿或填充，运行时 setTint），禁止在界面文字里用 emoji。
- 浮窗按钮全部走 `PlaybackLink.dispatchBlocking`（未挂上服务会自动拉起），结果经 `PlaybackLink.results` 显示在面板底部。


## 音色相关页面（2026-12-19）
- 音色一律显示中文雅名 + 「原名 X」小字，映射在 engine/tts/VoiceCatalog.kt（云端预设 anna→温言…；本地示例 news-female→晓岚…），不得在页面里写死名字。
- 音色管理页三组：「本地克隆」「模型自带示例 · 只作对照」「云端 · CosyVoice2」；不可用的卡用 error 色写明原因（只用本地/只用云端/模型缺失/参考文本含英文/无 Key）。
- 卡片操作行用等宽文字芯片（试听 金底墨字 / 其余乌木底细描边，40dp，12sp），不放图标，保证一行放下。
- 克隆入口：顶栏「克隆」或主按钮「克隆一个音色」→ `CloneSheet`（2026-12-24 重做，对齐 `design/voices.html` 五态：开始录音 / 录音中 / 完成结果 / 借云端好声音 / 已选文件）。两页签「克隆我的声音 / 借云端好声音」；「保存位置」胶囊选 存本机 / 云端 CosyVoice2 / 云端 MOSS-TTSD；本地录音态显示 12 秒计时金描边提词卡 +「取消 / 停止并克隆」；录音/导入中底部按钮区变进度条；成功发 `vm.cloneSuccess` 事件切「完成结果」卡（试听效果 / 设为主音色 / 再克隆一个）。
- 所有 YsScaffold 顶栏必须让开状态栏：YsTopBar 已带 windowInsetsPadding(WindowInsets.statusBars)，新写顶栏不要用固定 56dp 贴顶的 Box。
- 自动化定位文案（2026-12-24 核对源码）：音色管理 / 顶栏「克隆」或主按钮「克隆一个音色」（旧文案「克隆一个本地音色」已不存在）/ 抽屉内「克隆我的声音」「借云端好声音」「存本机」「云端 CosyVoice2」「云端 MOSS-TTSD」「声音名字（选填）」「换一句示例」「开始录音」「选音频文件」「停止并克隆」「取消」「试听效果」「设为主音色」「再克隆一个」「填回示例句」「收起」「关闭」。列表卡片的试听按钮仍是「试听」。


## 启动图标与原生行为层（2026-12-19）
- 启动图标 = 候选 c：`design/assets/icon-cand-c.png`（GPT Image：纯黑 #0E0E10 底 + 单色金圆盘 + 负空间火焰 + 一道声波）。改图先换这张源图，再在项目根用 DSH runtime python 跑 `scripts/make-launcher-icon.py`，它会重写 `mipmap-*dpi/ic_launcher_foreground.png`（108dp 画布主体占 62%）、`ic_launcher.png`（圆角 18%）/`ic_launcher_round.png`；`mipmap-anydpi-v26/ic_launcher*.xml` 的 foreground 与 monochrome 都指 `@mipmap/ic_launcher_foreground`。不要再手放 `drawable-nodpi/ic_launcher_foreground.png`。
- `YsNavigationBar` 必须不透明（surface 实色）：设计稿的 backdrop-filter 模糊 Compose 没有零成本等价物，半透明会让标签墙文字透底显鬼影（走查第 31 条）。「更多」页 2 列网格落单的最后一格占满整行，不留半行空位。
- 「原生感」平台层已做：NavDisplay 滑入/滑出 + 预测性返回过渡（MainActivity）；`YsPill` 有界水波纹；首页播放钮 LongPress 触感、底部四根页切页 TextHandleMove 触感（`YsNavigationBar` 内置）。
- `YsField` 的 `modifier` 只作用于外层 Column（可以传 `weight`）；输入框本体固定 `fillMaxWidth`，别再把同一个 modifier 复用到输入框上（曾导致首页指令框 0 高不可见）。
- 底部弹层（试听/克隆）一律 `rememberModalBottomSheetState(skipPartiallyExpanded = true)`，按钮不能藏在半屏之下。


## 浮窗与首页快捷键（2026-12-19 真机修订）
- 浮窗按钮（下一条 / 我要说 / 风格 / 纯音乐 / 底乐 / 焕新 / 按住说话条）一律用 `LinearLayout(horizontal, gravity=CENTER)` 放 ImageView + TextView，整体居中。**禁止** TextView + `setCompoundDrawablesRelative` + `gravity=CENTER`：compound drawable 固定在 View 左边缘，文字单独居中，真机上图标与文字「分家」（走查第 27 条）。
- 按住说话条三态：空闲「按住说话 · 上滑取消」金底；录音中文字让位给 28 根电平波形、朱红描边；直播 App 占麦时（`PttController.silenced`）灰底「直播占麦中 · 按住重试」。整条可按（触摸监听在容器上）。
- 设置页「按住说话」开关真正生效：关闭时说话条隐藏、浮球长按不录音；默认开启（POC-02 已验证不抢直播麦）。
- 首页头部右侧有「显示浮窗 / 隐藏浮窗」快捷键（`YsBrandHeader(actions=…)`，36dp 圆角方块，激活时金底墨图标，图标 `Icons.Outlined.PictureInPictureAlt`）；未授权时直接跳系统浮窗授权页，返回后自动显示。自动化定位文案：`显示浮窗` / `隐藏浮窗`。


## 说明文字按需（2026-12-20，用户反馈：页面像说明书、网页感）
- 页面不再铺成段解释。每页/每张卡最多一行副标题；解释性文字放进标题旁的 `YsHelpTip(text)`（18dp「?」圆钮，点开 DropdownMenu，最宽 264dp，contentDescription「说明」）；`YsSectionLabel(..., help=…)` 与 `YsRow(..., help=…)` 自带同款入口。页头级的说明用 `YsBrandHeader(…, actions = { YsHelpTip(…) })` 或 `YsScaffold(actions = …)`，不要把「?」单独放进列表第一项或卡片第一行。
- 首页：音量卡标题右「?」（人声/底乐含义）、内容卡标题后「?」（库存/自动补货/过热暂停）；素材页 AI 卡副标题只放范围「全库 N 条待讲解」，说明进面板。
- 「?」对齐铁律（2026-12-24 妻子验收反馈后加固）：
  - 标题右侧带「?」一律用 `YsRow(help=…)` / `YsSectionLabel(help=…)`（内部 `YsHelpTitle` 用 InlineTextContent 把 `Icons.AutoMirrored.Rounded.HelpOutline` 嵌在末字后，换行时贴最后一行末字、随首行基线居中；uiautomator 里标题 text 末尾会多一个「?」字符属正常）。
  - 单独 `YsHelpTip`（页面标题旁、小节内）所在 `Row` 必须 `verticalAlignment = Alignment.CenterVertically`——**不要 Bottom 对齐再配 CenterVertically 的子项**（音色管理「停顿倍率」卡曾因此「?」悬在文字上方约半行）。
  - `YsHelpTip` 本体 `24×44.dp` 盒内居中、图标 18dp、触控用 `requiredSize(44.dp)` 扩出；改样式时不要再给它加 `padding` 或改 `size`（会让 44dp 触控区把标题行撑高并与文字错开）。
  - 图标统一用 Material `Icons.Rounded.*`（不用自绘 SVG 图标）；RadioButton/Checkbox/Switch 用官方组件（RadioButton 放 `size(44.dp)` 圆角热区、文字行 `heightIn(min = 48.dp)` + Row CenterVertically 垂直居中）。
- 长表单（编辑器、设置）的操作反馈走 `SnackbarHost`，不要写在表单最底下（会被屏幕外吞掉）。
- 自动化定位：说明入口统一 contentDescription「说明」，一页可能多个，脚本要点就先缩小范围或用坐标。


## 首页「接下来」队列卡（2026-12-20）
- 位置：内容卡之后、方案胶囊之前；只在播讲中（sessionId 非空且 phase 不是 IDLE/STOPPED）显示，队列空时整卡不画。
- 内容：`YsCard` 标题「接下来」+ 右侧「队列 N 条 · 按方案自动排」labelSmall；最多 5 行 = 金色序号 + 标题（音乐段「只听音乐」/ 留白段「留白」/ 其它素材标题）+ 副行「栏目 · 状态」（已就绪 / 合成中 / 合成失败 / 待合成）+ 右侧计划分钟数。
- 自动化文案：「接下来」可 assert；开始后至少等 9 s 再下滑两屏（卡片在第三屏）。


## 首次引导页（2026-12-20）
- 设计稿 `design/onboarding.html`（档案步）与 `design/onboarding-init.html`（初始化步）；Compose：`feature/onboarding/OnboardingScreen.kt`。
- 骨架：`YsScaffold(title = WELCOME 时空否则「首次设置」, onBack 仅非欢迎步)` → `WizardBar`（3dp 五段金条，AI/档案/初始化 分别亮 1/2/3 段）→ `StepHeader`（kicker「第 N 步 · 共 5 步」labelSmall 金 + 宋体 26sp 标题 + bodyMedium 副文 onSurfaceVariant）→ 步骤内容 → 底部按钮行。
- 按钮：主行动 `YsPrimaryButton`（开始设置 / 保存，下一步 / AI 帮我整理 / 就用这个，下一步 / 完成，开始使用），次行动 `YsSecondaryButton`（手动填写 / 上一步）或文字按钮（先逛逛 / 先跳过）；运行中主钮文案改「整理中…」/「正在生成…」并禁用。
- 初始化清单项：`Row` = 20dp 状态点（等待：金 35% 描边空心圆；进行中：16dp CircularProgressIndicator 金；完成：金底 ✓ 墨色；失败：Danger 底 –）+ 标题 titleMedium + 说明 bodySmall onSurfaceVariant + 右侧状态字 labelMedium（等待 / 进行中 / 完成 / 跳过）；项间 `HorizontalDivider(0x33FFFFFF)`；整张清单放在一张 `YsCard` 里，不卡片套卡片。
- 结果反馈一律就地文本（测试连接成功 = primary 金、失败 = Danger），不用 Toast。
- 首页「开播前准备」卡只在 AI 未配置或档案为空时出现；两项都就绪时不占位。


## 音色禁用态（2026-12-20，用户：不想用但不想删）
- 每张音色卡操作行末尾固定一枚「禁用」芯片（禁用组里是「启用」），即使音色不可用（云端未配 Key / 本地模型缺失）也能点；其余芯片仍按 usable 置灰。
- 页面分组顺序：本地克隆 → 模型自带示例 → 云端 → 「已禁用 · N 个」（YsSectionLabel 带 ? 说明「禁用的音色不参与固定音色、随机池、AI 搭配和遥控选音色；不删除，随时点「启用」恢复」）。
- 禁用卡片的说明行用 onSurfaceVariant（不是 error 红）：「已禁用 · 不参与选声音，点「启用」恢复」；snackbar：「已禁用「X」，不再参与选音色；想用回来点「启用」」/「已启用「X」」。
- 选音色面板（VoicePickerSheet）、首页 / 编排页音色选项、服务端随机池 / AI 搭配 / 遥控列表都只含启用中的（读表走 `observeActive()` / `allActive()`）；主音色或对话第二音色被禁用时自动清空为「未选」/「无」。
- 自动化定位文案：「禁用」「启用」「已禁用 · N 个」「已启用「X」」。


## 语音控制页「多音字纠正」卡（2026-12-20，ADR 0015）

- 位置：「云端 TTS」卡之后、「浮窗权限」之前。YsSwitchRow（内置规则 · 共 N 条）→ 用户规则列表（每行 原文 → 同音字 + 右侧「删除」TextAction）→ 两个 YsField（原文 / 同音字）+ YsPrimaryButton「添加」→ 试听区：YsField 默认「房间很干燥，他慢慢地走着，觉得轻松多了。」+ 显示「送 TTS：…」或「没有需要替换的地方」+ YsSecondaryButton「试听」。说明走 YsHelpTip。
- 播讲引擎卡的本地模型状态行在释放期间显示「内置模型释放中 N% · 文件名」，完成后「本地模型就绪 · <dir>（安装包内置）」（ADR 0016）。


## 首启、栏目与克隆面板（2026-12-20，ADR 0019）
- 引导 AI / 档案步：操作按钮放 `YsScaffold.bottomBar` 的 `StepActionBar`（Surface + navigationBarsPadding + imePadding），服务商胶囊默认只露前 4 家 +「更多服务商」soft 胶囊；正文里不再放按钮。
- 栏目列表每行 `YsRow` 下方用 `FlowRow` 放四个纯文字 `RowAction`（Text bodyMedium SemiBold，金 / 删除用 Danger，clickable + padding 12dp）；**不要用 TextButton**——最小触控尺寸会把第四个挤到第二行。删除走 AlertDialog（删除 error 色）。「合成语音」与素材页批量合成共用 `PlanWidgets.SynthDialog`（`scope` 传「「X」可播」），不要在栏目页再写一次性命令。
- `YsEmptyGuide` 用于空库 / 空栏目 / 空方案：主按钮按是否配好 AI 分流（配好 → AI 一键建节目；没配 → 去 AI 设置），副按钮「放入示例内容」。
- 克隆面板 `CloneSheet`：目标芯片 Row「本地 ZipVoice / CosyVoice2 / MOSS-TTSD」（录/传中禁用；云端目标未配 Key 显示「去填 Key」）；「借一个云端的声音」只在本地目标显示；云端目标参考文本 placeholder 不带「当前模型不支持英文」。
- `CloudTtsSheet`（ModalBottomSheet）：Key 用 `YsField(password = true)`（dump 显示圆点），模型胶囊 / 预设音色胶囊 / 拉取克隆音色 / 试听一句 / 清除 Key；四处入口：AI 设置「播讲声音」、语音控制、音色管理、引导完成页。
- 定位文案：更多「栏目管理」、素材页「栏目」/「管理栏目」/「AI 写新内容」、栏目行「AI 写稿 / 合成语音 / 看素材 / 删除」、首页「AI 一键建节目 / 放入示例内容」、引导「先跳过 / 就用这个，下一步 / 手动填写」。


## 记录型长列表分页（2026-12-21）
- `core/data/LimitPager.kt`：`LimitPager(pageSize, initialPages = 1)`，`flow { limit -> dao.observeRecent(limit) }`；`more()` 把 LIMIT 调大一页重查（**不用 OFFSET**：新记录插到最前时不会重复或漏行），`pages: StateFlow<Int>`。
- VM 写法：`private val pager = LimitPager(30)`；`val list = pager.flow { dao.observeRecent(it) }…`；`val total = dao.observeCount()…`；`fun loadMore() = pager.more()`。
- UI：列表末尾 `if (list.isNotEmpty() && list.size < total) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { TextAction("加载更多（还有 " + (total - list.size) + " 条）") { vm.loadMore() } }`；会话时间轴是本地 state 先显 40 条 + 「显示更多（还有 N 条）」。
- 现用：创作室 生成任务 30/页、最近调用 30/页；AI 设置 最近调用 30/页；播放历史 60 场/页。汇总数字别拿已加载列表算（今日 token 用 `observeTokensSince` 的 SUM 查询）。


## 设计稿对照（第二十二轮，2026-12-23）
- `design/*.html` 是 12-19 版：视觉语言（色板 / 宋体 / 卡片 / 胶囊 / 金主按钮 / 「?」）仍是实现依据，内容层已滞后——先看 `design/设计稿对照-2026-12-23.md` 的逐页表，不要拿旧稿直接对比。
- 改某页版式：先把对应 HTML 更新到实现现状（补 12-19 后新增的卡片 / 入口 / 状态），再在新稿上改；ai-settings / voice-settings / materials 三页滞后最多，需要整页重画。
- 对照方法可复现：Chrome 无头 `--headless=new --force-device-scale-factor=2 --window-size=411,914` 渲染 → 与同页走查截图（`tools/testing/walk.py` 的 shot）同高并排；证据放 docs/testing/evidence/<日期>/auditNN/。
- 不可逆操作按钮用 `YsSecondaryButton(danger = true)`（红描边 + 红字，设计稿 data.html 的样式），普通次按钮不要带红。
- 批量选择框读屏名写「选择：X」，状态由旁边的胶囊文字读出；不要把选择框叫成状态名。

---

---


## 交互规则已拆到 yousheng-ui-interaction（2026-12-24）
对话框与软键盘让位、返回键与未保存确认、一次性提示、破坏性操作顺序、开关行 / 说明按钮 / 无障碍语义、窄屏与大字号、触控目标与流畅度、状态反馈与防抖、键盘流转、权限拒绝路径、进程重建草稿恢复、记录型列表分页、副机遥控网页、以及 v0.4.3–v0.4.5 各页（首页 / 素材 / 方案 / 栏目 / 语音控制 / 主播设定 / 知识库 / 克隆抽屉）的交互口径与自动化走查脚本坑，全部在 `skills/yousheng-ui-interaction/SKILL.md`。本文件只留视觉基调、组件库、导航与 VM 约定、首页层级、设计稿对照。改页面**行为**（不是版式）前先读那一份；两边都要改时（例如新增组件同时定它的交互）各写各的、互相引用不复制。
