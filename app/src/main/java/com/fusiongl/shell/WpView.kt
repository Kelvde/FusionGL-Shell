package com.fusiongl.shell

import android.content.Context
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import java.io.File

/**
 * 动态壁纸视图：把 .mpkg 解到缓存目录，交给 [WpRenderer] 渲染。
 *
 * 性能策略：
 *  - 贴图由 Rust 解码成 RGBA，一次性上传显存，之后不再读文件。
 *  - 帧率按质量档位控制（24/30/60fps）：用 RENDERMODE_WHEN_DIRTY + 定时 requestRender，
 *    静止壁纸不会空转满帧，画面几乎不动时显著降低功耗。
 *  - 只在可见时渲染，进后台直接暂停定时器。
 */
class WpView(context: Context, private val mpkgPath: String) : GLSurfaceView(context) {

    private val renderer: WpRenderer
    private var loaded = false
    private val handler = Handler(Looper.getMainLooper())
    private var ticking = false
    private var frameIntervalMs = 1000L / 30

    private val ticker = object : Runnable {
        override fun run() {
            if (!ticking) return
            requestRender()
            handler.postDelayed(this, frameIntervalMs)
        }
    }

    init {
        setEGLContextClientVersion(3)
        val dir = WpPreloader.cacheDir(context, mpkgPath)
        dir.mkdirs()
        renderer = WpRenderer(context, dir) { msg ->
            android.util.Log.i("FGLWallpaper", msg)
        }
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY

        // 关键修复：解包(磁盘层)在后台线程，load+上传(GPU层)必须在 GL 线程。
        // 先等磁盘层就绪（命中预加载缓存则瞬间返回），再把 load 放到 GL 线程执行。
        Thread {
            val manifest = File(dir, "manifest.json")
            val ver = runCatching {
                org.json.JSONObject(manifest.readText()).optInt("v", 0)
            }.getOrDefault(0)
            val need = !manifest.isFile || manifest.length() < 16 ||
                ver != CACHE_VERSION ||
                manifest.lastModified() < File(mpkgPath).lastModified()
            if (need) {
                runCatching { FglNative.nativeWpExtract("$mpkgPath|${dir.absolutePath}") }
            }
            // load() 内部会读 manifest 并 buildVertices；uploadAll 必须在 GL 线程，
            // 所以放到 queueEvent（GL 线程）里，surface 创建后才安全。
            queueEvent {
                renderer.load()
                loaded = true
                requestRender()
            }
        }.start()
    }

    /** 设置质量档位：0=性能(24fps) 1=普通(30fps) 2=高质(60fps+bloom) */
    fun setQuality(q: Int) {
        renderer.setQuality(q)
        frameIntervalMs = 1000L / when (q) {
            0 -> 24
            2 -> 60
            else -> 30
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean = false // 不拦截，让上层 UI 正常点击

    fun pauseRendering() {
        ticking = false
        handler.removeCallbacks(ticker)
        runCatching { onPause() }
    }

    fun resumeRendering() {
        runCatching { onResume() }
        if (!ticking) {
            ticking = true
            handler.post(ticker)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        resumeRendering()
    }

    override fun onDetachedFromWindow() {
        pauseRendering()
        super.onDetachedFromWindow()
    }

    val isLoaded: Boolean get() = loaded

    companion object {
        // 必须与 Rust wp::CACHE_VERSION 保持一致
        const val CACHE_VERSION = 3
        fun cacheRoot(ctx: Context): File = File(ctx.filesDir, "wallpaper_cache")
    }
}
