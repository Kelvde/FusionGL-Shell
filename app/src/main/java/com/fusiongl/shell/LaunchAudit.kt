package com.fusiongl.shell

import java.io.File

/**
 * 启动前审计与修复（按加载器类型隔离）。
 *
 * 设计原则：
 * 1. 所有"兼容性修复"只在 CLEANROOM 实例上执行；其它加载器完全不动。
 * 2. 每个检查项独立、幂等：修一次后第二次检查不再报问题。
 * 3. 只操作实例自己的 config 目录，绝不碰全局或其它实例。
 */
data class AuditResult(val changed: Boolean = false, val messages: List<String> = emptyList())

object LaunchAudit {

    /** 对整个实例做启动前审计；loaderKind 决定哪些规则生效 */
    fun audit(gameRoot: File, instDir: File, kind: LoaderKind): AuditResult {
        val msgs = mutableListOf<String>()

        // 1) 所有 mod 冲突修正：仅限 Cleanroom
        if (kind == LoaderKind.CLEANROOM) {
            msgs += auditCleanroomMods(instDir)
        }

        // 2) 补齐包内自带 mod：仅限从 zip 安装的整合包（有 source_zip.txt）
        val srcZip = File(instDir, "source_zip.txt")
        if (srcZip.isFile) {
            val zp = srcZip.readText().trim()
            if (File(zp).isFile) {
                val added = runCatching {
                    FglNative.nativeRestorePackMods("$zp|${File(instDir, "mods").absolutePath}")
                }.getOrDefault("OK|补齐 0 个")
                if (added.startsWith("OK") && !added.contains("补齐 0 个"))
                    msgs += "补齐包内模组: ${added.removePrefix("OK|")}"
            }
        }

        // 3) 损坏 jar 修复（所有加载器通用，但只修真正损坏的）
        val repair = runCatching {
            FglNative.nativeRepairCorruptJars(gameRoot.absolutePath)
        }.getOrDefault("OK|修复 0 个，失败 0 个")
        if (repair.startsWith("OK") && !repair.contains("修复 0 个"))
            msgs += repair.removePrefix("OK|")

        return AuditResult(msgs.isNotEmpty(), msgs)
    }

    /** Cleanroom 专属的 mod 冲突修正：每个都是幂等的 */
    private fun auditCleanroomMods(instDir: File): List<String> {
        val msgs = mutableListOf<String>()
        val config = File(instDir, "config")

        // 关闭一行布尔配置（正则锚定行首，幂等）
        fun disableBool(file: File, key: String, label: String) {
            if (!file.isFile) return
            runCatching {
                val t = file.readText()
                val re = Regex("""(?m)^(\s*(?:B:)?)?${Regex.escape(key)}\s*=\s*true\s*$""")
                if (re.containsMatchIn(t)) {
                    file.writeText(re.replace(t) { m -> m.value.replace("= true", "= false").replace("=true", "=false") })
                    msgs += label
                }
            }
        }

        disableBool(File(config, "loliasm.cfg"), "resourceLocationCanonicalization", "已关闭 Chibi ResourceLocation 规范化")
        disableBool(File(config, "vintagefix.properties"), "mixin.dynamic_resources", "已关闭 VintageFix dynamic_resources")
        disableBool(File(config, "stellar_core.cfg"), "ResourceLocationCanonicalization", "已关闭 StellarCore ResourceLocation 规范化")
        disableBool(File(config, "neofontrender-mixins.toml"), "MixinGuiTextFieldChatCharacters", "已关闭 neofontrender GuiTextField mixin")
        return msgs
    }
}
