package com.fusiongl.shell

import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 按钮控件（参考 ZL2 的事件模型，代码自行实现）。
 *
 * 支持：
 *  - 多指同时按（pressedPointers 集合）
 *  - 按下 / 抬起按键输出
 *  - 长按事件
 *  - 连点（autoClick）
 *  - 点击 / 双击事件（clickKeys / doubleClickKeys）
 *  - 滑动触发（swipable：滑动超过阈值时触发 pressKeys）
 *  - 穿透（penetrable：不拦截触摸，事件给下层）
 *  - 开关（toggleable）
 *  - 切层（switchLayer）
 */
class ButtonWidget(
    private val host: GameActivity,
    val data: FglButton,
    val view: View,
    /** 按钮所属层（用于层切换） */
    val layerId: String = "",
    /** 显式触摸区域（不依赖 View 的 layout 状态，避免 left/top 还没算出来） */
    private val rect: FloatArray = floatArrayOf(0f, 0f, 0f, 0f),
) : ControlWidget {

    override fun widgetView(): View = view
    override fun visibilityType(): String = data.visibility

    private val pressedPointers = HashSet<Int>()
    private var longRunnable: Runnable? = null
    private var autoRunnable: Runnable? = null
    private var longFired = false

    /** 按下时间与位置（用于区分点击/长按/滑动） */
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var swiped = false
    private var lastClickTime = 0L

    override fun hitTest(x: Float, y: Float): Boolean {
        if (data.penetrable) return false // 穿透：不拦截触摸
        // 优先用显式区域（布局时就确定），回退到 View 实际位置
        val l: Float; val t: Float; val r: Float; val b: Float
        if (rect[2] > 0f && rect[3] > 0f) {
            l = rect[0]; t = rect[1]; r = rect[0] + rect[2]; b = rect[1] + rect[3]
        } else {
            l = view.left.toFloat(); t = view.top.toFloat()
            r = l + view.width; b = t + view.height
        }
        return x >= l && x <= r && y >= t && y <= b
    }

    override fun onPointerDown(pointerId: Int, x: Float, y: Float) {
        pressedPointers.add(pointerId)
        downTime = System.currentTimeMillis()
        downX = x
        downY = y
        swiped = false

        // 切层 / 菜单 / 输入法 等动作
        if (data.switchLayers.isNotEmpty()) {
            // 依次切换（toggle）：一个按钮可同时隐藏多个控件层，
            // 例如 GUI 键把其他层全关掉，只留下自己所在的那层。
            data.switchLayers.forEach { host.switchControlLayer(it) }
            return
        }
        if (data.openMenu) {
            host.showControlCenterPublic()
            return
        }
        if (data.inputText) {
            android.util.Log.i("FGL_IME", "IME button pressed, calling showSoftKeyboard")
            runCatching {
                java.io.File("/sdcard/Download/FusionGL-Launcher/cursor.log").appendText(
                    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()) +
                    " IME BUTTON PRESSED inputText=${data.inputText}\n")
            }
            host.showSoftKeyboardPublic()
            return
        }
        if (data.outputText.isNotEmpty()) {
            data.outputText.forEach { host.sendCharPublic(it) }
        }

        host.controlButtonDown(data, view)

        // 长按
        if (data.longPressKeys.isNotEmpty() || data.longPressMouse.isNotEmpty()) {
            longFired = false
            val r = Runnable {
                if (!longFired) {
                    longFired = true
                    data.longPressKeys.forEach { host.sendKeyPublic(it, true); host.sendKeyPublic(it, false) }
                    data.longPressMouse.forEach { host.sendMousePublic(it, true); host.sendMousePublic(it, false) }
                }
            }
            longRunnable = r
            host.postDelayedPublic(r, 500L)
        }

        // 连点
        if (data.autoClick) {
            val r = object : Runnable {
                override fun run() {
                    data.pressKeys.forEach { host.sendKeyPublic(it, true); host.sendKeyPublic(it, false) }
                    data.pressMouse.forEach { host.sendMousePublic(it, true); host.sendMousePublic(it, false) }
                    host.postDelayedPublic(this, 120L)
                }
            }
            autoRunnable = r
            host.postDelayedPublic(r, 350L)
        }
    }

    override fun onPointerMove(pointerId: Int, x: Float, y: Float) {
        if (!pressedPointers.contains(pointerId)) return

        // 滑动触发：位移超过阈值时，释放按住改为触发一次
        if (data.swipable && !swiped) {
            val dist = hypot(x - downX, y - downY)
            if (dist > 40f) {
                swiped = true
                host.controlButtonUp(data, view)
                data.pressKeys.forEach { host.sendKeyPublic(it, true); host.sendKeyPublic(it, false) }
                data.pressMouse.forEach { host.sendMousePublic(it, true); host.sendMousePublic(it, false) }
                return
            }
        }

        // 手指滑出按钮 → 释放这个指针（其它指针不受影响）
        if (!data.swipable && !hitTest(x, y)) {
            pressedPointers.remove(pointerId)
            if (pressedPointers.isEmpty()) releaseAll()
        }
    }

    override fun onPointerUp(pointerId: Int, x: Float, y: Float) {
        pressedPointers.remove(pointerId)
        if (pressedPointers.isNotEmpty()) return

        val dur = System.currentTimeMillis() - downTime
        // 短按（< 250ms）且没滑动 → 点击事件
        if (!swiped && dur < 250) {
            if (data.clickKeys.isNotEmpty() || data.doubleClickKeys.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val isDouble = now - lastClickTime < 300
                if (isDouble && data.doubleClickKeys.isNotEmpty()) {
                    data.doubleClickKeys.forEach { host.sendKeyPublic(it, true); host.sendKeyPublic(it, false) }
                    lastClickTime = 0L
                } else {
                    if (data.clickKeys.isNotEmpty()) {
                        data.clickKeys.forEach { host.sendKeyPublic(it, true); host.sendKeyPublic(it, false) }
                    }
                    lastClickTime = now
                }
            }
        }
        releaseAll()
    }

    override fun onPointerCancel(pointerId: Int) {
        pressedPointers.remove(pointerId)
        if (pressedPointers.isEmpty()) releaseAll()
    }

    private fun releaseAll() {
        longRunnable?.let { host.removeCallbacksPublic(it) }
        autoRunnable?.let { host.removeCallbacksPublic(it) }
        longRunnable = null
        autoRunnable = null
        host.controlButtonUp(data, view)
    }
}

