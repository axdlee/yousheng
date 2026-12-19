package com.yousheng.live.feature.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.SessionState
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.feature.playback.PlaybackSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * F-19 悬浮窗（TYPE_APPLICATION_OVERLAY，经典 View）：
 * 收起态 56dp 浮球可拖动吸边，单击展开，长按按住说话；展开态给暂停/继续、下一条、我要说话、焕新、快捷风格、只听音乐、音乐开关、按住说话。
 * 不授权浮窗时直接打开系统授权页；主界面与通知栏仍可完整使用。
 */
object FloatingWindow {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _shown = MutableStateFlow(false)
    val shown: MutableStateFlow<Boolean> = _shown
    private var wm: WindowManager? = null
    private var ball: TextView? = null
    private var panel: LinearLayout? = null
    private var statusText: TextView? = null
    private var msgText: TextView? = null
    private var pttButton: TextView? = null
    private var playButton: TextView? = null
    private var ballParams: WindowManager.LayoutParams? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var job: Job? = null
    private var expanded = false
    private var planIndex = 0
    private var planIds: List<Pair<String, String>> = emptyList()
    private var snap: PlaybackSnapshot = PlaybackSnapshot()
    private val density get() = (ball?.context ?: panel?.context)?.resources?.displayMetrics?.density ?: 3f

    fun canDraw(context: Context) = Settings.canDrawOverlays(context)

    fun toggle(context: Context) { if (_shown.value) hide(context) else show(context) }

