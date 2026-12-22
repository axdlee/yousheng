package com.yousheng.live.engine.tts.moss

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * MOSS-TTS-Nano 的分词器：sentencepiece 0.2.x BPE 模型（tokenizer.model）的纯 Kotlin 移植，
 * 与训练侧一致的四段：charsmap 归一化（Darts 双数组 trie，normalizer.cc）→ 用户自定义片段整词切分
 * （<|audio_start|> 等 USER_DEFINED 片段原样放行且冻结不参与合并，bpe_model.cc）→ BPE 合并 → byte_fallback。
 * 不引 sentencepiece Android 包：省 2 MB 依赖，也避免它的 JNI 与 sherpa-onnx 的 ORT 共存问题。
 * 黄金向量由 tools/tts-eval/moss-golden-gen.py 用 sentencepiece 0.2.3 生成，MossTokenizerTest 逐条对照。
 */
class MossTokenizer private constructor(
    private val pieces: Array<String>,
    private val scores: FloatArray,
    private val types: IntArray,
    private val unkId: Int,
    /** 256 个 byte piece 的 id（byte_fallback）；模型没有 BYTE 片段时为 null */
    private val bytePieceIds: IntArray?,
    private val normalizer: CharsMapNormalizer,
) {
    /** 片段原文 → id，含控制/字节/unk 片段（对应 ModelInterface::PieceToId） */
    private val pieceToId = HashMap<String, Int>(pieces.size * 2).apply { for (i in pieces.indices) put(pieces[i], i) }

    /** 可参与 BPE 合并的片段：NORMAL / USER_DEFINED / UNUSED（对应 model_interface.cc 的 pieces_） */
    private val mergeable = HashMap<String, Int>(pieces.size * 2).apply {
        for (i in pieces.indices) if (types[i] == TYPE_NORMAL || types[i] == TYPE_USER_DEFINED || types[i] == TYPE_UNUSED) put(pieces[i], i)
    }

    val vocabSize: Int get() = pieces.size
    val unknownId: Int get() = unkId

    fun encodeIds(text: String): IntArray {
        val norm = normalizer.normalize(text)
        if (norm.isEmpty()) return IntArray(0)

        // 切成初始符号：用户自定义片段整词冻结，其余按 UTF-8 单字符
        val syms = ArrayList<Sym>(norm.size)
        var i = 0
        while (i < norm.size) {
            val ud = matchUserDefined(norm, i)
            if (ud > 0) {
                syms.add(Sym(i, i + ud, true))
                i += ud
                continue
            }
            val len = minOf(oneCharLen(norm[i]), norm.size - i)
            syms.add(Sym(i, i + len, false))
            i += len
        }
        for (k in syms.indices) {
            syms[k].prev = k - 1
            syms[k].next = if (k == syms.lastIndex) -1 else k + 1
        }

        fun pieceOf(s: Sym) = String(norm, s.start, s.end - s.start, Charsets.UTF_8)
        // 分数降序，再按左右下标升序（SymbolPairComparator）
        val heap = java.util.PriorityQueue<Merge> { a, b ->
            when {
                a.score != b.score -> if (a.score > b.score) -1 else 1
                a.left != b.left -> a.left.compareTo(b.left)
                else -> a.right.compareTo(b.right)
            }
        }
        // UNUSED 片段被合并出来时要拆回左右两半（resegment）
        val revMerge = HashMap<String, Pair<String, String>>()
        fun addPair(left: Int, right: Int) {
            if (left < 0 || right < 0) return
            val l = syms[left]
            val r = syms[right]
            if (l.dead || r.dead || l.frozen || r.frozen) return
            val piece = pieceOf(l) + pieceOf(r)
            val id = mergeable[piece] ?: return
            heap.add(Merge(scores[id], left, right, l.size() + r.size()))
            if (types[id] == TYPE_UNUSED) revMerge[piece] = pieceOf(l) to pieceOf(r)
        }
        for (k in 0 until syms.size - 1) addPair(k, k + 1)
        while (true) {
            val top = heap.poll() ?: break
            val l = syms[top.left]
            val r = syms[top.right]
            if (l.dead || r.dead || l.size() + r.size() != top.size) continue
            // 左符号吞掉右符号，右符号置空；再考虑左右两侧的新对
            l.end = r.end
            l.next = r.next
            if (r.next >= 0) syms[r.next].prev = top.left
            r.dead = true
            addPair(l.prev, top.left)
            addPair(top.left, l.next)
        }

        val out = ArrayList<Int>(syms.size + 4)
        fun emit(w: String) {
            val id = pieceToId[w] ?: -1
            if (id >= 0 && types[id] == TYPE_UNUSED) {
                val p = revMerge[w]
                if (p != null) {
                    emit(p.first)
                    emit(p.second)
                } else out.add(id)
                return
            }
            if (id >= 0 && types[id] != TYPE_UNKNOWN) {
                out.add(id)
                return
            }
            // 未知表面：byte_fallback，任一字节没有对应片段就整段记 unk
            val bp = bytePieceIds
            if (bp != null) {
                val bytes = w.toByteArray(Charsets.UTF_8)
                var ok = true
                for (b in bytes) if (bp[b.toInt() and 0xFF] < 0) { ok = false; break }
                if (ok) {
                    for (b in bytes) out.add(bp[b.toInt() and 0xFF])
                    return
                }
            }
            out.add(unkId)
        }
        var cur = 0
        while (cur >= 0) {
            emit(pieceOf(syms[cur]))
            cur = syms[cur].next
        }
        return out.toIntArray()
    }

    fun encodePieces(text: String): List<String> = encodeIds(text).map { pieces[it] }

    private fun matchUserDefined(src: ByteArray, pos: Int): Int {
        var best = 0
        for (u in normalizer.userDefined) {
            if (u.size <= best || pos + u.size > src.size) continue
            if (u.indices.all { src[pos + it] == u[it] }) best = u.size
        }
        return best
    }

    private class Sym(var start: Int, var end: Int, val frozen: Boolean) {
        var prev = -1
        var next = -1
        var dead = false
        fun size() = end - start
    }

    private class Merge(val score: Float, val left: Int, val right: Int, val size: Int)

    companion object {
        const val TYPE_NORMAL = 1
        const val TYPE_UNKNOWN = 2
        const val TYPE_CONTROL = 3
        const val TYPE_USER_DEFINED = 4
        const val TYPE_UNUSED = 5
        const val TYPE_BYTE = 6

        fun load(model: ByteArray): MossTokenizer {
            val r = Proto(model)
            val pieces = ArrayList<String>()
            val scores = ArrayList<Float>()
            val types = ArrayList<Int>()
            var charsMap: ByteArray? = null
            var addDummy = true
            var removeExtra = true
            var escape = true
            var modelType = -1
            while (true) {
                val tag = r.tag() ?: break
                when (tag shr 3) {
                    // pieces
                    1 -> {
                        val sp = Proto(r.bytes())
                        var piece = ""
                        var score = 0f
                        var type = TYPE_NORMAL
                        while (true) {
                            val t = sp.tag() ?: break
                            when (t shr 3) {
                                1 -> piece = String(sp.bytes(), Charsets.UTF_8)
                                2 -> score = java.lang.Float.intBitsToFloat(sp.fixed32())
                                3 -> type = sp.varint().toInt()
                                else -> sp.skip(t and 7)
                            }
                        }
                        pieces.add(piece); scores.add(score); types.add(type)
                    }
                    // trainer_spec.model_type（UNIGRAM=1 BPE=2 WORD=3 CHAR=4）
                    2 -> {
                        val ts = Proto(r.bytes())
                        while (true) {
                            val t = ts.tag() ?: break
                            if (t shr 3 == 3) modelType = ts.varint().toInt() else ts.skip(t and 7)
                        }
                    }
                    // normalizer_spec：charsmap=2 add_dummy_prefix=3 remove_extra_whitespaces=4 escape_whitespaces=5
                    3 -> {
                        val ns = Proto(r.bytes())
                        while (true) {
                            val t = ns.tag() ?: break
                            when (t shr 3) {
                                2 -> charsMap = ns.bytes()
                                3 -> addDummy = ns.varint() != 0L
                                4 -> removeExtra = ns.varint() != 0L
                                5 -> escape = ns.varint() != 0L
                                else -> ns.skip(t and 7)
                            }
                        }
                    }
                    else -> r.skip(tag and 7)
                }
            }
            require(modelType == 2) { "MOSS tokenizer 不是 BPE 模型（model_type=$modelType）" }
            val n = pieces.size
            var unkId = -1
            val byteIds = IntArray(256) { -1 }
            var hasByte = false
            val userDefined = ArrayList<ByteArray>()
            for (i in 0 until n) when (types[i]) {
                TYPE_UNKNOWN -> unkId = i
                TYPE_USER_DEFINED -> userDefined.add(pieces[i].toByteArray(Charsets.UTF_8))
                TYPE_BYTE -> if (pieces[i].length == 6 && pieces[i].startsWith("<0x") && pieces[i].endsWith(">")) {
                    val b = pieces[i].substring(3, 5).toIntOrNull(16)
                    if (b != null) { byteIds[b] = i; hasByte = true }
                }
            }
            require(unkId >= 0) { "MOSS tokenizer 缺 <unk>" }
            userDefined.sortBy { it.size }
            return MossTokenizer(pieces.toTypedArray(), scores.toFloatArray(), types.toIntArray(), unkId,
                if (hasByte) byteIds else null, CharsMapNormalizer(charsMap, addDummy, removeExtra, escape, userDefined))
        }

        /** UTF-8 首字节 → 序列长度（string_util::OneCharLen 的查表） */
        fun oneCharLen(b: Byte): Int = ONE_CHAR_LEN[b.toInt() and 0xFF]
        private val ONE_CHAR_LEN = IntArray(256) { b -> when (b shr 3) { in 24..27 -> 2; 28, 29 -> 3; 30 -> 4; else -> 1 } }
    }
}