/**
 * 摇杆控件：委托给 [JoystickView]（它已按 pointerId 跟踪手指）。
 */
class JoystickWidget(
    val data: FglJoystick,
    val view: JoystickView,
    val layerId: String = "",
    private val rect: FloatArray = floatArrayOf(0f, 0f, 0f, 0f),
) : ControlWidget {

    override fun widgetView(): View = view
    override fun visibilityType(): String = data.visibility

    private val activePointers = HashSet<Int>()

    override fun hitTest(x: Float, y: Float): Boolean {
        val l: Float; val t: Float; val w: Float; val h: Float
        if (rect[2] > 0f) {
            l = rect[0]; t = rect[1]; w = rect[2]; h = rect[3]
        } else {
            l = view.left.toFloat(); t = view.top.toFloat()
            w = view.width.toFloat(); h = view.height.toFloat()
        }
        val cx = l + w / 2f
        val cy = t + h / 2f
        return hypot(x - cx, y - cy) <= w / 2f
    }

    override fun onPointerDown(pointerId: Int, x: Float, y: Float) {
        activePointers.add(pointerId)
        forward(MotionEvent.ACTION_DOWN, x, y)
    }

    override fun onPointerMove(pointerId: Int, x: Float, y: Float) {
        if (activePointers.contains(pointerId)) forward(MotionEvent.ACTION_MOVE, x, y)
    }

    override fun onPointerUp(pointerId: Int, x: Float, y: Float) {
        if (activePointers.remove(pointerId)) forward(MotionEvent.ACTION_UP, x, y)
    }

    override fun onPointerCancel(pointerId: Int) {
        if (activePointers.remove(pointerId)) forward(MotionEvent.ACTION_CANCEL, 0f, 0f)
    }

    private fun forward(action: Int, x: Float, y: Float) {
        val ev = MotionEvent.obtain(
            0L, System.currentTimeMillis(), action, x - view.left, y - view.top, 0
        )
        runCatching { view.onTouchEvent(ev) }
        ev.recycle()
    }
}

/**
 * 虚拟鼠标触摸板：作为 ControlLayerView 的 fallback。
 * 多指独立跟踪位移，长按 = 右键。
 */
