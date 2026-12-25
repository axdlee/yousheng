package com.yousheng.live.feature.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.LimitPager
import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.PlatformMetric
import com.yousheng.live.core.model.PlayEvent
import com.yousheng.live.core.model.PlayEventType
import com.yousheng.live.core.model.Session
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 播放历史 / 复盘（PRD 466/492）：本地记录会话与时间轴；平台数据手工录入；缺观众数据只展示播放质量，不编造。 */
class HistoryViewModel(private val db: YouShengDatabase) : ViewModel() {
    /** 会话列表分页（每页 60 场）：点「加载更多」把 LIMIT 调大一页重新查 */
    private val sessionPager = LimitPager(60)
    val sessions: StateFlow<List<Session>> = sessionPager.flow { db.sessionDao().observeRecent(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val sessionTotal: StateFlow<Int> = db.sessionDao().observeCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    fun loadMoreSessions() = sessionPager.more()
    val planNames: StateFlow<Map<String, String>> = db.planDao().observeAll().map { l -> l.associate { p -> p.id to p.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected

    /** repeated = 这场里播完 ≥2 次的素材数（PRD「重复」：看节目是否在原地打转） */
    data class Summary(val played: Int, val skipped: Int, val favorites: Int, val takeovers: Int, val durationMs: Long, val repeated: Int = 0)
    data class Detail(val session: Session?, val events: List<PlayEvent>, val titles: Map<String, String>, val metrics: List<PlatformMetric>, val summary: Summary, val favorites: Set<String> = emptySet())

    @OptIn(ExperimentalCoroutinesApi::class)
    // 只按这场事件里出现过的素材 id 查标题/收藏（byIds），不再订阅整张素材表（第六轮审计）
    val detail: StateFlow<Detail?> = _selected.flatMapLatest { id ->
        if (id == null) flowOf(null) else combine(
            db.playEventDao().observeBySession(id), db.platformMetricDao().observeBySession(id),
        ) { ev, met -> ev to met }.mapLatest { (ev, met) ->
            val ids = ev.mapNotNull { it.materialId }.distinct()
            build(ev, met, if (ids.isEmpty()) emptyList() else db.materialDao().byIds(ids))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private fun build(ev: List<PlayEvent>, met: List<PlatformMetric>, mats: List<Material>): Detail {
        val titles = mats.associate { it.id to it.title }
        val favorites = mats.filter { it.favorite }.map { it.id }.toSet()
        return buildHistoryDetail(ev, met, mats)
    }

    fun select(id: String?) { _selected.value = id }

    fun addMetric(sessionId: String, viewers: Int, likes: Int, comments: Int, note: String) = viewModelScope.launch {
        db.platformMetricDao().insert(PlatformMetric(sessionId = sessionId, at = System.currentTimeMillis(), viewers = viewers, likes = likes, comments = comments, note = note.trim()))
    }

    fun deleteMetric(id: Long) = viewModelScope.launch { db.platformMetricDao().delete(id) }

    companion object {
        fun factory() = viewModelFactory { initializer { HistoryViewModel(AppGraph.db) } }
    }
}

/** 时间轴详情组装（纯函数）：最新事件排在最前，配合页面 take(40) 让用户一开复盘就看到刚播/刚点的内容，而不是开播最初 40 条 */
internal fun buildHistoryDetail(ev: List<PlayEvent>, met: List<PlatformMetric>, mats: List<Material>): HistoryViewModel.Detail {
    val titles = mats.associate { it.id to it.title }
    val favorites = mats.filter { it.favorite }.map { it.id }.toSet()
    return HistoryViewModel.Detail(null, ev.sortedByDescending { it.at }, titles, met, summarizePlayEvents(ev), favorites)
}

/** 一场播放的统计口径（纯函数，便于单测）：重复 = 这场里播完 ≥2 次的素材数 */
internal fun summarizePlayEvents(ev: List<PlayEvent>): HistoryViewModel.Summary = HistoryViewModel.Summary(
    played = ev.count { it.type == PlayEventType.COMPLETE },
    skipped = ev.count { it.type == PlayEventType.SKIP },
    favorites = (ev.count { it.type == PlayEventType.FAVORITE } - ev.count { it.type == PlayEventType.UNFAVORITE }).coerceAtLeast(0),
    takeovers = ev.count { it.type == PlayEventType.TAKEOVER_BEGIN },
    durationMs = 0,
    repeated = ev.filter { it.type == PlayEventType.COMPLETE && it.materialId != null }.groupBy { it.materialId }.count { it.value.size >= 2 },
)
