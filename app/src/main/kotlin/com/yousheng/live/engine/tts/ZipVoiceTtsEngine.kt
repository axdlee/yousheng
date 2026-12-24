package com.yousheng.live.engine.tts

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsZipVoiceModelConfig
import com.yousheng.live.engine.audio.WavIo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * 本地 ZipVoice-Distill INT8 零样本克隆引擎（ADR 0010，主引擎）。
 *
 * 模型组合 encoder.int8.onnx + decoder.int8.onnx + vocos_24khz.onnx（ADR 0010）。
 * 2026-12-24 电音/爆裂音根因治理（ADR 0026，[ZipVoicePrep]）：参考去静音尾补 200 ms + 参考数字归一并补标点、
 * guidance_scale 提到官方区间、speed 固定 1.0（官方 ONNX speed≠1 会把 prompt 段也除 speed 造成边界错位，短句直接吞空）、
 * Kotlin 语义分句逐句合成（sherpa 内部静默丢空块能被发现、接缝 crossfade、逐句防失控与取消），输出再过 AudioPost。
 *
 * 模型目录 files/models/zipvoice-distill-int8（或 getExternalFilesDir 同名目录，便于 adb push）；
 * 音色目录 files/voices/<id>.wav|.txt|.name；模型包自带的 test_wavs 只作测试基准。
 */
class ZipVoiceTtsEngine(private val context: Context, private val numThreads: Int = DEFAULT_THREADS, private val numSteps: Int = DEFAULT_STEPS) : TtsEngine, FaultReportingTtsEngine {
    override val id = ID
    override val modelVersion = MODEL_VERSION
    private var tts: OfflineTts? = null
    override val isPrepared: Boolean get() = tts != null

    /** sherpa-onnx 2.0.4 的 OfflineTts 没有 stop()：generate 回调返回 0 表示停止、1 表示继续（与旧 C API 相反）。
     *  取消用代次而不是布尔：cancel() 让代次 +1，合成各处比对「入口时取到的代次」，两路合成互不覆盖对方的取消标志。 */
    private val cancelGen = AtomicLong(0)
    private val inflight = InflightGuard()
    /** 同一个 OfflineTts 对象上不能两路 generate 重叠（试听撞上预合成）：后到的排队等前一路退出，而不是并发进原生 */
    private val synthLock = Any()
    @Volatile override var lastFaultAt = 0L
        private set
    @Volatile override var lastFault: String? = null
        private set
    @Volatile var lastWallMs = 0L
        private set
    @Volatile var lastAudioMs = 0L
        private set
    @Volatile private var voicesCache: List<TtsVoice> = emptyList()

    override suspend fun prepare() = withContext(Dispatchers.IO) {
        if (tts != null) return@withContext
        val (dir, missing) = modelStatus(context)
        if (missing.isNotEmpty()) throw TtsException("ZipVoice 模型缺失: " + missing.joinToString(", ") + "（目录 " + dir.absolutePath + "）")
        val t0 = System.currentTimeMillis()
        val obj = OfflineTts(null, config(context, dir, numThreads))
        tts = obj
        voicesCache = scanVoices(context)
        Log.i(TAG, "ZipVoice 就绪 loadMs=" + (System.currentTimeMillis() - t0) + " threads=" + numThreads + " steps=" + numSteps + " voices=" + voicesCache.size + " rate=" + obj.sampleRate())
    }

    override fun listVoices(): List<TtsVoice> = voicesCache.ifEmpty { scanVoices(context).also { voicesCache = it } }

    /** 按 files/voices 现状重扫音色表（要读盘，调用方放 IO）：导入 / 改名 / 删除后下标会重排，合成前对一次 */
    fun refreshVoices() { voicesCache = scanVoices(context) }

    override fun capabilities() = TtsCapabilities(
        engineId = id, modelVersion = modelVersion, sampleRate = SAMPLE_RATE, numSpeakers = listVoices().size,
        supportsSpeed = false, supportsPitch = false, supportsInstruction = false, supportsEmotion = false,
        supportsParalinguistic = false, supportsEmphasis = false, supportsPace = false,
    )

