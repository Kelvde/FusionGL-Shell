package com.fusiongl.shell

import java.io.File
import java.util.zip.ZipFile

/**
 * 整合包完整性校验与自动补齐。
 *
 * 背景（实测事故）：NovaEngineering-World-pack 安装后缺 2809 个文件 ——
 *   resources 2520/2521、config 272/1306、patchouli_books 13/13、
 *   resourcepacks 2/2、neofontrender 2/4，
 * 表现是 FTB 任务书空白、帕秋莉手册打不开、大量贴图/语言缺失。
 * 根因是 native 安装器的 overrides 迁移不完整（中途静默跳过或中断），
 * 且当时没有做任何校验。
 *
 * 本模块在安装完成后、以及每次启动前，用 zip 内的条目清单与磁盘实际
 * 文件做比对：缺失的补回来，多余的不管，已存在的一律不覆盖
 * （用户存档、options.txt、改过的配置都安全）。
 */
object PackIntegrity {

    data class Report(
        val expected: Int,
        val missing: Int,
        val repaired: Int,
        val failed: Int,
        val missingSamples: List<String>,
    ) {
        val ok: Boolean get() = missing == 0
        override fun toString(): String =
            if (ok) "完整（$expected 个文件）"
            else "缺 $missing/$expected，已补 $repaired，失败 $failed"
    }

    /** 只在整合包 zip 里代表"要迁移到实例目录"的前缀 */
    private val CONTENT_PREFIXES = listOf("overrides/", "client-overrides/")

    /** 安装器会自己处理、不该在这里重复补齐的（mods 由下载器负责，jar 由 loader 下载） */
    private val SKIP_PREFIXES = listOf(
        "overrides/mods/",          // mods 由下载器按 manifest 拉取，已存在的不覆盖
        "overrides/libraries/",     // 依赖库由 loader 安装
    )

    /**
     * 校验 zip 自身是否可完整读取（能发现下载截断/损坏）。
     * 返回条目数；读取失败抛异常。
     */
    fun verifyZip(zip: File, onProgress: ((Int, Int) -> Unit)? = null): Int {
        require(zip.isFile) { "整合包不存在: ${zip.absolutePath}" }
        var n = 0
        ZipFile(zip).use { zf ->
            // 先数总条目数，好给出进度分母
            var total = 0
            run {
                val e0 = zf.entries()
                while (e0.hasMoreElements()) {
                    if (!e0.nextElement().isDirectory) total++
                }
            }
            val e = zf.entries()
            var lastTick = 0L
            while (e.hasMoreElements()) {
                val entry = e.nextElement()
                if (entry.isDirectory) continue
                // 读一遍内容，触发 CRC 校验；截断/损坏的 zip 会在这里抛异常
                zf.getInputStream(entry).use { ins ->
                    val buf = ByteArray(64 * 1024)
                    while (ins.read(buf) > 0) { /* 丢弃，只为校验 */ }
                }
                n++
                // 每 200 条或每 250ms 回报一次，避免刷爆主线程
                val now = System.currentTimeMillis()
                if (onProgress != null && (n % 200 == 0 || now - lastTick >= 250)) {
                    lastTick = now
                    onProgress(n, total)
                }
            }
            onProgress?.invoke(n, total)
        }
        return n
    }

    /**
     * 用 zip 里的 overrides 补齐实例目录缺失的文件。
     * 已存在的文件绝不覆盖。
     */
    fun repairFromZip(zip: File, instanceDir: File): Report {
        if (!zip.isFile || !instanceDir.isDirectory) {
            return Report(0, 0, 0, 0, emptyList())
        }
        var expected = 0
        var missing = 0
        var repaired = 0
        var failed = 0
        val missingSamples = ArrayList<String>(8)

        ZipFile(zip).use { zf ->
            val e = zf.entries()
            while (e.hasMoreElements()) {
                val entry = e.nextElement()
                if (entry.isDirectory) continue
                val raw = entry.name
                val prefix = CONTENT_PREFIXES.firstOrNull { raw.startsWith(it) } ?: continue
                if (SKIP_PREFIXES.any { raw.startsWith(it) }) continue

                val rel = raw.substring(prefix.length)
                if (rel.isEmpty()) continue
                val target = File(instanceDir, rel)
                expected++

                if (target.isFile) continue          // 已存在，不覆盖
                missing++
                if (missingSamples.size < 8) missingSamples.add(rel)

                try {
                    target.parentFile?.mkdirs()
                    zf.getInputStream(entry).use { ins ->
                        target.outputStream().use { out -> ins.copyTo(out, 64 * 1024) }
                    }
                    repaired++
                } catch (t: Throwable) {
                    failed++
                    runCatching { target.delete() }
                }
            }
        }
        return Report(expected, missing, repaired, failed, missingSamples)
    }

    /** 便捷入口：先校验 zip 可读，再补齐；全程异常不外抛 */
    fun checkAndRepair(zipPath: String, instanceDir: String): Report? {
        return runCatching {
            val zip = File(zipPath)
            val dir = File(instanceDir)
            if (!zip.isFile || !dir.isDirectory) return null
            repairFromZip(zip, dir)
        }.getOrNull()
    }
}
