package com.fusiongl.shell.core

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.io.File

/**
 * Minecraft 启动参数组装。
 *
 * 依据公开的 Minecraft 版本 JSON 格式独立实现（`inheritsFrom` 继承链已由 Rust 侧合并）：
 *   - `libraries`：按 `rules` 过滤，解析 `downloads.artifact.path` 或 maven 坐标，
 *     `natives` 项不参与 classpath。
 *   - `arguments.jvm` / `arguments.game`：展开 `${}` 占位符。
 *   - 旧格式（1.12 及更早）没有 `arguments`，改用 `minecraftArguments` 字符串。
 *
 * 这里不依赖任何第三方启动器的代码，只依赖 Minecraft 自己公开的版本描述格式。
 */
object LaunchSpec {

    private val gson = Gson()

    /** 版本 JSON 的最小模型 */
    data class VersionJson(
        val id: String? = null,
        val mainClass: String? = null,
        val inheritsFrom: String? = null,
        val type: String? = null,
        val assets: String? = null,
        val minecraftArguments: String? = null,
        val libraries: List<Library>? = null,
        val arguments: Arguments? = null,
        val javaVersion: JavaVersion? = null,
        val assetIndex: AssetIndex? = null
    )

    data class JavaVersion(val component: String? = null, val majorVersion: Int = 0)

    data class AssetIndex(val id: String? = null, val sha1: String? = null)

    data class Arguments(
        val game: List<Any>? = null,
        val jvm: List<Any>? = null
    )

    data class Library(
        val name: String? = null,
        val url: String? = null,
        val rules: List<Rule>? = null,
        val natives: Map<String, String>? = null,
        val extract: Extract? = null,
        val downloads: Downloads? = null
    ) {
        val isNative: Boolean get() = natives != null && natives.isNotEmpty()
    }

    data class Downloads(val artifact: Artifact? = null, val classifiers: Map<String, Artifact>? = null)

    data class Artifact(val path: String? = null, val url: String? = null, val size: Long = 0)

    data class Extract(val exclude: List<String>? = null)

    data class Rule(val action: String? = null, val os: OsRule? = null, val features: Map<String, Boolean>? = null)

    data class OsRule(
        val name: String? = null,
        val version: String? = null,
        val arch: String? = null
    )

    /** 解析结果 */
    data class Result(
        val args: List<String>,
        val mainClass: String,
        val clientJar: File?,
        val version: VersionJson
    )

    /** 组装完整参数（含 `-cp` 与 mainClass，但不含调用方追加的 -D 前缀参数） */
    fun build(
        instanceDir: File,
        gameRoot: File,
        manifestJson: String,
        auth: AuthInfo,
        javaMajor: Int,
        lwjglVersion: Int,
        extraClasspath: List<String> = emptyList()
    ): Result {
        val v = gson.fromJson(manifestJson, VersionJson::class.java)
            ?: throw IllegalArgumentException("版本 JSON 解析失败")

        val libHome = File(gameRoot, "libraries")
        val clientJar = File(instanceDir, "${instanceDir.name}.jar").takeIf { it.isFile }
            ?: v.inheritsFrom?.let { inh ->
                File(gameRoot, "versions/$inh/$inh.jar").takeIf { it.isFile }
            }

        // ---- classpath ----
        val classpath = ArrayList<String>()
        // 启动器自带的 LWJGL / 包装器 jar 不在版本 JSON 里，需要显式加入
        extraClasspath.filter { File(it).isFile }.forEach { classpath.add(it) }
        for (lib in v.libraries ?: emptyList()) {
            if (!rulesAllow(lib.rules)) continue
            if (lib.isNative) continue                       // natives 不进 classpath
            val rel = artifactPath(lib) ?: continue
            val f = File(libHome, rel)
            if (f.isFile) classpath.add(f.absolutePath)
        }
        if (clientJar != null) classpath.add(clientJar.absolutePath)

        // ---- 占位符 ----
        val vars = mapOf(
            "auth_player_name" to auth.username,
            "version_name" to instanceDir.name,
            "game_directory" to instanceDir.absolutePath,
            "assets_root" to File(gameRoot, "assets").absolutePath,
            "assets_index_name" to (v.assetIndex?.id ?: v.assets ?: "legacy"),
            "auth_uuid" to auth.uuid,
            "auth_access_token" to auth.accessToken,
            "auth_session" to "token:${auth.accessToken}:${auth.uuid}",
            "user_type" to auth.userType,
            "version_type" to (v.type ?: "release"),
            "user_properties" to "{}",
            "clientid" to auth.clientId,
            "auth_xuid" to auth.xuid,
            "library_directory" to libHome.absolutePath,
            "classpath_separator" to File.pathSeparator,
            "resolution_width" to auth.width.toString(),
            "resolution_height" to auth.height.toString(),
            "natives_directory" to auth.nativesDir,
            // 版本 JSON 的 arguments.jvm 里会用 ${classpath}，必须由我们替换
            "classpath" to classpath.joinToString(File.pathSeparator),
            "launcher_name" to "FusionGL",
            "launcher_version" to "1"
        )

        val out = ArrayList<String>()

        // ---- JVM 参数 ----
        val jvmArgs = expand(v.arguments?.jvm, vars)
        out.addAll(jvmArgs)

        // ---- classpath（若 JSON 里已通过 ${classpath} 指定则不重复添加）----
        if (classpath.isNotEmpty() && !jvmArgs.contains("-cp")) {
            out.add("-cp")
            out.add(classpath.joinToString(File.pathSeparator))
        }

        // ---- 主类 ----
        val main = v.mainClass ?: throw IllegalArgumentException("版本 JSON 缺少 mainClass")
        out.add(main)

        // ---- 游戏参数 ----
        val gameArgs: List<String> = when {
            !v.arguments?.game.isNullOrEmpty() -> expand(v.arguments?.game, vars)
            !v.minecraftArguments.isNullOrBlank() -> splitLegacy(v.minecraftArguments, vars)
            else -> emptyList()
        }
        out.addAll(gameArgs)

        return Result(out, main, clientJar, v)
    }