    override suspend fun synthesize(text: String, params: TtsParams, target: File): SynthesisResult = withContext(Dispatchers.IO) {
        // 取实例与登记在途在同一个守卫里：release() 先把 tts 置空再等在途退出，这里拿不到已 free 的对象
        inflight.enter {
            val obj = tts ?: throw TtsException("ZipVoice 未加载")
            // 词典里没有数字、字母、%、℃：sherpa 对 OOV 是无声跳过（第六轮真机回识别实测「2024年他50岁，卖25%」念成「年他岁，卖」）
            val clean = SpokenText.localize(text).trim()
            if (clean.isEmpty()) throw TtsException("空文本")
            val voices = listVoices()
            // 指定音色不可用（参考文本为空/含英文）时直接报错，不再静默退回别的音色：
            // 2026-12-21 真机事故——用户克隆了男声，参考文本被判不可用后播讲悄悄换成女声示例，界面却仍显示自己的音色
            val wanted = voices.firstOrNull { it.speakerId == params.speakerId }
            if (wanted == null || !voiceUsable(context, wanted.id)) {
                val name = wanted?.displayName ?: ("#" + params.speakerId)
                val why = if (wanted == null) "不存在" else if (referenceTextOf(context, wanted).isBlank()) "参考文本为空" else "参考文本含英文"
                Log.e(TAG, "指定音色不可用，拒绝合成 voice=" + (wanted?.id ?: params.speakerId) + " reason=" + why)
                throw TtsException("音色「" + name + "」" + why + "，本地引擎用不了；请到音色管理改成中文参考文本，或换一个音色")
            }
            val v = wanted
            val myGen = cancelGen.get()
            val (gc, promptScale) = generationConfig(v)
            // 每块带「块尾是不是原文句末标点」：句末接缝补 350 ms × 倍率的停顿，逗号处切开的只做 crossfade（A2 节奏统一）
            val tagged = ZipVoicePrep.splitTagged(clean, ZipVoicePrep.MAX_CHUNK_READABLE).ifEmpty { listOf(ZipVoicePrep.addSentencePunctuation(clean) to true) }
            val chunksText = tagged.map { ZipVoicePrep.addSentencePunctuation(it.first) }
            val sentenceGapMs = (SentencePacing.SENTENCE_MS * params.pauseScale).toInt()
            synchronized(synthLock) {
                // 排队期间被抢占（cancel() 已让代次变化）就直接退出，不再进原生
                if (cancelGen.get() != myGen) throw TtsException("已取消")
                // RTF 计时从拿到合成锁起算，不把排在别人后面的等锁时间算进自身耗时
                val t0 = System.nanoTime()
                try {
                    val parts = ArrayList<FloatArray>(chunksText.size)
                    val gaps = ArrayList<Int>(chunksText.size)
                    var totalSamples = 0L
                    val totalCap = ((clean.length * 0.6 + 15.0) * SAMPLE_RATE).toLong()
                    for ((idx, s) in chunksText.withIndex()) {
                        if (cancelGen.get() != myGen) throw TtsException("已取消")
                        val rd = ZipVoicePrep.readableCount(s)
                        val sCap = ((rd * 0.6 + 8.0) * SAMPLE_RATE).toLong()
                        // 不用 callback：AAR 2.0.4 回调块长度与返回 PCM 不一致，而 min/max_words=60 下这里每次只产出一个块，
                        // generateWithConfig 返回的 audio.samples 就是该块完整 PCM；空块在 sherpa 内会被静默跳过，这里逐句接住
                        var pcm = obj.generateWithConfig(s, gc).samples
                        if (cancelGen.get() != myGen) throw TtsException("已取消")
                        if (isBadChunk(pcm, rd, sCap)) {
                            Log.w(TAG, "第" + (idx + 1) + "句异常（样本 " + pcm.size + "/上限 " + sCap + "），重抽一次：" + s.take(24))
                            pcm = obj.generateWithConfig(s, gc).samples
                            if (cancelGen.get() != myGen) throw TtsException("已取消")
                        }
                        if (pcm.size.toLong() > sCap || totalSamples + pcm.size.toLong() > totalCap) {
                            throw TtsException("输出异常：时长远超文本长度，参考文本可能与参考音频不符")
                        }
                        if (pcm.isEmpty() || (rd >= 2 && pcm.size < SAMPLE_RATE * 0.08)) {
                            Log.w(TAG, "第" + (idx + 1) + "句重抽后仍为空/过短（" + pcm.size + " 样本，" + rd + " 字），跳过该句：" + s.take(30))
                            continue
                        }
                        val chunkPcm = ZipVoicePrep.trimChunkEdges(pcm, SAMPLE_RATE)
                        parts.add(ZipVoicePrep.prepareChunkLinearInPlace(chunkPcm, promptScale))
                        gaps.add(if (tagged[idx].second) sentenceGapMs else 0)
                        totalSamples += chunkPcm.size
                    }
                    if (parts.isEmpty()) throw TtsException("合成结果为空")
                    val joined = SentencePacing.stitch(parts, gaps.toIntArray(), SAMPLE_RATE)
                    val samples = ZipVoicePrep.trimEdgeSilence(joined, SAMPLE_RATE, ZipVoicePrep.EDGE_KEEP_MS)
                    if (samples.isEmpty()) throw TtsException("合成结果为空")
                    val wallMs = (System.nanoTime() - t0) / 1_000_000
                    // ADR 0018：响度一致 + 抑制段内「越说越远」+ 去毛刺 + 底噪门限
                    writeLocalSpeech(target, samples, SAMPLE_RATE, wallMs).also {
                        lastWallMs = wallMs
                        lastAudioMs = it.durationMs
                    }
                } catch (e: TtsException) {
                    throw e
                } catch (e: Throwable) {
                    lastFaultAt = android.os.SystemClock.elapsedRealtime(); lastFault = e.message?.take(200) ?: e.javaClass.simpleName
                    throw TtsException("ZipVoice 合成失败: " + lastFault, e)
                }
            }
        }
    }

