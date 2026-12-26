package com.yousheng.live.feature.overlay

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.yousheng.live.R
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.engine.command.Command
import com.yousheng.live.core.model.SessionState
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.feature.playback.PlaybackSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * F-19 悬浮窗（TYPE_APPLICATION_OVERLAY，经典 View），视觉按 design/float.html「深夜书斋」：
 * 收起态是 56dp 的「灯」浮球（播放中金色发亮、待命乌木描金、录音中朱红），可拖动吸边，单击展开，长按按住说话；
 * 展开态：宋体标题 + 直播状态胶囊、灯形播放大钮、下一条 / 我要说、风格 / 纯音乐 / 音乐 / 焕新、按住说话、最近一条命令结果。
 * 不授权浮窗时直接打开系统授权页；主界面与通知栏仍可完整使用。
 */
object FloatingWindow {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _shown = MutableStateFlow(false)
    val shown: MutableStateFlow<Boolean> = _shown
    private var wm: WindowManager? = null
    private var ball: View? = null
    private var ballCore: ImageView? = null
    private var panel: LinearLayout? = null
    private var titleText: TextView? = null
    private var subText: TextView? = null
    private var livePill: TextView? = null
    private var msgText: TextView? = null
    private var pttLabel: LinearLayout? = null
    private var pttIcon: ImageView? = null
    private var pttText: TextView? = null
    private var pttBox: FrameLayout? = null
    private var wave: WaveView? = null
    /** 最近 2.8 s 的录音电平（28 根 × 100 ms），面板重建也不丢。 */
    private val waveHist = FloatArray(WAVE_BARS)
    /** 设置页「按住说话」开关：关闭时说话条隐藏、浮球长按不录音（之前这个开关存了但没生效）。 */
    @Volatile private var pttOn = true
    private var transport: ImageView? = null
    private var ballParams: WindowManager.LayoutParams? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private val jobs = mutableListOf<Job>()
    private var expanded = false
    private var planIndex = 0
/** 占麦态下短按 = 去 App 打字，按住超过 600 ms 才真的重试录音 */
private var pttRetry: Runnable? = null
private var pttPressed = false
    private var planIds: List<Pair<String, String>> = emptyList()
    private var snap: PlaybackSnapshot = PlaybackSnapshot()
    private var lastResult = ""
    private val density get() = (ball?.context ?: panel?.context)?.resources?.displayMetrics?.density ?: 3f

