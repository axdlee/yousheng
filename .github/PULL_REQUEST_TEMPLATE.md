## 改了什么

<!-- 一句话说清动机与改动；关联的 Issue 写 Fixes #123 -->

## 怎么验证的

- [ ] `./gradlew testDebugUnitTest` 通过（442 条）
- [ ] `./gradlew lintDebug` 0 errors
- [ ] UI / 交互改动：模拟器或真机 `tools/testing/walk.py` 走查通过，证据放 `docs/testing/`
- [ ] 真机相关改动：写明设备与系统版本（未真机验证请标注「仅模拟器」）
- [ ] 涉及架构 / 选型：已新增或更新 `docs/decisions/` 下的 ADR
- [ ] 改了 TTS 读法 / 后处理规则：已按 `skills/yousheng-tts-engines` 的「必须 +1 的版本号」清单处理
- [ ] 没有提交模型、APK、keystore、API Key、真实设备序列号或内网 IP

## 截图 / 日志（可选）

<!-- 界面改动请附前后对比截图 -->
