# CosyVoice3 内置 TTS 接入记录（ADR 0006）

## 1. 构建链路

- `scripts/build-native.sh`：FORCE=1 时先用 NDK 27.0.12077973 配置并编译 native/CrispASR（Release、BUILD_SHARED_LIBS=ON、GGML_VULKAN=OFF、CRISPASR_OPUS_FETCH=ON、CRISPASR_AMR=OFF——NDK 27 sysroot 没有 opencore-amr），再用 CMake+Ninja 编 native/ys-tts，strip 后复制到 app/src/main/jniLibs/arm64-v8a/。
- 产物：libcrispasr.so 23.0 MB、libggml-base 1.19 MB、libggml-cpu 0.96 MB、libggml 0.12 MB、libomp 0.96 MB（NDK 自带）、libys_tts.so 11 KB。Debug APK 由 121 MB 增至 151 MB。
- 模型：`scripts/fetch-models.sh` 下载 4 个 gguf 到 models/cosyvoice3/（sha256 记录在 models/SHA256SUMS.cosyvoice3）；`scripts/push-models.sh` 推送到设备 files/models/cosyvoice3/ 并 chmod -R a+rX。

## 2. JNI 桥（native/ys-tts/ys_tts.c → CosyNative）

open(modelPath, backend?, threads) / close / backend / setVoice(name|wav, refText?) / setTargetLanguage / setSeed / setMaxNewTokens / sampleRate / lastError / synthesize(text): ShortArray? / synthesizeStreaming(text, sink): Int / setEnv / availableBackends / detectBackend。会话句柄在 Kotlin 侧用 Mutex 串行化。

## 3. 引擎（CosyVoiceTtsEngine）

- id=cosyvoice3-rl，modelVersion=cosyvoice3-0.5b-2512-rl，24 kHz，capabilities 全部 false（无 instruct/情感/语速）。
- 分句合成：按「。！？；」切块（≥20 字才切），超 120 字再按「，、：」切；块间 120 ms 静音。
- 播放服务：（已被 ADR 0008 取代：auto = 云端优先、内置兜底、Kokoro 删除）当时 auto → CosyVoice3 优先，失败/冷却期回退 Kokoro；cosyvoice 只用内置；音色同步到 voice_profiles（前缀 cv3-）。

## 4. 实测

| 日期 | 设备 | 项目 | 结果 |
|---|---|---|---|
| 2026-12-19 | 模拟器 YouSheng_Phone（arm64 API 36，4 核 3 GB） | 库加载 | backend=cosyvoice3-tts，open 462 ms，加载后 PSS 377 MB |
| 同上 | 首条合成 | 9 字 → 2720 ms 音频，wall 15.2 s，RTF 5.60（含首句预热） |
| 同上 | 第二段 | 24 字 → 7120 ms 音频，wall 21.7 s，RTF 3.05 |
| 同上 | 资源 | 合成后 PSS 1.02–1.15 GB，thermal 0 |
| 同上 | 输出 | pcm_s16le 24 kHz 单声道 14.88 s，mean −21.8 dB，max −0.1 dB（已改为留 1 dB 余量） |

证据：evidence/2026-12-19/cosy/seed-poetry-b8ebfb1190_cv3-zero_shot.wav。

## 5. 已知问题 / 待办

- 模拟器 RTF 不代表手机：Ace 3（8 Gen 2）真机待测，目标热态 RTF < 0.6；直播期间温控退让沿用 THERMAL_PAUSE_STATUS。
- CosyVoice3 无 instruct：SoundScriptRenderer 的表演提示只能靠标点/语气词；多音色需离线烘焙更多中文音色进 voices.gguf。
- 运行时无文本正则化：数字/单位/英文读法由 TextNormalizer 前置（待补齐用例）。
- 首句预热慢（首包 15 s）：待接 synthesizeStreaming 按句流水线播放。

## 6. 真机复核（一加 Ace 3，2026-12-19 12:50–13:00）

