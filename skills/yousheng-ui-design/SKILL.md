---
name: yousheng-ui-design
description: 有声小筑（YouSheng）的 UI 设计规范与 Compose 实现约定：「深夜书斋」深色主题（近黑底 + 乌木表面 + 香槟金 + 宋体标题）、共享组件库 Ys.kt（YsScaffold/YsCard/YsRows/YsRow/YsPill/YsField…）、底部四根页、首页大卡信息层级、设计稿 design/*.html 的用法、Navigation 3 路由与 ViewModel factory 写法、自动化定位文案依赖。新建页面、改布局或做视觉验收前读。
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
品牌页头「有声小筑」+ 时段问候（早上好/中午好/下午好/晚上好/夜深了 + 「，今天想怎么播」）→ **大卡**（右上水墨葫芦灯插画；状态胶囊 待命/播讲中/合成中/已暂停/人工接管中/只听音乐/留白/已结束 + 方案名；宋体标题 headlineMedium 白字；副题、「第 x/y 段 · 栏目」、状态行；3dp 金进度条 + 时间；控制行：48dp 幽灵钮 下一条 / **84dp「灯」钮**（金色径向渐变 + 光晕，播放/暂停/开始/继续）/ 48dp 幽灵钮 停止）→ 快捷胶囊行（只听音乐 5 分钟 / 留白 5 分钟 / 下一条 / 收藏 / 不再播放）→ 对我说（YsField + 「执行」）→ 音量卡（人声 / 底乐）→ 自动补货卡（开关 + 库存/引擎/音色）→ 方案芯片 → 手作阶段芯片 → 救场卡（救场一句 / 话题卡）→ 主音色 / 对话第二音色芯片。
- 文字规则：待命时大卡标题「点灯，开始播讲」；有未正常结束的会话时大卡底部提示「上次播讲未正常结束，点「开始」从上次位置继续」。
- 自动化定位依赖的 contentDescription / text：`开始` / `继续` / `暂停`（灯钮）、`下一条`、`停止`、`返回`、底部 `陪伴`/`方案`/`素材`/`更多`、「更多」页各入口名（`AI 创作室`/`主播知识库`/`音色管理`/`语音 / 浮窗`…）；改文案要同步 `docs/testing/真机验证清单.md`。

## 实测与验收
- 模拟器 YouSheng_Phone（1080×2400，420dpi）截图在 `design/preview/`（home-v4.png 等）；首页首屏 = 页头 + 大卡 + 胶囊 + 指令 + 音量卡，与 home.html 一致；「更多」两列格子与 more.html 一致。
- 验收方法：`adb -s emulator-5554 exec-out screencap -p > design/preview/<page>.png`，缩到 1200 宽（`sips -Z 1200`）再看；对照设计稿逐屏核对结构，不抠像素。
- 待办：二级页按设计稿重做后逐页截图；字号放大 1.3× 复测；真机 Ace 3 复核状态栏/导航栏与 ColorOS 媒体通知配色。
\n## 主播设定页与去葫芦化（2026-12-19，ADR 0007）\n- 入口：更多 → 直播 → 「主播设定」（）。结构：未配 AI 提示卡 → 「一句话介绍自己」卡（YsField 多行 + 「AI 帮我填」+ 建议栏目 YsPill(soft)）→ 「主播档案」卡（带 label 的 YsField：主播名/直播主题（逗号分隔）/产品、背景介绍/特长/拿手话题/语气与风格/观众是谁/不要提到的 + 「保存档案」+「恢复默认（葫芦手作）」+ personaBlock 预览）→ 「AI 帮你准备内容」卡（生成知识库初稿 / 生成解读风格 / 一键编排节目方案，结果用 YsRows/YsRow + 入库按钮）→ busy 时 YsStatusPill。\n- 自动化定位文案：「AI 帮我填」「保存档案」「恢复默认（葫芦手作）」「生成知识库初稿」「生成解读风格」「一键编排节目方案」。\n- 多行输入统一用 （YsShape.Card），不要再用 OutlinedTextField。\n- 图标与插画不得与具体主题（葫芦）绑定：应用图标 = 金线纸灯 + 声波弧（design/assets/app-icon-v2.png → mipmap/ic_launcher*.png + ic_launcher_foreground.png，底色 #0E0E10）；首页插画 = drawable-nodpi/hero_lantern.png（纸灯/云/月，720×773，左缘与底部渐隐，HomeScreen 用 DstIn 再渐隐）。换图流程：GPT Image 生成 1024 底 #0E0E10 → runtime python 按与底色差抠图（<22 透明、22–70 线性）→ sips 缩放。\n- 方案页日期统一 （模拟器 locale 为英文，默认 DateFormat 会显示 11/15/23 6:13 AM）。\n