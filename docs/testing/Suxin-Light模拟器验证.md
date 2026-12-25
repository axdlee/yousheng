# Suxin-Light · 2026-12-22 模拟器验证

Android 16 / YouSheng_Phone / arm64，带模型 Debug，SuxinDeviceTest 直接使用 SuxinLightTtsEngine，未调用播放调度和回退。两轮测试通过；第二轮含重复 prepare 和 release 后状态检查。

样本保存在 evidence/2026-12-22/suxin-runtime/（第一轮）。均为 22050 Hz 单声道 PCM16，零满幅采样点。推理计时含前端、不含模型加载、后处理、写盘及识别。

- suxin-0.wav：开场白 5154 ms，推理 223 / 78 ms，−18.9 dBFS RMS；Paraformer 将“小筑”识别为“小助”。
- suxin-1.wav：静夜思 4887 ms，推理 97 / 71 ms，−19.2 dBFS RMS；20 字回识一致（忽略标点）。
- suxin-2.wav：Hello world 与年份 4411 ms，推理 135 / 62 ms，−19.0 dBFS RMS；回识“可都 wal 今天是二零二六年欢迎来到有声小筑”。不能据此判断英语发音。

Debug、仪器测试包、Release 构建、单元测试、lintDebug 均通过。未验证完整直播播放链、真机热稳态或主观音质。
