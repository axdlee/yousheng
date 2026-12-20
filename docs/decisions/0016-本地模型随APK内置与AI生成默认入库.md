# 0016 本地模型随 APK 内置 + AI 生成默认自动入库

- 日期：2026-12-20
- 状态：已采纳（release 包模拟器首启 7 s 释放 373 个文件 288 MB；创作室生成的新素材直接 APPROVED）

## 背景

- 用户 12-20：「apk 里为什么没有 tts 的模型？还需要用户单独导入？这非常不友好！就需要的模型，无论 tts 还是 asr 都直接打到 apk 包里就行，用户只想直接使用。」
- 用户同轮：「AI 生成后默认自动入库，可以改成不自动入库，但默认自动入库。」此前 `aiAutoReview` 默认 false，生成产物一律进「待审核」。

## 决策

1. `scripts/bundle-models.sh` 用 APFS clonefile 把 `models/zipvoice-distill-int8`（整目录，含 espeak-ng-data / test_wavs）与 Paraformer-Small 的 `model.int8.onnx / tokens.txt / test_wavs` 克隆到 `app/bundled-models/models/`，并按 `models/SHA256SUMS.zipvoice` 校验权重。共 373 个文件、288 MB（SenseVoice 229 MB 是回退引擎，不打包）。
2. `app/build.gradle.kts`：release 默认把 `bundled-models` 加进 assets 并 `BUNDLE_MODELS=true`；debug 默认不带（装机快）；`-PysBundleModels=true|false` 可强制；目录缺文件时构建直接失败并提示先跑 `bundle-models.sh`。模型放在 assets 里不压缩（onnx 已是无压缩格式，AAPT 对未知扩展名默认 store），APK 从 130 MB 增到 364 MB。
3. `engine/model/BundledModels.ensure()`：应用启动后在应用级协程里跑（`YouShengApp.onCreate`），用 `ZipFile(sourceDir)` 列出 `assets/models/` 条目与大小，只复制「缺失或大小不符」的文件，先写 `.part` 再 rename（引擎可能 mmap 旧文件）；按路径排序释放、`vocos_24khz.onnx` 排最后 → 引擎的 REQUIRED 判定只在整包写完后才成立。幂等，失败下次启动重试；`progress: StateFlow<Progress>` 供语音控制页显示「内置模型释放中 N%」/「本地模型就绪（安装包内置）」。
4. 现有 `ModelStore` / `ModelPackages` / 应用内 zip 导入 / `adb push` 路径全部保留：内置释放只是「首启自动把 files/models 补齐」，之后的就绪判定、删除、重新导入逻辑不变。
5. `Settings.aiAutoReview` / `AiSettings.autoReview` / `ContentDirector.refresh/rewrite` 的 `autoReview` 默认改为 true；AI 设置页、创作室、素材页的开关文案都标「默认开」。老安装若曾显式存过 false 仍按 false（不覆盖用户选择）。

## 影响

- release APK：`dist/yousheng-v0.3.0-release-20261220.apk`，首启后台释放约 7 s（模拟器），期间本地引擎不可用、云端照常。
- 新单测 `BundledModelsTest`（plan 跳过已就位 / 大小不符重拷 / 进度百分比）。
- 已知限制：模型升级需要重新出 APK；debug 包默认不带模型，模拟器验证内置路径要用 `-PysBundleModels=true` 或直接装 release 包。