    // 「深夜书斋」色板（与 ui/theme 一致；浮窗用经典 View，不经 Compose 主题）
    private const val INK = 0xFF17140E.toInt()
    private const val GOLD = 0xFFC9A86A.toInt()
    private const val GOLD_LIGHT = 0xFFE8B86B.toInt()
    private const val NIGHT = 0xFF0E0E10.toInt()
    private const val SURFACE = 0xFF19191C.toInt()
    private const val SURFACE_2 = 0xFF242428.toInt()
    private const val TEXT = 0xFFF2EFE9.toInt()
    private const val MUTED = 0xFFA19C93.toInt()
    private const val LINE = 0x2EFFFFFF
    private const val GOLD_SOFT = 0x24C9A86A
    private const val DANGER = 0xFFD9635B.toInt()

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
        jobs += scope.launch {
            PlaybackLink.state.collect { snap = it; render() }
        }
        jobs += scope.launch { PttController.phase.collect { render() } }
        jobs += scope.launch { PttController.message.collect { render() } }
        jobs += scope.launch { PttController.silenced.collect { render() } }
        jobs += scope.launch { AppGraph.settings.pttSettings.collect { pttOn = it.enabled; render() } }
        jobs += scope.launch { PttController.level.collect { l -> if (PttController.phase.value == PttPhase.RECORDING) { System.arraycopy(waveHist, 1, waveHist, 0, waveHist.size - 1); waveHist[waveHist.size - 1] = l; wave?.invalidate() } } }
        jobs += scope.launch { PlaybackLink.results.collect { r -> lastResult = r.message; msgText?.text = r.message; Log.i(TAG, "命令结果 " + r.status + " " + r.message) } }
        Log.i(TAG, "浮窗已显示")
    }

    fun hide(context: Context) {
        ball?.let { runCatching { wm?.removeView(it) } }
        panel?.let { runCatching { wm?.removeView(it) } }
        ball = null; ballCore = null; panel = null; titleText = null; subText = null; livePill = null; msgText = null; pttLabel = null; pttIcon = null; pttText = null; pttBox = null; wave = null; transport = null
        expanded = false
        jobs.forEach { it.cancel() }; jobs.clear()
        _shown.value = false
        Log.i(TAG, "浮窗已隐藏")
    }

    private fun overlayParams(x: Int, y: Int, w: Int, h: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START; this.x = x; this.y = y }

    private fun dp(v: Int) = (v * density).toInt()

    private fun circle(color: Int, stroke: Int = 0, strokeW: Int = 1) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(color); if (stroke != 0) setStroke(dp(strokeW), stroke)
    }

    private fun goldCore() = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; colors = intArrayOf(GOLD_LIGHT, GOLD); orientation = GradientDrawable.Orientation.TOP_BOTTOM
    }

    private fun rounded(color: Int, radiusDp: Int, stroke: Int = 0) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat(); setColor(color); if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun icon(context: Context, res: Int, sizeDp: Int, tint: Int) = ImageView(context).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /** 浮球：外圈 6dp 光晕 + 56dp 灯芯，图标 26dp */
    private fun addBall(context: Context) {
        val core = dp(56)
        val size = core + dp(12)
        val inner = ImageView(context).apply {
            setImageResource(R.drawable.ys_ic_lamp); imageTintList = ColorStateList.valueOf(INK)
            background = goldCore(); elevation = dp(3).toFloat(); setPadding(dp(15), dp(15), dp(15), dp(15))
            layoutParams = LinearLayout.LayoutParams(core, core).apply { gravity = Gravity.CENTER }
        }
        val b = LinearLayout(context).apply {
            background = circle(GOLD_SOFT)
            layoutParams = ViewGroup.LayoutParams(size, size)
            addView(inner)
        }
        // 无障碍：浮球要有可读的名字与 clickable 语义（TalkBack/自动化都能点到）
        b.contentDescription = "有声小筑浮窗：点一下展开面板，拖到屏幕底部隐藏"
        b.isClickable = true; b.isFocusable = true
        ballCore = inner
        val metrics = context.resources.displayMetrics
        val params = overlayParams(metrics.widthPixels - size - dp(2), metrics.heightPixels / 3, size, size)
        ballParams = params
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false; var ptt = false
        val slop = dp(8)
        val longPress = Runnable {
            if (!moved && pttOn) {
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
                    } else { v.performClick(); toggleExpand() }
                }
            }
            true
        }
        ball = b
        wm?.addView(b, params)
    }

    private fun toggleExpand() { if (expanded) collapse() else ballParams?.let { expand(ball!!.context, it.x, it.y) } }

    /** 回到 App（首页指令框就在首屏）：浮窗做不了的事（打字、选音色、看方案）都从这里走 */
/** 直接打开「语音控制」页（麦克风权限申请入口），打不开就退到普通启动 */
private fun openVoiceSettings(context: Context) {
    runCatching {
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.putExtra("openRoute", "voice-settings")
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
    }.onFailure { openApp(context) }
}

private fun openApp(context: Context) {
    runCatching { context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) } }
}

