package com.fusiongl.shell

import java.io.File

/** 一个可被识别的 Minecraft 实例 */
data class McInstance(
    val name: String,
    val dir: File,
    val versionName: String?,
    val source: String
) : java.io.Serializable

/**
 * 外部实例扫描：不创建私有目录，只读 /sdcard 上已有的实例。
 * 识别 FCL / Pojav / 官方 .minecraft 等启动器布局。
 */
object InstanceScanner {

    private const val EXTERNAL = "/sdcard"

    /** 已知启动器的实例根目录特征 */
    private data class Layout(val source: String, val paths: List<String>)

    private val layouts = listOf(
        Layout("共享目录", listOf("MC实例", "Minecraft", "games/Minecraft")),
        Layout("FCL", listOf("Android/data/com.tungsten.fcl/files/.minecraft", "games/FCL/.minecraft", "FCL/.minecraft")),
        Layout("Pojav", listOf("Android/data/net.kdt.pojavlaunch/files/.minecraft", "PojavLauncher/.minecraft")),
        Layout("Legacy", listOf("Android/data/com.fusiongl.shell.core/files/.minecraft")),
        Layout("官方", listOf("Android/data/com.mojang.minecraftpe/files/.minecraft", ".minecraft"))
    )

    /** 扫描所有可识别实例 */
    fun scan(): List<McInstance> {
        val root = File(EXTERNAL)
        if (!root.isDirectory) return emptyList()
        val result = LinkedHashMap<String, McInstance>()

        for (layout in layouts) {
            for (rel in layout.paths) {
                val base = File(root, rel)
                if (!base.isDirectory) continue
                collectFromMinecraftRoot(base, layout.source, result)
            }
        }
        return result.values.toList().sortedBy { it.name.lowercase() }
    }

    /** 从某个 .minecraft 根目录收集版本实例 */
    private fun collectFromMinecraftRoot(
        base: File,
        source: String,
        out: LinkedHashMap<String, McInstance>
    ) {
        val versionsDir = File(base, "versions")
        if (versionsDir.isDirectory) {
            versionsDir.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
                val json = File(dir, "${dir.name}.json")
                if (json.isFile) {
                    val key = "${dir.absolutePath}"
                    out.putIfAbsent(
                        key,
                        McInstance(dir.name, dir, dir.name, "$source · versions")
                    )
                }
            }
        }
        // 版本隔离的实例（FCL 的 gameDir 布局）
        val gameDirs = listOf(File(base, "game"), File(base, "instances"), base)
        gameDirs.forEach { gd ->
            if (!gd.isDirectory) return@forEach
            gd.listFiles()?.filter { it.isDirectory }?.forEach { inst ->
                if (File(inst, "version.json").isFile || File(inst, "instance.cfg").isFile) {
                    out.putIfAbsent(
                        inst.absolutePath,
                        McInstance(inst.name, inst, null, "$source · instance")
                    )
                }
            }
        }
    }
}
