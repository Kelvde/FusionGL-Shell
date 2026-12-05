package com.fusiongl.shell

import android.content.Context
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

/**
 * JRE 运行时安装与自动拾取。支持 jre8 / jre17 / jre21。
 * assets/runtime/jreX-arm64.tar 为预解压的 arm64 JRE。
 *
 * 部署逻辑对齐 FGL-source 的 RuntimesManager（postPrepare / uncompressTarXZ / installRuntime）：
 *  - libFolder 以 "lib" 起步，按 release 的 OS_ARCH 追加 "/<arch>"（仅当 lib/<arch> 存在），
 *    JDK8（jre/ 且 bin/javac 存在）再加 "/jre" 前缀。
 *  - libfreetype.so.6 → libfreetype.so，带长度校验。
 *  - libawt_xawt.so 先删目标再无条件复制；libjsound.so 存在才装；绝不触碰 headless
 *    （JRE 自带真库，jniLibs 中的 headless 桩已删除，不做任何从 assets 恢复 headless 的自愈）。
 *  - tar 符号链接（typeFlag '2'）用 Os.symlink 重建，不再跳过。
 *  - 解包 / 预处理任一环节异常，回滚删除整个目标目录（原子安装）。
 */
object RuntimeInstaller {

    data class JreInfo(val dir: File, val java: File, val libDir: File, val serverDir: File, val jliDir: File)

    private const val ASSET_PREFIX = "runtime/"

    /** 所有可用 JRE 版本 */
    val versions = listOf("jre8", "jre17", "jre21")

    // v2/v3/vN 后缀只是强制重装的版本标记，asset 文件名始终是基础名
    fun assetName(version: String) = "runtime/${version.replace(Regex("v\\d+$"), "")}-arm64.tar"

    /** 安装指定版本（幂等），返回目录信息 */
    fun install(context: Context, version: String, onProgress: ((String) -> Unit)? = null): JreInfo? {
        installed(context, version)?.let { return it }

        val root = File(context.filesDir, "runtime/$version")
        // 原子安装起点：清掉任何残留，准备全新目录
        if (root.exists()) root.deleteRecursively()
        root.mkdirs()

        val input: InputStream = try {
            context.assets.open(assetName(version))
        } catch (e: Exception) {
            onProgress?.invoke("缺少 JRE 资源: ${assetName(version)}")
            return null
        }

        try {
            input.use { extractTar(it, root, onProgress) }
            markExecutable(root)
            postPrepare(root, context.applicationInfo.nativeLibraryDir, context)
        } catch (e: Exception) {
            // 对齐 RuntimesManager.installRuntime：任意异常都把整个 dest 删掉
            root.deleteRecursively()
            onProgress?.invoke("JRE $version 部署失败，已回滚: ${e.message}")
            return null
        }

        return installed(context, version) ?: run {
            root.deleteRecursively()
            onProgress?.invoke("JRE $version 解包后未找到 bin/java")
            null
        }
    }

    /** libFolder 判定：lib → lib/<OS_ARCH>（目录存在才追加）→ JDK8 加 /jre 前缀 */
    private fun resolveLibFolder(root: File): String {
        var libFolder = "lib"
        val release = File(root, "release")
        val arch = if (release.isFile) {
            release.useLines { lines ->
                lines.firstOrNull { it.startsWith("OS_ARCH=\"") }
                    ?.removePrefix("OS_ARCH=\"")
                    ?.substringBefore('"')
                    ?.takeIf { it.isNotBlank() }
            }
        } else null
        if (arch != null && File(File(root, libFolder), arch).exists()) {
            libFolder += "/$arch"
        }
        if (isJDK8(root)) {
            libFolder = "/jre$libFolder"
        }
        return libFolder
    }

    /** 与标准答案一致：jre/ 存在且 bin/javac 存在才算 JDK8 */
    private fun isJDK8(root: File): Boolean =
        File(root, "jre").exists() && File(root, "bin/javac").exists()

    private fun libBase(root: File, libFolder: String): File = File(root, libFolder.trim('/'))

    private fun libFile(root: File, libFolder: String, name: String): File = File(libBase(root, libFolder), name)

