package com.yousheng.live.engine

import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.engine.command.LocalCommandParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * POC-08 文本级预演：用 app/src/test/resources/poc08/command-set.json 的 129 条口令跑本地指令引擎，
 * 成功 = 解析出的单个动作与预期一致且无需确认（CONFIRM 预期必须确认；NONE 预期必须无命令）。
 * 目标 ≥97%（需求 F-20 白名单口径）。失败项打印到 stdout 便于逐条修正规则或样本。
 */
class CommandSetBenchmarkTest {
    @Test fun textCommandSet_successRateAtLeast97() {
        // 样本随仓库入库并打进测试 classpath：不依赖工作目录，也不依赖被 .gitignore 忽略的本地文件（新克隆同样可跑）
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("poc08/command-set.json")) { "测试资源缺失：app/src/test/resources/poc08/command-set.json" }
        val items = Json.parseToJsonElement(stream.readBytes().decodeToString()).jsonObject["items"]!!.jsonArray
        val p = LocalCommandParser()
        val fails = ArrayList<String>()
        var ok = 0
        val t0 = System.nanoTime()
        for (e in items) {
            val o = e.jsonObject
            val text = o["text"]!!.jsonPrimitive.content
            val want = o["expected"]!!.jsonPrimitive.content
            val out = p.parse(text, CommandSource.VOICE)
            val got = out.commands.singleOrNull()?.action?.name ?: if (out.commands.isEmpty()) "NONE" else "MULTI"
            val good = when (want) {
                "CONFIRM" -> out.needsConfirm && out.commands.isEmpty()
                "NONE" -> out.commands.isEmpty()
                "MULTI" -> out.commands.size >= 2 && !out.needsConfirm
                else -> got == want && !out.needsConfirm
            }
            if (good) ok++ else fails += o["id"]!!.jsonPrimitive.content + " [" + o["group"]!!.jsonPrimitive.content + "] " + text + " → " + got + (if (out.needsConfirm) " (confirm: " + out.message + ")" else "") + "  期望 " + want
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        val rate = ok.toDouble() / items.size
        println("POC-08 文本预演：成功 " + ok + "/" + items.size + " = " + "%.1f".format(rate * 100) + "%，总解析 " + ms + " ms，平均 " + "%.2f".format(ms.toDouble() * 1000 / items.size) + " µs/条")
        fails.forEach { println("  ✗ " + it) }
        assertTrue("指令集成功率 " + "%.1f".format(rate * 100) + "% 低于 97%，失败 " + fails.size + " 条", rate >= 0.97)
    }
}