    private fun isBadChunk(pcm: FloatArray, rd: Int, sCap: Long): Boolean =
        pcm.isEmpty() || (rd >= 2 && pcm.size < SAMPLE_RATE * 0.08) || pcm.size.toLong() > sCap

    override fun cancel() { cancelGen.incrementAndGet() }

    override fun release() {
        // 先摘实例（之后的合成直接报「未加载」）、置取消、等在途合成退出原生调用再 free，最多等 3 s。
        // 到点仍在途不能 free（对正在生成的对象 free 是 use-after-free）：交给后台线程等它退出再 free，最多再等 10 分钟（复审 M14）
        val old = inflight.quiesce(RELEASE_WAIT_MS, cancel = { cancelGen.incrementAndGet() }, onStuck = { t ->
            Log.w(TAG, "释放时合成仍在途，等它退出再释放模型")
            kotlin.concurrent.thread(name = "tts-release", isDaemon = true) {
                if (inflight.awaitIdle(STUCK_RELEASE_WAIT_MS)) t.free() else Log.e(TAG, "合成 10 分钟仍未退出，放弃释放这份模型内存")
            }
        }) { val t = tts; tts = null; t }
        old?.free()
    }

    private fun generationConfig(v: TtsVoice): Pair<GenerationConfig, Float> {
        val wav = WavIo.read(File(v.ref ?: throw TtsException("参考音频不存在: " + v.displayName)))
        val ref = FloatArray(wav.samples.size / wav.channels) { wav.samples[it * wav.channels] / 32768f }
        val promptAudio = ZipVoicePrep.preparePromptAudio(ref, wav.sampleRate)
        // 参考文本里的数字（如「36年前」「1987年」）若直接送词典会被 OOV 静默丢掉，造成 prompt 音文不对齐；先归一成中文数字并补句末标点
        val promptText = ZipVoicePrep.addPromptPunctuation(SpokenText.localize(referenceTextOf(context, v)))
        val extra = mapOf(
            "guidance_scale" to ZipVoicePrep.DEFAULT_GUIDANCE_SCALE.toString(),
            "min_words_in_sentence" to ZipVoicePrep.SHERPA_WORDS_LIMIT,
            "max_words_in_sentence" to ZipVoicePrep.SHERPA_WORDS_LIMIT,
        )
        val gc = GenerationConfig().apply {
            referenceAudio = promptAudio
            referenceSampleRate = wav.sampleRate
            referenceText = promptText
            numSteps = this@ZipVoiceTtsEngine.numSteps.coerceIn(ZipVoicePrep.MIN_STEPS, 8)
            // 固定 1×：官方 ONNX encoder 把 prompt+目标总长当 tokens_len 除 speed，speed≠1 时 prompt/目标边界错位 P*(1-1/speed) 帧，
            // 短句还触发 num_frames<=prompt_feat_len 返回空音频被静默吞掉（实测 speed=1.2 CER 0.40 vs 1.0 时 0.003）；语速由播放器变速负责
            this.speed = 1.0f
            this.extra = extra
        }
        return gc to ZipVoicePrep.promptScaleFor(promptAudio)
    }


