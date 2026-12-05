package com.fusiongl.shell

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * 真摇杆：圆盘 + 可拖动摇杆头，按偏移方向输出按键。
 *
 * 方向判定仿 FCL `handleLeftJoyStick`：atan2 求角度 → 8 个 45° 扇区
 * （扇区内输出单键或双键组合，例如 45° 同时按 W+D）。
 *
 * 多指：按 pointerId 跟踪操控摇杆的那根手指，其它手指的移动不会影响摇杆头。
 */
class JoystickView(
    context: Context,
    private val upKeys: List<Int>,
    private val downKeys: List<Int>,
    private val leftKeys: List<Int>,
    private val rightKeys: List<Int>,
    private val canLock: Boolean = false,
    /** 死区比例 0~1 */
    private val deadZone: Float = 0.2f,
    /** 锁定阈值 0~1 */
    private val lockThreshold: Float = 0.8f,
    private val onKey: (Int, Boolean) -> Unit,
    /** 模拟轴值回调（归一化 -1~1，Y 向下为正）：供 GLFW gamepad 通道使用 */
    private val onAxis: ((Float, Float) -> Unit)? = null,
) : View(context) {

    private val pressedKeys = LinkedHashSet<Int>()
    private var locked = false
    private var dbgCount = 0
    private var knobDx = 0f
    private var knobDy = 0f
    private var lastAxisMs = 0L

    /** 正在操控摇杆的那根手指（多指时必须按 id 跟踪，否则会用错坐标） */
    private var activePointerId = -1

    private val dens = resources.displayMetrics.density
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#331A3352")
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * dens
        color = Color.parseColor("#88FFFFFF")
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#CCFFFFFF")
    }
    private val knobRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * dens
        color = Color.parseColor("#CC000000")
    }
    private val lockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * dens
        color = Color.parseColor("#FF35D0C0")
    }
    /** 方向标签（显示绑定的键名） */
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AAFFFFFF")
        textAlign = Paint.Align.CENTER
        textSize = 13f * dens
    }

    init {
        setWillNotDraw(false)
        isClickable = true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(ev.actionIndex)
                handleMove(ev.getX(ev.actionIndex), ev.getY(ev.actionIndex), cx, cy, radius)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // 已有手指在推摇杆时，新手指不抢控制权；
                // 没有手指时，新手指立即接管并按当前位置触发（之前只记 id 不触发，
                // 导致"另一根手指在滑屏幕时，点摇杆没反应，要动一下才行"）
                if (activePointerId == -1) {
                    activePointerId = ev.getPointerId(ev.actionIndex)
                    handleMove(ev.getX(ev.actionIndex), ev.getY(ev.actionIndex), cx, cy, radius)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                // 没有手指在操控摇杆时，任何 MOVE 都不处理
                // （之前这里 fallback 到 pointer 0，会把摇杆头拽到别的手指位置）
                if (activePointerId < 0) return true
                val idx = ev.findPointerIndex(activePointerId)
                if (idx < 0) return true
                handleMove(ev.getX(idx), ev.getY(idx), cx, cy, radius)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // 锁定态(摇杆锁定前进)才保留方向；非锁定态一律释放。
                // 之前这里走 releaseIfNeeded()，若 locked 意外为 true
                // 松手不会停，正好对应「松手后持续走」。
                if (locked) {
                    knobDx = 0f; knobDy = 0f
                } else {
                    releaseAll()
                    knobDx = 0f; knobDy = 0f
                    onAxis?.invoke(0f, 0f)
                }
                activePointerId = -1
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (ev.getPointerId(ev.actionIndex) == activePointerId) {
                    releaseIfNeeded()
                    activePointerId = -1
                    invalidate()
                }
            }
        }
        return true
    }

    private fun releaseIfNeeded() {
        if (!locked) {
            releaseAll()
            knobDx = 0f
            knobDy = 0f
            onAxis?.invoke(0f, 0f)
        }
    }

    /** 处理摇杆移动（px/py 是操控摇杆那根手指的坐标） */
    private fun handleMove(px: Float, py: Float, cx: Float, cy: Float, radius: Float) {
        var dx = px - cx
        var dy = py - cy
        val dist = hypot(dx, dy)
        val maxR = radius * 0.78f
        if (dist > maxR && dist > 0f) {
            dx = dx / dist * maxR
            dy = dy / dist * maxR
        }
        knobDx = dx
        knobDy = dy

        // 上报模拟轴值（节流 16ms）
        if (radius > 0f) {
            val now = System.currentTimeMillis()
            if (now - lastAxisMs >= 16L) {
                lastAxisMs = now
                onAxis?.invoke((dx / radius).coerceIn(-1f, 1f), (dy / radius).coerceIn(-1f, 1f))
            }
        }

        val norm = if (radius > 0f) dist / radius else 0f
        if (norm < deadZone) {
            releaseAll()
        } else {
            val nx = if (radius > 0f) dx / radius else 0f
            val ny = if (radius > 0f) dy / radius else 0f
            // FCL 的 8 扇区算法
            var degrees = Math.toDegrees(-kotlin.math.atan2(ny.toDouble(), nx.toDouble()))
            if (degrees < 0) degrees += 360.0
            val dir = ((degrees + 22.5) / 45.0).toInt() % 8
            val want = LinkedHashSet<Int>()
            when (dir) {
                0 -> want.addAll(rightKeys)
                1 -> { want.addAll(rightKeys); want.addAll(upKeys) }
                2 -> want.addAll(upKeys)
                3 -> { want.addAll(upKeys); want.addAll(leftKeys) }
                4 -> want.addAll(leftKeys)
                5 -> { want.addAll(leftKeys); want.addAll(downKeys) }
                6 -> want.addAll(downKeys)
                7 -> { want.addAll(downKeys); want.addAll(rightKeys) }
            }
            if (canLock && ny < -lockThreshold) locked = true
            if (dbgCount < 30) {
                dbgCount++
                android.util.Log.i("FGLJoy", "dir=$dir deg=${"%.0f".format(degrees)}"
                        + " nx=${"%.2f".format(nx)} ny=${"%.2f".format(ny)}"
                        + " want=$want locked=$locked")
            }
            applyKeys(want)
        }
        invalidate()
    }

    /** 锁定状态下再点一下解除 */
    fun unlock() {
        if (!locked) return
        locked = false
        releaseAll()
        knobDx = 0f
        knobDy = 0f
        onAxis?.invoke(0f, 0f)
        invalidate()
    }

    /** 把当前按键集合同步到目标集合：多退少补 */
    private fun applyKeys(want: Set<Int>) {
        val toRelease = pressedKeys.filter { it !in want }
        val toPress = want.filter { it !in pressedKeys }
        // 关键：单键隔离 + finally 更新状态。
        // 旧实现若 onKey 抛异常（nativeSendKey 失败等），后面的
        // pressedKeys.clear()/addAll 不会执行，pressedKeys 会停留在
        // 错误状态 —— 表现为「松手后仍在走、方向错乱、要连跳几下才恢复」。
        try {
            toRelease.forEach { runCatching { onKey(it, false) } }
            toPress.forEach { runCatching { onKey(it, true) } }
        } finally {
            pressedKeys.clear()
            pressedKeys.addAll(want)
        }
    }

    private fun releaseAll() {
        if (pressedKeys.isEmpty()) return
        try {
            pressedKeys.forEach { runCatching { onKey(it, false) } }
        } finally {
            pressedKeys.clear()
        }
    }

    /** 当前按着哪些键（调试用） */
    fun currentKeys(): Set<Int> = pressedKeys.toSet()

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy)
        if (radius <= 0f) return

        canvas.drawCircle(cx, cy, radius * 0.95f, basePaint)
        canvas.drawCircle(cx, cy, radius * 0.95f, ringPaint)
        canvas.drawCircle(cx, cy, radius * deadZone, ringPaint)
        if (locked) canvas.drawCircle(cx, cy, radius * 0.95f, lockPaint)

        // 方向标签：把绑定的键码显示成字符（W/A/S/D 或 ↑↓←→）
        val labelR = radius * 0.72f
        fun label(keys: List<Int>, dx: Float, dy: Float) {
            val text = keys.firstOrNull()?.let { glfwKeyLabel(it) } ?: return
            val baseY = cy + dy * labelR
            val fontH = labelPaint.textSize
            canvas.drawText(text, cx + dx * labelR, baseY + fontH / 3f, labelPaint)
        }
        label(upKeys, 0f, -1f)
        label(downKeys, 0f, 1f)
        label(leftKeys, -1f, 0f)
        label(rightKeys, 1f, 0f)

        val kx = cx + knobDx
        val ky = cy + knobDy
        val kr = radius * 0.32f
        canvas.drawCircle(kx, ky, kr, knobPaint)
        canvas.drawCircle(kx, ky, kr, knobRingPaint)
    }

    /** GLFW 键码 → 显示字符 */
    private fun glfwKeyLabel(key: Int): String = when (key) {
        in 65..90 -> ('A' + (key - 65)).toString()
        in 48..57 -> ('0' + (key - 48)).toString()
        32 -> "SP"
        340, 344 -> "SH"
        341, 345 -> "CT"
        256 -> "ESC"
        258 -> "TAB"
        257 -> "EN"
        else -> "?"
    }
}
