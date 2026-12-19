# 0010 TTS 架构：本地 ZipVoice-Distill INT8 主引擎 + 云端 CosyVoice2 兜底

日期：2026-12-19　状态：已采纳（替代 ADR 0009「云端唯一」）

## 背景
- ADR 0009 把 TTS 改为云端唯一，理由是内置 CosyVoice3 在 Ace 3 上 RTF 3–7、PSS 1 GB、75 s 触温控，小模型音质差。
- POC-09 复评（docs/testing/POC-09-轻量TTS复评记录.md）：Mac M4 实测 ZipVoice-Distill INT8（sherpa-onnx 2.0.4，4 步，Vocos 24k）RTF 0.4–0.95；用户盲听排序：**ZipVoice（雷军克隆）几乎像真人** > Pocket > Suxin > Matcha；用户自装 CloneTTS（ZipVoice + NPU）在 Ace 3 上 RTF 0.5–0.6、首字 1.6–2 s。
- 用户 2026-12-19 两次明确（m07788 / m07848）：押注 ZipVoice-Distill INT8 作为主引擎，音质优先、低资源、直播稳定，不追求首音延迟；Pocket 仅备用；Suxin/Matcha/Kokoro/CosyVoice3 停止投入；默认保持盲听通过的步数/精度，不得擅自降步数或再量化。
- 云端 CosyVoice2（ADR 0008）实测 RTF 0.09–0.19、音质已进盲听页，但依赖网络与第三方服务，直播中断网即无人声。

## 决策
1. **本地 ZipVoice-Distill INT8 是主播讲引擎**（预合成场景：一条 150–600 字素材一次 Generate，RTF≈1 可接受；库存机制已保证提前合成）。音质基准固定为盲听所用配置：encoder.int8.onnx + decoder.int8.onnx + vocos_24khz.onnx，num_steps=4，参考音频 + 参考文本克隆；步数/精度不得改动，除非用户重新盲听通过。
2. **云端 CosyVoice2 保留为兜底与可选项**：本地失败、模型缺失、机身温控 ≥ 2（机身较热）且云端已配置时切云端；冷却 45 s 后回切。
3. **底乐垫场**仍为最后防线（ADR 0009 的冷却/垫场逻辑保留）。
4. 引擎选择设置 `ttsEngine = auto | zipvoice | cloud`（默认 auto：本地优先，云端兜底）。
5. 音色 = 用户导入的参考音频（≤ 10 s）+ 参考文本，存 `files/voices/<id>.wav|.txt`；模型包自带的测试参考只作基准，正式直播用授权音色。
6. 不做：NPU/QNN 路线（成本高、无公开可复现链路，另案研究）；参考特征预计算缓存（实测对整条预合成价值小：Ace 3 约每次 Generate 省 1 s，列 P2）；再量化/降步数。

## 后果
- APK 重新携带 sherpa-onnx AAR（已在依赖中），模型 `models/zipvoice-distill-int8`（约 199 MB）由 scripts/fetch-models.sh 下载、push-models.sh 推送，不入库。
- 推理必须有温控退让：热时让云端/垫场；补货只在库存不足时进行，不做无意义的常驻推理。
- 待真机复核：Ace 3 上 RTF / PSS / 温度（探针 TTS 页可直接测）。

## 验证
- 模拟器功能验证：引擎加载、音色列表、合成、失败回退云端、垫场。
- 真机数据待手机交回后补入 POC-09 记录 §5。