    companion object {
        const val ID = "zipvoice"
        const val MODEL_VERSION = "zipvoice-distill-int8-zh-en-emilia"
        const val MODEL_DIR = "zipvoice-distill-int8"
        const val VOICE_ID_PREFIX = "zv:"
        const val TEST_VOICE_ID_PREFIX = "zv:test-"
        /** 默认隐藏的模型自带测试参考：news-female-2（语晴）噪声最重，2026-12-23 用户拍板隐藏语晴、保留晓岚、默认远山；音频文件保留供基准评测 */
        internal val HIDDEN_TEST_STEMS = setOf("news-female-2")
        internal fun includeTestStem(stem: String): Boolean = stem !in HIDDEN_TEST_STEMS
        const val SAMPLE_RATE = 24000
        const val DEFAULT_THREADS = 4
        /**
         * 默认 3 步（2026-12-20 用户要求 2→3）：Mac 回环评测 3 步 CER 2.0%、相似度 0.881、大跳变 22/s，
         * 均优于 2 步（3.7% / 0.865 / 29/s）；Ace 3 真机约 1.0 倍实时（2 步 0.75、4 步 1.2–1.4）。
         */
        const val DEFAULT_STEPS = 3
        /** release() 等在途合成退出的上限：ZipVoice 一句 1–2 s，原生 generate 本身只按句取消 */
        const val RELEASE_WAIT_MS = 3_000L
        // 释放到点仍在途：后台线程最多再等这么久，还不退出就放弃（这份模型内存留给进程回收）
        private const val STUCK_RELEASE_WAIT_MS = 10 * 60_000L
        /** 参考音频上限：ZipVoice 建议短参考（单说话人 <3 s 最佳，过长会拖慢并劣化），超过部分截断 */
        const val MAX_REF_SECONDS = 12
        private val REQUIRED = listOf("encoder.int8.onnx", "decoder.int8.onnx", "vocos_24khz.onnx", "lexicon.txt", "tokens.txt")
        private const val TAG = "YS/ZipVoice"

        fun voicesDir(context: Context): File = File(context.filesDir, "voices").apply { mkdirs() }

        /** 模型目录：内部 files 优先，其次外部私有目录；返回 (目录, 缺失文件) */
        fun modelStatus(context: Context): Pair<File, List<String>> {
            val candidates = listOfNotNull(context.filesDir, context.getExternalFilesDir(null)).map { File(it, "models/" + MODEL_DIR) }
            // 0 字节文件不算就绪（半截下载 / 写盘失败留下的空壳会让引擎加载到一半才炸）
            fun ok(d: File, it: String) = File(d, it).let { f -> f.isFile && f.length() > 0L }
            val ready = candidates.firstOrNull { d -> d.isDirectory && REQUIRED.all { ok(d, it) } }
            if (ready != null) return ready to emptyList()
            // 没就绪时报「真实存在的那份」缺什么（此前固定报外部目录，内部只少一个声码器也会列成全缺）
            val d = candidates.firstOrNull { it.isDirectory } ?: candidates.first()
            return d to REQUIRED.filter { !ok(d, it) }
        }

        fun isModelReady(context: Context): Boolean = modelStatus(context).second.isEmpty()

        /** 用户导入的参考音色（按名字排序，speakerId 即列表下标）；模型包自带的测试参考排在后面，只作基准 */
        fun scanVoices(context: Context): List<TtsVoice> {
            val mine = voicesDir(context).listFiles { f -> f.extension == "wav" }.orEmpty()
                .map { f ->
                    val stem = f.nameWithoutExtension
                    TtsVoice(id = VOICE_ID_PREFIX + stem, speakerId = -1, displayName = displayNameOf(context, stem), lang = "zh", ref = f.absolutePath)
                }.sortedBy { it.displayName }
            return (mine + testVoices(context)).mapIndexed { i, v -> v.copy(speakerId = i) }
        }

        private fun referenceTextFile(context: Context, stem: String) = File(voicesDir(context), stem + ".txt")
        private fun nameFile(context: Context, stem: String) = File(voicesDir(context), stem + ".name")
        fun displayNameOf(context: Context, stem: String): String = nameFile(context, stem).takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() } ?: stem