/** 极简 protobuf wire 读取（只读 sentencepiece ModelProto 需要的字段） */
private class Proto(private val b: ByteArray) {
    private var pos = 0
    private val end = b.size

    fun tag(): Int? {
        if (pos >= end) return null
        return varint().toInt()
    }

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val c = b[pos++].toInt() and 0xFF
            result = result or ((c and 0x7F).toLong() shl shift)
            if (c and 0x80 == 0) return result
            shift += 7
        }
    }

    fun fixed32(): Int {
        val v = ByteBuffer.wrap(b, pos, 4).order(ByteOrder.LITTLE_ENDIAN).int
        pos += 4
        return v
    }

    fun bytes(): ByteArray {
        val len = varint().toInt()
        val out = b.copyOfRange(pos, pos + len)
        pos += len
        return out
    }

    fun skip(wire: Int) {
        when (wire) {
            0 -> varint()
            1 -> pos += 8
            2 -> {
                val len = varint().toInt()
                pos += len
            }
            5 -> pos += 4
            else -> throw IllegalStateException("protobuf wire type $wire")
        }
    }
}

/**
 * precompiled_charsmap 归一化（normalizer.cc Normalizer::Normalize + NormalizePrefix）。
 * 布局：4 字节 little-endian trie 字节数 → int32 数组（Darts 双数组）→ 归一化目标串（\0 分隔，值即偏移）。
 */
