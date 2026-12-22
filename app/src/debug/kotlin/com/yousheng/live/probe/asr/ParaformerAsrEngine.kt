package com.yousheng.live.probe.asr

import android.content.Context
import com.yousheng.live.engine.model.ModelStore

/** POC-08 候选 2：Paraformer 小模型 int8（离线整句），与 SenseVoice 走同一识别代码路径，只换模型。 */
class ParaformerAsrEngine(context: Context) :
    SenseVoiceAsrEngine(context, { t -> ModelStore.paraformerConfig(context, t) }, "paraformer")