        private fun testVoices(context: Context): List<TtsVoice> {
            val (dir, _) = modelStatus(context)
            val f = File(dir, "test_wavs/prompt.txt")
            if (!f.exists()) return emptyList()
            return f.readLines().mapNotNull { line ->
                val idx = line.indexOf(' ')
                if (idx <= 0) null else {
                    val wav = line.substring(0, idx).trim()
                    val text = line.substring(idx + 1).trim()
                    val stem = wav.substringBeforeLast('.')
                    if (!includeTestStem(stem) || text.isEmpty() || !File(dir, "test_wavs/" + wav).exists()) null
                    else TtsVoice(id = TEST_VOICE_ID_PREFIX + stem, speakerId = -1, displayName = "测试参考 " + stem, lang = "zh", ref = File(dir, "test_wavs/" + wav).absolutePath)
                }
            }.sortedBy { if (it.id == TEST_VOICE_ID_PREFIX + "leijun-1") 0 else 1 }.mapIndexed { i, v -> v.copy(speakerId = i) }
        }

        /** 参考文本：用户音色在 files/voices/<id>.txt；测试参考在模型包 test_wavs/prompt.txt */
        fun referenceTextOf(context: Context, v: TtsVoice): String {
            val stem = v.id.removePrefix(VOICE_ID_PREFIX)
            referenceTextFile(context, stem).takeIf { it.exists() }?.let { return it.readText().trim() }
            val wavName = v.id.removePrefix(TEST_VOICE_ID_PREFIX) + ".wav"
            val (dir, _) = modelStatus(context)
            return File(dir, "test_wavs/prompt.txt").takeIf { it.exists() }?.readLines()?.firstOrNull { it.startsWith(wavName + " ") }?.substringAfter(' ')?.trim() ?: ""
        }

        /** 删除用户导入的参考音色（测试参考不可删） */
        fun deleteVoice(context: Context, id: String) {
            val stem = id.removePrefix(VOICE_ID_PREFIX)
            if (stem.isBlank() || id.startsWith(TEST_VOICE_ID_PREFIX)) return
            listOf("wav", "txt", "name").forEach { File(voicesDir(context), stem + "." + it).delete() }
        }