    fun show(context: Context) {
        val app = context.applicationContext
        if (!canDraw(app)) {
            app.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + app.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (_shown.value) return
        wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        addBall(app)
        _shown.value = true
        scope.launch {
            planIds = AppGraph.plans.observePlans().first().map { it.id to it.name }
        }
        job = scope.launch {
            combine(PlaybackLink.state, PttController.phase, PttController.message) { s, _, _ -> s }
                .collect { snap = it; render() }
        }
        job = scope.launch { PttController.phase.collect { render() } }
        job = scope.launch { PttController.message.collect { render() } }
        job = scope.launch { PlaybackLink.results.collect { r -> msgText?.let { it.text = r.message }; Log.i(TAG, "命令结果 " + r.status + " " + r.message) } }
        Log.i(TAG, "浮窗已显示")
    }

    fun hide(context: Context) {
        ball?.let { runCatching { wm?.removeView(it) } }
        panel?.let { runCatching { wm?.removeView(it) } }
        ball = null; panel = null; statusText = null; msgText = null; pttButton = null; playButton = null
        expanded = false
        job?.cancel(); job = null
        _shown.value = false
        Log.i(TAG, "浮窗已隐藏")
    }

    private fun overlayParams(x: Int, y: Int, w: Int, h: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START; this.x = x; this.y = y }

    private fun dp(v: Int) = (v * density).toInt()

    private fun circle(color: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

    private fun rounded(color: Int, stroke: Int) = GradientDrawable().apply { cornerRadius = dp(16f.toInt()).toFloat(); setColor(color); setStroke(dp(1), stroke) }

    private fun addBall(context: Context) {
        val size = dp(56)
        val b = TextView(context).apply {
            gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            background = circle(0xFF42664F.toInt()); elevation = dp(4).toFloat(); text = "▶"
        }
        val metrics = context.resources.displayMetrics
        val params = overlayParams(metrics.widthPixels - size - dp(8), metrics.heightPixels / 3, size, size)
        ballParams = params
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false; var ptt = false
        val slop = dp(8)
        val longPress = Runnable {
            if (!moved) {
                // 不阻塞等录音就绪：先按「已按下」处理，颜色/文字由 render() 跟随 PttController.phase；启动失败时 release() 为空操作
                PttController.press(context); ptt = true; render()
            }
        }
        b.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; startX = params.x; startY = params.y; moved = false; ptt = false
                    v.postDelayed(longPress, 600)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (ptt) { if (ev.rawY < downY - dp(120)) { PttController.requestCancel(context); ptt = false } }
                    else {
                        val dx = ev.rawX - downX; val dy = ev.rawY - downY
                        if (!moved && (Math.abs(dx) > slop || Math.abs(dy) > slop)) { moved = true; v.removeCallbacks(longPress) }
                        if (moved) { params.x = (startX + dx).toInt(); params.y = (startY + dy).toInt(); wm?.updateViewLayout(v, params) }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPress)
                    if (ptt) { PttController.release(context); ptt = false; render() }
                    else if (moved) {
                        val metrics2 = context.resources.displayMetrics
                        if (params.y > metrics2.heightPixels - dp(120) && ev.rawY > metrics2.heightPixels - dp(120)) { hide(context); return@setOnTouchListener true }
                        // 吸边
                        val mid = params.x + size / 2
                        params.x = if (mid < metrics2.widthPixels / 2) dp(4) else metrics2.widthPixels - size - dp(4)
                        params.y = params.y.coerceIn(dp(4), metrics2.heightPixels - size - dp(64))
                        wm?.updateViewLayout(v, params)
                    } else toggleExpand()
                }
            }
            true
        }
        ball = b
        wm?.addView(b, params)
    }

    private fun toggleExpand() { if (expanded) collapse() else ballParams?.let { expand(ball!!.context, it.x, it.y) } }

    private fun expand(context: Context, x: Int, y: Int) {
        if (panel != null) return
        val metrics = context.resources.displayMetrics
        val width = minOf(metrics.widthPixels - dp(24), dp(340))
        val p = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFFF7F5EF.toInt(), 0xFF42664F.toInt())
            setPadding(dp(12), dp(10), dp(12), dp(12)); elevation = dp(6).toFloat()
        }
        fun label(text: String, size: Float = 14f, color: Int = 0xFF30473A.toInt()) = TextView(context).apply {
            this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color); maxLines = 2
            setPadding(0, dp(2), 0, dp(6))
        }
        fun btn(text: String, onClick: () -> Unit) = Button(context).apply {
            this.text = text; textSize = 13f; isAllCaps = false; minWidth = 0; minimumWidth = 0; minHeight = dp(44); minimumHeight = dp(44)
            setPadding(dp(6), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
            setOnClickListener { onClick() }
        }
        statusText = label("", 15f)
        p.addView(statusText)
        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        playButton = btn(if (snap.phase == SessionState.PLAYING) "⏸ 暂停" else "▶ 继续") {
            PlaybackLink.dispatchBlocking(if (snap.phase == SessionState.PLAYING) CommandAction.PAUSE else CommandAction.RESUME)
        }
        row1.addView(playButton)
        row1.addView(btn("⏭ 下一条") { PlaybackLink.dispatchBlocking(CommandAction.SKIP_ITEM) })
        row1.addView(btn("🎙 我要说") { PlaybackLink.dispatchBlocking(CommandAction.HUMAN_TAKEOVER) })
        row1.addView(btn("✨ 焕新") { PlaybackLink.dispatchBlocking(CommandAction.REFRESH, mapOf("mode" to "light")) })
        p.addView(row1)
        val row2 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(btn("🎭 风格") {
            if (planIds.isEmpty()) return@btn
            planIndex = (planIndex + 1) % planIds.size
            PlaybackLink.dispatchBlocking(CommandAction.SET_PRESET, mapOf("id" to planIds[planIndex].first))
            msgText?.text = "切换方案：" + planIds[planIndex].second
        })
        row2.addView(btn("🎵 只听音乐") { PlaybackLink.dispatchBlocking(CommandAction.MUSIC_ONLY, mapOf("minutes" to "5")) })
        row2.addView(btn("🔊 音乐") {
            val mute = snap.musicVolume > 0f
            PlaybackLink.dispatchBlocking(CommandAction.SET_VOLUME, if (mute) mapOf("channel" to "music", "value" to "0") else mapOf("channel" to "music", "value" to "20"))
            msgText?.text = if (mute) "音乐已静音" else "音乐已恢复"
        })
        row2.addView(btn("✕") { collapse() })
        p.addView(row2)
        pttButton = TextView(context).apply {
            text = "按住说话（上滑取消）"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = rounded(0xFF42664F.toInt(), 0xFF42664F.toInt())
            setPadding(0, dp(16), 0, dp(16))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        var pttDownY = 0f
        pttButton!!.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pttDownY = ev.rawY; v.alpha = 0.8f; PttController.press(context); true }
                MotionEvent.ACTION_MOVE -> { if (ev.rawY < pttDownY - dp(120)) PttController.requestCancel(context); true }
                MotionEvent.ACTION_UP -> { v.alpha = 1f; PttController.release(context); true }
                MotionEvent.ACTION_CANCEL -> { v.alpha = 1f; PttController.requestCancel(context); true }
                else -> false
            }
        }
        p.addView(pttButton)
        msgText = label("", 13f, 0xFF42664F.toInt()).apply { minHeight = dp(20) }
        p.addView(msgText)
        val params = overlayParams(x.coerceIn(dp(4), metrics.widthPixels - width - dp(4)), y.coerceIn(dp(4), metrics.heightPixels / 2), width, ViewGroup.LayoutParams.WRAP_CONTENT)
        panelParams = params
        panel = p
        wm?.addView(p, params)
        ball?.visibility = View.INVISIBLE
        expanded = true
        render()
    }

    private fun collapse() {
        panel?.let { runCatching { wm?.removeView(it) } }
        panel = null; statusText = null; msgText = null; pttButton = null; playButton = null
        ball?.visibility = View.VISIBLE
        expanded = false
    }

    private fun render() {
        val s = snap
        val phase = PttController.phase.value
        ball?.let { b ->
            val playing = s.phase == SessionState.PLAYING
            b.background = circle(if (phase != PttPhase.IDLE) 0xFFB3261E.toInt() else if (playing) 0xFF42664F.toInt() else 0xFF8A8F86.toInt())
            b.text = when { phase == PttPhase.RECORDING -> "●"; phase == PttPhase.RECOGNIZING -> "…"; playing -> "▶"; else -> "⏸" }
        }
        val title = when {
            s.phase == SessionState.IDLE -> "未开始"
            s.phase == SessionState.TAKEOVER -> "真人接管中 · " + s.title
            s.title.isNotEmpty() -> s.title
            else -> s.planName.ifEmpty { "未开始" }
        }
        statusText?.text = title + (if (s.subtitle.isNotBlank()) "\n" + s.subtitle else "") + (if (s.status.isNotBlank()) "\n" + s.status else "")
        playButton?.text = if (s.phase == SessionState.PLAYING) "⏸ 暂停" else "▶ 继续"
        pttButton?.let { b ->
            val enabled = phase == PttPhase.IDLE
            b.alpha = if (enabled) 1f else 0.6f
            b.text = when (phase) { PttPhase.RECORDING -> "● 录音中，上滑取消"; PttPhase.RECOGNIZING -> "识别中…"; else -> "按住说话（上滑取消）" }
        }
        if (phase != PttPhase.RECORDING) msgText?.text = PttController.message.value
    }

    private const val TAG = "YS/Float"
}
