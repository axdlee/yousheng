package com.yousheng.live

import com.yousheng.live.engine.ai.AiLog
import android.app.Application
import com.yousheng.live.core.data.AppGraph
import kotlinx.coroutines.launch

class YouShengApp : Application() {
    override fun onCreate() {
        AiLog.sink = { android.util.Log.i("YS/AI", it) }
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
    }
}