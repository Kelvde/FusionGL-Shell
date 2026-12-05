package com.fusiongl.shell

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

/**
 * 虚拟快捷物品栏（参考 FCL 的 GameItemBar 行为，代码自行实现）。
 *
 * 一块贴在屏幕底部的真实 View，分成 9 格：
 *  - 点击第 N 格 → 发数字键 N（选中对应物品栏）
 *  - 按住滑动到别的格 → 连续切栏
 *  - 双击同一格 → 发 F（与副手交换物品）
 *
 * 尺寸由外部设置（宽度=9格总宽，高度=单格高），横向居中、纵向贴底。
 */
class HotbarView(
    context: Context,
    private val onKey: (Int) -> Unit,
    /** 双击同一格 → 交换副手 */
    private val onSwapHands: () -> Unit,
) : View(context) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#2235D0C0")
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#CC35D0C0")
        strokeWidth = 2f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 28f
    }

    private var lastSlot = 0
    private var lastClickTime = 0L
    private var lastClickSlot = 0
    private var activePointerId = -1
    /** 独立透明度（0=完全透明但功能仍在，100=完全可见）。不受全局布局透明度影响。 */
    private var hotbarAlpha = 0f
    /** 强制显示（调大小时临时开启，忽略 hotbarAlpha） */
    private var forceVisible = false
    /** 调参数时的高亮状态 */
    private var highlightUntil = 0L
    private val highlightStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFFF4080")
        strokeWidth = 6f
    }

    /** 设置独立透明度（0~100）。0=完全透明但依然可点击。 */
    fun setHotbarAlpha(value: Int) {
        hotbarAlpha = (value.coerceIn(0, 100) / 100f)
        refreshVisualAlpha()
    }

    /** 调试时强制显示（忽略透明度），结束后恢复 */
    fun setForceVisible(on: Boolean) {
        forceVisible = on
        refreshVisualAlpha()
    }

    private fun refreshVisualAlpha() {
        val visible = forceVisible || hotbarAlpha > 0f
        alpha = if (visible) 1f else 0f
        invalidate()
    }

    /** 调参数时调用：高亮边界 1.5 秒 */
    fun flashBoundary() {
        highlightUntil = System.currentTimeMillis() + 1500L
        invalidate()
        postDelayed({ invalidate() }, 1600L)
    }

    init {
        setWillNotDraw(false)
        isClickable = true
        // 默认完全透明：功能在（能点），但看不见
        refreshVisualAlpha()
    }

    private fun slotAt(x: Float): Int {
        if (x < 0 || x > width) return 0
        val cellW = width / 9f
        return ((x / cellW).toInt() + 1).coerceIn(1, 9)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(ev.actionIndex)
                val slot = slotAt(ev.x)
                if (slot > 0) {
                    onKey(48 + slot) // GLFW KEY_1..KEY_9 = 49..57? 需确认
                    val now = System.currentTimeMillis()
                    if (now - lastClickTime < 250 && slot == lastClickSlot) {
                        onSwapHands()
                        lastClickTime = 0
                        lastClickSlot = 0
                    } else {
                        lastClickTime = now
                        lastClickSlot = slot
                    }
                    lastSlot = slot
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId >= 0) {
                    val idx = ev.findPointerIndex(activePointerId)
                    if (idx >= 0) {
                        val slot = slotAt(ev.getX(idx))
                        if (slot > 0 && slot != lastSlot) {
                            onKey(48 + slot)
                            lastSlot = slot
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_POINTER_UP -> {
                activePointerId = -1
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val cellW = width / 9f
        for (i in 0 until 9) {
            val l = i * cellW
            canvas.drawRect(l + 1f, 1f, l + cellW - 1f, height - 1f, fillPaint)
            canvas.drawRect(l + 1f, 1f, l + cellW - 1f, height - 1f, strokePaint)
            val label = (i + 1).toString()
            val x = l + cellW / 2f
            val y = height / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, x, y, textPaint)
        }
        // 调参数时高亮整个边界（FCL 同款：manually 改变时闪边界）
        if (System.currentTimeMillis() < highlightUntil) {
            canvas.drawRect(3f, 3f, width - 3f, height - 3f, highlightStroke)
        }
    }
}
