package com.fusiongl.shell

import android.content.Context
import android.util.Log
import com.fusiongl.shell.core.LaunchSpec
import java.io.File

/**
 * 用 [LaunchSpec] 组装启动参数。
 *
 * 这里只做三件事：
 *   1. 调 [LaunchSpec] 生成 classpath / mainClass / 游戏参数（依据公开的版本 JSON 格式）
 *   2. 补 JVM 侧的基础 `-D` 属性
 *   3. 补 caciocavallo（Android 上的 AWT 实现）所需参数
 */
object LaunchArgsBridge {

    private const val TAG = "LaunchArgsBridge"

    data class Result(
        val args: List<String>,
        val mainClass: String,
        val clientJar: File?
    )

    fun build(
        context: Context,
        instanceDir: File,
        gameRoot: File,
        jre: RuntimeInstaller.JreInfo,
        javaVersion: Int,
        rendererLibPath: String?,
        accountName: String,
        accountUuid: String,
        accessToken: String,
        screenWidth: Int,
        screenHeight: Int,
        lwjglVer: String = "3.3.3"
    ): Result {
        // 1) Rust 侧已合并 inheritsFrom 继承链，直接拿到完整 manifest
        val mergedJson = FglNative.nativeResolveVersion("${gameRoot.absolutePath}|${instanceDir.name}")
        if (mergedJson.startsWith("ERROR")) {
            throw IllegalArgumentException("版本解析失败: $mergedJson")
        }

        val nativeLibDir = context.applicationInfo.nativeLibraryDir ?: ""
        val lwjglDir = File(context.filesDir, "components/lwjgl/$lwjglVer")
        // LWJGL 3.4.x 没有 Android 版原生库，natives 目录回退到 3.3.3 那份
        val lwjglNativesDir = File(lwjglDir, "natives/arm64-v8a")
            .takeIf { it.isDirectory }?.absolutePath
            ?: File(context.filesDir, "components/lwjgl/3.3.3/natives/arm64-v8a")
                .takeIf { it.isDirectory }?.absolutePath
            ?: lwjglDir.absolutePath

        val resolv = File(gameRoot, "resolv.conf").apply {
            if (!isFile) runCatching { writeText("nameserver 223.5.5.5\nnameserver 114.114.114.114\n") }
        }

        val spec = LaunchSpec.build(
            instanceDir = instanceDir,
            gameRoot = gameRoot,
            manifestJson = mergedJson,
            auth = LaunchSpec.AuthInfo(
                username = accountName,
                uuid = accountUuid,
                accessToken = accessToken,
                userType = "msa",
                nativesDir = nativeLibDir,
                width = screenWidth,
                height = screenHeight
            ),
            javaMajor = javaVersion,
            lwjglVersion = 3,
            extraClasspath = buildList {
                // LWJGL（按标准顺序：核心 → merged-modules → 各扩展）
                val core = File(lwjglDir, "lwjgl.jar")
                val merged = lwjglDir.listFiles()?.firstOrNull { it.name.contains("merged-modules") }
                if (core.isFile) add(core.absolutePath)
                if (merged?.isFile == true) add(merged.absolutePath)
                lwjglDir.listFiles()?.filter {
                    it.isFile && it.name.endsWith(".jar") &&
                        it.name != "lwjgl.jar" && !it.name.contains("merged-modules")
                }?.sortedBy { it.name }?.forEach { add(it.absolutePath) }
                // 启动包装器（mio.Wrapper 由它提供）
                val wrapper = com.fusiongl.shell.core.CacioPaths.launcher(context)
                File(wrapper, "MioLaunchWrapper.jar").takeIf { it.isFile }?.let { add(it.absolutePath) }
            }
        )

        // 2) 基础 -D 属性
        val baseProps = linkedMapOf(
            "java.home" to jre.dir.absolutePath,
            "java.io.tmpdir" to context.cacheDir.absolutePath,
            "jna.boot.library.path" to nativeLibDir,
            "user.home" to gameRoot.absolutePath,
            "user.language" to (System.getProperty("user.language") ?: "zh"),
            "user.country" to (java.util.Locale.getDefault().country ?: "CN"),
            "user.timezone" to java.util.TimeZone.getDefault().id,
            "os.name" to "Linux",
            "os.version" to "Android-${android.os.Build.VERSION.RELEASE}",
            "pojav.path.minecraft" to gameRoot.absolutePath,
            "org.lwjgl.vulkan.libname" to "libvulkan.so",
            "org.lwjgl.librarypath" to lwjglNativesDir,
            "glfwstub.windowWidth" to screenWidth.toString(),
            "glfwstub.windowHeight" to screenHeight.toString(),
            "glfwstub.initEgl" to "false",
            "ext.net.resolvPath" to resolv.absolutePath,
            "log4j2.formatMsgNoLookups" to "true",
            "java.rmi.server.useCodebaseOnly" to "true",
            "com.sun.jndi.rmi.object.trustURLCodebase" to "false",
            "com.sun.jndi.cosnaming.object.trustURLCodebase" to "false",
            "net.minecraft.clientmodname" to "FusionGL",
            "fml.earlyprogresswindow" to "false",
            "fml.ignoreInvalidMinecraftCertificates" to "true",
            "fml.ignorePatchDiscrepancies" to "true",
            "loader.disable_forked_guis" to "true",
            "jdk.lang.Process.launchMechanism" to "FORK",
            "sodium.checks.issue2561" to "false",
            "file.encoding" to "UTF-8",
            "sun.stdout.encoding" to "UTF-8",
            "sun.stderr.encoding" to "UTF-8",
            "cpu.name" to (android.os.Build.HARDWARE ?: "unknown"),
            "jna.tmpdir" to context.cacheDir.absolutePath,
            "org.lwjgl.system.SharedLibraryExtractPath" to context.cacheDir.absolutePath,
            "io.netty.native.workdir" to context.cacheDir.absolutePath,
            "java.net.preferIPv6Addresses" to "system"
        )

        val finalArgs = ArrayList<String>()
        baseProps.forEach { (k, v) -> finalArgs.add("-D$k=$v") }

        // 3) LWJGL 原生库定位（必须放在主类之前）
        if (rendererLibPath != null) finalArgs.add("-Dorg.lwjgl.opengl.libname=$rendererLibPath")
        finalArgs.add("-Dorg.lwjgl.openal.libname=openal")
        finalArgs.add("-Dorg.lwjgl.freetype.libname=$lwjglNativesDir/libfreetype.so")
        finalArgs.add("-Dorg.lwjgl.spvc.libname=spirv-cross-c-shared")
        finalArgs.add("-Dorg.lwjgl.system.allocator=system")

        // 4) caciocavallo
        finalArgs.addAll(cacioArgs(context, javaVersion, screenWidth, screenHeight))

        // 5) LaunchSpec 产出的部分（jvm args + -cp + mainClass + 游戏参数）
        finalArgs.addAll(spec.args)

        // 诊断
        runCatching {
            val cpIdx = finalArgs.indexOf("-cp")
            if (cpIdx >= 0 && cpIdx + 1 < finalArgs.size) {
                val parts = finalArgs[cpIdx + 1].split(File.pathSeparator)
                Log.i(TAG, "CP 段数=${parts.size} 空段=${parts.count { it.isEmpty() }} " +
                        "lwjgl=${parts.count { it.contains("/lwjgl/3.3.3/") }}")
            }
            Log.i(TAG, "生成 ${finalArgs.size} 个参数, mainClass=${spec.mainClass}")
        }

        return Result(finalArgs, spec.mainClass, spec.clientJar)
    }

