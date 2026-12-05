package com.fusiongl.shell.core.utils.logging

import java.io.File
import java.io.FileOutputStream

/**
 * 启动链日志：直接写外部文件（不依赖 native 日志桥，避免 UnsatisfiedLinkError）。
 * 输出到 /sdcard/Download/FusionGL-Launcher/game-log/launcher.log
 */
object Logger {
    private const val DIR = "/sdcard/Download/FusionGL-Launcher/game-log"
    @Volatile private var ready = false

    private fun ensure() {
        if (ready) return
        synchronized(this) {
            if (ready) return
            runCatching { File(DIR).mkdirs() }
            ready = true
        }
    }

    @JvmStatic fun info(tag: String, msg: String) = write("INFO", tag, msg)
    @JvmStatic fun debug(tag: String, msg: String) = write("DEBUG", tag, msg)
    @JvmStatic fun warning(tag: String, msg: String) = write("WARN", tag, msg)
    @JvmStatic fun warning(tag: String, msg: String, t: Throwable) =
        write("WARN", tag, "$msg\n${t.stackTraceToString()}")
    @JvmStatic fun error(tag: String, msg: String, t: Throwable? = null) =
        write("ERROR", tag, if (t != null) "$msg\n${t.stackTraceToString()}" else msg)

    private fun write(level: String, tag: String, msg: String) {
        ensure()
        val line = "[$level] $tag: $msg"
        android.util.Log.println(
            when (level) {
                "ERROR" -> android.util.Log.ERROR
                "WARN" -> android.util.Log.WARN
                "DEBUG" -> android.util.Log.DEBUG
                else -> android.util.Log.INFO
            }, "FGL", line)
        runCatching {
            FileOutputStream(File(DIR, "launcher.log"), true).use { fos ->
                fos.write((line + "\n").toByteArray())
                fos.flush()
            }
        }
    }
}
