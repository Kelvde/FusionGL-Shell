package com.fusiongl.shell

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * 场景壁纸预加载器（磁盘层）。
 *
 * 解决"必须退出重进才显示"的问题：
 * 壁纸显示慢的根因是首次进入时要同步做 Rust 解包（mpkg → manifest + 贴图 bin），
 * 这一步在主线程/视图创建时做会卡顿甚至时序错乱。
 *
 * 预加载策略：
 *  - 在应用空闲时（启动后、选壁纸后）提前把 mpkg 解包到缓存目录
 *  - 校验缓存版本 v 和时间戳，避免用旧数据
 *  - 预热完成后，WpView 创建时只需读 manifest + GPU 上传，秒开
 *
 * 注意：GPU 层（纹理上传、shader 编译）必须在 GL 线程做，由 WpRenderer 负责，
 * 这里只做磁盘层。两层解耦是"预加载对未来重要"的关键设计。
 */
object WpPreloader {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val inFlight = HashSet<String>()
    private val done = HashSet<String>()
    private val listeners = HashMap<String, MutableList<(Boolean) -> Unit>>()

    fun cacheDir(ctx: Context, mpkgPath: String): File =
        File(ctx.filesDir, "wallpaper_cache/v3_" + mpkgPath.hashCode().toUInt().toString(16))

    /** 判断缓存是否就绪（版本正确 + manifest 存在 + 比源文件新） */
    fun isReady(ctx: Context, mpkgPath: String): Boolean {
        val p = File(mpkgPath)
        if (!p.isFile) return false
        val dir = cacheDir(ctx, mpkgPath)
        val mf = File(dir, "manifest.json")
        if (!mf.isFile || mf.length() < 16) return false
        val ver = runCatching { JSONObject(mf.readText()).optInt("v", 0) }.getOrDefault(0)
        if (ver != WpView.CACHE_VERSION) return false
        if (mf.lastModified() < p.lastModified()) return false
        return true
    }

    /**
     * 预热一个 mpkg。已在缓存中则立即回调 true；否则后台解包。
     * 多次调用同一个路径只会解包一次，全部回调都会收到结果。
     */
    fun preload(ctx: Context, mpkgPath: String, onDone: ((Boolean) -> Unit)? = null) {
        if (mpkgPath.isBlank() || !File(mpkgPath).isFile) {
            onDone?.invoke(false); return
        }
        if (onDone != null) {
            synchronized(listeners) {
                listeners.getOrPut(mpkgPath) { mutableListOf() }.add(onDone)
            }
        }
        if (isReady(ctx, mpkgPath)) {
            fire(mpkgPath, true); return
        }
        synchronized(inFlight) {
            if (!inFlight.add(mpkgPath)) return  // 正在解包，等它完成统一回调
        }
        val dir = cacheDir(ctx, mpkgPath)
        dir.mkdirs()
        Thread {
            val ok = runCatching {
                val raw = FglNative.nativeWpExtract("$mpkgPath|${dir.absolutePath}")
                !raw.startsWith("ERROR")
            }.getOrDefault(false)
            synchronized(inFlight) { inFlight.remove(mpkgPath) }
            if (ok) synchronized(done) { done.add(mpkgPath) }
            Log.i("FGLWallpaper", "预加载 $mpkgPath: ${if (ok) "完成" else "失败"}")
            mainHandler.post { fire(mpkgPath, ok) }
        }.start()
    }

    private fun fire(path: String, ok: Boolean) {
        val cbs = synchronized(listeners) { listeners.remove(path)?.toList() ?: emptyList() }
        cbs.forEach { runCatching { it(ok) } }
    }

    /** 应用启动时预热当前设置的壁纸 */
    fun warmCurrent(ctx: Context) {
        val p = runCatching {
            val f = File("/sdcard/MC实例/fusiongl_settings.json")
            if (f.isFile) JSONObject(f.readText()).optString("wallpaperPath", "") else ""
        }.getOrDefault("")
        if (p.isNotBlank()) preload(ctx, p)
    }
}