    /**
     * 对齐 RuntimesManager.postPrepare 的核心预处理：
     * freetype 规范化 + xawt/jsound 补装（headless 不参与）。
     */
    private fun postPrepare(root: File, nativeDir: String?, context: android.content.Context? = null) {
        val libFolder = resolveLibFolder(root)

        // freetype：libfreetype.so.6 → libfreetype.so，带长度校验
        val ftIn = libFile(root, libFolder, "libfreetype.so.6")
        val ftOut = libFile(root, libFolder, "libfreetype.so")
        if (ftIn.exists() && (!ftOut.exists() || ftIn.length() != ftOut.length())) {
            if (!ftIn.renameTo(ftOut)) throw IOException("freetype rename failed: ${ftIn.name}")
        }

        // 补丁版 JDK8 (8.0_504) 的 libjli.so 在 lib/ 根目录找 libjava.so/libjvm.so，
        // 而实际 so 在 lib/aarch64/。在 lib/ 根建软链接，满足两种布局。
        // 8.0_442 不需要（它查 aarch64/），但多一层链接无害。
        val aarch64Dir = File(root, "lib/aarch64")
        val libRoot = File(root, "lib")
        if (aarch64Dir.isDirectory) {
            for (name in listOf("libjava.so", "libjvm.so", "libverify.so", "libnet.so", "libnio.so",
                                "libzip.so", "libawt.so", "libawt_headless.so", "libfontmanager.so",
                                "libfreetype.so", "libjsig.so", "libsctp.so", "libjawt.so")) {
                val src = File(aarch64Dir, name)
                val dst = File(libRoot, name)
                if (src.isFile && !dst.exists()) {
                    // 用实体复制而非软链接：JLI 的 libjava 查找走 dlopen(绝对/相对路径)，
                    // 软链接在 Android app 私有目录可能被 linker 拒绝解析。
                    runCatching { src.copyTo(dst, overwrite = false) }
                }
            }
            val srcServer = File(aarch64Dir, "server/libjvm.so")
            val dstServer = File(libRoot, "server/libjvm.so")
            if (srcServer.isFile && !dstServer.exists()) {
                runCatching {
                    dstServer.parentFile?.mkdirs()
                    srcServer.copyTo(dstServer, overwrite = false)
                }
            }
        }

        installNativeLibs(root, nativeDir, libFolder, context)
    }

    /**
     * 对齐 postPrepare 的原生库安装：
     * xawt 先删目标再无条件复制；jsound 仅当本地存在时装；绝不碰 headless。
     * 抛出的异常由 install 的回滚逻辑统一处理。
     */
    private fun installNativeLibs(root: File, nativeDir: String?, libFolder: String = resolveLibFolder(root), context: android.content.Context? = null) {
        val targetDir = libBase(root, libFolder)
        targetDir.mkdirs()

        // 从 assets 复制（nativeLibraryDir 的 so 可能是未解压的延迟映射，copyTo 会失败）
        for (name in listOf("libawt_xawt.so", "libjsound.so")) {
            val target = File(targetDir, name)
            if (target.exists()) target.delete()
            var ok = false
            if (context != null) {
                try {
                    context.assets.open("jre_libs/$name").use { input ->
                        java.io.FileOutputStream(target).use { out -> input.copyTo(out) }
                    }
                    ok = true
                } catch (_: Exception) {}
            }
            if (!ok && !nativeDir.isNullOrBlank()) {
                val local = File(nativeDir, name)
                if (local.isFile) local.copyTo(target, overwrite = true) else ok = false
            }
            if (!target.exists()) throw java.io.IOException("AWT stub $name 部署失败")
            target.setExecutable(true)
        }
    }

    /**
     * 已安装的 JRE 也要补装 cacio 需要的 AWT 桩 so（GameActivity 在 install 之后仍会调用）。
     * 保持原有非抛出语义，避免影响既有调用方；新安装路径使用上面会抛异常的 installNativeLibs
     * 以保证失败时整体回滚。
     */
    fun installJreNativeLibs(context: Context, root: File) {
        runCatching { installNativeLibs(root, context.applicationInfo.nativeLibraryDir, context = context) }
    }

    /** 已安装检测 + 路径信息（自适应 jre8 与 jre17+ 的不同布局） */
    fun installed(context: Context, version: String): JreInfo? {
        val root = File(context.filesDir, "runtime/$version")
        val java = File(root, "bin/java")
        if (!java.isFile || !java.canExecute()) return null
        // jre8: lib/aarch64/{jli,server}；jre17+: lib/{jli? server}
        val aarch64 = File(root, "lib/aarch64")
        val libBase = if (aarch64.isDirectory) aarch64 else File(root, "lib")
        val server = File(libBase, "server").takeIf { File(it, "libjvm.so").isFile() }
            ?: libBase // jre17+ server 在 lib/server
        val jli = File(libBase, "jli").takeIf { File(it, "libjli.so").isFile() } ?: libBase
        return JreInfo(root, java, libBase, server, jli)
    }