### 6.1 两处必须记住的构建/运行事实
- **ggml 默认没编 NEON dot/i8mm**：CrispASR 的 Android 构建里 `GGML_NATIVE=OFF`、`GGML_CPU_ARM_ARCH` 为空，libggml-cpu 走 armv8-a 标量路径（`llvm-objdump -d libggml-cpu.so | grep -cE "\b(smmla|sdot|udot)\b"` = 0）。已给 `scripts/build-native.sh` 加 `-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+i8mm`，重编后 1399 条 dot 指令。Ace 3 的 /proc/cpuinfo Features 含 `asimddp`、`i8mm`、`bf16`、`bti`。
- **合成线程绑大核**：JNI `pin_to_big_cores()` 按 `cpuinfo_max_freq ≥ 2.4GHz` 选核并与现有亲和取交集（Ace 3 = 2×A715 + X3 等 5 核），synthesize 结束后恢复。Ace 3 拓扑：3×A510 cpu0-2（2016MHz）、2×A710 + 2×A715 cpu3-6（2803MHz）、1×X3 cpu7（3187MHz）。

### 6.2 实测表（Debug 包，4 线程，CosyVoice3 0.5B RL q4_k + flow q8_0）
| 轮次 | 条件 | 首段起播 | 分段 RTF | 整条 RTF | PSS | 温控 |
|---|---|---|---|---|---|---|
| 1 | 旧 ggml（无 i8mm），未绑核 | 50 s（3.5 s 音频） | ≈14 | — | 1.0–1.17 GB | Status 3，skin 43.9→? °C，X3 上限 1843MHz |
| 2 | 新 ggml，但能力检查误写 "dotprod" → 回退 Kokoro fp32 | — | 0.62–0.80 | 0.59（解佩令 24.6 s 音频 / 14.5 s） | ≈840 MB | Status 3 |
| 3 | 新 ggml + 绑 5 大核 | 24 s（3.1 s 音频） | — | 7.74（3.08 s / 23.8 s） | 1.08 GB | Status 3，skin 44.9→47.7 °C，X3 上限 1843MHz |
| 4 | 同 3 + bench 开关（未生效） | 28 s（2.7 s 音频） | — | — | 1.17 GB | Status 3，skin 50.5 °C，X3 上限 1478MHz |
| 对照 | 模拟器（M4，arm64 翻译） | 12 s（9 字） | 3.3–5.7 | 3.49 | 1.0–1.14 GB | 0 |

**结论**：热态（Status 3）下 Ace 3 的 CosyVoice3 RTF 7.7，远慢于实时，流水线只能做到「首段 20 多秒后起播、段间断档靠底乐填」。冷态数据还没拿到：测试开始时机身 skin 已 42–44 °C（AC 充电 + 边充边用），四轮测到 50 °C 后停止保护设备。**冷态（拔充电器静置后）的 RTF 是决定 CosyVoice3 能否做主力的关键数据，待补。**

### 6.3 温控退让（已实现，PlaybackService.kt）
- 预合成补货：Status ≥ 2（MODERATE）暂停（原有）。
- 按需合成：Status ≥ 3（SEVERE）时 `ensureEngine(degrade=true)` 跳过 CosyVoice3，释放它改用兜底引擎（ADR 0008 后为云端 TTS；`THERMAL_DEGRADE_STATUS=3`，日志「机身较热，CosyVoice3 暂退，改用云端 TTS」）；`degradedForThermal` 标记，机身降回 < 3 后下一次合成自动换回主力引擎。
- bench 分阶段计时：`adb shell run-as com.yousheng.live.debug touch files/cosy-bench.enable` → CrispASR `CRISPASR_COSYVOICE3_BENCH=1`，stderr 重定向到 `cache/cosy-bench.log`（JNI `redirectStderr`）。之前用 `setprop debug.yousheng.cosybench` 在 Android 16 上读不到，已改为文件开关。
- 看温控：`dumpsys thermalservice | grep "Thermal Status"`，skin 节点 /sys/class/thermal/thermal_zone92/temp，cpuss-0 thermal_zone31。ColorOS 的 skin 阈值很低（43 °C 即 SEVERE），边充电边用基本一直在 3。
- 日志：`YS/CosyTTS` 标签在 logcat 里的 pid 是 5 位，`scripts/yslog.py` 匹配不到，看引擎细节用 `adb logcat -d -v time | grep -F CosyTTS`。
