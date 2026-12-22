package com.yousheng.live.engine.model

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.PushbackInputStream

/**
 * 解 sherpa-onnx 官方发布的模型归档（tar.bz2，兼容 tar.gz / tar）。
 * 拒绝 .. 与绝对路径（zip-slip）、跳过链接与设备文件、限制解压总量；
 * 解出来若只有一个顶层目录就返回它 —— 等于去掉归档自带的 sherpa-onnx-xxx/ 这一层，引擎目录只认目录名 + 必需文件。
 */
object ModelArchive {
    class ArchiveException(message: String) : Exception(message)

    fun extract(archive: File, into: File, maxBytes: Long = 2L shl 30, onProgress: (written: Long) -> Unit = {}): File {
        into.mkdirs()
        val root = into.canonicalFile
        var written = 0L
        archive.inputStream().use { raw ->
            val push = PushbackInputStream(raw, 4)
            val head = ByteArray(3)
            val n = push.read(head)
            if (n > 0) push.unread(head, 0, n)
            val tar: InputStream = when {
                // 解压器内部大量单字节 read，必须先缓冲，否则每个字节都是一次系统调用（实测慢 10 倍以上）
                n >= 3 && head[0] == 'B'.code.toByte() && head[1] == 'Z'.code.toByte() && head[2] == 'h'.code.toByte() -> BZip2CompressorInputStream(BufferedInputStream(push, 1 shl 18))
                n >= 2 && head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte() -> GzipCompressorInputStream(BufferedInputStream(push, 1 shl 18))
                else -> push
            }
            TarArchiveInputStream(tar.buffered(1 shl 16)).use { t ->
                while (true) {
                    val e = t.nextTarEntry ?: break
                    val name = e.name.replace('\\', '/').removePrefix("./").trimEnd('/')
                    val safe = name.isNotEmpty() && !name.startsWith("/") && name.split('/').none { it == ".." }
                    val target = File(into, name)
                    if (!safe || !target.canonicalPath.startsWith(root.path + File.separator)) {
                        if (!e.isDirectory) throw ArchiveException("归档里有不安全的路径：${e.name}")
                        continue
                    }
                    if (e.isDirectory) { target.mkdirs(); continue }
                    if (!e.isFile) continue // 链接 / 设备文件：模型归档不该有，有也不要
                    if (written + e.size > maxBytes) throw ArchiveException("归档解压后超过 ${maxBytes shr 20} MB 上限")
                    target.parentFile?.mkdirs()
                    // 边解边报进度（每满 1 MB 一次）：大模型单个文件就上百 MB，只在条目结束时报会让页面长时间停在同一个百分比
                    val buf = ByteArray(1 shl 16)
                    target.outputStream().buffered(1 shl 16).use { out ->
                        var done = 0L
                        var nextReport = 1L shl 20
                        while (true) {
                            val n = t.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            if (done >= nextReport) { onProgress(written + done); nextReport += 1L shl 20 }
                        }
                        written += done
                    }
                    onProgress(written)
                }
            }
        }
        val children = into.listFiles().orEmpty()
        return if (children.size == 1 && children[0].isDirectory) children[0] else into
    }
}
