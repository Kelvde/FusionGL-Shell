// SPDX-License-Identifier: GPL-3.0-or-later
// com.fusiongl.shell.WpAssets
//
// Wallpaper Engine 资源目录的定位与导入。
//
// 合规要求：开源版不能把 Wallpaper Engine 的官方资源（shaders/materials/effects）
// 打包进 APK 分发。所以资源必须来自用户自己合法拥有的正版安装。
//
// 策略（按优先级）：
//   1. 应用私有目录里已导入过的（filesDir/wpe-assets）
//   2. 用户手动指定并记住的目录
//   3. 自动扫描手机常见位置（下载目录、WE 应用数据目录、Android/data 等）
//   4. APK 内置（仅用于旧预览版兼容；正式开源版不会有）
//   5. 都没有 → 返回 null，由界面引导用户选择目录
package com.fusiongl.shell

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream

object WpAssets {

    /** 私有目录下的最终资源位置（C++ 引擎直接读这个路径） */
    private const val TARGET_NAME = "wpe-assets"

    /** 标记文件：记录资源来源与导入时间，避免重复扫描/复制 */
    private const val MARKER = ".import-marker"

    /** 判定一个目录是不是合法的 WE assets：至少要有这几个子目录之一 */
    private val REQUIRED_DIRS = listOf("shaders", "materials", "effects")

    /**
     * 手机/存储上可能存放 Wallpaper Engine 资源的路径。
     * 用户从电脑拷过来的、或用手机版 WE 客户端下载的，基本都在这些位置。
     */
    private val CANDIDATE_ROOTS = listOf(
        "/sdcard/WallpaperEngine",
        "/sdcard/wallpaper_engine",
        "/sdcard/Wallpaper Engine",
        "/sdcard/Download/WallpaperEngine",
        "/sdcard/Download/wallpaper_engine",
        "/sdcard/Download/Wallpaper Engine",
        "/sdcard/Documents/WallpaperEngine",
        "/sdcard/Documents/wallpaper_engine",
        "/sdcard/Android/data/io.wallpaperengine.weclient/files/assets",
        "/sdcard/Android/data/io.wallpaperengine.weclient/files",
        "/sdcard/Android/data/io.wallpaperengine.weclient",
        "/sdcard/Android/obb/io.wallpaperengine.weclient",
        "/sdcard/WE",
        "/sdcard/we"
    )

