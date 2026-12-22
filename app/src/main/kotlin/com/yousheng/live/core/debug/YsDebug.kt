package com.yousheng.live.core.debug

import androidx.compose.runtime.Composable

/**
 * debug 源集向正式代码注入开发工具页的唯一通道（第九轮把探针 Kotlin 迁到 app/src/debug，第十轮把页面壳也迁出 main）。
 * 正式代码只知道「名字 → 入口文案 → 页面」这一张表：release 里表恒为空，「更多」页不出现任何开发工具格，DebugRoute 永远不会被压栈。
 */
object YsDebug {
    private val screens = LinkedHashMap<String, Pair<String, @Composable () -> Unit>>()
    fun register(name: String, label: String, screen: @Composable () -> Unit) { screens[name] = label to screen }
    /** 「更多」页入口：(路由名, 入口文案)。 */
    val entries: List<Pair<String, String>> get() = screens.map { (k, v) -> k to v.first }
    fun label(name: String): String? = screens[name]?.first
    fun screen(name: String): (@Composable () -> Unit)? = screens[name]?.second
}
