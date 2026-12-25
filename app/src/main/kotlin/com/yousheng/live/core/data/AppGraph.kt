package com.yousheng.live.core.data

import android.app.Application
import android.content.Context
import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.engine.ai.ContentDirector
import com.yousheng.live.engine.ai.ContentGenerator
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.UrlHttpTransport
import com.yousheng.live.engine.asr.AsrEngine
import com.yousheng.live.engine.asr.ParaformerAsrEngine
import com.yousheng.live.engine.asr.SenseVoiceAsrEngine
import com.yousheng.live.engine.asr.XAsrEngine
import com.yousheng.live.engine.model.DownloadMirrors
import com.yousheng.live.engine.model.ModelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 进程级依赖容器（单模块、家庭自用，不上 DI 框架）。 */
object AppGraph {
    lateinit var db: YouShengDatabase
        private set
    lateinit var settings: SettingsRepository
        private set
    lateinit var plans: PlanRepository
        private set
    lateinit var materials: MaterialRepository
        private set
    lateinit var appCtx: Context
        private set
    /** 离线 ASR（按住说话用）：模型 230 MB 起常驻，由语音设置决定是否预加载/释放。 */
    @Volatile private var asrWant: String = "auto"
    private val asrLock = Any()
    private var asrInst: AsrEngine? = null
    private var asrInstKey: String? = null

    /**
     * POC-08 真机定稿默认 Paraformer-Small（指令识别最准最快最省内存，40 ms/句）；语音控制页可固定 paraformer / sensevoice / x-asr。
     * 固定的模型没装时回退到 auto 的顺序；换了设置下次取用就换实例（旧实例释放）。加载与释放都由调用方放在 IO 线程。
     */
    val asr: AsrEngine
        get() = synchronized(asrLock) {
            asrInst?.takeIf { asrInstKey == asrWant } ?: createAsr(asrWant).also { n -> asrInst?.release(); asrInst = n; asrInstKey = asrWant }
        }

    /** 页面显示「已加载」用：不触发建实例，主线程安全 */
    fun asrLoaded(): Boolean = asrInst?.isLoaded == true

    private fun createAsr(want: String): AsrEngine {
        val fallback = if (ModelStore.paraformerStatus(appCtx).ready) ParaformerAsrEngine(appCtx) else SenseVoiceAsrEngine(appCtx)
        return when (want) {
            "sensevoice" -> SenseVoiceAsrEngine(appCtx)
            "x-asr" -> if (ModelStore.xasrStatus(appCtx).ready) XAsrEngine(appCtx) else fallback.also { android.util.Log.w("YS/ASR", "X-ASR 模型未安装，回退 " + it.javaClass.simpleName) }
            "paraformer" -> fallback
            else -> fallback
        }
    }
    /** LLM 客户端：无状态/轻量，首次使用时创建。 */
    val llmClient: LlmClient by lazy { LlmClient(UrlHttpTransport()) }
    private val directorLock = Any()
    @Volatile private var _director: ContentDirector? = null
    /** 内容导演：首次使用时创建；恢复备份/重置数据会换库（rebuildDb），旧实例持有的是已关闭的库，必须一起重建。 */
    val director: ContentDirector get() = _director ?: synchronized(directorLock) { _director ?: ContentDirector(db, materials, ContentGenerator(llmClient)).also { _director = it } }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** 「重置全部数据」的次数：引导页与返回栈据此回到干净的首启状态（ViewModel 不能复用上一次引导的进度）。 */
    val resetEpoch = MutableStateFlow(0)
    private val seedMutex = Mutex()
    @Volatile private var seeded = false

    fun init(app: Application) {
        db = YouShengDatabase.build(app)
        settings = SettingsRepository(app)
        plans = PlanRepository(db)
        materials = MaterialRepository(db)
        appCtx = app
        // 设置里的 ASR 选型与自填镜像前缀同步给引擎/下载器（Flow 在 IO 线程，首次值到达前用默认）
        scope.launch { settings.settings.collect { s -> asrWant = s.asrModel; DownloadMirrors.setCustomPrefix(s.mirrorCustom) } }
        // 每日 token 上限的查询源（PRD F-12）：达到上限后 LlmClient 不再发起新的生成请求
        llmClient.usedToday = {
            val dayStart = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            db.aiCallLogDao().tokensSince(dayStart)
        }
        // 启动对账失败（磁盘满、库异常）只记日志：不能让 App 一启动就崩，也不能每次都重跑（审计 L4）
        scope.launch { runCatching { ensureSeeded() }.onFailure { android.util.Log.e("YS/DB", "启动对账失败", it) } }
    }

    /** 恢复备份后重建数据库单例：先关闭旧实例（调用方在 lambda 里完成文件替换），再按迁移重新打开。 */
    fun rebuildDb(replace: (close: () -> Unit) -> Unit) {
        val old = db
        replace { old.close() }
        db = YouShengDatabase.build(appCtx)
        plans = PlanRepository(db)
        materials = MaterialRepository(db)
        _director = null
        seeded = false
        scope.launch { runCatching { ensureSeeded() }.onFailure { android.util.Log.e("YS/DB", "恢复后对账失败", it) } }
    }

