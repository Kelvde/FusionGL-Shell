package com.fusiongl.shell.core.game.multirt

import com.fusiongl.shell.RuntimeInstaller
import com.fusiongl.shell.core.path.PathManager
import com.fusiongl.shell.core.utils.device.Architecture
import java.io.File

/**
 * JRE 管理：JRE 管理。
 * 实际安装/解包交给壳的 [RuntimeInstaller]（含 xawt/jsound 部署），
 * 这里只负责把已安装的目录包装成 [Runtime]。
 */
object RuntimesManager {
    private val cache = HashMap<String, Runtime>()

    /** 从 release 文件读 java.version，失败按目录名推断 */
    private fun detectJavaVersion(home: File, name: String): Int {
        runCatching {
            val release = File(home, "release")
            if (release.isFile) {
                release.useLines { lines ->
                    lines.firstOrNull { it.startsWith("JAVA_VERSION=") }?.let { line ->
                        val v = line.substringAfter('=').trim().trim('"')
                        val major = v.substringBefore('.').toIntOrNull()
                        if (major != null) return if (major == 1) {
                            v.split('.').getOrNull(1)?.toIntOrNull() ?: 8
                        } else major
                    }
                }
            }
        }
        return when {
            name.contains("8") -> 8
            name.contains("17") -> 17
            else -> 21
        }
    }

    fun loadRuntime(name: String): Runtime {
        cache[name]?.let { return it }
        val home = File(PathManager.DIR_MULTIRT, name)
        val rt = Runtime(name = name, home = home, javaVersion = detectJavaVersion(home, name),
            arch = Architecture.currentArch)
        cache[name] = rt
        return rt
    }

    fun forceReload(name: String): Runtime {
        cache.remove(name)
        return loadRuntime(name)
    }

    fun isRuntimeUsable(name: String): Boolean {
        val home = File(PathManager.DIR_MULTIRT, name)
        return File(home, "bin/java").isFile
    }

    fun isJDK8(home: File): Boolean = File(home, "jre").isDirectory

    /** 已安装的 JRE 名称列表 */
    fun listInstalled(): List<String> {
        val dir = PathManager.DIR_MULTIRT
        return dir.listFiles()?.filter { it.isDirectory && File(it, "bin/java").isFile }
            ?.map { it.name }?.sorted() ?: emptyList()
    }

    /** 选一个最接近目标版本的已安装 JRE */
    fun getNearestJreName(target: Int): String? {
        val installed = listInstalled()
        if (installed.isEmpty()) return null
        return installed
            .map { it to detectJavaVersion(File(PathManager.DIR_MULTIRT, it), it) }
            .filter { it.second >= target }
            .minByOrNull { it.second }?.first
            ?: installed.maxByOrNull { detectJavaVersion(File(PathManager.DIR_MULTIRT, it), it) }
    }

    fun getCompatibleJreName(min: Int): String? = getNearestJreName(min)

    /** 确保某个 javaVersion 对应的 JRE 已安装（调用壳的安装器） */
    fun ensureInstalled(context: android.content.Context, javaVersion: Int): Runtime? {
        val name = RuntimeInstaller.pickVersion(javaVersion)
        val info = RuntimeInstaller.install(context, name) ?: return null
        return Runtime(name = name, home = info.dir, javaVersion = javaVersion,
            arch = Architecture.currentArch).also { cache[name] = it }
    }
}
