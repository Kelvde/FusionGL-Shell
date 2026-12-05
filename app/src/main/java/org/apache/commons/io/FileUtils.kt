package org.apache.commons.io

import java.io.File

/**
 * 最小 FileUtils 替身：启动链只用到 copyFile / deleteQuietly / listFiles。
 * 避免为了 3 个方法引入 commons-io（本环境 AAR/JAR 依赖不便）。
 */
object FileUtils {
    @JvmStatic
    fun copyFile(src: File, dest: File) {
        dest.parentFile?.mkdirs()
        src.copyTo(dest, overwrite = true)
    }

    @JvmStatic
    fun deleteQuietly(file: File?): Boolean = runCatching { file?.delete() == true }.getOrDefault(false)

    @JvmStatic
    fun deleteDirectory(dir: File) {
        runCatching { dir.deleteRecursively() }
    }

    @JvmStatic
    fun listFiles(dir: File, extensions: Array<String>, recursive: Boolean): Collection<File> {
        val out = ArrayList<File>()
        val walk = if (recursive) dir.walkTopDown() else dir.walkTopDown().maxDepth(1)
        walk.forEach { f ->
            if (f.isFile && extensions.any { f.name.endsWith(".$it") }) out.add(f)
        }
        return out
    }
}
