// SPDX-License-Identifier: GPL-3.0-or-later
// com.fusiongl.shell.WpAssets
// 把 APK 内 assets/wpe-assets（正版 Wallpaper Engine 资源，91MB/2935 文件）
// 首次运行时释放到应用内部 filesDir，供 C++ 引擎作为全局 assets 目录读取。
// 用版本标记避免重复解压（只在 App 升级/首次安装时解压一次）。
package com.fusiongl.shell

import android.content.Context
import java.io.File
import java.io.FileOutputStream

object WpAssets {
    private const val ASSET_NAME = "wpe-assets"
    private const val VERSION = "v1"   // 改了 assets 内容时递增，触发重新解压

    fun ensureExtracted(context: Context): File {
        val target = File(context.filesDir, ASSET_NAME)
        val marker = File(target, ".version-$VERSION")
        if (marker.isFile && target.listFiles()?.isNotEmpty() == true) {
            return target
        }
        android.util.Log.i("WpAssets", "首次释放 $ASSET_NAME 到 ${target.absolutePath}")
        // 清理旧版本残留
        if (target.isDirectory) runCatching { target.deleteRecursively() }
        target.mkdirs()

        val am = context.assets
        // 递归遍历 assets/wpe-assets
        val queue = ArrayDeque<String>()
        queue.add(ASSET_NAME)
        var count = 0
        while (queue.isNotEmpty()) {
            val rel = queue.removeFirst()
            val entries: Array<String> = runCatching { am.list(rel) }.getOrNull() ?: emptyArray()
            if (entries.isEmpty()) {
                // 是文件
                val out = File(target, rel.removePrefix("$ASSET_NAME/"))
                out.parentFile?.mkdirs()
                runCatching {
                    am.open(rel).use { input ->
                        FileOutputStream(out).use { output -> input.copyTo(output, 64 * 1024) }
                    }
                    count++
                }.onFailure { android.util.Log.w("WpAssets", "释放失败 $rel: ${it.message}") }
            } else {
                // 是目录，继续遍历
                entries.forEach { child -> queue.add("$rel/$child") }
            }
        }
        runCatching { marker.createNewFile() }
        android.util.Log.i("WpAssets", "释放完成: $count 个文件")
        return target
    }
}
