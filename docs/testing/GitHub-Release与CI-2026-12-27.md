# GitHub Release 与 CI 工作流（2026-12-27）

## 结论
- 公开仓库 `axdlee/yousheng` 已发布 GitHub Release **v0.4.7**：附件 `yousheng-v0.4.7-release-20261226.apk`（130,772,151 字节，SHA-256 `de8f1cd0f95b9ae49663393c5260eefa1d9ae8fe78590d1d7d329ef9d03499d0`），状态 `uploaded`，非 draft、非 prerelease。
- GitHub Actions CI（`.github/workflows/ci.yml`）首次运行 52074756869 失败于 `android-actions/setup-android@v3`；修复后运行 **52075194703 全绿**（success，2026-12-27 07:28:52Z → 07:39:30Z，约 10.6 分钟），11 个步骤全部 success。
- 提交：`406cf74` ci: 添加 GitHub Actions 工作流（单测 / Lint / 构建）并补 Releases 下载入口；`2621954` ci: 改用 runner 自带 Android SDK，去掉已下线的 setup-android 动作。tag `v0.4.7` 指向 `406cf74`。
- Release URL：https://github.com/axdlee/yousheng/releases/tag/v0.4.7 ；CI 运行：https://github.com/axdlee/yousheng/actions/runs/52075194703 。

## CI 工作流
- 触发：push 到 `master`、`pull_request`、`workflow_dispatch`；`concurrency` 按 ref 取消旧运行；`permissions: contents: read`。
- job `build`（`ubuntu-latest`，`timeout-minutes: 60`）：`checkout@v4` → `setup-java@v4`（temurin 21，cache gradle）→ 安装 SDK 组件 → `chmod +x gradlew` → `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease --stacktrace` → 上传 `reports`（`if: always`）与 `apks`（`app-debug.apk` + `app-release.apk`，缺文件即报错）。
- **为何不用 setup-android**：v3 会安装已下线的 `tools` 包，日志 `Warning: Failed to find package 'tools'` → `The process '/usr/local/lib/android/sdk/cmdline-tools/16.0/bin/sdkmanager' failed with exit code 1`（run 52074756869）。改为直接使用 runner 预装的 Android SDK（`ANDROID_HOME=/usr/local/lib/android/sdk`）：`SDKMANAGER=$(command -v sdkmanager)`，为空则 `ls -d "${ANDROID_HOME:-$ANDROID_SDK_ROOT}"/cmdline-tools/*/bin/sdkmanager | sort | tail -1`；先 `yes | "$SDKMANAGER" --licenses`，再安装 `platform-tools`、`platforms;android-36`、`build-tools;36.0.0`、`cmake;3.22.1`、`ndk;27.0.12077973`。
- 一次构建同时覆盖：单元测试（442 条）、Lint、Debug APK、默认瘦身 Release APK（`BUNDLE_MODELS=false`）。

## 为什么不从 CI 自动发布 / 签名
- Release 沿用家庭自用的 debug 证书（证书 SHA-256 `230009b6db3b41920c51f4ba199514d3a5684ef1290ba3d4b698451992a42ec1`，`CN=Android Debug`），已装正式包的用户靠它覆盖升级。
- 本机 `~/.android/debug.keystore` 的读取被 CC Safety Net 规则拦截（`secret.ext-pattern.keystore`），因此不能把 keystore 上传成 GitHub secret，也不能在 CI 里复现同一签名。
- GitHub 托管 runner 每次构建都会生成新的 debug 证书，CI 的 `app-release.apk` 签名与历史发布不同、**不能覆盖升级**；因此 CI 产物只作构建验证，正式发布仍用开发机构建的 `dist/` 包。README 的「持续集成」段落已写明这一点。

## GitHub Release
- 命令：`gh release create v0.4.7 dist/yousheng-v0.4.7-release-20261226.apk#yousheng-v0.4.7-release.apk --title '有声小筑 v0.4.7' --notes-file docs/testing/发布说明-v0.4.7.md --target master`。
- 标题「有声小筑 v0.4.7」，说明取自 `docs/testing/发布说明-v0.4.7.md`；`gh` 以源文件名上传资产，因此资产名为 `yousheng-v0.4.7-release-20261226.apk`（130,772,151 字节，`state=uploaded`）。
- `git ls-remote --tags origin`：`refs/tags/v0.4.7` → `406cf746201fe61527f3a9ecb0c579759694c87d`。
- 注：`gh release view --json isLatest` 字段在当前 gh 版本不存在（报 Unknown JSON field），改用 `isDraft` / `isPrerelease` / `assets` 核对。

## 验证
- `gh run view 52075194703`：`conclusion=success`，步骤「安装 SDK 组件」「单元测试 + Lint + Debug / 瘦身 Release 构建」「上传测试与 Lint 报告」「上传构建出的 APK」全部 success。
- `gh api repos/axdlee/yousheng/actions/runs/52075194703/artifacts`：`reports` 259,339 字节、`apks` 139,222,008 字节，均未过期。
- `gh release view v0.4.7`：`isDraft=false`、`isPrerelease=false`、资产 `state=uploaded`、`publishedAt=2026-12-27T07:26:05Z`。
- README 新增 CI 徽章与「下载安装」「持续集成」说明，CHANGELOG 加 `[Unreleased]` 条目。

## 已知限制
- CI 只做构建与 JVM 单测/Lint，不含真机或模拟器测试（GitHub 托管 runner 无 Android 设备）；真机验证仍需本机 adb。
- SDK 组件安装依赖 runner 镜像预装 `sdkmanager`；若镜像路径或包名变化需同步调整 workflow。