    /** 启动对账（幂等）：示例内容升级清理（只做一次）、底乐库同步、旧音色清理、风格预设、FTS 校正；不再自动种入示例内容。 */
    suspend fun ensureSeeded() {
        if (seeded) return
        seedMutex.withLock {
            if (seeded) return
            try {
            // ADR 0019：示例内容包不再随包自动种入——新用户由首次引导按档案生成；无 AI / 空库时由引导或空态按钮按需导入
            // 2026-12-20：旧默认 max_tokens 2048 / 超时 60 s 一次性抬到 20480 / 120 s（用户改过的不动）
            runCatching { settings.migrateLlmDefaults() }.onFailure { android.util.Log.w("YS/AI", "默认参数迁移失败", it) }
            SamplePackUpgrade.cleanupLegacySeeds(settings, db)
            // 内置底乐库按 id 幂等同步（老库升级也拿到新曲），并清掉早期合成版「小筑底乐」
            BuiltinMusic.sync(db)
            // ADR 0008：Kokoro 已移除，清掉旧版本种下的 Kokoro 音色行
            db.voiceProfileDao().deleteKokoro()
            // 解读风格默认库：只在还没有任何 style 条目时种入，用户改过就不再覆盖
            if (db.knowledgeDao().confirmed().none { it.category == "style" } && db.knowledgeDao().byId("style-preset-0") == null) {
                val now = System.currentTimeMillis()
                SeedData.stylePresets.forEachIndexed { i, (t, c) -> db.knowledgeDao().upsert(com.yousheng.live.core.model.KnowledgeItem("style-preset-" + i, t, c, "style", true, now, now)) }
            }
            // FTS 与主表行数不一致（首次建库/迁移）时重建索引
            if (db.materialFtsDao().count() != db.materialDao().count()) MaterialRepository(db).rebuildFts()
            // 运行日志只留 90 天（command_log / ai_call_log），播放事件留 365 天：PRD F-21 要求本地长期记录播放/跳过，跳过率与偏好统计要用；90 天前已结束的会话连同其队列一起清掉（D7；第十一轮把 play_events 从 90 天放宽到 365 天）
            runCatching {
                // 时钟被调远（最近一条播放事件比现在早一天以上）时以它为基准：否则一次启动就把播放历史清光且不可逆（第十一轮）
                val nowAt = System.currentTimeMillis()
                val newestAt = db.playEventDao().newestAt() ?: 0L
                val base = if (newestAt > 0 && nowAt - newestAt > 24L * 3600 * 1000) newestAt else nowAt
                val before = base - 90L * 24 * 3600 * 1000
                db.commandLogDao().prune(before)
                db.aiCallLogDao().prune(before)
                db.playEventDao().prune(base - 365L * 24 * 3600 * 1000)
                db.generationJobDao().pruneFinished(200)
                db.sessionDao().endedBefore(before).forEach { s ->
                    db.queueDao().deleteBySession(s.id)
                    db.sessionDao().delete(s.id)
                }
            }.onFailure { android.util.Log.w("YS/DB", "清理旧运行日志失败", it) }
            com.yousheng.live.engine.command.LocalCommandParser.loadLexicon(db)
            runCatching { materials.normalizeLegacyBlocked() }
            // 本地克隆音色与磁盘对账：重置数据后 DB 清空了、files/voices 里的参考音频还在，立刻同步回来（首页音色列表不会空）
            runCatching {
                com.yousheng.live.engine.tts.ZipVoiceProfiles.sync(appCtx, db.voiceProfileDao(), com.yousheng.live.engine.tts.ZipVoiceTtsEngine.scanVoices(appCtx)).let { r -> if (r.removed.isNotEmpty()) com.yousheng.live.engine.tts.ZipVoiceProfiles.purgeAudio(db, r.removed.map { it.id }) }
                com.yousheng.live.engine.tts.FixedLocalEngines.syncAll(appCtx, db.voiceProfileDao())
                ensureDefaultVoice()
            }.onFailure { android.util.Log.w("YS/Model", "启动音色同步失败", it) }
            } catch (e: Exception) {
                // 中途抛异常（内置底乐复制失败、FTS 重建失败…）以前会让启动/点灯崩溃且 seeded 永不置位、每次重跑：记日志并放行，失败步骤下次启动再补
                android.util.Log.e("YS/DB", "启动对账中途失败（下次启动再补）", e)
            } finally {
                seeded = true
            }
        }
    }

    /**
     * 没选过主音色时给一个默认值：否则首页写「未选」、播放服务却悄悄用引擎的第一个音色，前后不一致。
     * 云端 TTS 配好了就优先挑云端音色（与 auto 引擎「云端优先」一致）；没配就挑本地示例音色（远山优先，2026-12-23 用户拍板）。
     */
    suspend fun ensureDefaultVoice() {
        // 已选音色还在表里才保留；音色被下架/清理（如语晴）后旧 voiceId 失效，重挑默认音色
        val cur = settings.settings.first().voiceId
        if (cur.isNotBlank() && db.voiceProfileDao().byId(cur) != null) return
        val active = db.voiceProfileDao().allActive()
        val cloud = settings.cloudTts.first()
        val pick = (if (cloud.isConfigured) active.firstOrNull { it.id.startsWith(com.yousheng.live.engine.tts.CloudTtsEngine.VOICE_ID_PREFIX) } else null)
            ?: active.firstOrNull { it.id == "zv:test-leijun-1" }
            ?: active.firstOrNull { it.id.startsWith(com.yousheng.live.engine.tts.ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX) }
            ?: active.firstOrNull { it.id.startsWith(com.yousheng.live.engine.tts.ZipVoiceTtsEngine.VOICE_ID_PREFIX) }
        if (pick != null) settings.setVoice(pick.id)
    }

    fun appContext(context: Context): Context = context.applicationContext
}
