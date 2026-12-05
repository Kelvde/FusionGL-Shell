package com.fusiongl.shell

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * U6 修复：自绘深色滑块，替代 android.widget.SeekBar。
 *
 * 系统 SeekBar 在深色界面里是浅色轨道 + 系统配色，非常突兀。
 * 这个版本：圆角轨道 + 青色进度 + 白色圆点手柄，触摸拖动即时响应。
 */
class FglSlider(ctx: Context) : View(ctx) {

    var max: Int = 100
        set(v) { field = v.coerceAtLeast(1); invalidate() }

    var progress: Int = 0
        set(v) { field = v.coerceIn(0, max); invalidate() }

    /** 拖动结束（松手）时回调，避免拖动过程中频繁触发重活 */
    var onProgressChanged: ((Int) -> Unit)? = null
    var onProgressCommitted: ((Int) -> Unit)? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A3A55")
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#35D0C0")
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F2F5F8")
    }
    private val rect = RectF()
    private var dragging = false

    private fun dp(v: Float) = v * resources.displayMetrics.density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = dp(34f).toInt()
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val padH = dp(10f)
        val cy = height / 2f
        val trackH = dp(8f)
        val left = padH
        val right = width - padH
        val ratio = if (max <= 0) 0f else progress.toFloat() / max
        val thumbX = left + (right - left) * ratio

        // 底轨
        rect.set(left, cy - trackH / 2, right, cy + trackH / 2)
        canvas.drawRoundRect(rect, trackH / 2, trackH / 2, trackPaint)
        // 已选进度
        if (thumbX > left) {
            rect.set(left, cy - trackH / 2, thumbX, cy + trackH / 2)
            canvas.drawRoundRect(rect, trackH / 2, trackH / 2, fillPaint)
        }
        // 手柄
        canvas.drawCircle(thumbX, cy, dp(if (dragging) 11f else 9f), thumbPaint)
        canvas.drawCircle(thumbX, cy, dp(if (dragging) 7f else 6f), fillPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                dragging = true
                updateFromTouch(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                updateFromTouch(event.x)
                onProgressCommitted?.invoke(progress)
                invalidate()
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun updateFromTouch(x: Float) {
        val padH = dp(10f)
        val left = padH
        val right = width - padH
        if (right <= left) return
        val ratio = ((x - left) / (right - left)).coerceIn(0f, 1f)
        val v = (ratio * max).toInt()
        if (v != progress) {
            progress = v
            onProgressChanged?.invoke(v)
        }
    }
}