        /**
         * 导入参考音色：任意可解码音频 → 单声道 24 kHz PCM16，超过 [MAX_REF_SECONDS] 截断。
         * 参考文本必须与音频内容严格对应（ZipVoice 对齐敏感）。
         */
        fun importVoice(context: Context, uri: Uri, displayName: String, referenceText: String, onNote: (String) -> Unit = {}): TtsVoice {
            val text = referenceText.trim()
            require(text.isNotEmpty()) { "参考文本不能为空" }
            require(!text.any { it in 'A'..'Z' || it in 'a'..'z' }) { "参考文本请用中文（并配中文语音）：当前模型对英文参考文本会失控" }
            val pcm = PcmDecoder.decode(context, uri, SAMPLE_RATE, MAX_REF_SECONDS) ?: throw TtsException("无法解码该音频（请选 wav / mp3 / m4a）")
            return saveVoicePcm(context, pcm, displayName, text, onNote)
        }

        /**
         * 已是 24 kHz 单声道 PCM16 的参考音频落盘（录音导入用）。
         * 落盘前先过 [refCheckAndDenoise]：削顶/爆裂的参考直接拒绝（抛 IllegalArgumentException，message 是给用户看的原因），
         * 停顿底噪偏高的先降噪；[onNote] 收集「已降噪 / 偏短」这类说明，拼进成功提示。
         */
        fun saveVoicePcm(context: Context, pcm: ShortArray, displayName: String, referenceText: String, onNote: (String) -> Unit = {}): TtsVoice {
            val text = referenceText.trim()
            require(text.isNotEmpty()) { "参考文本不能为空" }
            require(pcm.size > SAMPLE_RATE / 2) { "参考音频太短（至少 0.5 秒）" }
            val pcmCapped = ZipVoicePrep.capAtPause(pcm, SAMPLE_RATE, MAX_REF_SECONDS)
            val kept = refCheckAndDenoise(context, pcmCapped, onNote)
            val name = displayName.trim().ifEmpty { "音色" }
            val stem = System.currentTimeMillis().toString(36) + "_" + name.map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").take(16)
            val dir = voicesDir(context)
            // 三件套先写临时名再一起改名：中途失败不留半个音色目录（缺 txt 会被判不可用还删不掉）
            val exts = listOf("wav", "txt", "name")
            val staged = exts.map { File(dir, stem + "." + it + ".tmp") }
            try {
                WavIo.write(staged[0], kept, SAMPLE_RATE)
                staged[1].writeText(text)
                staged[2].writeText(name)
                exts.forEachIndexed { i, ext -> if (!staged[i].renameTo(File(dir, stem + "." + ext))) error("音色文件改名失败：$ext") }
            } catch (e: Exception) {
                staged.forEach { it.delete() }
                exts.forEach { File(dir, stem + "." + it).delete() }
                throw e
            }
            return TtsVoice(id = VOICE_ID_PREFIX + stem, speakerId = -1, displayName = name, lang = "zh", ref = File(dir, stem + ".wav").absolutePath)
        }

        /**
         * 导入体检 + 条件降噪（ADR 0024）。零样本克隆会把参考里的停顿底噪和削顶毛刺原样学走，事后在合成输出上救不回来：
         * 削顶/爆裂直接拒绝；停顿底噪偏高才用 DPDFNet2 降噪一次，干净参考不经过任何模型。
         * 包内可见：云端克隆上传前也走这同一条（ADR 0027），入参必须是 [SAMPLE_RATE] 单声道 PCM16。
         */
        internal fun refCheckAndDenoise(context: Context, pcm: ShortArray, onNote: (String) -> Unit): ShortArray {
            val before = RefAudioCheck.measure(pcm, SAMPLE_RATE)
            val verdict = RefAudioCheck.judge(before)
            Log.i(TAG, "参考体检 " + RefAudioCheck.describe(before))
            verdict.rejectReason?.let { Log.w(TAG, "参考体检不通过：$it"); throw IllegalArgumentException(it) }
            var out = pcm
            if (verdict.shouldDenoise) {
                val denoised = RefAudioDenoiser.denoise(context, pcm, SAMPLE_RATE)
                if (denoised == null) {
                    onNote("底噪偏高，但降噪模型不可用，已按原样导入")
                } else {
                    val after = RefAudioCheck.measure(denoised, SAMPLE_RATE)
                    out = ZipVoicePrep.capAtPause(denoised, SAMPLE_RATE, MAX_REF_SECONDS)
                    Log.i(TAG, "参考降噪后 " + RefAudioCheck.describe(after))
                    onNote("底噪偏高，已降噪：停顿底噪 " + "%.1f".format(before.pauseDb) + " → " + "%.1f".format(after.pauseDb) + " dB")
                }
            }
            verdict.warnings.forEach(onNote)
            return out
        }

