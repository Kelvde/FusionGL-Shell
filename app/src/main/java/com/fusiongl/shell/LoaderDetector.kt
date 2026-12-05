package com.fusiongl.shell

import java.io.File

/**
 * 启动器类型检测。
 *
 * Cleanroom / Forge / Fabric / Quilt / OptiFine / NeoForge / Vanilla / 1.7.10-Java17+
 * 的启动链、classloader、native hook 需求都不同。启动时检测一次，全链路按类型走对应配置，
 * 不再到处用 isCleanroom 散落判断。
 */
enum class LoaderKind {
    CLEANROOM,   // top.outlands.foundation.boot.Foundation（1.12.2 Cleanroom）
    FORGE,       // cpw.mods / net.minecraftforge（1.7.10 / 1.12.2 / 1.20+）
    NEOFORGE,
    FABRIC,
    QUILT,       // org.quiltmc:quilt-loader（Fabric 的分支，启动形态类似）
    OPTIFINE,    // optifine:OptiFine 独立版（launchwrapper + tweakClass，无 Forge 库）
    LEGACY_17_JAVA17, // 1.7.10 + lwjgl3ify（GTNH 等），实际跑 Java17+/RFB 特殊链
    VANILLA,
    UNKNOWN;

    /** 是否需要我们手动 RegisterNatives 到 GLFW（lwjgl3ify/GTNH/标准 Forge 需要） */
    val needsManualGlfwNatives: Boolean get() = this != CLEANROOM

    /** 是否允许 MioLibPatcher javaagent（Cleanroom 自定义 classloader 下会冲突） */
    val allowMioLibPatcher: Boolean get() = this != CLEANROOM

    /** 是否默认关闭 hookExec / lwjgl dlopen hook（Cleanroom 下 RegisterNatives 冲突） */
    val skipNativeHooks: Boolean get() = this == CLEANROOM

    /** 原生侧环境变量值（C 层读它决定 hook 行为，替代原来的 hack 判断） */
    val nativeFlag: String get() = if (skipNativeHooks) "1" else "0"
}

object LoaderDetector {