private class CharsMapNormalizer(
    blob: ByteArray?,
    private val addDummyPrefix: Boolean,
    private val removeExtraWhitespaces: Boolean,
    private val escapeWhitespaces: Boolean,
    val userDefined: List<ByteArray>,
) {
    private val trie: IntArray?
    private val norm: ByteArray

    init {
        if (blob == null || blob.size < 4) {
            trie = null
            norm = ByteArray(0)
        } else {
            // 头 4 字节是 trie 的字节数（DecodePrecompiledCharsMap 的 trie_blob_size），不是节点数
            val trieBytes = ByteBuffer.wrap(blob, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
            require(trieBytes in 4 until blob.size && trieBytes % 4 == 0) { "charsmap trie 大小非法：$trieBytes" }
            trie = IntArray(trieBytes / 4) { ByteBuffer.wrap(blob, 4 + it * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int }
            norm = blob.copyOfRange(4 + trieBytes, blob.size)
        }
    }

    fun normalize(text: String): ByteArray {
        var input = text.toByteArray(Charsets.UTF_8)
        // 去头部空白
        if (removeExtraWhitespaces) {
            while (input.isNotEmpty()) {
                val p = prefix(input, 0)
                if (!p.first.contentEquals(SPACE)) break
                input = input.copyOfRange(p.second, input.size)
            }
        }
        if (input.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream(input.size * 3)
        // 句首补一个空白符号，让「▁词」能成为独立片段
        if (addDummyPrefix) addWs(out)
        var isPrevSpace = removeExtraWhitespaces
        var pos = 0
        while (pos < input.size) {
            val p = prefix(input, pos)
            val sp = p.first
            var s0 = 0
            while (isPrevSpace && s0 < sp.size && sp[s0] == SPACE[0]) s0++
            if (s0 < sp.size) {
                for (k in s0 until sp.size) {
                    if (escapeWhitespaces && sp[k] == SPACE[0]) out.write(SPACE_SYMBOL) else out.write(sp[k].toInt())
                }
                isPrevSpace = sp[sp.size - 1] == SPACE[0]
            }
            pos += p.second
            if (!removeExtraWhitespaces) isPrevSpace = false
        }
        var bytes = out.toByteArray()
        // 去尾部空白
        if (removeExtraWhitespaces) {
            val space = if (escapeWhitespaces) SPACE_SYMBOL else SPACE
            var len = bytes.size
            while (len >= space.size && bytes.endsWithSlice(space, len)) len -= space.size
            if (len != bytes.size) bytes = bytes.copyOf(len)
        }
        return bytes
    }

    private fun addWs(out: ByteArrayOutputStream) {
        if (escapeWhitespaces) out.write(SPACE_SYMBOL) else out.write(' '.code)
    }

    /** Normalizer::NormalizePrefix：返回 (归一化后的替换串, 消费的输入字节数) */
    private fun prefix(src: ByteArray, pos: Int): Pair<ByteArray, Int> {
        val len = src.size - pos
        // 用户自定义片段原样放行（Normalizer::NormalizePrefix 里的 matcher_）
        val ud = matchUserDefined(src, pos)
        if (ud > 0) return src.copyOfRange(pos, pos + ud) to ud
        val t = trie
        if (t != null && t.isNotEmpty()) {
            // Darts::DoubleArray::commonPrefixSearch，取最长前缀
            var nodePos = 0
            var unit = t[0]
            nodePos = nodePos xor offset(unit)
            var matchLen = 0
            var value = 0
            for (i in 0 until len) {
                val b = src[pos + i].toInt() and 0xFF
                nodePos = nodePos xor b
                if (nodePos < 0 || nodePos >= t.size) break
                unit = t[nodePos]
                if (label(unit) != b) break
                nodePos = nodePos xor offset(unit)
                if (hasLeaf(unit)) {
                    if (nodePos < 0 || nodePos >= t.size) break
                    value = t[nodePos] and 0x7FFFFFFF
                    matchLen = i + 1
                }
            }
            if (matchLen > 0) {
                var end = value
                while (end < norm.size && norm[end].toInt() != 0) end++
                return norm.copyOfRange(value, end) to matchLen
            }
        }
        val mblen = minOf(MossTokenizer.oneCharLen(src[pos]), len)
        return if (isValidUtf8(src, pos, mblen)) src.copyOfRange(pos, pos + mblen) to mblen else REPLACEMENT to 1
    }

    private fun matchUserDefined(src: ByteArray, pos: Int): Int {
        var best = 0
        for (u in userDefined) {
            if (u.size <= best || pos + u.size > src.size) continue
            if (u.indices.all { src[pos + it] == u[it] }) best = u.size
        }
        return best
    }

    // DoubleArrayUnit 位布局（darts.h）
    private fun hasLeaf(unit: Int) = ((unit ushr 8) and 1) == 1
    private fun label(unit: Int) = unit and (0x80000000.toInt() or 0xFF)
    private fun offset(unit: Int) = (unit ushr 10) shl ((unit ushr 6) and 8)

    private fun ByteArray.endsWithSlice(s: ByteArray, endExclusive: Int): Boolean {
        if (endExclusive < s.size) return false
        for (i in s.indices) if (this[endExclusive - s.size + i] != s[i]) return false
        return true
    }

    /** string_util::IsValidDecodeUTF8：非法序列归一化为 U+FFFD 且只吞 1 字节 */
    private fun isValidUtf8(b: ByteArray, pos: Int, len: Int): Boolean {
        if (len == 1) return (b[pos].toInt() and 0xFF) < 0x80
        if (pos + len > b.size) return false
        val first = b[pos].toInt() and 0xFF
        var cp = 0
        for (i in 1 until len) {
            val c = b[pos + i].toInt() and 0xFF
            if (c and 0xC0 != 0x80) return false
            cp = (cp shl 6) or (c and 0x3F)
        }
        cp = cp or when (len) {
            2 -> (first and 0x1F) shl 6
            3 -> (first and 0x0F) shl 12
            else -> (first and 0x07) shl 18
        }
        val min = when (len) { 2 -> 0x80; 3 -> 0x800; else -> 0x10000 }
        return cp in min..0x10FFFF && cp !in 0xD800..0xDFFF && (len != 4 || first and 0x08 == 0) && (len != 3 || first and 0x10 == 0) && (len != 2 || first and 0x1E != 0)
    }

    companion object {
        private val SPACE = " ".toByteArray(Charsets.UTF_8)
        private val SPACE_SYMBOL = "▁".toByteArray(Charsets.UTF_8)
        // U+FFFD 替换字符（不是 U+FFFF）
        private val REPLACEMENT = "\uFFFD".toByteArray(Charsets.UTF_8)
    }
}