    /**
     * 统一使用 jre21（主启动器验证过的 Internal-21 JRE，原样打包）。
     * 目录名带 v2 后缀，强制全新安装，避开早期版本被污染的 jre21 目录。
     */
    /**
     * 按 javaVersion 选 JRE（对齐主启动器 RuntimesManager.getNearestJreName）：
     *  - java 8  → jre21v2（jre8 的 8.0_442 在本设备有 aarch64 assembler bug，用 21 规避；
     *             主启动器 GTNH 实测也是 Internal-21）
     *  - java 17 → jre17v2（Forge 1.20.1 实测用 Internal-17，用 21 会因模块系统差异失败）
     *  - 其它    → jre21v2
     */
    /** 从 JRE 目录名推出真实主版本（jre21v2 -> 21）。cacio 参数分支必须按它判断，
     *  不能按 version json 的 javaVersion——GTNH 的 json 写 8，实际跑的是 21。 */
    fun majorOf(jreName: String): Int = when {
        jreName.contains("25") -> 25
        jreName.contains("21") -> 21
        jreName.contains("17") -> 17
        jreName.contains("8") -> 8
        else -> 21
    }

    fun pickVersion(javaMajor: Int): String = when {
        javaMajor >= 25 -> "jre25v2"
        javaMajor in 9..17 -> "jre17v2"
        else -> "jre21v2"
    }

    /**
     * 按实例特征选 JRE：
     *  - 有 lwjgl3ify 的 1.7.10（GTNH）→ jre21（RFB 才能接管）
     *  - 原版 1.7.10 / 1.8.9（json javaMajor<=8，无 lwjgl3ify）→ jre8
     *    LaunchWrapper 的 Launch.<init> 会把系统类加载器强转成 URLClassLoader，
     *    Java 9+ 的 AppClassLoader 不是 URLClassLoader，会直接 ClassCastException。
     *  - 1.17~1.20.x（Forge/NeoForge 新版）→ jre17
     *  - 其余 → jre21
     */
    /** 读实例手动选择的 JAVA（fusiongl_instance_prefs.json 的 javaRuntime，空=自动） */
    private fun readChosenJava(instName: String?): String? {
        if (instName.isNullOrBlank()) return null
        return runCatching {
            val f = java.io.File("/sdcard/MC实例/fusiongl_instance_prefs.json")
            if (!f.isFile()) return null
            val all = org.json.JSONObject(f.readText())
            val e = all.optJSONObject("instances")?.optJSONObject(instName) ?: return null
            val v = e.optString("javaRuntime", "").trim()
            if (v.isBlank() || v == "auto") null else v
        }.getOrNull()
    }

    /** 全局默认 JAVA（fusiongl_settings.json 的 defaultJavaRuntime，空/auto = 自动判定） */
    private fun readGlobalJava(): String? = runCatching {
        val f = java.io.File("/sdcard/MC实例/fusiongl_settings.json")
        if (!f.isFile) return null
        val v = org.json.JSONObject(f.readText()).optString("defaultJavaRuntime", "").trim()
        if (v.isBlank() || v == "auto") null else v
    }.getOrNull()

    /**
     * 启动/预检共用的唯一 JRE 判定入口。
     * Cleanroom（1.12.2）必须锁定 jre25v2，绕过手选残留；其余走 pickVersion。
     * GameActivity 和 LaunchPreflight 都调这里，杜绝两条路径算出不同运行时。
     */
    fun pickForLaunch(context: Context, instDir: File?): String {
        if (instDir != null && LoaderDetector.detect(instDir) == LoaderKind.CLEANROOM) {
            return "jre25v2"
        }
        val javaMajor = runCatching {
            val jf = instDir?.let { File(it, "${it.name}.json") }
            if (jf?.isFile == true) {
                org.json.JSONObject(jf.readText())
                    .optJSONObject("javaVersion")?.optInt("majorVersion", 0) ?: 0
            } else 0
        }.getOrDefault(0)
        return pickVersion(context, instDir, if (javaMajor == 0) 8 else javaMajor)
    }

