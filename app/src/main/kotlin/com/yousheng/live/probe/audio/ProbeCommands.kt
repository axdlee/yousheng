package com.yousheng.live.probe.audio

/** MediaSession 自定义命令（阶段 00 探针）。 */
object ProbeCommands {
    const val PLAY_SAMPLE = "com.yousheng.live.probe.PLAY_SAMPLE"   // arg: index (Int)
    const val PLAY_FILE = "com.yousheng.live.probe.PLAY_FILE"       // arg: path (String)
    const val NEXT = "com.yousheng.live.probe.NEXT"
    const val STOP = "com.yousheng.live.probe.STOP"
    const val MUSIC_START = "com.yousheng.live.probe.MUSIC_START"
    const val MUSIC_STOP = "com.yousheng.live.probe.MUSIC_STOP"
    const val SET_FOCUS_POLICY = "com.yousheng.live.probe.SET_FOCUS_POLICY" // arg: policy (String name)
    const val SET_DUCK_VOLUME = "com.yousheng.live.probe.SET_DUCK_VOLUME"   // arg: volume (Float 0..1)
    const val SET_REPEAT = "com.yousheng.live.probe.SET_REPEAT"          // arg: repeat (Boolean) 列表循环，POC-06 长跑用
    const val STATE = "com.yousheng.live.probe.STATE"                       // 返回服务状态 Bundle
    const val SYNTH_LOOP = "com.yousheng.live.probe.SYNTH_LOOP"           // args: count/threads/variant/sid/gapMs 连续合成压测（POC-03 十分钟）
    /** 连续合成压测文本（与 TTS 页默认文本一致，46 字） */
    const val SOAK_TEXT = "欢迎来到有声小筑。今天的葫芦里，装的是一首关于秋天的小诗。愿这只小葫芦，陪你慢慢过一个下午。"
    const val RECORD_START = "com.yousheng.live.probe.RECORD_START"         // arg: source (Source.name)
    const val RECORD_STOP = "com.yousheng.live.probe.RECORD_STOP"
    /** 通过 adb shell am start-foreground-service --es cmd <命令名短名> 驱动时使用的短名映射 */
    val SHORT = mapOf(
        "play_sample" to PLAY_SAMPLE, "play_file" to PLAY_FILE, "next" to NEXT, "stop" to STOP,
        "music_start" to MUSIC_START, "music_stop" to MUSIC_STOP, "set_policy" to SET_FOCUS_POLICY,
        "set_duck_volume" to SET_DUCK_VOLUME, "record_start" to RECORD_START, "record_stop" to RECORD_STOP, "set_repeat" to SET_REPEAT, "synth_loop" to SYNTH_LOOP,
    )

    val ALL = listOf(PLAY_SAMPLE, PLAY_FILE, NEXT, STOP, MUSIC_START, MUSIC_STOP, SET_FOCUS_POLICY, SET_DUCK_VOLUME, SET_REPEAT, RECORD_START, RECORD_STOP, STATE, SYNTH_LOOP)
}

/** 焦点策略：遵循系统焦点，或忽略焦点丢失以验证直播间能否听到后台播讲（POC-01 核心变量）。 */
enum class FocusPolicy(val label: String) {
    OBEY("遵循音频焦点"),
    KEEP_PLAYING("忽略焦点丢失（实验）"),
}

/** 内置样本播放列表（assets/probe/）。 */
data class ProbeSample(val asset: String, val title: String, val note: String)

object ProbeSamples {
    val ALL = listOf(
        ProbeSample("sample_voice_1.wav", "一葫一诗", "栏目播讲样本 A"),
        ProbeSample("sample_voice_2.wav", "葫芦里的小知识", "栏目播讲样本 B"),
        ProbeSample("sample_voice_3.wav", "葫说八道", "栏目播讲样本 C"),
    )
    const val MUSIC = "music_bed.mp3"
    fun assetUri(asset: String) = android.net.Uri.parse("asset:///probe/" + asset)
}
