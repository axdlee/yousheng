# 参与贡献

欢迎提 Issue 和 PR。这个项目面向家庭自用场景，代码和文档都以「在真机上真的能用」为准，所以请先花几分钟了解它的约定。

## 开始之前
1. 读 [AGENTS.md](AGENTS.md)：项目结构、技术栈、硬性约定与常用命令的入口（约 60 KB，信息密度高）。
2. 按主题读 `skills/yousheng-*/SKILL.md`：音频、ColorOS、端侧 AI、TTS 引擎、内容引擎、UI 设计、交互、真机测试。
3. 涉及架构或行为变更时，看 `docs/decisions/` 里相关的 ADR；重要决策请补一篇新的 ADR（`docs/decisions/NNNN-标题.md`）。

## 开发流程
```bash
# 1) 准备 JDK 21 与 Android SDK（见 README「快速开始」）
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest      # 442 条单元测试，提交前必须全绿
./gradlew lintDebug              # 0 errors 基线
```
- **改了 UI / 交互**：在模拟器或真机上用 `tools/testing/walk.py` 跑相关页面走查（见 `tools/testing/pages.walk`），把失败截图或证据放到 `docs/testing/` 下对应的记录里。
- **改了 TTS / 读法 / 缓存**：注意 `skills/yousheng-tts-engines` 里「改规则必须 +1 的版本号」清单；改了引擎参数要在 PR 里说明对缓存的影响。
- **改了真机相关逻辑**：请说明验证设备、系统版本与复现步骤；没在真机上验证的结论请明确标注「仅模拟器」。

## 代码与文档约定
- Kotlin 官方代码风格（4 空格缩进），Compose 页面只用 `ui/components/Ys.kt` 里的共享组件。
- 注释用中文，只写有价值的注释。
- 一次性提示用 `MutableSharedFlow` + `LaunchedEffect(Unit)`；不要用 `StateFlow<String?>` + `consume()`（见 AGENTS.md 硬性约定）。
- 不要把模型文件、APK、签名 keystore、API Key、真实设备序列号或内网 IP 提交进仓库（`.gitignore` 已覆盖大部分）。
- 新增文档请放在 `docs/testing/`（验证记录）或 `docs/decisions/`（架构决策），并在文件开头写清日期与结论。
- `AGENTS.md` 有 60,000 字节的加载预算：只加索引与硬规则，细节写进 `docs/` 或 `skills/`。

## 提交 PR
1. 从 `master` 拉分支，一个 PR 只做一件事。
2. 写清「为什么改 / 改了什么 / 怎么验证的」；有界面改动请附截图（模拟器即可）。
3. 确保 `./gradlew testDebugUnitTest` 通过，并在 PR 描述里贴出结果。
4. 不要求一定附真机验证；涉及真机行为的改动，说明你验证到的程度即可。

## 报 Bug 与提需求
用仓库的 Issue 模板（Bug 报告 / 功能建议）。Bug 请附：设备型号与 Android 版本、应用版本、复现步骤、期望与实际；日志可过滤 `YS/`（`adb logcat | grep YS/`）。

## 行为准则
友善、就事论事。对事不对人，技术分歧用可复现的证据说话。
