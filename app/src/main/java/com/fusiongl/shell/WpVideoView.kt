package com.fusiongl.shell

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.util.Log
import android.view.TextureView
import java.io.File

/**
 * 视频类 Wallpaper Engine 壁纸（.mpkg 里内嵌 mp4）。
 *
 * 用 TextureView + MediaPlayer 而不是 VideoView：
 * VideoView 在作为底层 View 且上面盖着复杂 UI 时，surface 创建/尺寸经常不对，
 * 表现为"显示第一帧图片不动"或比例错乱。TextureView 直接挂在视图树里，
 * surface 生命周期自己可控，缩放用 Matrix 精确按视频比例居中裁切。
 */
class WpVideoView(context: Context, private val mpkgPath: String) : TextureView(context),
    TextureView.SurfaceTextureListener {

    private var player: MediaPlayer? = null
    private var ready = false
    private var loopCheckHandler: android.os.Handler? = null
    private var videoDurationMs = 0
    private var videoW = 0
    private var videoH = 0

    init {
        // 硬件层合成：避免上层半透明卡片变化触发整屏重绘导致视频掉帧
        setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
        surfaceTextureListener = this
        val dir = File(context.filesDir, "wallpaper_video/" + mpkgPath.hashCode().toUInt().toString(16))
        dir.mkdirs()
        val mp4 = File(dir, "wallpaper.mp4")

        Thread {
            try {
                // 每次都校验：缓存文件必须 >1MB 且是有效 mp4 头（ftyp）
                if (!validMp4(mp4)) {
                    val raw = FglNative.nativeWpVideo("$mpkgPath|${dir.absolutePath}")
                    Log.i("FGLWallpaper", "video extract: ${raw.take(160)}")
                }
                if (validMp4(mp4)) {
                    post { openPlayer(mp4) }
                } else {
                    Log.e("FGLWallpaper", "视频提取失败，文件无效: ${mp4.length()}")
                }
            } catch (e: Throwable) {
                Log.e("FGLWallpaper", "视频壁纸提取异常: ${e.message}")
            }
        }.start()
    }

    private fun validMp4(f: File): Boolean {
        if (!f.isFile || f.length() < 1024) return false
        return runCatching {
            f.inputStream().use { ins ->
                val head = ByteArray(12)
                val n = ins.read(head)
                // ISO BMFF: 前 4 字节是 box 长度，接着必须是 "ftyp"
                n >= 12 && head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() &&
                    head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte()
            }
        }.getOrDefault(false)
    }

    private fun openPlayer(mp4: File) {
        runCatching {
            val p = MediaPlayer()
            player = p
            p.setDataSource(mp4.absolutePath)
            p.isLooping = true
            p.setVolume(0f, 0f)
            p.setOnVideoSizeChangedListener { _, w, h ->
                videoW = w; videoH = h
                applyScale()
                Log.i("FGLWallpaper", "视频尺寸 ${w}x${h}")
            }
            p.setOnPreparedListener { mp ->
                ready = true
                surfaceTexture?.let { st ->
                    runCatching { mp.setSurface(android.view.Surface(st)) }
                }
                applyScale()
                videoDurationMs = mp.duration
                mp.isLooping = false   // 用自己的接缝处理代替系统 loop
                mp.start()
                startLoopSeamCheck()
                Log.i("FGLWallpaper", "视频壁纸播放中 ${mp4.length()} 字节 时长=${videoDurationMs}ms")
            }
            p.setOnErrorListener { _, what, extra ->
                Log.e("FGLWallpaper", "视频播放错误 what=$what extra=$extra")
                false
            }
            p.prepareAsync()
        }.onFailure {
            Log.e("FGLWallpaper", "播放器初始化失败: ${it.message}")
        }
    }

    /**
     * 循环接缝处理：在距离结尾 ~350ms 时提前 seek 回 0。
     * 这样跳过结尾可能的解码停顿/黑帧，让循环点更平滑。
     * 用一个低频（每 200ms）检查，开销可忽略。
     */
    private fun startLoopSeamCheck() {
        loopCheckHandler?.removeCallbacksAndMessages(null)
        loopCheckHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val check = object : Runnable {
            override fun run() {
                val p = player
                if (p == null || !ready) return
                runCatching {
                    if (videoDurationMs > 1000 && p.isPlaying) {
                        val remain = videoDurationMs - p.currentPosition
                        if (remain in 1..350) {
                            p.seekTo(0)
                            Log.i("FGLWallpaper", "循环接缝：提前 seek 回 0（remain=$remain）")
                        }
                    }
                }
                loopCheckHandler?.postDelayed(this, 200L)
            }
        }
        loopCheckHandler?.post(check)
    }

    /**
     * CENTER_CROP（铺满、等比、不变形）。
     *
     * 关键：TextureView 在应用 Transform 之前，已经把视频拉伸铺满了整个 view。
     * 所以 Transform 的 scale 不是"视频→屏幕"的比例，而是在"已铺满"基础上做的修正：
     *   view 比视频更宽 → 视频被拉扁了，纵向放大 sy=屏幕比/视频比 把比例拉回来，上下溢出裁切
     *   view 比视频更高 → 视频被拉长了，横向放大 sx=视频比/屏幕比 把比例拉回来，左右溢出裁切
     * 之前直接用 max(屏宽/视频宽, ...) 当 scale，等于把铺满的画面又缩小 → 壁纸缩在左上角。
     */
    private fun applyScale() {
        if (videoW <= 0 || videoH <= 0 || width <= 0 || height <= 0) return
        val videoRatio = videoW.toFloat() / videoH
        val viewRatio = width.toFloat() / height
        val sx: Float
        val sy: Float
        if (viewRatio > videoRatio) {
            // view 比视频更宽：视频已被横向拉宽变扁 → 纵向放大把比例拉回来，上下溢出裁切
            sx = 1f; sy = viewRatio / videoRatio
        } else {
            // view 比视频更高：视频被纵向拉长 → 横向放大把比例拉回来，左右溢出裁切
            sx = videoRatio / viewRatio; sy = 1f
        }
        // 以 view 中心为轴缩放，溢出部分被裁掉
        val m = android.graphics.Matrix()
        m.setScale(sx, sy, width / 2f, height / 2f)
        setTransform(m)
        Log.i("FGLWallpaper", "视频CENTER_CROP ${videoW}x${videoH}→${width}x${height} sx=$sx sy=$sy")
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        applyScale()
        player?.let { p ->
            runCatching { p.setSurface(android.view.Surface(st)) }
            if (ready) runCatching { if (!p.isPlaying) p.start() }
        }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = applyScale()

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        player?.let { runCatching { it.setSurface(null) } }
        return true
    }

    private var frameCount = 0
    private var lastFpsNs = 0L
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
        // 帧率诊断：每 2 秒打一次，方便确认掉帧是否发生在解码端
        frameCount++
        val now = System.nanoTime()
        if (lastFpsNs == 0L) lastFpsNs = now
        if (now - lastFpsNs >= 2_000_000_000L) {
            val fps = frameCount * 1_000_000_000L / (now - lastFpsNs)
            Log.i("FGLWallpaper", "视频实际帧率=${fps}fps")
            frameCount = 0; lastFpsNs = now
        }
    }

    fun pausePlayback() {
        runCatching { player?.takeIf { it.isPlaying }?.pause() }
    }

    fun resumePlayback() {
        runCatching { player?.takeIf { ready && !it.isPlaying }?.start() }
    }

    fun release() {
        loopCheckHandler?.removeCallbacksAndMessages(null)
        loopCheckHandler = null
        runCatching { player?.release() }
        player = null
    }
}