    // ---------------- 内部实现 ----------------

    /** 展开 `arguments` 数组：字符串做占位符替换，对象按 rules 判断是否保留 */
    private fun expand(list: List<Any>?, vars: Map<String, String>): List<String> {
        if (list == null) return emptyList()
        val res = ArrayList<String>()
        for (item in list) {
            when (item) {
                is String -> res.add(substitute(item, vars))
                is Map<*, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    val m = item as Map<String, Any?>
                    val rules = gson.fromJson(gson.toJson(m["rules"]),
                        Array<Rule>::class.java)?.toList()
                    if (!rulesAllow(rules)) continue
                    when (val val_ = m["value"]) {
                        is String -> res.add(substitute(val_, vars))
                        is List<*> -> val_.forEach { if (it is String) res.add(substitute(it, vars)) }
                    }
                }
            }
        }
        return res
    }

    /** 旧格式：`minecraftArguments` 是一整串 */
    private fun splitLegacy(raw: String, vars: Map<String, String>): List<String> =
        raw.trim().split(Regex("\\s+")).map { substitute(it, vars) }

    private fun substitute(s: String, vars: Map<String, String>): String {
        var r = s
        for ((k, v) in vars) r = r.replace("\${$k}", v)
        return r
    }

    /**
     * 规则求值：从「不允许」开始，按顺序应用 allow/disallow。
     * 没有 rules 表示允许。
     */
    fun rulesAllow(rules: List<Rule>?): Boolean {
        if (rules.isNullOrEmpty()) return true
        var allowed = false
        for (r in rules) {
            val matches = ruleMatches(r)
            if (!matches) continue
            allowed = (r.action ?: "allow") == "allow"
        }
        return allowed
    }

    private fun ruleMatches(r: Rule): Boolean {
        // OS 条件
        val os = r.os
        if (os != null) {
            val name = os.name
            if (name != null && name != "linux") return false
            val arch = os.arch
            if (arch != null && arch != "aarch64" && arch != "arm64") return false
            val ver = os.version
            if (ver != null) {
                val m = Regex("\\^(.+)").find(ver)
                if (m != null) {
                    // ^ 表示「以此开头」
                    if (!"Android-16".startsWith(m.groupValues[1])) return false
                }
            }
        }
        // features 条件（本项目不开 demo / custom resolution）
        val feats = r.features
        if (feats != null) {
            for ((k, v) in feats) {
                val actual = when (k) {
                    "is_demo_user" -> false
                    "has_custom_resolution" -> false
                    "has_quick_plays_support" -> false
                    "is_quick_play_singleplayer" -> false
                    "is_quick_play_multiplayer" -> false
                    "is_quick_play_realms" -> false
                    else -> false
                }
                if (actual != v) return false
            }
        }
        return true
    }

    /**
     * 库在 `libraries/` 下的相对路径。
     * 优先用 `downloads.artifact.path`；没有就按 maven 坐标推导。
     */
    fun artifactPath(lib: Library): String? {
        lib.downloads?.artifact?.path?.let { if (it.isNotBlank()) return it }
        val name = lib.name ?: return null
        val parts = name.split(":")
        if (parts.size < 3) return null
        val group = parts[0].replace('.', '/')
        val artifact = parts[1]
        val version = parts[2]
        val classifier = if (parts.size > 3) "-${parts[3]}" else ""
        return "$group/$artifact/$version/$artifact-$version$classifier.jar"
    }

    /** 调用方需要提供给占位符的信息 */
    data class AuthInfo(
        val username: String,
        val uuid: String,
        val accessToken: String,
        val userType: String = "msa",
        val clientId: String = "",
        val xuid: String = "",
        val nativesDir: String = "",
        val width: Int = 0,
        val height: Int = 0
    )
}
