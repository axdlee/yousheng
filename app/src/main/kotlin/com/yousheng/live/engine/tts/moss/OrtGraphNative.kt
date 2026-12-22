package com.yousheng.live.engine.tts.moss

/**
 * ys_ort 里 MOSS 多图推理的 JNI 桥（app/src/main/cpp/moss.c）。
 * 张量类型值沿用 ONNX 枚举：FLOAT=1、INT32=6；上一轮输出留在原生侧，下一步用 passThrough 索引直通。
 */
internal object OrtGraphNative {
    init { System.loadLibrary("ys_ort") }

    external fun create(threads: Int): Long
    external fun load(g: Long, name: String, path: String)
    external fun releaseGraph(g: Long, name: String)
    /** inData[i] 在 passThrough[i] >= 0 时忽略（可传空数组）；输出留在原生侧 */
    external fun run(
        g: Long, name: String, inNames: Array<String>, inTypes: IntArray, inShapes: Array<IntArray>, inData: Array<Any>,
        passThrough: IntArray, outNames: Array<String>,
    )
    external fun adopt(g: Long, to: String, from: String)
    external fun outShape(g: Long, name: String, idx: Int): IntArray
    external fun outType(g: Long, name: String, idx: Int): Int
    external fun outInts(g: Long, name: String, idx: Int): IntArray
    external fun outFloats(g: Long, name: String, idx: Int): FloatArray
    external fun lastStep(g: Long, name: String, idx: Int): FloatArray
    /** int32 / int64 标量（如 audio_lengths），失败返回 -1 */
    external fun outScalarInt(g: Long, name: String, idx: Int): Int
    external fun close(g: Long)

    const val FLOAT = 1
    const val INT32 = 6
}