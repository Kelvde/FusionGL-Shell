package com.fusiongl.shell

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewTreeObserver
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.roundToInt

/**
 * 输入放大镜（照搬 FCL 的 InputMagnifierView 行为，代码自行实现）。
 *
 * 系统输入法弹出遮挡游戏画面时，显示一个悬浮小窗，
 * 实时抓取游戏 TextureView 的画面，支持双指缩放 / 单指拖动，
 * 让玩家能看到被输入法挡住的游戏内容。
 */
class InputMagnifierView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private val viewport = MagnifierViewport(context)
    private val magnifierWindow = FrameLayout(context)
    private val showButton = FrameLayout(context)
    private val settingsPanel = LinearLayout(context)
    private val autoShowCheckBox = CheckBox(context)
    private val visibleFrame = Rect()
    private val locationOnScreen = IntArray(2)
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { updateInputState() }

    private var registeredObserver: ViewTreeObserver? = null
    private var textureView: TextureView? = null
    private var touchInput: TouchCharInput? = null
    private var frame: Bitmap? = null
    private var dismissedForInput = false
    private var inputOccludesGame = false
    private var lastCaptureTime = 0L

    /** 自动显示开关（外部可读写并持久化） */
    /** 自动显示开关变化回调（供外部持久化） */
    var autoShowCallback: ((Boolean) -> Unit)? = null

    var autoShow: Boolean = true
        set(value) {
            field = value
            autoShowCheckBox.isChecked = value
            autoShowCallback?.invoke(value)
        }

    init {
        isFocusable = false
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS

        magnifierWindow.addView(viewport, LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val windowParams = LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL)
        windowParams.topMargin = dp(12f)
        windowParams.bottomMargin = dp(12f)
        addView(magnifierWindow, windowParams)

        // 右上角工具栏：设置 / 关闭
        val toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg(Color.argb(166, 0, 0, 0), 8f)
        }
        val moreBtn = iconButton("⚙") { settingsPanel.visibility = if (settingsPanel.visibility == VISIBLE) GONE else VISIBLE }
        val closeBtn = iconButton("✕") { close() }
        toolbar.addView(moreBtn, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        toolbar.addView(closeBtn, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        val toolbarParams = LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        toolbarParams.setMargins(dp(8f), dp(8f), dp(8f), dp(8f))
        magnifierWindow.addView(toolbar, toolbarParams)

        // 设置面板：自动显示勾选
        settingsPanel.apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.argb(217, 0, 0, 0), 8f)
            setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
            visibility = GONE
        }
        autoShowCheckBox.apply {
            text = "输入法弹出时自动放大"
            setTextColor(Color.WHITE)
            isFocusable = false
            isChecked = autoShow
            setOnCheckedChangeListener { _, c ->
                autoShow = c
            }
        }
        settingsPanel.addView(autoShowCheckBox, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val settingsParams = LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        settingsParams.topMargin = dp(56f)
        settingsParams.rightMargin = dp(8f)
        magnifierWindow.addView(settingsPanel, settingsParams)

        // 右下角显示按钮
        showButton.background = roundedBg(Color.argb(140, 0, 0, 0), 20f)
        showButton.addView(iconButton("🔍") { setMagnifierVisible(true) },
            LayoutParams(dp(40f), dp(40f)))
        val showParams = LayoutParams(dp(40f), dp(40f), Gravity.BOTTOM or Gravity.END)
        showParams.setMargins(dp(16f), dp(16f), dp(16f), dp(16f))
        addView(showButton, showParams)

        visibility = GONE
        refreshTheme()
    }

    fun setup(tv: TextureView, input: TouchCharInput, autoShowValue: Boolean) {
        textureView = tv
        touchInput = input
        autoShow = autoShowValue
        updateInputState()
    }

    /** 抓帧（30fps 节流） */
    fun captureFrame(force: Boolean = false) {
        if (!isMagnifierVisible()) return
        val tv = textureView ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastCaptureTime < 33L) return
        lastCaptureTime = now
        val w = tv.width
        val h = tv.height
        if (!tv.isAvailable || w <= 0 || h <= 0) return
        var target = frame
        if (target == null || target.width != w || target.height != h) {
            target = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        val captured = try { tv.getBitmap(target) } catch (_: RuntimeException) { return }
        if (captured != null) {
            frame = captured
            viewport.setFrame(captured)
        }
    }

    fun isMagnifierVisible(): Boolean = isShown && magnifierWindow.isShown

    private fun close() {
        dismissedForInput = true
        setMagnifierVisible(false)
    }

    private fun setMagnifierVisible(visible: Boolean) {
        magnifierWindow.visibility = if (visible) VISIBLE else GONE
        showButton.visibility = if (visible) GONE else VISIBLE
        if (visible) {
            dismissedForInput = false
            captureFrame(force = true)
        } else {
            settingsPanel.visibility = GONE
        }
    }

    /** 输入法遮挡游戏时自动显示 */
    private fun updateInputState() {
        val input = touchInput ?: return
        rootView.getWindowVisibleDisplayFrame(visibleFrame)
        val inputActive = input.isEnabled
        if (!inputActive) dismissedForInput = false
        // 遮挡高度 = 输入法顶部到底部（用屏幕高度 - 可见区域底部估算）
        val screenH = resources.displayMetrics.heightPixels
        getLocationOnScreen(locationOnScreen)
        val occluded = if (input.isImeVisible() && screenH > 0) {
            (screenH - visibleFrame.bottom).coerceAtLeast(0)
        } else 0
        if (occluded <= 0) {
            inputOccludesGame = false
            visibility = GONE
            return
        }
        val availableHeight = maxOf(0, minOf(height, visibleFrame.bottom - locationOnScreen[1]))
        val bottomPadding = maxOf(0, height - availableHeight)
        if (paddingBottom != bottomPadding) setPadding(0, 0, 0, bottomPadding)
        val windowWidth = (width * 0.6f).roundToInt()
        val wp = magnifierWindow.layoutParams
        if (wp.width != windowWidth) {
            wp.width = windowWidth
            magnifierWindow.layoutParams = wp
        }
        visibility = VISIBLE
        if (!inputOccludesGame) {
            inputOccludesGame = true
            setMagnifierVisible(!dismissedForInput && autoShow)
        }
    }

    private fun refreshTheme() {
        magnifierWindow.background = roundedBg(Color.BLACK, 12f)
        magnifierWindow.foreground = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = dp(12f).toFloat()
            setStroke(dp(3f), Color.WHITE)
        }
    }

    private fun iconButton(label: String, click: () -> Unit): View =
        android.widget.TextView(context).apply {
            text = label
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            isFocusable = false
            setOnClickListener { click() }
        }

    private fun roundedBg(color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        registeredObserver = viewTreeObserver.also { it.addOnGlobalLayoutListener(layoutListener) }
    }

    override fun onDetachedFromWindow() {
        registeredObserver?.let { obs ->
            if (obs.isAlive) runCatching { obs.removeOnGlobalLayoutListener(layoutListener) }
        }
        registeredObserver = null
        super.onDetachedFromWindow()
    }

    /** 放大镜视口：抓帧 Bitmap 的缩放/平移绘制 */
    private class MagnifierViewport(context: Context) : View(context) {

        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val sourceRect = Rect()
        private val destRect = Rect()
        private val scaleDetector: ScaleGestureDetector
        private var frame: Bitmap? = null
        private var zoom = 1.0f
        private var sourceCenterX = 0f
        private var sourceCenterY = 1.0f
        private var lastCX = 0f
        private var lastCY = 0f
        private var pendingPanX = 0f
        private var pendingPanY = 0f

        init {
            setBackgroundColor(Color.BLACK)
            isFocusable = false
            isClickable = true
            scaleDetector = ScaleGestureDetector(context,
                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScale(d: ScaleGestureDetector): Boolean {
                        applyGesture(d.scaleFactor, d.focusX, d.focusY, pendingPanX, pendingPanY)
                        return true
                    }
                })
        }

        fun setFrame(bmp: Bitmap) { frame = bmp; invalidate() }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bmp = frame ?: return
            if (bmp.width <= 0 || bmp.height <= 0 || width <= 0 || height <= 0) return
            val sw = sourceWidth(zoom)
            val sh = sourceHeight(zoom)
            val cx = clampedCenterX(sw)
            val cy = clampedCenterY(sh)
            val left = clampInt((cx - sw / 2f).roundToInt(), 0, bmp.width - sw)
            val top = clampInt((cy - sh / 2f).roundToInt(), 0, bmp.height - sh)
            sourceRect.set(left, top, left + sw, top + sh)
            destRect.set(0, 0, width, height)
            canvas.drawBitmap(bmp, sourceRect, destRect, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    lastCX = ev.x; lastCY = ev.y
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    lastCX = centroid(ev, true); lastCY = centroid(ev, false)
                }
                MotionEvent.ACTION_MOVE -> {
                    val cx = centroid(ev, true)
                    val cy = centroid(ev, false)
                    pendingPanX = cx - lastCX
                    pendingPanY = cy - lastCY
                    lastCX = cx; lastCY = cy
                }
            }
            scaleDetector.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_MOVE && ev.pointerCount == 1) {
                applyGesture(1f, lastCX, lastCY, pendingPanX, pendingPanY)
            }
            if (ev.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                lastCX = centroidExcluding(ev, ev.actionIndex, true)
                lastCY = centroidExcluding(ev, ev.actionIndex, false)
            } else if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                finishGesture()
            }
            return true
        }

        private fun applyGesture(factor: Float, fx: Float, fy: Float, px: Float, py: Float) {
            val bmp = frame ?: return
            if (width <= 0 || height <= 0) return
            val oldZoom = zoom
            val newZoom = clampFloat(oldZoom * factor, 1f, 4f)
            val oldCX = clampedCenterX(sourceWidth(oldZoom))
            val oldCY = clampedCenterY(sourceHeight(oldZoom))
            val fox = fx - width / 2f
            val foy = fy - height / 2f
            val nx = oldCX + fox / oldZoom - fox / newZoom - px * 0.8f / newZoom
            val ny = oldCY + foy / oldZoom - foy / newZoom - py * 0.8f / newZoom
            zoom = newZoom
            sourceCenterX = clampFloat(nx / bmp.width, 0f, 1f)
            sourceCenterY = clampFloat(ny / bmp.height, 0f, 1f)
            invalidate()
        }

        private fun finishGesture() {
            val bmp = frame ?: return
            if (width <= 0 || height <= 0) return
            sourceCenterX = clampedCenterX(sourceWidth(zoom)) / bmp.width
            sourceCenterY = clampedCenterY(sourceHeight(zoom)) / bmp.height
        }

        private fun sourceWidth(z: Float): Int {
            val bmp = frame ?: return 1
            return clampInt((width * fitScale(bmp) / z).roundToInt(), 1, bmp.width)
        }

        private fun sourceHeight(z: Float): Int {
            val bmp = frame ?: return 1
            return clampInt((height * fitScale(bmp) / z).roundToInt(), 1, bmp.height)
        }

        private fun fitScale(bmp: Bitmap): Float =
            1f.coerceAtMost(bmp.width / width.toFloat().coerceAtLeast(1f))
                .coerceAtMost(bmp.height / height.toFloat().coerceAtLeast(1f))

        private fun clampedCenterX(sw: Int): Float {
            val bmp = frame ?: return 0f
            val half = sw / 2f
            return clampFloat(sourceCenterX * bmp.width, half, half.coerceAtLeast(bmp.width - half))
        }

        private fun clampedCenterY(sh: Int): Float {
            val bmp = frame ?: return 0f
            val half = sh / 2f
            return clampFloat(sourceCenterY * bmp.height, half, half.coerceAtLeast(bmp.height - half))
        }

        private fun centroid(ev: MotionEvent, x: Boolean): Float = centroidExcluding(ev, -1, x)

        private fun centroidExcluding(ev: MotionEvent, exclude: Int, x: Boolean): Float {
            var sum = 0f; var n = 0
            for (i in 0 until ev.pointerCount) {
                if (i != exclude) {
                    sum += if (x) ev.getX(i) else ev.getY(i)
                    n++
                }
            }
            return if (n == 0) 0f else sum / n
        }

        private fun clampFloat(v: Float, lo: Float, hi: Float) = lo.coerceAtLeast(hi.coerceAtMost(v))
        private fun clampInt(v: Int, lo: Int, hi: Int) = lo.coerceAtLeast(hi.coerceAtMost(v))
    }
}
