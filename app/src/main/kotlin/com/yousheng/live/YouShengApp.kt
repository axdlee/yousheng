package com.yousheng.live

import com.yousheng.live.engine.ai.AiLog
import android.app.Application
import com.yousheng.live.core.data.AppGraph
import kotlinx.coroutines.launch

open class YouShengApp : Application() {
    override fun onCreate() {
        // 恢复备份中途被杀（旧库已改名 .bak、新库还没拷完）：主库缺失就把 .bak 挪回去；主库在而 .bak 还在说明上次恢复成功只是没来得及删
        runCatching {
            val target = getDatabasePath(com.yousheng.live.core.data.db.YouShengDatabase.NAME)
            val bak = java.io.File(target.absolutePath + ".bak")
            val tmp = java.io.File(target.absolutePath + ".tmp")
            if (bak.exists()) {
                if (!target.exists()) { bak.renameTo(target); android.util.Log.w("YS/DB", "上次恢复备份没做完，已把旧库从 .bak 还原") }
                else bak.delete()
            }
            if (tmp.exists()) tmp.delete()
            // 恢复备份时 voices / music 先拷到同级 .tmp 再整目录交换：中途被杀留下的 .tmp 要清掉，否则一直占着空间
            for (n in listOf("voices", "music")) java.io.File(filesDir, n + ".tmp").takeIf { it.exists() }?.let { it.deleteRecursively(); android.util.Log.w("YS/DB", "清掉上次恢复备份没做完的 " + n + ".tmp") }
        }
        AiLog.sink = { android.util.Log.i("YS/AI", it) }
        // 模型回非法 JSON 时全文落盘（日志只留头尾），文件名含用途，便于事后排查
        com.yousheng.live.engine.ai.LlmFailureSink.dump = { purpose, content, finish ->
            val dir = java.io.File(filesDir, "ai-failures").apply { mkdirs() }
            val name = java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS", java.util.Locale.US).format(java.util.Date()) + "-" + purpose.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".txt"
            java.io.File(dir, name).writeText("finish=" + finish + "\nlen=" + content.length + "\n\n" + content)
            // 只留最近 20 个：每次非法 JSON 都落全文，长期只增不减
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(20)?.forEach { it.delete() }
        }
        super.onCreate()
        // debug 包开 StrictMode（只记日志不崩）：把主线程 IO、泄漏的 Cursor/Activity 打到 logcat，真机/模拟器走查时顺手抓（第五轮审计 P9）
        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build())
            android.os.StrictMode.setVmPolicy(android.os.StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectActivityLeaks().penaltyLog().build())
        }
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
                    com.yousheng.live.engine.tts.ZipVoiceProfiles.sync(this@YouShengApp, AppGraph.db.voiceProfileDao(), com.yousheng.live.engine.tts.ZipVoiceTtsEngine.scanVoices(this@YouShengApp)).let { r -> if (r.removed.isNotEmpty()) com.yousheng.live.engine.tts.ZipVoiceProfiles.purgeAudio(AppGraph.db, r.removed.map { it.id }) }
                    com.yousheng.live.engine.tts.FixedLocalEngines.syncAll(this@YouShengApp, AppGraph.db.voiceProfileDao())
                    AppGraph.ensureDefaultVoice()
                }.onFailure { android.util.Log.w("YS/Model", "内置模型释放后音色同步失败", it) }
            }
        }
    }
}