package com.yousheng.live

import com.yousheng.live.engine.ai.AiLog
import android.app.Application
import com.yousheng.live.core.data.AppGraph
import kotlinx.coroutines.launch

class YouShengApp : Application() {
    override fun onCreate() {
        AiLog.sink = { android.util.Log.i("YS/AI", it) }
        // 模型回非法 JSON 时全文落盘（日志只留头尾），文件名含用途，便于事后排查
        com.yousheng.live.engine.ai.LlmFailureSink.dump = { purpose, content, finish ->
            val dir = java.io.File(filesDir, "ai-failures").apply { mkdirs() }
            val name = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + "-" + purpose.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".txt"
            java.io.File(dir, name).writeText("finish=" + finish + "\nlen=" + content.length + "\n\n" + content)
        }
        super.onCreate()
        AppGraph.init(this)
        // 依赖 AppGraph.settings（lateinit），必须在 init 之后（2026-12-19 09:16 真机启动崩溃）
        com.yousheng.live.feature.remote.RemoteControl.autoStart()
        // 主播档案镜像：内容导演 / 方案生成 / 语音解析都要读它，不各自订阅 DataStore
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            AppGraph.settings.settings.collect { com.yousheng.live.core.model.BroadcasterProfileRuntime.current = it.profile }
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            runCatching { AppGraph.director.failStaleJobs() }
        }
        // 正式包内置本地模型：首启在后台释放到 files/models（幂等；debug 包不带模型时为空操作，ADR 0016）
        if (BuildConfig.BUNDLE_MODELS) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                com.yousheng.live.engine.model.BundledModels.ensure(this@YouShengApp)
                // 首启时 ensureSeeded 的音色同步可能跑在模型释放完成之前（那时 scanVoices 还看不到示例音色）：释放完再对一次账，并给没选过主音色的用户挑个默认音色
                runCatching {
                    com.yousheng.live.engine.tts.ZipVoiceProfiles.sync(this@YouShengApp, AppGraph.db.voiceProfileDao(), com.yousheng.live.engine.tts.ZipVoiceTtsEngine.scanVoices(this@YouShengApp))
                    AppGraph.ensureDefaultVoice()
                }.onFailure { android.util.Log.w("YS/Model", "内置模型释放后音色同步失败", it) }
            }
        }
    }
}