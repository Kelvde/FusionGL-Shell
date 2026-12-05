package com.fusiongl.shell

import android.util.Log
import java.io.File

/**
 * P3 + P7 修复：统一安全 IO。
 *
 * P3：readText() 无大小检查 —— MC 的 latest.log 可达几十 MB，一次性读入会 OOM。
 * P7：writeText() 无异常保护 —— 磁盘满 / 权限不足直接崩。
 */
object SafeIO {
    private const val TAG = "FGLSafeIO"
    /** 单文件读入上限：4MB。超过只读头尾各 512KB（足够匹配崩溃关键字）。 */
    private const val MAX_FULL_READ = 4L * 1024 * 1024
    private const val TAIL_READ = 512 * 1024

    /**
     * 安全读取文本。文件过大时只返回「头部 512KB + 尾部 512KB」，
     * 中间用省略标记连起来——足够做关键字匹配，又不会 OOM。
     */
    fun readTextSafe(file: File): String? {
        if (!file.isFile) return null
        return runCatching {
            val len = file.length()
            if (len <= MAX_FULL_READ) return@runCatching file.readText()
            val head = StringBuilder()
            file.inputStream().use { ins ->
                val buf = ByteArray(TAIL_READ)
                var read = 0
                while (read < TAIL_READ) {
                    val n = ins.read(buf, read, TAIL_READ - read)
                    if (n < 0) break
                    read += n
                }
                head.append(String(buf, 0, read, Charsets.UTF_8))
            }
            val tail = StringBuilder()
            java.io.RandomAccessFile(file, "r").use { raf ->
                val start = (len - TAIL_READ).coerceAtLeast(0)
                raf.seek(start)
                val buf = ByteArray((len - start).toInt())
                raf.readFully(buf)
                tail.append(String(buf, Charsets.UTF_8))
            }
            "$head\n…[中间省略 ${(len - TAIL_READ * 2) / 1024}KB]…\n$tail"
        }.onFailure { Log.w(TAG, "读取失败 ${file.name}: ${it.message}") }.getOrNull()
    }

    /** 安全写文本，失败返回 false（不抛异常） */
    fun writeTextSafe(file: File, content: String): Boolean = runCatching {
        file.parentFile?.mkdirs()
        file.writeText(content)
        true
    }.onFailure { Log.w(TAG, "写入失败 ${file.name}: ${it.message}") }.getOrDefault(false)

    /** 安全写字节 */
    fun writeBytesSafe(file: File, bytes: ByteArray): Boolean = runCatching {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        true
    }.onFailure { Log.w(TAG, "写入失败 ${file.name}: ${it.message}") }.getOrDefault(false)
}