    /** 是否是合法资源目录（看关键子目录） */
    fun isValid(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory) return false
        val names = runCatching { dir.list()?.toSet() }.getOrNull() ?: return false
        return REQUIRED_DIRS.any { it in names }
    }

    /** 应用私有目录里的资源位置 */
    fun targetDir(context: Context): File = File(context.filesDir, TARGET_NAME)

    /** 已经导入好的资源目录（有效才返回） */
    fun imported(context: Context): File? {
        val t = targetDir(context)
        return if (isValid(t)) t else null
    }

    /**
     * 解析出可用的资源目录。
     * 顺序：已导入 → 用户指定的 → 自动扫描 → APK 内置 → null
     */
    fun resolve(context: Context): File? {
        imported(context)?.let { return it }

        // 用户手动指定过（且文件仍在）
        val saved = savedPath(context)
        if (saved.isNotBlank()) {
            val f = File(saved)
            if (isValid(f)) {
                // 用户目录不在私有空间时，复制一份进来保证 C++ 能直读
                if (!f.absolutePath.startsWith(context.filesDir.absolutePath)) {
                    return importFrom(context, f)
                }
                return f
            }
        }

        // 自动扫描
        scanCandidates()?.let { found ->
            android.util.Log.i("WpAssets", "自动找到资源目录: ${found.absolutePath}")
            return importFrom(context, found)
        }

        // 旧预览版兼容：APK 里还带着资源
        if (hasBundled(context)) {
            android.util.Log.i("WpAssets", "使用 APK 内置资源（兼容模式）")
            return extractBundled(context)
        }

        android.util.Log.w("WpAssets", "未找到 Wallpaper Engine 资源目录")
        return null
    }

    /** 扫描候选路径，返回第一个合法目录 */
    fun scanCandidates(): File? {
        for (root in CANDIDATE_ROOTS) {
            val dir = File(root)
            if (!dir.exists()) continue
            // 路径本身可能就是 assets
            if (isValid(dir)) return dir
            // 也可能下面有 assets 子目录
            listOf("assets", "Assets", "wallpaper_engine/assets").forEach { sub ->
                val child = File(dir, sub)
                if (isValid(child)) return child
            }
        }
        return null
    }

    /**
     * 从任意目录导入资源到私有目录。
     * 复制而不是直接引用：C++ 侧用 std::filesystem 直接读绝对路径，
     * SAF 的 content:// 无法直读，且外部目录权限会随系统变化。
     */
    fun importFrom(context: Context, source: File): File? {
        if (!isValid(source)) return null
        val target = targetDir(context)
        runCatching {
            if (target.exists()) target.deleteRecursively()
            target.mkdirs()
            source.copyRecursively(target, overwrite = true)
            File(target, MARKER).writeText("source=${source.absolutePath}\ntime=${System.currentTimeMillis()}")
        }.onFailure {
            android.util.Log.e("WpAssets", "导入失败: ${it.message}")
            return null
        }
        return if (isValid(target)) target else null
    }

    /** 用户手动选择目录（SAF）后调用 */
    fun importFromTreeUri(context: Context, uri: Uri): File? {
        val target = targetDir(context)
        runCatching {
            if (target.exists()) target.deleteRecursively()
            target.mkdirs()
            copyTree(context, uri, target)
            File(target, MARKER).writeText("uri=$uri\ntime=${System.currentTimeMillis()}")
        }.onFailure {
            android.util.Log.e("WpAssets", "从 SAF 导入失败: ${it.message}")
            return null
        }
        if (!isValid(target)) return null
        savePath(context, target.absolutePath)
        return target
    }

    private fun copyTree(context: Context, treeUri: Uri, dest: File) {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        context.contentResolver.query(childrenUri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val typeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val childIdIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx) ?: continue
                val mime = cursor.getString(typeIdx) ?: ""
                val childId = cursor.getString(childIdIdx) ?: continue
                val out = File(dest, name)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    out.mkdirs()
                    val childTree = DocumentsContract.buildTreeDocumentUri(
                        treeUri.authority, childId
                    )
                    copyTree(context, childTree, out)
                } else {
                    runCatching {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        context.contentResolver.openInputStream(fileUri)?.use { input ->
                            FileOutputStream(out).use { output -> input.copyTo(output, 64 * 1024) }
                        }
                    }
                }
            }
        }
    }

    // ---- 记住用户选择 ----

    private fun settingsFile(context: Context) = File(context.filesDir, "wp_assets.json")

    fun savedPath(context: Context): String = runCatching {
        val f = settingsFile(context)
        if (!f.isFile) "" else org.json.JSONObject(f.readText()).optString("assetsDir", "")
    }.getOrDefault("")

    fun savePath(context: Context, path: String) {
        runCatching {
            settingsFile(context).writeText(org.json.JSONObject().put("assetsDir", path).toString())
        }
    }

    // ---- APK 内置资源（旧预览版兼容） ----

    private const val BUNDLED = "wpe-assets"
    private const val BUNDLED_VERSION = "v1"

    private fun hasBundled(context: Context): Boolean =
        runCatching { context.assets.list(BUNDLED)?.isNotEmpty() == true }.getOrDefault(false)

    private fun extractBundled(context: Context): File {
        val target = targetDir(context)
        val marker = File(target, ".version-$BUNDLED_VERSION")
        if (marker.isFile && isValid(target)) return target
        if (target.isDirectory) runCatching { target.deleteRecursively() }
        target.mkdirs()

        val am = context.assets
        val queue = ArrayDeque<String>()
        queue.add(BUNDLED)
        var count = 0
        while (queue.isNotEmpty()) {
            val rel = queue.removeFirst()
            val entries: Array<String> = runCatching { am.list(rel) }.getOrNull() ?: emptyArray()
            if (entries.isEmpty()) {
                val out = File(target, rel.removePrefix("$BUNDLED/"))
                out.parentFile?.mkdirs()
                runCatching {
                    am.open(rel).use { input ->
                        FileOutputStream(out).use { output -> input.copyTo(output, 64 * 1024) }
                    }
                    count++
                }
            } else {
                entries.forEach { child -> queue.add("$rel/$child") }
            }
        }
        runCatching { marker.createNewFile() }
        android.util.Log.i("WpAssets", "内置资源释放完成: $count 个文件")
        return target
    }

    /** 清空已导入资源（设置里"重新选择资源目录"用） */
    fun clear(context: Context) {
        runCatching { targetDir(context).deleteRecursively() }
        savePath(context, "")
    }
}
