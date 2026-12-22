# 0021 · Suxin-Light 固定音色本地驱动

保留 TtsEngine 作为边界。自动模式选中 sx:light 时优先使用 Suxin；没有固定音色时不改变原有云端与 ZipVoice 优先级。仅 Suxin 模式不回退主音色。

模型不是 sherpa 标准 VITS，不能通过补元数据代替 mixed 前端。Java JNI 桥绑定 VERS_1.20.0，不能直接配合 sherpa 的 VERS_1.28.2。用 NDK 27.0.12077973、CMake 3.22.1 编译 C 适配器，通过 OrtGetApiBase 获取 API 20 兼容表，复用唯一的 libonnxruntime.so。头文件和 MIT 授权取自 microsoft/onnxruntime v1.20.0。

构建期按 scripts/build-suxin-runtime-assets.py 首行命令生成拼音和英文 IPA 词典，再执行 scripts/bundle-models.sh。英文以 CMUdict 词表为索引，读音由 eSpeak 预计算，未收录单词按字母拼读。与在线逐句前端不完全等价。中文使用最长匹配、变调与数字展开，每段最多 256 个组内及分隔符 ID，另加首尾标记。图直接返回 PCM；共用本地后处理、WAV 和计时逻辑。取消在推理块之间生效。
