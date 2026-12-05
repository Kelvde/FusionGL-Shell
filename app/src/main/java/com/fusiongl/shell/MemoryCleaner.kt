package com.fusiongl.shell

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.io.File

/**
 * 系统内存清理。
 *
 * 无 root 的 Android 上，第三方应用能真正"释放系统 RAM"的手段只有一个：
 * `ActivityManager.killBackgroundProcesses(pkg)` —— 杀掉**处于后台**的进程。
 * 前台/正在使用的应用不会被杀（系统会拒绝），所以不会误杀用户正在用的东西。
 *
 * 注意：Android 8+ 起 `getRunningAppProcesses()` 只返回本进程，
 * 所以这里退化为「遍历已安装的非系统应用逐个请求回收」——
 * 对没在跑的包是 no-op，代价只是几十毫秒。
 *
 * 顺带做两件不涉及系统的收尾：
 *   - 释放本进程堆（gc）
 *   - 清理磁盘垃圾（旧日志/崩溃报告/下载残留）——磁盘，不是内存
 */
object MemoryCleaner {

    data class Result(
        val availBeforeMb: Long,
        val availAfterMb: Long,
        val killedCount: Int,
        val skippedCount: Int = 0,
        val freedDiskBytes: Long,
        val details: List<String>,
    ) {
        val freedDiskMb: Long get() = freedDiskBytes / 1024 / 1024
        val gainedRamMb: Long get() = (availAfterMb - availBeforeMb).coerceAtLeast(0)
    }

    private const val SETTINGS_FILE = "/sdcard/MC实例/fusiongl_settings.json"

