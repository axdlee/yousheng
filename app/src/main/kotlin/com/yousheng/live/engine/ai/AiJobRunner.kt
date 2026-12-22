package com.yousheng.live.engine.ai

import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.feature.ai.AiJobService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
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
                // 作业行由 ContentDirector 自己在 catch(CancellationException) 里标「已取消」；这里不再 cancelAllActive——
                // 同 tag 重提时新作业已排进 mutex 等待，旧作业的收尾会把它一并标成取消（第七轮审计 P2-7）
                throw e
            } finally {
                // 同 tag 重提时，旧作业的 finally 不能清掉新作业的任务行或停止前台服务。
                val current = jobs[tag]
                if (current?.id == runId) {
                    jobs.remove(tag, current)
                    _tasks.value = _tasks.value.filterNot { it.tag == tag }
                    val tasksNow = _tasks.value
                    // 用户取消有两种收尾：块抛 CancellationException，或 job 已被 cancel 但在飞的请求跑完后导演按「已取消」正常返回。
                    // 两种都不能弹「AI 任务完成」（第十九轮实测：取消 3 秒后请求返回，通知栏反而多了「完成」）
                    val wasCancelled = cancelledByUser || !isActive
                    if (tasksNow.isEmpty()) {
                        if (wasCancelled) AiJobService.stop(AppGraph.appCtx) else AiJobService.finish(AppGraph.appCtx)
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

    /**
     * 等正在运行的协程退出前，先把作业行标成已取消、撤掉通知、停掉前台服务：在飞的 HTTP 要跑到返回才退出（可能几十秒），
     * 通知不能陪它等（第十九轮实测「全部取消」后通知一直挂着）。数据清理/恢复前也用它，旧结果不会写回新数据。
     */
    suspend fun cancelAllAndWait() {
        val snapshot = jobs.values.toList()
        snapshot.forEach { it.job.cancel() }
        runCatching { AppGraph.director.cancelAllActive("已取消") }
        AiJobService.stop(AppGraph.appCtx)
        snapshot.forEach { runCatching { it.job.join() } }
    }
}
