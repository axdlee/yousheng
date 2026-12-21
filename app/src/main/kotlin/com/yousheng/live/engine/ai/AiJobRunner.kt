package com.yousheng.live.engine.ai

import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.feature.ai.AiJobService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * 应用级 AI 作业队列（用户 2026-12-20：生成耗时长，要能当后台任务跑）。
 * 作业放在进程级作用域里，页面退出、切后台、锁屏都不中断；运行期间挂 dataSync 前台服务 + 通知
 * （ColorOS 会冻结后台应用，没有前台服务时生成会停在半路）。
 * 同一 tag 重复提交会取消上一个（例如重复点「开始生成」）。
 */
object AiJobRunner {
    data class Task(val tag: String, val label: String, val startedAt: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _tasks = MutableStateFlow<List<Task>>(emptyList())
    val tasks: StateFlow<List<Task>> = _tasks
    val active: Boolean get() = _tasks.value.isNotEmpty()
    fun has(tag: String): Boolean = _tasks.value.any { it.tag == tag }
    private data class Running(val id: String, val job: Job)
    private val jobs = java.util.concurrent.ConcurrentHashMap<String, Running>()

    fun submit(tag: String, label: String, block: suspend () -> Unit): Job {
        jobs.remove(tag)?.job?.cancel()
        _tasks.value = _tasks.value.filterNot { it.tag == tag } + Task(tag, label, System.currentTimeMillis())
        AiJobService.start(AppGraph.appCtx)
        val runId = UUID.randomUUID().toString()
        val job = scope.launch {
            var cancelledByUser = false
            try {
                block()
            } catch (e: CancellationException) {
                cancelledByUser = true
                // 被取消：作业表里还挂着的「生成中」标成已取消，避免创作室堆僵尸任务（已取消的协程里要 NonCancellable 才能再挂起）
                withContext(NonCancellable) { runCatching { AppGraph.director.cancelAllActive("已取消") } }
                throw e
            } finally {
                // 同 tag 重提时，旧作业的 finally 不能清掉新作业的任务行或停止前台服务。
                val current = jobs[tag]
                if (current?.id == runId) {
                    jobs.remove(tag, current)
                    _tasks.value = _tasks.value.filterNot { it.tag == tag }
                    val tasksNow = _tasks.value
                    if (tasksNow.isEmpty()) {
                        if (cancelledByUser) AiJobService.stop(AppGraph.appCtx) else AiJobService.finish(AppGraph.appCtx)
                    } else AiJobService.refresh(AppGraph.appCtx)
                } else {
                    AiJobService.refresh(AppGraph.appCtx)
                }
            }
        }
        jobs[tag] = Running(runId, job)
        return job
    }

    /** 通知栏「全部取消」 */
    fun cancelAll() {
        scope.launch { cancelAllAndWait() }
    }

    /** 数据清理/恢复前使用：等待正在运行的协程退出，再停止前台服务，避免旧结果写回新数据。 */
    suspend fun cancelAllAndWait() {
        val snapshot = jobs.values.toList()
        snapshot.forEach { it.job.cancel() }
        snapshot.forEach { runCatching { it.job.join() } }
        runCatching { AppGraph.director.cancelAllActive("已取消") }
        AiJobService.stop(AppGraph.appCtx)
    }
}
