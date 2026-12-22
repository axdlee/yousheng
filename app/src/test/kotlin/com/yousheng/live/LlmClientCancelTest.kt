package com.yousheng.live

import com.yousheng.live.engine.ai.AiActivity
import com.yousheng.live.engine.ai.HttpTransport
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.LlmConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 第十九轮：通知栏「全部取消」后，正在飞的云端请求不能拖住收尾（通知、前台服务、AI 活动胶囊都要立刻消失） */
class LlmClientCancelTest {
    private val cfg = LlmConfig(baseUrl = "https://api.example.com/v1/", model = "main", apiKey = "sk-abcd1234")

    @Test fun cancelReturnsImmediatelyWhileRequestStillInFlight() = runBlocking {
        val gate = CountDownLatch(1)
        val transport = object : HttpTransport {
            override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpTransport.Response = error("不走普通 post")
            override fun postStream(url: String, headers: Map<String, String>, body: String, connectMs: Int, stallMs: Int, onLine: (String) -> Unit): HttpTransport.Response {
                gate.await(30, TimeUnit.SECONDS) // 服务端迟迟不回第一个字
                return HttpTransport.Response(200, "{}")
            }
        }
        val job = launch(Dispatchers.Default) { LlmClient(transport).chat(cfg, listOf("user" to "hi"), "generate:test") }
        while (AiActivity.ops.value.isEmpty()) Thread.sleep(20) // 等请求真的在飞
        val t0 = System.currentTimeMillis()
        job.cancelAndJoin()
        assertTrue("取消应立刻返回，不等请求回来（耗时 " + (System.currentTimeMillis() - t0) + " ms）", System.currentTimeMillis() - t0 < 1500)
        assertTrue("AI 活动胶囊应立刻消失", AiActivity.ops.value.isEmpty())
        gate.countDown()
    }
}