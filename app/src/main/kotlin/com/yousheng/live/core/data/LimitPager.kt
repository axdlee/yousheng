package com.yousheng.live.core.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest

/**
 * 记录型长列表的「加载更多」分页：AI 调用记录、生成任务、播放历史会话等会随时间越攒越多的表。
 * 每点一次「加载更多」就把查询的 LIMIT 调大一页重新查，而不是用 OFFSET 翻页——
 * 新记录插到最前面时不会造成下一页重复或漏行，Compose 列表也用稳定 key。
 */
class LimitPager(private val pageSize: Int, private val initialPages: Int = 1) {
    private val _pages = MutableStateFlow(initialPages)

    /** 当前已请求的页数；UI 用它判断还能不能继续加载。 */
    val pages: MutableStateFlow<Int> = _pages

    fun more() { _pages.value += 1 }
    fun reset() { _pages.value = initialPages }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun <T> flow(query: (Int) -> Flow<List<T>>): Flow<List<T>> = _pages.flatMapLatest { query(pageSize * it) }
}