private fun text(context: Context, sizeSp: Float, color: Int, serif: Boolean = false, maxLines: Int = 2) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp); setTextColor(color); this.maxLines = maxLines
        ellipsize = android.text.TextUtils.TruncateAt.END   // 超长标题截成两行时带省略号，不是硬切（第二十轮）
        if (serif) typeface = ResourcesCompat.getFont(context, R.font.ys_serif) ?: Typeface.SERIF
    }

    /** 胶囊按钮：图标（金线稿）+ 文字整体居中，44dp / 小号 40dp。TextView 的 compound drawable 会贴左边缘而文字单独居中，图标和文字会分家，所以用 LinearLayout。 */
    private fun pillBtn(context: Context, label: String, iconRes: Int, small: Boolean = false, onClick: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        background = rounded(SURFACE_2, if (small) 20 else 22, LINE)
        minimumHeight = dp(if (small) 40 else 44)
        setPadding(dp(if (small) 7 else 14), 0, dp(if (small) 7 else 14), 0)
        isClickable = true; isFocusable = true
        val s = dp(if (small) 13 else 18)
        addView(ImageView(context).apply {
            setImageResource(iconRes); imageTintList = ColorStateList.valueOf(GOLD)
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = dp(if (small) 4 else 7) }
        })
        addView(TextView(context).apply {
            text = label; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, if (small) 11.5f else 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(if (small) 5 else 6) }
        setOnClickListener { onClick() }
    }

    private fun expand(context: Context, x: Int, y: Int) {
        if (panel != null) return
        val metrics = context.resources.displayMetrics
        val width = minOf(metrics.widthPixels - dp(24), dp(340))
        val p = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(SURFACE, 20, LINE)
            setPadding(dp(16), dp(14), dp(16), dp(16)); elevation = dp(10).toFloat()
        }
        // 头部：宋体标题 + 说明 / 直播状态胶囊 / 收起
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
        val headCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleText = text(context, 16f, TEXT, serif = true).apply { setPadding(0, 0, 0, dp(4)); setOnClickListener { openApp(it.context) } }
        subText = text(context, 12f, MUTED)
        headCol.addView(titleText); headCol.addView(subText)
        head.addView(headCol)
        livePill = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(GOLD); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(9), dp(3), dp(9), dp(3)); background = rounded(GOLD_SOFT, 12)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8); topMargin = dp(1) }
        }
        head.addView(livePill)
        val close = icon(context, R.drawable.ys_ic_close, 32, MUTED).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginStart = dp(4); topMargin = dp(-2); marginEnd = dp(-8) }
            setOnClickListener { collapse() }
        }
        head.addView(close)
        p.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })

        // 主行：灯形播放大钮 + 下一条 / 我要说
        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        transport = ImageView(context).apply {
            background = goldCore(); elevation = dp(2).toFloat(); setPadding(dp(16), dp(16), dp(16), dp(16))
            imageTintList = ColorStateList.valueOf(INK)
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(10) }
            // 与首页播放钮同一套口径：待命/已停止 = 开播（走 ACTION_START，进前台并等崩溃恢复）；播放中 = 暂停；其余 = 继续
            setOnClickListener {
                when (snap.phase) {
                    SessionState.IDLE, SessionState.STOPPED -> PlaybackLink.start(context)
                    SessionState.PLAYING, SessionState.MUSIC_ONLY, SessionState.SILENCE -> PlaybackLink.dispatchBlocking(CommandAction.PAUSE)
                    else -> PlaybackLink.dispatchBlocking(CommandAction.RESUME)
                }
            }
        }
        row1.addView(transport)
        row1.addView(pillBtn(context, "下一条", R.drawable.ys_ic_next) { PlaybackLink.dispatchBlocking(CommandAction.SKIP_ITEM) })
        row1.addView(pillBtn(context, "我要说", R.drawable.ys_ic_mic) { PlaybackLink.dispatchBlocking(CommandAction.HUMAN_TAKEOVER) })
        p.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        // 次行：风格 / 纯音乐 / 音乐 / 焕新
        val row2 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(pillBtn(context, "风格", R.drawable.ys_ic_palette, small = true) {
            if (planIds.isEmpty()) { msgText?.text = "还没有第二个方案，去「方案」页新建"; return@pillBtn }
            // 轮到下一个方案；只有服务确认切成功才前进游标，失败时回执由 results 统一显示，不先报成功
            val next = (planIndex + 1) % planIds.size
            scope.launch {
                val res = PlaybackLink.send(context, Command(CommandAction.SET_PRESET, com.yousheng.live.core.model.CommandSource.UI, args = mapOf("id" to planIds[next].first)))
                if (res.status == com.yousheng.live.core.model.CommandStatus.APPLIED) planIndex = next
            }
        })
        row2.addView(pillBtn(context, "纯音乐", R.drawable.ys_ic_music_note, small = true) { PlaybackLink.dispatchBlocking(CommandAction.MUSIC_ONLY, mapOf("minutes" to "5")) })
        row2.addView(pillBtn(context, "底乐", R.drawable.ys_ic_volume, small = true) {
            val mute = snap.musicVolume > 0f
            PlaybackLink.dispatchBlocking(CommandAction.SET_VOLUME, if (mute) mapOf("channel" to "music", "value" to "0") else mapOf("channel" to "music", "value" to "20"))
            msgText?.text = if (mute) "音乐已静音" else "音乐已恢复"
        })
        row2.addView(pillBtn(context, "焕新", R.drawable.ys_ic_sparkle, small = true) { PlaybackLink.dispatchBlocking(CommandAction.REFRESH, mapOf("mode" to "light")) }.also { it.layoutParams = (it.layoutParams as LinearLayout.LayoutParams).apply { marginEnd = 0 } })
        p.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })

        // 按住说话
        pttBox = FrameLayout(context).apply { background = rounded(GOLD_SOFT, 24, GOLD); minimumHeight = dp(48) }
        wave = WaveView(context, waveHist).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(22)).apply { gravity = Gravity.CENTER; marginStart = dp(56); marginEnd = dp(16) }
        }
        pttBox!!.addView(wave)
        // 标签组（麦克风 + 文字）整体居中；录音时让位给波形
        pttLabel = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        pttIcon = ImageView(context).apply {
            setImageResource(R.drawable.ys_ic_mic); imageTintList = ColorStateList.valueOf(GOLD)
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) }
        }
        pttText = TextView(context).apply {
            text = "按住说话 · 上滑取消"; setTextColor(GOLD); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); maxLines = 1
        }
        pttLabel!!.addView(pttIcon); pttLabel!!.addView(pttText)
        pttLabel!!.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        pttBox!!.addView(pttLabel)
        pttBox!!.minimumHeight = dp(48)
        var pttDownY = 0f
        pttBox!!.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pttDownY = ev.rawY; v.alpha = 0.7f; pttPressed = false
                    if (PttController.silenced.value) pttRetry = Runnable { pttPressed = true; PttController.press(context) }.also { v.postDelayed(it, 600) }
                    else { pttPressed = true; PttController.press(context) }
                    true
                }
                MotionEvent.ACTION_MOVE -> { if (ev.rawY < pttDownY - dp(120)) PttController.requestCancel(context); true }
                MotionEvent.ACTION_UP -> {
                    v.alpha = 1f; v.performClick()
                    pttRetry?.let { v.removeCallbacks(it) }; pttRetry = null
                    if (pttPressed) PttController.release(context) else openApp(context)
                    true
                }
                MotionEvent.ACTION_CANCEL -> { v.alpha = 1f; pttRetry?.let { v.removeCallbacks(it) }; pttRetry = null; if (pttPressed) PttController.requestCancel(context); true }
                else -> false
            }
        }
        p.addView(pttBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        // 最近一条命令结果
        msgText = text(context, 12f, GOLD, maxLines = 3).apply {
            minHeight = dp(18)
            // 「需要麦克风权限」这句点一下直达语音控制页（申请入口在那里），不必自己找（第十九轮）
            setOnClickListener { if (text?.toString()?.startsWith("需要麦克风权限") == true) openVoiceSettings(it.context) }
        }
        p.addView(msgText)

        val params = overlayParams(x.coerceIn(dp(12), metrics.widthPixels - width - dp(12)), y.coerceIn(dp(4), metrics.heightPixels / 2), width, ViewGroup.LayoutParams.WRAP_CONTENT)
        panelParams = params
        panel = p
        wm?.addView(p, params)
        ball?.visibility = View.INVISIBLE
        expanded = true
        render()
    }

    private fun collapse() {
        panel?.let { runCatching { wm?.removeView(it) } }
        panel = null; titleText = null; subText = null; livePill = null; msgText = null; pttLabel = null; pttIcon = null; pttText = null; pttBox = null; wave = null; transport = null
        ball?.visibility = View.VISIBLE
        expanded = false
    }

    private fun render() {
        val s = snap
        val phase = PttController.phase.value
        val playing = s.phase == SessionState.PLAYING || s.phase == SessionState.MUSIC_ONLY || s.phase == SessionState.SILENCE
        val active = s.phase != SessionState.IDLE && s.phase != SessionState.STOPPED
        ball?.let { b ->
            val (core, halo, tint, iconRes) = when {
                phase == PttPhase.RECORDING || phase == PttPhase.RECOGNIZING -> Quad(DANGER, 0x2ED9635B, INK, R.drawable.ys_ic_mic)
                playing -> Quad(0, GOLD_SOFT, INK, R.drawable.ys_ic_lamp)
                else -> Quad(SURFACE_2, 0, GOLD, R.drawable.ys_ic_lamp)
            }
            b.background = circle(halo)
            ballCore?.let { c ->
                c.background = if (core == 0) goldCore() else circle(core, if (core == SURFACE_2) LINE else 0)
                c.imageTintList = ColorStateList.valueOf(tint)
                c.setImageResource(iconRes)
                c.alpha = if (phase == PttPhase.RECOGNIZING) 0.6f else 1f
            }
        }
        val title = when {
            s.phase == SessionState.IDLE -> "点灯，开始播讲"
            s.phase == SessionState.STOPPED -> "播讲已结束"
            s.phase == SessionState.TAKEOVER -> "真人接管中 · " + s.title
            s.title.isNotEmpty() -> s.title
            else -> s.planName.ifEmpty { "点灯，开始播讲" }
        }
        titleText?.text = title
        val sub = listOf(s.planName, s.subtitle).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        subText?.text = sub
        subText?.visibility = if (sub.isBlank()) View.GONE else View.VISIBLE
        livePill?.text = when { playing -> "直播中"; active -> "暂停中"; else -> "待命" }
        livePill?.setTextColor(if (playing) GOLD else MUTED)
        livePill?.background = rounded(if (playing) GOLD_SOFT else SURFACE_2, 12)
        transport?.setImageResource(if (playing) R.drawable.ys_ic_pause else R.drawable.ys_ic_play)
        transport?.contentDescription = if (playing) "暂停" else "继续"
        pttBox?.let { box ->
            if (!pttOn) { box.visibility = View.GONE; return@let }
            box.visibility = View.VISIBLE
            // 录音中：文字让位给波形，只留波形；无障碍用 contentDescription 说明状态
            val recording = phase == PttPhase.RECORDING
            val rec = phase != PttPhase.IDLE
            val silenced = !rec && PttController.silenced.value
            pttLabel?.visibility = if (recording) View.GONE else View.VISIBLE
            pttIcon?.alpha = if (phase == PttPhase.RECOGNIZING) 0.5f else 1f
            pttText?.text = when {
                phase == PttPhase.RECOGNIZING -> "识别中…"
                silenced -> "直播占麦中 · 点这里打开 App 打字，按住重试"
                else -> "按住说话 · 上滑取消"
            }
            val fg = when { rec -> TEXT; silenced -> MUTED; else -> GOLD }
            pttText?.setTextColor(fg); pttIcon?.imageTintList = ColorStateList.valueOf(fg)
            box.background = rounded(if (rec) 0x38D9635B else if (silenced) SURFACE_2 else GOLD_SOFT, 24, if (rec) DANGER else LINE)
            box.alpha = if (phase == PttPhase.IDLE) 1f else 0.85f
            box.contentDescription = if (recording) "录音中，上滑取消" else pttText?.text
            wave?.visibility = if (recording) View.VISIBLE else View.GONE
            if (phase != PttPhase.RECORDING) waveHist.fill(0f)
        }
        if (phase != PttPhase.RECORDING) msgText?.text = PttController.message.value.ifBlank { lastResult }
    }

    private data class Quad(val core: Int, val halo: Int, val tint: Int, val icon: Int)

    /** 按住说话条里的电平波形：28 根圆头竖线，从右往左推进，旧样本渐隐。 */
    private class WaveView(context: Context, private val hist: FloatArray) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6F2EFE9.toInt(); strokeCap = Paint.Cap.ROUND }
        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            paint.strokeWidth = 2.5f * d
            val n = hist.size
            val gap = width.toFloat() / n
            val mid = height / 2f
            val minH = 3f * d
            for (i in 0 until n) {
                val h = minH + hist[i] * (height - minH)
                paint.alpha = (90 + 165f * (i + 1) / n).toInt()
                val x = gap * (i + 0.5f)
                c.drawLine(x, mid - h / 2, x, mid + h / 2, paint)
            }
        }
    }

    private const val WAVE_BARS = 28
    private const val TAG = "YS/Float"
}
