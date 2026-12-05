package com.fusiongl.shell

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

/**
 * L2 修复：统一网络/本地图片加载器。
 *
 * 修掉的老问题（原 LauncherActivity 里每个列表项直接 new Thread + decodeStream）：
 *   1. 每个列表项开一个线程 → 一页 20 项就是 20 个线程，翻页再翻倍
 *   2. InputStream 从不关闭 → 文件句柄泄露
 *   3. 无缓存 → 每次重建都重新下载同一张图
 *   4. Bitmap 不限制尺寸 → 大图直接 OOM
 *   5. View 已被回收仍 setImageBitmap → 偶发崩溃
 *
 * 现在的做法：
 *   - 固定 4 线程池，并发可控
 *   - LruCache 内存缓存（按 1/8 可用内存）
 *   - 按目标尺寸采样解码（inSampleSize）
 *   - setTag 校验：View 复用时旧任务结果直接丢弃
 *   - 流用 use{} 保证关闭
 */
object ImageLoader {
    private const val TAG_KEY = 0x7F0A0001
    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())

    private val cache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).toInt().coerceAtLeast(8 * 1024 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** 加载网络图到 ImageView。view 复用或已回收时自动丢弃结果。 */
    fun load(url: String, view: ImageView, targetPx: Int = 120) {
        if (url.isBlank()) return
        cache.get(url)?.let { if (!it.isRecycled) { view.setImageBitmap(it); return } }
        view.tag = TAG_KEY to url
        pool.execute {
            val bmp = runCatching { decode(url, targetPx) }.getOrNull() ?: return@execute
            if (bmp.isRecycled) return@execute
            cache.put(url, bmp)
            main.post {
                val tag = view.tag
                if (tag is Pair<*, *> && tag.first == TAG_KEY && tag.second == url) {
                    if (!bmp.isRecycled) view.setImageBitmap(bmp)
                }
            }
        }
    }

    /** 加载本地文件图 */
    fun loadFile(file: File, view: ImageView, targetPx: Int = 120) {
        load("file://" + file.absolutePath, view, targetPx)
    }

    fun clear() = cache.evictAll()

    private fun decode(url: String, targetPx: Int): Bitmap? =
        if (url.startsWith("file://")) {
            val f = File(url.removePrefix("file://"))
            if (!f.isFile) null else decodeFile(f, targetPx)
        } else {
            val conn = java.net.URL(url).openConnection()
            conn.connectTimeout = 6000
            conn.readTimeout = 8000
            // 用 use{} 保证流关闭（老代码从不关闭）
            conn.getInputStream().use { ins -> decodeBytes(ins.readBytes(), targetPx) }
        }

    private fun decodeFile(f: File, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        val sample = sampleFor(bounds, targetPx)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(f.absolutePath, opts)
    }

    private fun decodeBytes(bytes: ByteArray, targetPx: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val sample = sampleFor(bounds, targetPx)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /** 算采样率：目标是 targetPx 的 2 倍以内即可，避免解码过大 */
    private fun sampleFor(bounds: BitmapFactory.Options, targetPx: Int): Int {
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return 1
        var sample = 1
        while (bounds.outWidth / sample > targetPx * 2 ||
               bounds.outHeight / sample > targetPx * 2) {
            sample *= 2
        }
        return sample
    }
}
