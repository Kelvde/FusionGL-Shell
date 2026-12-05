package com.fusiongl.shell

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 进程死亡原因取证。
 *
 * Android 11（API 30）起系统记录每次进程退出原因，公开接口是
 * `ActivityManager.getHistoricalProcessExitReasons(packageName, id, maxNum)`。
 * （注意不是 getHistoricalProcessExitInfos —— 那是 @SystemApi，应用调不到）
 *
 * 能区分：
 *   REASON_SIGNALED       被信号杀死，status 就是信号号（9=SIGKILL、11=SIGSEGV…）
 *   REASON_LOW_MEMORY     LMK 内存不足
 *   REASON_ANR            无响应被杀
 *   REASON_CRASH_NATIVE   native 崩溃
 *   REASON_EXCESSIVE_RESOURCE_USAGE  资源占用过高（厂商管控常见）
 *   REASON_OTHER          其它（含省电/厂商冻结）
 */
object ExitReason {

    private const val OUT = "/sdcard/Download/FusionGL-Launcher/exit-reason.txt"

    private fun reasonName(r: Int): String = when (r) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF(自己调了exit)"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED(被信号杀死)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY(LMK内存不足)"
        ApplicationExitInfo.REASON_CRASH -> "CRASH(Java崩溃)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE(native崩溃)"
        ApplicationExitInfo.REASON_ANR -> "ANR(无响应)"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE(资源占用过高被系统杀)"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED(用户/系统请求结束)"
        ApplicationExitInfo.REASON_OTHER -> "OTHER(其它/厂商管控)"
        else -> "REASON_$r"
    }

    private fun signalName(sig: Int): String = when (sig) {
        1 -> "SIGHUP"; 2 -> "SIGINT"; 3 -> "SIGQUIT"; 4 -> "SIGILL"
        6 -> "SIGABRT"; 7 -> "SIGBUS"; 8 -> "SIGFPE"
        9 -> "SIGKILL(不可捕获=外部强杀)"
        11 -> "SIGSEGV"; 13 -> "SIGPIPE"; 15 -> "SIGTERM"
        else -> "SIG$sig"
    }

    private fun fetch(context: Context): List<ApplicationExitInfo> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return emptyList()
        return runCatching {
            am.getHistoricalProcessExitReasons(context.packageName, 0, 20)
        }.getOrDefault(emptyList())
    }

    /** 收集最近退出记录并落盘，返回给人看的文本。无论成功与否都会写文件。 */
    fun collect(context: Context): String {
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.append("===== 进程退出记录 ").append(fmt.format(Date())).append(" =====\n")

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            sb.append("系统版本过低（<API30），无法取证\n")
            write(sb)
            return sb.toString()
        }

        val infos = fetch(context)
        sb.append("条数: ").append(infos.size).append('\n')

        var n = 0
        for (info in infos) {
            if (n >= 12) break
            n++
            val ts = runCatching { info.timestamp }.getOrDefault(0L)
            val reason = runCatching { info.reason }.getOrDefault(-1)
            val status = runCatching { info.status }.getOrDefault(0)
            val desc = runCatching { info.description }.getOrNull().orEmpty()
            val rssMb = runCatching { info.rss }.getOrDefault(0L) / 1024 / 1024
            val pssMb = runCatching { info.pss }.getOrDefault(0L) / 1024 / 1024
            val importance = runCatching { info.importance }.getOrDefault(0)

            sb.append("--- ").append(fmt.format(Date(ts))).append('\n')
            sb.append("  reason : ").append(reasonName(reason)).append('\n')
            if (reason == ApplicationExitInfo.REASON_SIGNALED) {
                sb.append("  signal : ").append(status).append(" = ").append(signalName(status)).append('\n')
            } else {
                sb.append("  status : ").append(status).append('\n')
            }
            sb.append("  rss    : ").append(rssMb).append("MB  pss: ").append(pssMb).append("MB\n")
            sb.append("  import : ").append(importance).append('\n')
            if (desc.isNotBlank()) sb.append("  desc   : ").append(desc.take(600)).append('\n')
        }
        if (n == 0) sb.append("（没有本应用的退出记录）\n")

        write(sb)
        return sb.toString()
    }

    private fun write(sb: StringBuilder) {
        runCatching { File(OUT).writeText(sb.toString()) }
    }

    /** 最近一次退出原因（给 UI 一行摘要） */
    fun lastGameExitSummary(context: Context): String {
        val infos = fetch(context)
        val info = infos.firstOrNull() ?: return "无记录"
        val reason = runCatching { info.reason }.getOrDefault(-1)
        val status = runCatching { info.status }.getOrDefault(0)
        val rssMb = runCatching { info.rss }.getOrDefault(0L) / 1024 / 1024
        val r = if (reason == ApplicationExitInfo.REASON_SIGNALED)
            signalName(status) else reasonName(reason)
        return "$r · RSS ${rssMb}MB"
    }
}