        /** 参考文本可用：非空且不含英文字母（英文参考文本会让模型失控，2026-12-19 Mac 复现） */
        fun voiceUsable(context: Context, id: String): Boolean = voiceProblem(context, id) == null

        /** 本地音色为什么用不了（null = 可用）：参考音频丢了 / 参考文本为空 / 含英文。音色管理页与播讲失败提示共用这个口径 */
        fun voiceProblem(context: Context, id: String): String? {
            val refOk = when {
                id.startsWith(TEST_VOICE_ID_PREFIX) -> testVoices(context).any { it.id == id }
                else -> File(voicesDir(context), id.removePrefix(VOICE_ID_PREFIX) + ".wav").isFile
            }
            if (!refOk) return "参考音频不存在"
            val t = referenceTextOf(context, TtsVoice(id, 0, "", "zh"))
            if (t.isBlank()) return "参考文本为空"
            if (t.any { it in 'A'..'Z' || it in 'a'..'z' }) return "参考文本含英文"
            return null
        }

        /** 改显示名（写入 .name；参考音频不动） */
        fun renameVoice(context: Context, id: String, name: String) {
            val stem = id.removePrefix(VOICE_ID_PREFIX)
            val n = name.trim()
            if (id.startsWith(TEST_VOICE_ID_PREFIX) || stem.isBlank() || n.isEmpty()) return
            File(voicesDir(context), stem + ".name").writeText(n)
        }

        fun updateReferenceText(context: Context, id: String, text: String) {
            val stem = id.removePrefix(VOICE_ID_PREFIX)
            if (id.startsWith(TEST_VOICE_ID_PREFIX) || stem.isBlank()) return
            referenceTextFile(context, stem).writeText(text.trim())
        }

        /**
         * 合并模型自带词典与 APK 内补充词典（assets/tts/lexicon-extra.txt）。
         * ZipVoice 中文 G2P 完全靠词典、按最长匹配切词；「得」děi 这类没有同音字可替换的读法，只能补词条
         * （如「那得」「得看」→ d0 ei3）。改了补充词典就把 [LEXICON_EXTRA_VERSION] +1，旧合并文件会被重写。
         * 公开：音频缓存签名要带上它（补充词典变了，ZipVoice 合成的音频要按签名重新核对）。
         */
        const val LEXICON_EXTRA_VERSION = 1
        fun mergedLexicon(context: Context, dir: File): String {
            val out = File(context.filesDir, "zipvoice-lexicon-v$LEXICON_EXTRA_VERSION.txt")
            if (out.length() > 0L) return out.absolutePath
            val extra = context.assets.open("tts/lexicon-extra.txt").bufferedReader().readLines()
                .filter { it.isNotBlank() && !it.startsWith("#") }
            val base = File(dir, "lexicon.txt").readLines()
            // 先写临时文件再整体改名：写一半被杀不会留下半截词典（下一句就会按残缺词典合成）
            val tmp = File(out.parentFile, out.name + ".tmp")
            tmp.writeText((base + extra).joinToString("\n", postfix = "\n"))
            if (!tmp.renameTo(out)) { tmp.delete(); throw TtsException("合并词典写入失败: " + out.name) }
            Log.i(TAG, "合并词典 " + base.size + " + " + extra.size + " 条 → " + out.name)
            return out.absolutePath
        }

