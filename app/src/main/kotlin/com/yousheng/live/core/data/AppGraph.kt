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
import com.yousheng.live.probe.model.ModelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
    /** 离线 ASR（按住说话用）：模型约 230 MB 常驻，由语音设置决定是否预加载/释放。 */
    /** POC-08 真机定稿：Paraformer-Small 指令识别最准、最快（40 ms/句）、最省内存；设备缺该模型时退回 SenseVoice。 */
val asr: AsrEngine by lazy { if (ModelStore.paraformerStatus(appCtx).ready) ParaformerAsrEngine(appCtx) else SenseVoiceAsrEngine(appCtx) }
    /** LLM 客户端与内容导演：无状态/轻量，首次使用时创建。 */
    val llmClient: LlmClient by lazy { LlmClient(UrlHttpTransport()) }
    val director: ContentDirector by lazy { ContentDirector(db, materials, ContentGenerator(llmClient)) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val seedMutex = Mutex()
    @Volatile private var seeded = false

    fun init(app: Application) {
        db = YouShengDatabase.build(app)
        settings = SettingsRepository(app)
        plans = PlanRepository(db)
        materials = MaterialRepository(db)
        appCtx = app
        scope.launch { ensureSeeded() }
    }

    /** 恢复备份后重建数据库单例：先关闭旧实例（调用方在 lambda 里完成文件替换），再按迁移重新打开。 */
    fun rebuildDb(replace: (close: () -> Unit) -> Unit) {
        val old = db
        replace { old.close() }
        db = YouShengDatabase.build(appCtx)
        plans = PlanRepository(db)
        materials = MaterialRepository(db)
        seeded = false
        scope.launch { ensureSeeded() }
    }

    /** 种子导入幂等：以方案数为准，升级时新增的内置方案/素材会在后续版本用迁移补。 */
    suspend fun ensureSeeded() {
        if (seeded) return
        seedMutex.withLock {
            if (seeded) return
            if (db.planDao().count() == 0) {
                db.seedDao().importSeed(SeedData.categories, SeedData.materials, SeedData.plans, emptyList(), SeedData.music,
                    db.categoryDao(), db.materialDao(), db.planDao(), db.voiceProfileDao(), db.musicAssetDao())
            }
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
            seeded = true
        }
    }

    fun appContext(context: Context): Context = context.applicationContext
}
