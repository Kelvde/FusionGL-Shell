package com.fusiongl.shell

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 启动前文件预检 —— Kotlin 只是薄壳，真正的检查在 Rust 核心（libfgl_core.so）。
 *
 * 为什么要预检：缺文件时直接拉 JVM 会黑屏几秒再秒退，容易误判成渲染问题。
 * 提前把「缺什么」摊在弹窗上，并落一份清单到 Download 方便排查。
 *
 * 分级：
 *  - critical：缺了必然起不来（版本 JSON/JAR、JRE、LWJGL 组件、java8 的 rt.jar/cacio）
 *  - warn：能跑但可能有怪问题（资源索引、natives、只有 rt.jar.pack）
 */
object LaunchPreflight {

    data class Report(
        val critical: List<String> = emptyList(),
        val warn: List<String> = emptyList(),
        val lines: List<String> = emptyList(),
    ) {
        // ok 只看致命项：warn 是"能跑但可能有问题"，不该拦截启动/弹修复框
        val ok: Boolean get() = critical.isEmpty()
        val canLaunch: Boolean get() = critical.isEmpty()
        val hasWarnings: Boolean get() = warn.isNotEmpty()
    }

    private const val GAME_ROOT = "/sdcard/MC实例"

    fun check(ctx: Context, instDir: File, instName: String): Report {
        // 运行时与 javaMajor 必须来自同一判定，否则 Cleanroom 本体（json 无
        // javaVersion）会被算成 javaMajor=8，Rust 端据此误查 rt.jar/cacio。
        // 两者都从 pickForLaunch 派生的 jreName 反推，保证一致。
        val jreName = runCatching { RuntimeInstaller.pickForLaunch(ctx, instDir) }
            .getOrDefault("jre8v16")
        val javaMajor = RuntimeInstaller.majorOf(jreName)

        val input = listOf(
            instDir.absolutePath,
            instName,
            ctx.filesDir.absolutePath,
            jreName,
            javaMajor.toString(),
            GAME_ROOT,
        ).joinToString("|")

        val raw = runCatching { FglNative.nativePreflight(input) }.getOrElse {
            return Report(critical = listOf("预检调用失败: ${it.message}"))
        }

        if (raw.startsWith("ERROR|")) {
            return Report(critical = listOf(raw.removePrefix("ERROR|")))
        }

        val report = runCatching {
            val o = JSONObject(raw)
            fun arr(k: String) = buildList {
                val a = o.optJSONArray(k) ?: return@buildList
                for (i in 0 until a.length()) a.optString(i)?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            Report(critical = arr("critical"), warn = arr("warn"), lines = arr("lines"))
        }.getOrElse {
            return Report(critical = listOf("预检结果解析失败: ${it.message}"))
        }

        // 落盘清单（Rust 不做 IO 写文件，避免核心层有副作用）
        runCatching {
            val out = File("/sdcard/Download/FusionGL-Launcher/preflight-$instName.txt")
            out.parentFile?.mkdirs()
            out.writeText(
                "实例: $instName\nJava: $javaMajor  运行时: $jreName\n\n" +
                    report.lines.joinToString("\n") +
                    "\n\ncritical: ${report.critical.size}  warn: ${report.warn.size}\n" +
                    report.critical.joinToString("") { "  ! $it\n" } +
                    report.warn.joinToString("") { "  ? $it\n" }
            )
        }

        return report
    }

    /** 给弹窗用的短摘要（手机屏幕窄，只列问题） */
    fun summary(r: Report): String {
        if (r.ok) return "文件检查通过 ✓"
        val sb = StringBuilder()
        if (r.critical.isNotEmpty()) {
            sb.append("缺少必需文件：\n")
            r.critical.take(6).forEach { sb.append("• ").append(it).append('\n') }
        }
        if (r.warn.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append("提示（不影响启动）：\n")
            r.warn.take(4).forEach { sb.append("• ").append(it).append('\n') }
        }
        return sb.toString().trimEnd()
    }
}
