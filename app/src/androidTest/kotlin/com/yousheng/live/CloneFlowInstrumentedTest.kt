package com.yousheng.live

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 克隆声音抽屉全流程测试（单次 am instrument 同进程执行，不被重启打断）。 */
@RunWith(AndroidJUnit4::class)
class CloneFlowInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ui get() = inst.uiAutomation
    private val outDir: File
        get() = File(inst.targetContext.getExternalFilesDir(null), "clone-test").apply { mkdirs() }

    private fun shot(name: String) {
        Thread.sleep(500)
        val bmp = ui.takeScreenshot() ?: return
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SHOT " + File(outDir, "$name.png").absolutePath)
    }

    private fun collect(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        out.add(node)
        for (i in 0 until node.childCount) collect(node.getChild(i), out)
    }

    private fun tapOutside(text: String, exact: Boolean = true): Boolean {
        val all = mutableListOf<AccessibilityNodeInfo>()
        collect(ui.rootInActiveWindow, all)
        for (n in all) {
            val v = n.text?.toString().orEmpty()
            if (v.isEmpty()) continue
            if ((if (exact) v == text else v.contains(text))) {
                val r = Rect()
                n.getBoundsInScreen(r)
                val cx = r.centerX().toFloat()
                val cy = r.centerY().toFloat()
                ui.injectInputEvent(MotionEvent.obtain(System.currentTimeMillis(), System.currentTimeMillis(), 0, cx, cy, 0), true)
                ui.injectInputEvent(MotionEvent.obtain(System.currentTimeMillis(), System.currentTimeMillis() + 50, 1, cx, cy, 0), true)
                return true
            }
        }
        return false
    }

    private fun pickSampleWav(): Boolean {
        Thread.sleep(2000)
        for (i in 0 until 15) {
            val pkg = ui.rootInActiveWindow?.packageName?.toString().orEmpty()
            if (pkg.contains("com.yousheng.live")) return true
            val ns = mutableListOf<AccessibilityNodeInfo>()
            collect(ui.rootInActiveWindow, ns)
            val item = ns.firstOrNull { it.text?.toString() == "mom_ref.wav" }
            if (item != null) {
                var p: AccessibilityNodeInfo? = item
                while (p != null && !p.isClickable) p = p.parent
                val clicked = (p ?: item).performAction(AccessibilityNodeInfo.ACTION_CLICK, null)
                println("PICK ACTION_CLICK=$clicked")
                Thread.sleep(1800)
                val ns2 = mutableListOf<AccessibilityNodeInfo>()
                collect(ui.rootInActiveWindow, ns2)
                for (b in ns2.filter { it.text?.toString() == "Select" || it.text?.toString() == "选择" }) {
                    b.performAction(AccessibilityNodeInfo.ACTION_CLICK, null)
                    Thread.sleep(1000)
                }
            } else {
                tapOutside("Downloads", exact = true)
                Thread.sleep(1500)
            }
        }
        return ui.rootInActiveWindow?.packageName?.toString()?.contains("com.yousheng.live") == true
    }

    private fun setRef(text: String) {
        val c = rule.onAllNodes(hasSetTextAction(), useUnmergedTree = true)
        val nodes = c.fetchSemanticsNodes()
        println("EDITS count=" + nodes.size)
        c.onLast().performTextClearance()
        if (text.isNotEmpty()) c.onLast().performTextInput(text)
        rule.waitForIdle()
        // 收起输入法避免遮挡按钮
        ui.executeShellCommand("input keyevent 111")
        Thread.sleep(300)
    }

    private fun visibleText(sub: String, timeoutMs: Long = 8000): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val found = rule.onAllNodesWithText(sub, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            if (found) return true
            Thread.sleep(300)
        }
        return false
    }

    private fun assertTrueMsg(cond: Boolean, msg: String) {
        if (!cond) {
            try { shot("FAIL_" + System.currentTimeMillis()) } catch (_: Throwable) {}
            throw AssertionError(msg)
        }
    }

    private fun openCloneSheet() {
        rule.waitForIdle()
        Thread.sleep(2500)
        rule.onAllNodesWithText("更多", useUnmergedTree = true).onLast().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("音色管理", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        Thread.sleep(800)
        rule.onAllNodesWithText("克隆", useUnmergedTree = true).onFirst().performClick()
        rule.waitForIdle()
        assertTrueMsg(visibleText("克隆我的声音", 5000), "克隆抽屉未打开")
    }

    @Test
    fun grantedFlow() {
        val pkg = inst.targetContext.packageName
        openCloneSheet()
        assertTrueMsg(visibleText("借云端好声音"), "借云端好声音页签缺失")
        shot("01_initial")

        // 换一句示例
        rule.onNodeWithText("换一句示例", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrueMsg(visibleText("清晨的阳光", 4000), "换一句示例未生效")

        // 英文参考文本：不弹权限框，直接内联提示 + 填回示例句
        setRef("Hello world this is English")
        rule.onNodeWithText("开始录音", useUnmergedTree = true).performScrollTo().performClick()
        rule.waitForIdle()
        assertTrueMsg(visibleText("参考文本里有英文字母", 5000), "英文参考未给出中文提醒")
        assertTrueMsg(ui.rootInActiveWindow?.packageName?.toString()?.contains("yousheng") == true, "英文参考竟弹出了权限/外部窗口")
        shot("02_english_notice")
        assertTrueMsg(visibleText("填回示例句", 3000), "未出现「填回示例句」按钮")
        rule.onAllNodesWithText("填回示例句", useUnmergedTree = true).onFirst().performClick()
        rule.waitForIdle()
        assertTrueMsg(visibleText("晚风") || visibleText("清晨"), "填回示例句后没有填入示例文本")

        // 保存位置胶囊切换：切到云端再切回本机，不残留红卡
        rule.onNodeWithText("云端 CosyVoice2", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("存本机", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrueMsg(visibleText("开始录音"), "切回存本机后表单异常")

        // 正常录音 → 计时卡片 → 取消
        setRef("晚风吹过窗台，桌上的茶正温着。坐下来歇一歇，听我慢慢读一段好文字。")
        rule.onNodeWithText("开始录音", useUnmergedTree = true).performScrollTo().performClick()
        Thread.sleep(3000)
        val recordingShown = visibleText("正在录音", 6000) && visibleText("停止并克隆", 3000)
        println("RECORDING CARD SHOWN = $recordingShown")
        shot("03_recording")
        assertTrueMsg(recordingShown, "录音态卡片未出现")
        rule.onAllNodesWithText("取消", useUnmergedTree = true).onLast().performClick()
        rule.waitForIdle()
        assertTrueMsg(visibleText("开始录音", 6000), "取消录音后未回到主表单")
        shot("04_after_cancel")

        // 再次录音 → 停止并克隆（短录音/静音也应优雅落回明确提示或完成卡，不卡死）
        rule.onNodeWithText("开始录音", useUnmergedTree = true).performScrollTo().performClick()
        Thread.sleep(2500)
        rule.onNodeWithText("停止并克隆", useUnmergedTree = true).performClick()
        var stopOutcome = "timeout"
        for (i in 0 until 45) {
            when {
                visibleText("已经会你的声音了", 500) -> { stopOutcome = "done_card"; break }
                visibleText("录音太短", 400) -> { stopOutcome = "too_short"; break }
                visibleText("录音几乎无声", 400) -> { stopOutcome = "silent"; break }
                visibleText("导入失败", 400) -> { stopOutcome = "import_failed"; break }
            }
        }
        println("STOP RECORD OUTCOME = $stopOutcome")
        shot("05_stop_record_result")
        assertTrueMsg(stopOutcome != "timeout", "停止录音后 60 秒仍无明确结果（卡在进度态）")
        if (stopOutcome == "done_card") {
            rule.onNodeWithText("再克隆一个", useUnmergedTree = true).performClick()
            rule.waitForIdle()
            assertTrueMsg(visibleText("克隆我的声音", 5000), "再克隆一个未回到主表单")
        }

        // 选音频文件 → 文件卡 → 导入 → 完成结果卡 → 试听 → 再克隆一个
        rule.onNodeWithText("选音频文件", useUnmergedTree = true).performScrollTo().performClick()
        val picked = pickSampleWav()
        println("FILE PICKED RETURNED = $picked")
        Thread.sleep(1500)
        assertTrueMsg(visibleText("用这个文件导入本机", 6000), "选文件后未出现文件卡主按钮: pkg=" + ui.rootInActiveWindow?.packageName)
        shot("06_file_card")

        val edits = rule.onAllNodes(hasSetTextAction(), useUnmergedTree = true)
        if (edits.fetchSemanticsNodes().size >= 2) {
            edits.onFirst().performTextClearance()
            edits.onFirst().performTextInput("妈妈")
        }
        setRef("晚风吹过窗台，桌上的茶正温着。坐下来歇一歇，听我慢慢读一段好文字。")
        rule.onNodeWithText("用这个文件导入本机", useUnmergedTree = true).performScrollTo().performClick()
        val doneOk = visibleText("已经会你的声音了", 90_000)
        println("CLONE DONE CARD SHOWN = $doneOk")
        shot("07_clone_done")
        assertTrueMsg(doneOk, "本地文件克隆未出现完成结果卡")

        val previewDir = File(inst.targetContext.cacheDir, "preview")
        val tPreview = System.currentTimeMillis() - 2000
        rule.onNodeWithText("试听效果", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrueMsg(visibleText("已请求用", 5000), "试听点击后无试听提示")
        var previewWav: File? = null
        for (i in 0 until 180) {
            previewWav = previewDir.listFiles { f -> f.name.endsWith(".wav") && f.lastModified() >= tPreview && f.length() > 50_000 }?.maxByOrNull { it.lastModified() }
            if (previewWav != null) break
            Thread.sleep(500)
        }
        println("PREVIEW WAV = " + (previewWav?.absolutePath ?: "NONE") + " size=" + (previewWav?.length() ?: 0))
        assertTrueMsg(previewWav != null, "点击试听后 90 秒内没有合成出预览 wav（试听未真正发声）")
        Thread.sleep(1000)
        shot("08_after_preview_click")
        rule.onNodeWithText("再克隆一个", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrueMsg(visibleText("克隆我的声音", 5000), "再克隆一个未回到主表单")
        println("CLONE GRANTED FLOW PASSED")
    }

    @Test
    fun deniedFlow() {
        openCloneSheet()
        setRef("晚风吹过窗台，桌上的茶正温着。坐下来歇一歇，听我慢慢读一段好文字。")
        rule.onNodeWithText("开始录音", useUnmergedTree = true).performScrollTo().performClick()
        Thread.sleep(2500)
        shot("10_perm_dialog")
        val denied = tapOutside("Don’t allow") || tapOutside("Don't allow") || tapOutside("DENY") || tapOutside("拒绝") || tapOutside("不允许")
        println("TAPPED DENY = $denied")
        Thread.sleep(2000)
        // 首次拒绝 → 内联权限提示；若系统弹固定拒绝确认框，先关掉
        val inlineOk = visibleText("没有麦克风权限", 4000)
        if (!inlineOk && visibleText("去设置", 1500)) {
            rule.onAllNodesWithText("取消", useUnmergedTree = true).onLast().performClick()
            rule.waitForIdle()
        }
        shot("11_after_deny")
        assertTrueMsg(visibleText("没有麦克风权限", 3000) || visibleText("开始录音"), "权限被拒后抽屉状态异常")
        assertTrueMsg(visibleText("没有麦克风权限", 1000), "权限被拒后没有内联说明提示")
        println("CLONE DENIED FLOW PASSED")
    }
}