    /** 清理白名单：这些包的后台进程不会被回收（用户自己加的，比如聊天软件） */
    fun readWhitelist(): Set<String> = runCatching {
        val f = File(SETTINGS_FILE)
        if (!f.isFile) return emptySet<String>()
        val arr = org.json.JSONObject(f.readText()).optJSONArray("cleanWhitelist") ?: return emptySet()
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }.toSet()
    }.getOrDefault(emptySet())

    fun writeWhitelist(pkgs: Collection<String>) {
        runCatching {
            val f = File(SETTINGS_FILE)
            val obj = if (f.isFile) org.json.JSONObject(f.readText()) else org.json.JSONObject()
            val arr = org.json.JSONArray()
            pkgs.sorted().forEach { arr.put(it) }
            obj.put("cleanWhitelist", arr)
            f.writeText(obj.toString())
        }
    }

    /**
     * 绝对不能回收的包：
     *  - 自己
     *  - 渲染器插件（top.fusiongl.plugin，提供 libng_gl4es.so 等 native）
     *  - 用户白名单
     * 少了这一层会把渲染器进程杀掉，游戏直接起不来。
     */
    private fun protectedPackages(context: Context): Set<String> {
        val out = HashSet<String>()
        out.add(context.packageName)
        out.addAll(readWhitelist())
        val renderer = runCatching {
            val f = File(SETTINGS_FILE)
            if (!f.isFile) return@runCatching "top.fusiongl.plugin"
            org.json.JSONObject(f.readText()).optString("rendererPackage", "top.fusiongl.plugin")
        }.getOrDefault("top.fusiongl.plugin")
        if (renderer.isNotBlank()) out.add(renderer)
        return out
    }

    private fun isProtected(pkg: String, protected: Set<String>): Boolean =
        pkg in protected ||
            pkg.startsWith("top.fusiongl.plugin") ||
            pkg.startsWith("com.fusiongl.shell")

    fun availableRamMb(): Long = readMemInfo("MemAvailable:")
    fun totalRamMb(): Long = readMemInfo("MemTotal:")

    private fun readMemInfo(key: String): Long = runCatching {
        File("/proc/meminfo").readLines()
            .firstOrNull { it.startsWith(key) }
            ?.trim()?.split(Regex("\\s+"))?.getOrNull(1)?.toLong()?.div(1024) ?: 0L
    }.getOrDefault(0L)

    /**
     * 清系统内存：杀掉其它应用的后台进程。
     *
     * @param includeSystem 是否也请求回收系统应用（默认 false，只清用户装的第三方应用）
     */
    fun cleanSystemMemory(
        context: Context,
        includeSystem: Boolean = false,
        trace: (String) -> Unit = {},
    ): Result {
        val before = availableRamMb()
        val details = ArrayList<String>()

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val myPkg = context.packageName
        val white = readWhitelist()
        val protected = protectedPackages(context)
        var killed = 0
        var skipped = 0

        if (am != null) {
            // 1) 能拿到运行列表就先按运行列表来（省时间，也更准）
            val running = runCatching { am.runningAppProcesses }.getOrNull().orEmpty()
            val targets = LinkedHashSet<String>()
            running.forEach { p ->
                p.pkgList?.forEach { pkg ->
                    if (pkg != myPkg) targets.add(pkg)
                }
            }

            // 2) 运行列表拿不到别的应用时，退化为遍历已安装的非系统应用
            if (targets.isEmpty()) {
                runCatching {
                    val pm = context.packageManager
                    @Suppress("DEPRECATION")
                    val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                    apps.forEach { ai ->
                        if (ai.packageName == myPkg) return@forEach
                        val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        if (isSystem && !includeSystem) return@forEach
                        if (ai.packageName == "android") return@forEach
                        targets.add(ai.packageName)
                    }
                }.onFailure { trace("枚举应用失败: $it") }
            }

            targets.forEach { pkg ->
                if (isProtected(pkg, protected)) { skipped++; return@forEach }
                runCatching {
                    am.killBackgroundProcesses(pkg)
                    killed++
                }
            }
            details.add("请求回收 $killed 个应用的后台进程" + if (skipped > 0) "，跳过白名单 $skipped 个" else "")
        } else {
            details.add("拿不到 ActivityManager")
        }

        // 3) 顺带释放本进程堆（我们要启动游戏，自己也占着内存）
        runCatching {
            Runtime.getRuntime().gc()
            System.runFinalization()
            Runtime.getRuntime().gc()
        }

        val after = availableRamMb()
        trace("cleanSystemMemory: 可用 ${before}MB → ${after}MB, 请求回收 $killed 个应用")
        return Result(
            availBeforeMb = before,
            availAfterMb = after,
            killedCount = killed,
            skippedCount = skipped,
            freedDiskBytes = 0L,
            details = details,
        )
    }

    /**
     * 清磁盘垃圾（不是内存）。启动前用 light，手动点按钮用 deep。
     * 不碰存档 / mods / config / libraries。
     */
    fun cleanDisk(context: Context, deep: Boolean = true, trace: (String) -> Unit = {}): Long {
        var freed = 0L
        val details = ArrayList<String>()

        // 旧日志：保留最新 2 个
        File("/sdcard/MC实例/logs")
            .listFiles { f -> f.isFile && (f.name.endsWith(".log") || f.name.endsWith(".log.gz")) }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(2)
            ?.forEach { if (it.delete()) freed += it.length() }

        // 旧崩溃报告：保留最新 5 个
        // 审计修复：原来第二个路径硬编码了 "NovaEngineering-World-pack"，
        // 导致其它实例的 crash-reports 永远清不到。现在扫描所有实例。
        val crashDirs = mutableListOf(File("/sdcard/MC实例/crash-reports"))
        runCatching {
            File("/sdcard/MC实例/versions").listFiles()?.forEach { inst ->
                if (inst.isDirectory) crashDirs.add(File(inst, "crash-reports"))
            }
        }
        crashDirs.forEach { dir ->
            dir.listFiles { f -> f.isFile && f.name.startsWith("crash-") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(5)
                ?.forEach { if (it.delete()) freed += it.length() }
        }

        // 下载临时文件
        File("/sdcard/Download/FusionGL-Launcher").listFiles { f ->
            f.isFile && (f.name.endsWith(".part") || f.name.endsWith(".tmp"))
        }?.forEach { freed += it.length(); it.delete() }

        if (deep) {
            // App cache 里与游戏无关的临时文件（不动 LWJGL 解压目录，避免影响运行中的游戏）
            context.cacheDir?.listFiles()?.forEach { f ->
                if (f.name.startsWith("image_cache") || f.name.endsWith(".tmp")) {
                    freed += runCatching { if (f.isFile) f.length() else 0L }.getOrDefault(0L)
                    f.deleteRecursively()
                }
            }
            details.add("cache 临时文件")
        }

        trace("cleanDisk: 释放 ${freed / 1024 / 1024}MB, ${details.size} 类")
        return freed
    }

    /** 一行摘要，给 toast 用 */
    fun summary(r: Result): String {
        val wl = if (r.skippedCount > 0) "，跳过白名单 ${r.skippedCount} 个" else ""
        return "可用 ${r.availBeforeMb}→${r.availAfterMb}MB（+${r.gainedRamMb}MB）· 回收 ${r.killedCount} 个后台应用$wl"
    }
}