    /** 从实例目录检测加载器类型：读实例 json + 继承链 */
    fun detect(instDir: File): LoaderKind {
        val visited = HashSet<String>()
        var dir = instDir
        // 沿 inheritsFrom 走继承链，最多 10 层
        repeat(10) {
            // 只认 <目录名>.json，绝不抓目录里随便一个 json
            // （GTNH 目录里有 MeteoriteLootTable.json 这种资源 json，会误判）
            val jsonName = File(dir, "${dir.name}.json").takeIf { it.isFile }
                ?: return@repeat
            val text = runCatching { jsonName.readText() }.getOrElse { return@repeat }
            if (!visited.add(dir.absolutePath)) return@repeat
            val mainClass = Regex("\"mainClass\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1) ?: ""
            val inherits = Regex("\"inheritsFrom\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1) ?: ""
            // 库名列表：很多加载器（尤其 NeoForge）mainClass 复用 BootstrapLauncher，
            // 仅看 mainClass 会误判，必须结合 libraries 判断。
            val libNames = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"")
                .findAll(text).map { it.groupValues[1] }.joinToString(" ").lowercase()

            // Cleanroom 的 Foundation 主类是最明确的标志；
            // 库名 com.cleanroommc:* 是第二标志（改名实例/继承子包目录名可能不含
            // cleanroom，只能靠库名识别，漏判会让 Cleanroom 专用修复失效）。
            if (mainClass.contains("outlands.foundation", true) ||
                mainClass.contains("cleanroom", true) ||
                dir.name.contains("cleanroom", true) ||
                libNames.contains("com.cleanroommc") ||
                libNames.contains("cleanroommc")
            ) return LoaderKind.CLEANROOM
            // NeoForge：mainClass 常是 BootstrapLauncher，与 Forge 1.20+ 相同，
            // 靠 libraries 的 net.neoforged.* / 目录名区分，必须排在 FORGE 之前。
            if (mainClass.contains("neoforge", true) ||
                libNames.contains("neoforged") ||
                dir.name.contains("neoforge", true)
            ) return LoaderKind.NEOFORGE
            // Quilt：Fabric 分支，库名 org.quiltmc:quilt-loader，
            // 必须排在 FABRIC 之前（部分 Quilt 实例仍带 fabric 兼容库）。
            if (mainClass.contains("quilt", true) ||
                libNames.contains("quilt-loader") ||
                libNames.contains("org.quiltmc")
            ) return LoaderKind.QUILT
            if (mainClass.contains("fabric", true) ||
                libNames.contains("fabric-loader")
            ) return LoaderKind.FABRIC
            // OptiFine 独立版：库里有 optifine、mainClass 是 launchwrapper，
            // 但没有 net.minecraftforge —— 不能当成 Forge。必须在 FORGE 之前判。
            if (libNames.contains("optifine") &&
                !libNames.contains("minecraftforge") &&
                !libNames.contains("neoforged")
            ) return LoaderKind.OPTIFINE
            // 1.7.10 + lwjgl3ify（GTNH 等）：pickVersion 会强制 jre21，
            // 必须走 RetroFuturaBootstrap / LWJGL3.4 这条特殊链。
            // 单独成类，防止后续针对普通 Forge 的优化误伤它。排在 FORGE 之前。
            if (isLegacy17Modded(instDir)) return LoaderKind.LEGACY_17_JAVA17
            // Forge：1.7.10 用 launchwrapper，1.20+ 用 BootstrapLauncher。
            // launchwrapper 也用于 OptiFine/LiteLoader 独立版，故上面先排除它们。
            if (mainClass.contains("forge", true) ||
                mainClass.contains("bootstraplauncher", true) ||
                mainClass.contains("launchwrapper", true) ||
                libNames.contains("minecraftforge")
            ) return LoaderKind.FORGE

            if (inherits.isBlank()) return@repeat
            val parent = File(dir.parentFile, inherits)
            if (!parent.exists()) return@repeat
            dir = parent
        }
        return LoaderKind.VANILLA
    }

    /**
     * 是否为 1.7.10 + lwjgl3ify 的整合包（GTNH 等）。
     *
     * 判据必须同时满足两点，且都不能依赖目录名（GTNH 目录名不含 1.7.10）：
     *  1. libs 里有 forge:1.7.10（MC 主版本 1.7.10 的权威标志，在 json 库名里，
     *     不依赖目录名，也不依赖运行时 JRE）。沿继承链收集，父 json 也算。
     *  2. 实例 mods 下有 lwjgl3ify*.jar（1.7.10 专属兼容层）。
     * 满足时 pickVersion 必选 jre21（Java17+），启动走 RFB/LWJGL3.4 特殊链。
     */
    private fun isLegacy17Modded(instDir: File): Boolean {
        // 1) 必须有 lwjgl3ify（1.7.10 专属兼容层）
        val hasLwjgl3ify = File(instDir, "mods").listFiles()
            ?.any { it.name.startsWith("lwjgl3ify", true) } == true
        if (!hasLwjgl3ify) return false
        // 2) 沿继承链找 forge:1.7.10 库名，确认 MC 主版本是 1.7.10（不靠目录名）
        val visited = HashSet<String>()
        var dir = instDir
        repeat(10) {
            val j = File(dir, "${dir.name}.json").takeIf { it.isFile } ?: return@repeat
            if (!visited.add(dir.absolutePath)) return@repeat
            val text = runCatching { j.readText() }.getOrElse { return@repeat }
            val libs = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"")
                .findAll(text).map { it.groupValues[1] }.joinToString(" ").lowercase()
            if (libs.contains("forge:1.7.10") || libs.contains("forge-1.7.10")) return true
            val inh = Regex("\"inheritsFrom\"\\s*:\\s*\"([^\"]+)\"")
                .find(text)?.groupValues?.get(1) ?: ""
            if (inh.isBlank()) return@repeat
            val parent = File(dir.parentFile, inh)
            if (!parent.exists()) return@repeat
            dir = parent
        }
        return false
    }
}