    /** caciocavallo：Android 上的 AWT 实现，Forge 的早期窗口依赖它 */
    private fun cacioArgs(ctx: Context, javaMajor: Int, w: Int, h: Int): List<String> {
        val isJava8 = javaMajor <= 8
        val list = ArrayList<String>()
        list.add("-Djava.awt.headless=false")
        list.add("-Dcacio.managed.screensize=${w}x${h}")
        list.add("-Dcacio.font.fontmanager=sun.awt.X11FontManager")
        list.add("-Dcacio.font.fontscaler=sun.font.FreetypeFontScaler")
        list.add("-Dswing.defaultlaf=javax.swing.plaf.nimbus.NimbusLookAndFeel")
        if (isJava8) {
            list.add("-Dawt.toolkit=net.java.openjdk.cacio.ctc.CTCToolkit")
            list.add("-Djava.awt.graphicsenv=net.java.openjdk.cacio.ctc.CTCGraphicsEnvironment")
        } else {
            list.add("-Dawt.toolkit=com.github.caciocavallosilano.cacio.ctc.CTCToolkit")
            list.add("-Djava.awt.graphicsenv=com.github.caciocavallosilano.cacio.ctc.CTCGraphicsEnvironment")
            list.add("-javaagent:${com.fusiongl.shell.core.CacioPaths.agent(ctx).absolutePath}")
            list.add("--add-exports=java.desktop/java.awt=ALL-UNNAMED")
            list.add("--add-exports=java.desktop/java.awt.peer=ALL-UNNAMED")
            list.add("--add-exports=java.desktop/sun.awt.image=ALL-UNNAMED")
            list.add("--add-exports=java.desktop/sun.java2d=ALL-UNNAMED")
            list.add("--add-exports=java.desktop/java.awt.dnd.peer=ALL-UNNAMED")
            list.add("--add-exports=java.desktop/sun.awt=ALL-UNNAMED")
            list.add("--add-exports=java.desktop/sun.awt.event=ALL-UNNAMED")
            list.add("--add-exports=java.desktop/sun.awt.datatransfer=ALL-UNNAMED")
            list.add("--add-exports=java.desktop/sun.font=ALL-UNNAMED")
            list.add("--add-exports=java.base/sun.security.action=ALL-UNNAMED")
            list.add("--add-opens=java.base/java.util=ALL-UNNAMED")
            list.add("--add-opens=java.desktop/java.awt=ALL-UNNAMED")
            list.add("--add-opens=java.desktop/sun.font=ALL-UNNAMED")
            list.add("--add-opens=java.desktop/sun.java2d=ALL-UNNAMED")
            list.add("--add-opens=java.base/java.lang.reflect=ALL-UNNAMED")
            list.add("--add-opens=java.base/java.net=ALL-UNNAMED")
        }
        val sb = StringBuilder("-Xbootclasspath/").append(if (isJava8) "p" else "a")
        // java8 必须用 caciocavallo 1.10（提供 net.java.openjdk.cacio.ctc.CTCToolkit），
        // 之前误用 cacio17（com.github... 包名）导致 toolkit 类缺失。
        val cacioDir = if (isJava8) com.fusiongl.shell.core.CacioPaths.cacio8(ctx)
                       else com.fusiongl.shell.core.CacioPaths.cacio17(ctx)
        cacioDir.listFiles()
            ?.filter { it.name.endsWith(".jar") }
            ?.sortedBy { it.name }
            ?.forEach { sb.append(":").append(it.absolutePath) }
        list.add(sb.toString())
        return list
    }
}
