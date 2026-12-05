package com.fusiongl.shell

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

/**
 * 虚拟鼠标触摸板（照搬 FCL 的架构）。
 *
 * 关键设计：它是一块**独立的全屏 View**，铺在虚拟按键层的最底下。
 * 手指落在按钮/摇杆上 → 那些 View 消费，这里收不到；
 * 手指落在空白区 → 这里收到，驱动鼠标。
 * 多指由 Android 原生分发处理，天然互不干扰（不再在 Activity 里手动拦截）。
 */
class TouchPadView(
    context: Context,
    /** 控制模式：0=关闭 1=滑动控制 2=点击控制 */
    private val modeProvider: () -> Int,
    private val sensitivityProvider: () -> Float,
    private val onMove: (dx: Float, dy: Float) -> Unit,
    private val onTap: (x: Float, y: Float) -> Unit,
    private val onLongPress: () -> Unit,
    private val longPressMsProvider: () -> Long,
) : View(context) {

    /** 每根手指的上次位置（多指独立跟踪） */
    private val lastX = HashMap<Int, Float>()
    private val lastY = HashMap<Int, Float>()
    private var longPressRunnable: Runnable? = null
    private var handler: android.os.Handler? = null

    init {
        setWillNotDraw(true) // 不绘制任何东西，纯触摸层
        isClickable = true
        handler = android.os.Handler(android.os.Looper.getMainLooper())
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val mode = modeProvider()
        if (mode <= 0) return false

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = ev.actionIndex
                val id = ev.getPointerId(idx)
                val x = ev.getX(idx)
                val y = ev.getY(idx)
                lastX[id] = x
                lastY[id] = y
                if (mode == 2) {
                    // 点击控制：绝对定位 + 自动左键
                    onTap(x, y)
                }
                // 长按 = 右键
                cancelLongPressR()
                val r = Runnable { runCatching { onLongPress() } }
                longPressRunnable = r
                handler?.postDelayed(r, longPressMsProvider().coerceIn(100, 1500))
            }

            MotionEvent.ACTION_MOVE -> {
                if (mode != 1) return true
                // 遍历所有 pointer：每根手指独立累加位移
                for (i in 0 until ev.pointerCount) {
                    val id = ev.getPointerId(i)
                    val x = ev.getX(i)
                    val y = ev.getY(i)
                    val px = lastX[id] ?: x
                    val py = lastY[id] ?: y
                    val dx = x - px
                    val dy = y - py
                    if (dx != 0f || dy != 0f) {
                        onMove(dx * sensitivityProvider(), dy * sensitivityProvider())
                        // 有移动就取消长按
                        if (kotlin.math.abs(dx) > 2f || kotlin.math.abs(dy) > 2f) cancelLongPressR()
                    }
                    lastX[id] = x
                    lastY[id] = y
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val idx = ev.actionIndex.coerceIn(0, ev.pointerCount - 1)
                val id = ev.getPointerId(idx)
                lastX.remove(id)
                lastY.remove(id)
                cancelLongPressR()
            }
        }
        return true
    }

    private fun cancelLongPressR() {
        longPressRunnable?.let { handler?.removeCallbacks(it) }
        longPressRunnable = null
    }

    override fun onDraw(canvas: Canvas) {
        // 纯触摸层，不绘制
    }
}