class MouseWidget(
    private val modeProvider: () -> Int,
    private val sensitivityProvider: () -> Float,
    private val onMove: (dx: Float, dy: Float) -> Unit,
    private val onTap: (x: Float, y: Float) -> Unit,
    private val onLongPress: () -> Unit,
    private val longPressMsProvider: () -> Long,
    private val postDelayed: (Runnable, Long) -> Unit,
    private val removeCallbacks: (Runnable) -> Unit,
) : ControlWidget {

    private val lastX = HashMap<Int, Float>()
    private val lastY = HashMap<Int, Float>()
    private var longRunnable: Runnable? = null
    /** 每根手指按下时的位置与时间（用于区分"点一下"和"拖动"） */
    private val downX = HashMap<Int, Float>()
    private val downY = HashMap<Int, Float>()
    private val downTime = HashMap<Int, Long>()
    private val moved = HashMap<Int, Boolean>()
    /** 长按是否已触发（触发后抬手不能再发左键） */
    private val longFiredMap = HashMap<Int, Boolean>()

    override fun hitTest(x: Float, y: Float): Boolean = true

    override fun onPointerDown(pointerId: Int, x: Float, y: Float) {
        if (modeProvider() <= 0) return
        lastX[pointerId] = x
        lastY[pointerId] = y
        downX[pointerId] = x
        downY[pointerId] = y
        downTime[pointerId] = System.currentTimeMillis()
        moved[pointerId] = false
        longFiredMap[pointerId] = false
        // 点击模式：按下时先不点击！否则想拖动时会先在起点误点一下。
        // 真正的点击在 onPointerUp 里、确认没有拖动后才发。
        cancelLongR()
        // 点击模式下：300ms 是"点击"和"滑动"的分界。
        // 按住 <300ms 松手 = 点击（抬手时发左键）；
        // 按住 ≥300ms = 进入滑动状态，只移动视角，不发点击/右键。
        // 右键交给虚拟按键，这里不排长按右键。
        if (modeProvider() != 2) {
            val r = Runnable { runCatching { onLongPress() } }
            longRunnable = r
            postDelayed(r, longPressMsProvider().coerceIn(100, 1500))
        }
    }

    override fun onPointerMove(pointerId: Int, x: Float, y: Float) {
        // 滑动模式(1) 与 点击模式(2) 都支持拖动滑动（游戏内转视角）。
        // 两种模式的区别只在"单击/长按"如何触发，拖动本身一致。
        val mode = modeProvider()
        if (mode <= 0) return
        val px = lastX[pointerId] ?: x
        val py = lastY[pointerId] ?: y
        val dx = x - px
        val dy = y - py
        if (dx != 0f || dy != 0f) {
            val sens = sensitivityProvider()
            onMove(dx * sens, dy * sens)
            val ox = downX[pointerId] ?: x
            val oy = downY[pointerId] ?: y
            val dist = abs(x - ox) + abs(y - oy)
            if (mode == 2) {
                // 点击模式：按住 ≥300ms 且有位移 → 滑动（后续抬手不点击）
                val held = System.currentTimeMillis() - (downTime[pointerId] ?: 0L)
                if (held >= 300L && dist > 3f) moved[pointerId] = true
            } else {
                if (dist > 6f) { moved[pointerId] = true; cancelLongR() }
            }
        }
        lastX[pointerId] = x
        lastY[pointerId] = y
    }

    override fun onPointerUp(pointerId: Int, x: Float, y: Float) {
        // 点击模式：短按且没拖动 → 把光标移到抬手位置并发左键。
        // 拖动过（moved=true）→ 只当作滑动，绝不点击。
        if (modeProvider() == 2 && moved[pointerId] != true) {
            val dur = System.currentTimeMillis() - (downTime[pointerId] ?: 0L)
            // <300ms 且没进入滑动 → 点击；≥300ms → 视为滑动，不点击
            if (dur < 300L) runCatching { onTap(x, y) }
        }
        // 滑动模式(1) 不触发点击 —— 左右键完全由虚拟按键负责
        lastX.remove(pointerId)
        lastY.remove(pointerId)
        downX.remove(pointerId)
        downY.remove(pointerId)
        downTime.remove(pointerId)
        moved.remove(pointerId)
        longFiredMap.remove(pointerId)
        cancelLongR()
    }

    override fun onPointerCancel(pointerId: Int) {
        lastX.remove(pointerId)
        lastY.remove(pointerId)
        downX.remove(pointerId)
        downY.remove(pointerId)
        downTime.remove(pointerId)
        moved.remove(pointerId)
        longFiredMap.remove(pointerId)
        cancelLongR()
    }

    private fun cancelLongR() {
        longRunnable?.let { removeCallbacks(it) }
        longRunnable = null
    }
}