    fun pickVersion(context: Context, instDir: File?, javaMajor: Int): String {
        // 1) 实例手动选择优先（用户对单个实例的显式决定）
        readChosenJava(instDir?.name)?.let { return it }

        // 2) 特殊分类：各自锁定，不受「全局默认 Java」影响
        //    - lwjgl3ify（GTNH 等 1.7.10 现代化）必须 Java 21
        //    - 需要 Java 8 的旧版本只能用 Java 8（用高版本会直接起不来）
        //    - Cleanroom 在 pickForLaunch 里已提前锁定 jre25v2
        val hasLwjgl3ify = instDir != null &&
            File(instDir, "mods").listFiles()?.any { it.name.startsWith("lwjgl3ify") } == true
        if (hasLwjgl3ify) return "jre21v2"
        if (javaMajor <= 8) return "jre8v16"

        // 3) 普通实例：全局默认（设置 → 全局默认 → Java）
        readGlobalJava()?.let { return it }

        // 4) 自动判定
        if (javaMajor >= 25) return "jre25v2"
        return if (javaMajor <= 17) "jre17v2" else "jre21v2"
    }

    /** 确保默认 JRE 可用 */
    fun ensureDefault(context: Context, onProgress: ((String) -> Unit)? = null): JreInfo? =
        install(context, "jre21v2", onProgress)

    private fun markExecutable(root: File) {
        root.walkTopDown().forEach { f ->
            if (f.isFile && (f.parentFile?.name == "bin" || f.name == "jexec" ||
                f.name.endsWith(".so") || f.name == "keytool" || f.name == "jspawnhelper")) {
                f.setExecutable(true)
            }
        }
    }

    /**
     * 极简 tar 解包器（标准 ustar）。
     * 对齐 RuntimesManager.uncompressTarXZ：目录、普通文件、符号链接（typeFlag '2'，Os.symlink）。
     */
    private fun extractTar(input: InputStream, dest: File, onProgress: ((String) -> Unit)?) {
        val buf = ByteArray(512)
        var entryCount = 0
        while (true) {
            var off = 0
            while (off < 512) {
                val n = input.read(buf, off, 512 - off)
                if (n < 0) return
                off += n
            }
            if (buf.all { it == 0.toByte() }) return
            val name = String(buf, 0, 100, Charsets.UTF_8).trimEnd('\u0000', ' ')
            if (name.isEmpty()) return
            val sizeField = String(buf, 124, 12, Charsets.UTF_8).trimEnd('\u0000', ' ').trim()
            val size = sizeField.toLongOrNull(8) ?: run {
                var r = 0L; for (c in sizeField) { if (c in '0'..'7') r = r * 8 + (c - '0') }; r
            }
            val typeFlag = buf[156].toInt().toChar()
            val linkName = if (typeFlag == '2') {
                String(buf, 157, 100, Charsets.UTF_8).trimEnd('\u0000', ' ')
            } else ""
            val target = File(dest, name).canonicalFile
            if (!target.path.startsWith(dest.canonicalFile.path)) { skip(input, size); continue }
            when (typeFlag) {
                '5' -> target.mkdirs()
                '2' -> {
                    // 不再 skip：按标准答案用 Os.symlink 重建符号链接
                    target.parentFile?.mkdirs()
                    try {
                        Files.deleteIfExists(target.toPath())
                        Os.symlink(linkName, target.absolutePath)
                    } catch (e: Throwable) {
                        onProgress?.invoke("符号链接创建失败: ${target.name} -> $linkName (${e.message})")
                    }
                }
                '0', '\u0000' -> {
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out ->
                        var remaining = size
                        val data = ByteArray(8192)
                        while (remaining > 0) {
                            val n = input.read(data, 0, minOf(data.size.toLong(), remaining).toInt())
                            if (n < 0) break
                            out.write(data, 0, n)
                            remaining -= n
                        }
                    }
                    entryCount++
                    if (entryCount % 30 == 0) onProgress?.invoke("解包中… $entryCount 个文件")
                }
                else -> skip(input, size)
            }
            skip(input, (512 - (size % 512)) % 512)
        }
    }

    private fun skip(input: InputStream, count: Long) {
        var remaining = count
        val buf = ByteArray(8192)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) break
            remaining -= n
        }
    }
}