        fun config(context: Context, dir: File, numThreads: Int): OfflineTtsConfig {
            fun p(n: String) = File(dir, n).absolutePath
            val dataDir = File(dir, "espeak-ng-data").takeIf { it.isDirectory }?.absolutePath ?: ""
            return OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    zipvoice = OfflineTtsZipVoiceModelConfig(
                        tokens = p("tokens.txt"), encoder = p("encoder.int8.onnx"), decoder = p("decoder.int8.onnx"),
                        vocoder = p("vocos_24khz.onnx"), dataDir = dataDir, lexicon = mergedLexicon(context, dir),
                        guidanceScale = ZipVoicePrep.DEFAULT_GUIDANCE_SCALE,
                    ),
                    numThreads = numThreads, provider = "cpu",
                ),
                ruleFsts = "", maxNumSentences = 1,
            )
        }
    }
}

/** 把任意可解码音频解码成单声道 PCM16 并线性重采样到目标采样率（参考音色导入用）。 */
object PcmDecoder {
    fun decode(context: Context, uri: Uri, targetRate: Int, maxSeconds: Int): ShortArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var track = -1
            var fmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; fmt = f; break }
            }
            if (track < 0 || fmt == null) return null
            extractor.selectTrack(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()
            val out = ArrayList<ShortArray>()
            var total = 0L
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val maxSamples = targetRate.toLong() * maxSeconds
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone && total < maxSamples * 4) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) { codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0); extractor.advance() }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    outIdx >= 0 -> {
                        val buf = codec.getOutputBuffer(outIdx)!!
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.LITTLE_ENDIAN)
                        val frames = info.size / (2 * channels)
                        val mono = ShortArray(frames)
                        var p = 0
                        for (fr in 0 until frames) {
                            var acc = 0
                            for (c in 0 until channels) acc += buf.getShort(p + (fr * channels + c) * 2).toInt()
                            mono[fr] = (acc / channels).toShort()
                        }
                        val resampled = if (rate == targetRate) mono else resample(mono, rate, targetRate)
                        out += resampled; total += resampled.size
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            codec.stop(); codec.release(); codec = null
            if (out.isEmpty()) return null
            val all = ShortArray(total.coerceAtMost(maxSamples).toInt())
            var pos = 0
            for (c in out) { val n = minOf(c.size.toLong(), all.size - pos.toLong()).toInt(); if (n <= 0) break; c.copyInto(all, pos, 0, n); pos += n }
            return all
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * 带限重采样：汉明窗 sinc 核按相位表（512 相位 × 63 阶）直接插值，截止 = 较低采样率的 0.45 倍（留 10% 余量）。
     * 真机实测：纯线性插值会把参考音频里的高频噪声/镜像折进可听频段，零样本克隆会连这份「电磁音」一起复刻（2026-12-19 小雅事件）。
     * 通带到截止频率前平坦、阻带 > 50 dB；12 秒参考音频耗时百毫秒级，只在导入时跑一次。
     */
    fun resample(src: ShortArray, from: Int, to: Int): ShortArray {
        if (from == to || src.isEmpty()) return src
        val taps = 63
        val half = taps / 2
        val phases = 512
        val fc = 0.45 * minOf(from, to) / from
        val table = Array(phases) { p ->
            val frac = p.toDouble() / phases
            val row = DoubleArray(taps) { k ->
                val t = frac + half - k
                val sinc = if (abs(t) < 1e-9) 2 * fc else Math.sin(2 * Math.PI * fc * t) / (Math.PI * t)
                (0.54 + 0.46 * Math.cos(Math.PI * t / half)) * sinc
            }
            val s = row.sum()
            for (k in row.indices) row[k] /= s
            row
        }
        val ratio = from.toDouble() / to
        val n = (src.size / ratio).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val x = i * ratio
            val j0 = Math.floor(x).toInt().coerceIn(0, src.size - 1)
            val row = table[((x - j0) * phases).toInt().coerceIn(0, phases - 1)]
            var acc = 0.0
            for (k in 0 until taps) {
                val j = j0 + k - half
                if (j in src.indices) acc += row[k] * src[j]
            }
            out[i] = Math.round(acc).coerceIn(-32768L, 32767L).toShort()
        }
        return out
    }}
