package com.yousheng.live.core.debug

import androidx.compose.runtime.Composable

/**
 * debug 源集向正式代码注入开发工具入口的唯一通道（第九轮审计：探针 Kotlin 已整体迁到 app/src/debug）。
 * release 里始终为 null；「更多」页的入口按钮也只在 BuildConfig.DEBUG 显示，所以 ProbeRoute 永远不会被压栈。
 */
object YsDebug {
    @Volatile var probeScreen: (@Composable () -> Unit)? = null
}
