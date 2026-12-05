// SPDX-License-Identifier: GPL-3.0-or-later
// com.fusiongl.shell.WpNativeView
// 用 GLSurfaceView 承载完整 C++ Wallpaper Engine 渲染器。
package com.fusiongl.shell

import android.content.Context
import android.opengl.GLSurfaceView
import android.util.Log
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class WpNativeView(
    context: Context,
    private val cacheDir: File,
) : GLSurfaceView(context) {

    @Volatile private var handle = 0L

    /** 进游戏后置 true：停止渲染并保持引擎已释放，避免和游戏抢内存 */
    @Volatile private var suspended = false

    /** 记住 surface 是否就绪，用于返回时重建引擎 */
    @Volatile private var surfaceReady = false

    /**
     * 重建失败标志：wpCreate 失败时置 true，避免在 onDrawFrame 里每帧重试
     * （重建要解析整个 mpkg，每帧重试会把 GL 线程彻底卡死）。
     * 只有 restoreEngineAfterGame / onSurfaceCreated 才允许清除它重试。
     */
    @Volatile private var createFailed = false

    private fun log(msg: String) {
        Log.i("WpNativeView", msg)
        runCatching {
            val f = java.io.File("/sdcard/Download/FusionGL-Launcher/wpe-engine.log")
            f.parentFile?.mkdirs()
            f.appendText("[Kotlin] $msg\n")
        }
    }

    /** 在 GL 线程创建引擎（GL 上下文必须已就绪） */
    private fun createEngine() {
        if (handle != 0L || createFailed) return
        handle = try {
            // 资源目录优先用用户手机上已有的 Wallpaper Engine 正版资源
            // （开源版不内置，避免分发第三方版权资源）
            val assetsDir = WpAssets.resolve(context)
            if (assetsDir == null) {
                log("未找到 Wallpaper Engine 资源目录，场景壁纸无法渲染")
                handle = 0L
                return
            }
            log("assetsDir=${assetsDir.absolutePath}")
            WpNative.wpCreate(cacheDir.absolutePath, assetsDir.absolutePath, holder.surface)
        } catch (e: Throwable) {
            log("wpCreate 异常: ${e.message}")
            0L
        }
        if (handle == 0L) {
            createFailed = true
            log("wpCreate 失败，本次运行不再重试（避免每帧阻塞 GL 线程）")
            return
        }
        log("wpCreate handle=$handle ${runCatching { WpNative.wpInfo(handle) }.getOrDefault("")}")
    }

    /** 在 GL 线程销毁引擎（释放纹理 / FBO / shader 等全部显存与内存） */
    private fun destroyEngine() {
        if (handle != 0L) {
            runCatching { WpNative.wpDestroy(handle) }
            handle = 0L
            createFailed = false
            log("wpDestroy 完成，引擎资源已释放")
        }
    }

    private val renderer = object : Renderer {
        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            // 在 GL 线程创建应用（EGL 上下文此时已就绪）
            log("onSurfaceCreated cacheDir=${cacheDir.absolutePath} 存在=${cacheDir.isDirectory}")
            surfaceReady = true
            createFailed = false
            if (!suspended) {
                createEngine()
            }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            // 尺寸变化由 AndroidVideoDriver.resizeWindow 处理
        }

        override fun onDrawFrame(gl: GL10?) {
            // 进游戏期间完全不渲染：既省电，也保证不碰引擎资源
            if (suspended) return
            // 从游戏返回后引擎已被释放，这里在 GL 线程安全重建
            // （onDrawFrame 只在 surface 有效时被调用，比手动 createEngine 安全）
            if (handle == 0L) {
                createEngine()
            }
            if (handle != 0L) {
                runCatching { WpNative.wpRender(handle) }
                    .onFailure { log("render 异常: ${it.message}") }
            }
        }
    }

    init {
        setEGLContextClientVersion(3)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    /**
     * 进入游戏前调用：停止渲染并释放 C++ 引擎占用的全部 GL 资源。
     *
     * 为什么不直接摘掉 GLSurfaceView：
     * 0.9.119 试过摘视图树 + 重建 UI，实测进游戏后进程被系统杀掉，已回退。
     * 这里保留视图与 EGL 上下文，只释放引擎内部资源（纹理 / FBO / shader），
     * 那是内存占用的绝对大头，且释放后 GL 上下文完好，返回时可原地重建。
     *
     * @param waitMs 等待 GL 线程完成销毁的最长时间；0 表示不等待
     */
    fun releaseEngineForGame(waitMs: Long = 0) {
        suspended = true
        renderMode = RENDERMODE_WHEN_DIRTY
        if (!surfaceReady) return

        val latch = CountDownLatch(1)
        queueEvent {
            try {
                destroyEngine()
            } finally {
                latch.countDown()
            }
        }
        if (waitMs > 0) {
            runCatching { latch.await(waitMs, TimeUnit.MILLISECONDS) }
        }
    }

    /**
     * 从游戏返回后调用：恢复渲染。
     * 引擎重建交给 onDrawFrame（GL 线程 + surface 有效时才创建），避免在
     * surface 已失效时手动调用 wpCreate 导致崩溃。
     */
    fun restoreEngineAfterGame() {
        suspended = false
        createFailed = false
        renderMode = RENDERMODE_CONTINUOUSLY
        requestRender()
    }

    override fun onDetachedFromWindow() {
        queueEvent { destroyEngine() }
        super.onDetachedFromWindow()
    }
}
