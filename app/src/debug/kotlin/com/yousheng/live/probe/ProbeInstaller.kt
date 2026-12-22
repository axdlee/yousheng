package com.yousheng.live.probe

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModelProvider
import com.yousheng.live.YouShengApp
import com.yousheng.live.core.debug.YsDebug
import com.yousheng.live.probe.ui.ProbeScreen
import com.yousheng.live.probe.ui.ProbeViewModel

/** debug 包专用 Application：清单用 tools:replace 覆盖 android:name，启动时把探针页面挂进 YsDebug。 */
class ProbeApp : YouShengApp() {
    override fun onCreate() {
        super.onCreate()
        YsDebug.register("probe", "阶段 00 探针") { ProbeEntry() }
    }
}

private fun Context.activity(): ComponentActivity {
    var c = this
    while (c is ContextWrapper) { if (c is ComponentActivity) return c; c = c.baseContext }
    error("探针页找不到宿主 Activity")
}

/** 探针页 VM 挂 Activity 作用域（与迁移前 by viewModels() 一致）：离开页面再回来，探针日志与状态不丢。 */
@Composable
private fun ProbeEntry() {
    val activity = androidx.compose.ui.platform.LocalContext.current.activity()
    val vm = remember(activity) { ViewModelProvider(activity)[ProbeViewModel::class.java] }
    ProbeScreen(vm)
}
