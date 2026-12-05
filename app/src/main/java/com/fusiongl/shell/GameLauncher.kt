package com.fusiongl.shell

import org.json.JSONObject
import java.io.File

/**
 * 游戏启动参数组装。
 *
 * 架构参考 PojavLauncher (JREUtils)，
 * 用 Kotlin 重写实现。致谢见项目根目录 ACKNOWLEDGEMENTS.md。
 */
object GameLauncher {

    /** 库过滤（参考 filterLibrary：org.lwjgl 等由启动器自带组件提供） */
    private fun isFiltered(name: String): Boolean =
        name.contains("org.lwjgl") || name.contains("jinput-platform") ||
            name.contains("twitch-platform")

    /** group:artifact:version[:classifier] -> 路径（参考 artifactToPath） */
    private fun artifactToPath(name: String, isNative: Boolean = false): String? {
        val parts = name.split(":")
        if (parts.size < 3) return null
        val group = parts[0].replace('.', '/')
        val artifact = parts[1]
        val version = parts[2]
        val classifier = if (parts.size > 3) "-${parts[3]}" else ""
        return "$group/$artifact/$version/$artifact-$version$classifier.jar"
    }

    /**
     * 组装完整 JVM + 游戏参数（不含 argv[0]）
     * @param lwjglDir 启动器自带的 LWJGL 组件目录
     */
    fun buildArgs(
        instance: McInstance,
        gameRoot: File,
        lwjglDir: File?,
        rendererSo: File?,
        nativesDir: String,
        jsonFile: File
    ): Array<String> {
        val versionDir = instance.dir
        val json = JSONObject(jsonFile.readText())

        // 1) classpath: 版本 libraries（过滤 lwjgl）+ client jar + 启动器 LWJGL 组件
        val cp = mutableListOf<String>()
        val libs = json.optJSONArray("libraries") ?: org.json.JSONArray()
        for (i in 0 until libs.length()) {
            val lib = libs.getJSONObject(i)
            val name = lib.optString("name")
            if (isFiltered(name)) continue

            // rules 过滤：仅允许 Linux / 无限制的库
            if (!rulesAllow(lib)) continue

            val path = lib.optJSONObject("downloads")
                ?.optJSONObject("artifact")?.optString("path")?.takeIf { it.isNotEmpty() }
                ?: artifactToPath(name)
            if (path == null) continue
            val f = File(gameRoot, "libraries/$path")
            if (f.isFile) cp.add(f.absolutePath)
        }
        // 客户端 jar（<实例名>.jar）
        val clientJar = File(versionDir, "${versionDir.name}.jar").takeIf { it.isFile }
        if (clientJar != null) cp.add(clientJar.absolutePath)
        // 启动器 LWJGL 组件（核心在前）
        lwjglDir?.listFiles()?.filter { it.isFile && it.name.endsWith(".jar") }
            ?.sortedBy { if (it.name == "lwjgl.jar") 0 else if (it.name.endsWith("merged-modules.jar")) 1 else 2 }
            ?.forEach { cp.add(it.absolutePath) }

        val mainClass = json.optString("mainClass")
        if (mainClass.isEmpty()) throw IllegalArgumentException("JSON 缺少 mainClass")

        // 2) JVM 参数
        val args = mutableListOf<String>()
        args += listOf("-Xmx1024M", "-Xms256M")
        if (rendererSo != null) {
            args.add("-Dorg.lwjgl.opengl.libname=${rendererSo.absolutePath}")
        }
        args.add("-Dorg.lwjgl.freetype.libname=$nativesDir/libfreetype.so")
        args += listOf(
            "-Djava.library.path=$nativesDir",
            "-Duser.home=${gameRoot.absolutePath}",
            "-Dos.name=Linux",
            "-Dfile.encoding=UTF-8"
        )
        // Java8: cacio 需要 bootclasspath 前置（参考 LaunchArgs cacioClassPath）
        // Forge bootstrap（1.13+）：
        if (mainClass.contains("BootstrapLauncher")) {
            // Forge 需要的额外参数
            args.add("-DignoreList=bootstraplauncher,securejarhandler,asm-commons,asm-util,asm-analysis,asm-tree,asm,JarJarFileSystems")
            args.add("-DmergeModules=jna-5.10.0.jar,jna-platform-5.10.0.jar")
            args.add("-DlibraryDirectory=${File(gameRoot, "libraries").absolutePath}")
        }
        args += listOf("-cp", cp.joinToString(":"))
        args.add(mainClass)

        // 3) 游戏参数：优先 JSON arguments.game 占位符替换，退回默认
        val assetIndex = json.optJSONObject("assetIndex")?.optString("id") ?: "1.20"
        val defaults = mapOf(
            "auth_player_name" to "FusionGL",
            "version_name" to instance.name,
            "game_directory" to gameRoot.absolutePath,
            "assets_root" to File(gameRoot, "assets").absolutePath,
            "assets_index_name" to assetIndex,
            "auth_uuid" to "00000000-0000-0000-0000-000000000000",
            "auth_access_token" to "0",
            "auth_xuid" to "0", "clientid" to "FusionGL", "user_type" to "legacy",
            "version_type" to (json.optString("type").ifEmpty { "release" }),
            "launcher_name" to "FusionGL-Shell", "launcher_version" to "1.0",
            "auth_session" to "0", "game_assets" to File(gameRoot, "assets/virtual/legacy").absolutePath,
            "user_properties" to "{}", "classpath" to cp.joinToString(":"),
            "classpath_separator" to ":"
        )
        val gameArgs = json.optJSONObject("arguments")?.optJSONArray("game")
        if (gameArgs != null && gameArgs.length() > 0) {
            for (i in 0 until gameArgs.length()) {
                val raw = gameArgs.optString(i)
                var out = raw
                defaults.forEach { (k, v) -> out = out.replace("\${$k}", v) }
                args.add(out)
            }
        } else {
            args += listOf(
                "--username", defaults["auth_player_name"]!!,
                "--version", instance.name,
                "--gameDir", gameRoot.absolutePath,
                "--assetsDir", defaults["assets_root"]!!,
                "--assetIndex", assetIndex,
                "--uuid", defaults["auth_uuid"]!!,
                "--accessToken", "0",
                "--userType", "legacy"
            )
        }
        return args.toTypedArray()
    }

    /** rules 过滤：allow/disallow，os.name 匹配 linux */
    private fun rulesAllow(lib: JSONObject): Boolean {
        val rules = lib.optJSONArray("rules") ?: return true
        var allow = false
        for (i in 0 until rules.length()) {
            val rule = rules.getJSONObject(i)
            val action = rule.optString("action")
            val osObj = rule.optJSONObject("os")
            var osMatch = true
            if (osObj != null) {
                val osName = osObj.optString("name")
                osMatch = osName == "linux" || osName.isEmpty()
            }
            if (!osMatch) continue
            when (action) {
                "allow" -> allow = true
                "disallow" -> allow = false
            }
        }
        return allow
    }
}
