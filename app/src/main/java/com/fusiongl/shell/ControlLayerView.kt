package com.fusiongl.shell

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

/**
 * 可接收指针事件的控件（参考 ZL2 的 Widget 接口设计，代码自行实现）。
 *
 * 每个控件自己判断"这个点是不是我的"，自己处理按下/移动/抬起。
 * 容器负责把**每根手指**路由给正确的控件，互不干扰。
 */
interface ControlWidget {
    /** 控件对应的 View（层切换时控制可见性） */
    fun widgetView(): android.view.View? = null
    /**
     * 控件可见场景：always / in_game / in_menu。
     * in_game = 鼠标被游戏捕获时（进入世界）；in_menu = 鼠标被释放时（菜单/GUI）。
     */
    fun visibilityType(): String = "always"
    /** 这个点是否落在控件上（命中测试） */
    fun hitTest(x: Float, y: Float): Boolean
    /** 某根手指按下 */
    fun onPointerDown(pointerId: Int, x: Float, y: Float)
    /** 某根手指移动 */
    fun onPointerMove(pointerId: Int, x: Float, y: Float)
    /** 某根手指抬起 */
    fun onPointerUp(pointerId: Int, x: Float, y: Float)
    /** 某根手指被取消 */
    fun onPointerCancel(pointerId: Int)
}

/**
 * 控制层容器：多指针路由（参考 ZL2 的 TouchProcessor 架构，代码自行实现）。
 *
 * 核心思路：
 *  - 维护 `pointerId -> 控件` 的映射
 *  - 手指按下时做命中测试，找到控件就绑定
 *  - 之后这根手指的所有事件都只发给它绑定的控件
 *  - 没有命中任何控件的手指交给 [fallback]（虚拟鼠标触摸板）
 *
 * 这样：一指推摇杆、一指按按钮、一指滑视角，三者完全独立，
 * 不依赖 Activity.dispatchTouchEvent 的手动拦截（那是之前所有触摸 bug 的根源）。
 */
class ControlLayerView(context: Context) : FrameLayout(context) {

    /** 所有可交互控件（按钮、摇杆等） */
    val widgets = mutableListOf<ControlWidget>()

    /** 层 id → 该层控件（用于层切换） */
    private val layerWidgets = HashMap<String, MutableList<ControlWidget>>()
    /** 控件 → 所属层（快速反查，避免每次遍历所有层） */
    private val widgetLayer = HashMap<ControlWidget, String>()
    /** 层可见状态：true=显示。缺省视为 true。 */
    private val layerVisible = HashMap<String, Boolean>()
    /** 当前是否处于游戏内（鼠标被捕获）。由 GameActivity 更新。 */
    var inGame: Boolean = false

    /** 没命中控件时的兜底（虚拟鼠标） */
    var fallback: ControlWidget? = null

    /** 指针 → 控件 绑定表 */
    private val pointerOwner = HashMap<Int, ControlWidget>()

    /** 是否拦截触摸（控制中心/编辑器打开时设 true，让上层处理） */
    var interceptTouch = false
    /** 快捷物品栏子 View（点击它时走原生分发，不被多指路由吞掉） */
    var hotbarChild: View? = null

    fun addWidget(w: ControlWidget, layerId: String = "") {
        widgets.add(w)
        if (layerId.isNotEmpty()) {
            layerWidgets.getOrPut(layerId) { mutableListOf() }.add(w)
            widgetLayer[w] = layerId
        }
        applyVisibilityTo(w)
    }

    fun clearWidgets() {
        widgets.clear()
        layerWidgets.clear()
        widgetLayer.clear()
        pointerOwner.clear()
    }

    /** 只隐藏/显示控件按钮，不影响光标/浮层/快捷栏等其他子 View */
    fun setWidgetsVisible(visible: Boolean) {
        widgets.forEach { w -> runCatching { w.widgetView()?.visibility = if (visible) View.VISIBLE else View.GONE } }
    }

    /**
     * 切换指定控件层的显示状态（toggle）。
     *
     * 语义：点击一次翻转该层的可见性；层内控件跟随层；触发切换的控件
     * 若就在该层，会随层一起切换，因此「隐藏其他按键、保留自己」的布局
     * 需要把开关放在独立层里（默认布局的 gui 层就是这么做的）。
     *
     * @param layerId 目标层；空字符串 = 全部恢复显示
     */
    fun switchLayer(layerId: String) {
        if (layerId.isEmpty()) {
            layerVisible.clear()
            applyAllVisibility()
            return
        }
        val current = layerVisible[layerId] ?: true
        layerVisible[layerId] = !current
        applyAllVisibility()
    }

    /** 强制显示某层（不受 toggle 影响） */
    fun showLayer(layerId: String) {
        if (layerId.isEmpty()) return
        layerVisible[layerId] = true
        applyAllVisibility()
    }

    /** 强制隐藏某层 */
    fun hideLayer(layerId: String) {
        if (layerId.isEmpty()) return
        layerVisible[layerId] = false
        applyAllVisibility()
    }

    /** 重置所有层为可见（进出游戏、重建控件时调用） */
    fun resetLayers() {
        layerVisible.clear()
        applyAllVisibility()
    }

    /** 更新「是否游戏内」并立即刷新可见性 */
    fun updateInGame(value: Boolean) {
        if (inGame == value) return
        inGame = value
        applyAllVisibility()
    }

    private fun applyAllVisibility() {
        widgets.forEach { applyVisibilityTo(it) }
    }

    /** 单个控件的最终可见性 = 所属层可见 && 控件自身场景匹配 */
    private fun applyVisibilityTo(w: ControlWidget) {
        val layerId = widgetLayer[w]
        val layerOk = if (layerId.isNullOrEmpty()) true else (layerVisible[layerId] ?: true)
        val sceneOk = when (w.visibilityType()) {
            "in_game" -> inGame
            "in_menu" -> !inGame
            else -> true
        }
        runCatching {
            w.widgetView()?.visibility = if (layerOk && sceneOk) View.VISIBLE else View.GONE
        }
    }

    /** 触摸诊断日志（写 cursor.log，方便用户导出） */
    private fun log(msg: String) {
        runCatching {
            java.io.File("/sdcard/Download/FusionGL-Launcher/cursor.log")
                .appendText(android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString() + " TOUCH " + msg + "\n")
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (interceptTouch) { log("intercept=true -> skip"); return false }

        // 快捷物品栏（HotbarView）是普通子 View，不受多指路由管理。
        // 落在它上面的手指必须直接交给 Android 原生分发，不能被本容器吞掉，
        // 否则点击快捷栏格子没有任何反应。
        val hotbar = hotbarChild
        if (hotbar != null && hotbar.visibility == View.VISIBLE) {
            val hx = ev.x; val hy = ev.y
            if (hx >= hotbar.left && hx <= hotbar.left + hotbar.width &&
                hy >= hotbar.top && hy <= hotbar.top + hotbar.height) {
                return super.dispatchTouchEvent(ev)
            }
        }

        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            log("dispatch DOWN xy=(${ev.x.toInt()},${ev.y.toInt()}) widgets=${widgets.size} size=${width}x${height}")
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = ev.actionIndex
                val id = ev.getPointerId(idx)
                val x = ev.getX(idx)
                val y = ev.getY(idx)
                // 命中测试：从后往前（后加的在上层）
                var target: ControlWidget? = null
                for (i in widgets.indices.reversed()) {
                    if (widgets[i].hitTest(x, y)) { target = widgets[i]; break }
                }
                if (target == null) target = fallback
                if (target != null) {
                    pointerOwner[id] = target
                    target.onPointerDown(id, x, y)
                }
                log("DOWN id=$id xy=($x,$y) target=${target?.javaClass?.simpleName} widgets=${widgets.size}")
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until ev.pointerCount) {
                    val id = ev.getPointerId(i)
                    pointerOwner[id]?.onPointerMove(id, ev.getX(i), ev.getY(i))
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = ev.actionIndex.coerceIn(0, ev.pointerCount - 1)
                val id = ev.getPointerId(idx)
                pointerOwner[id]?.onPointerUp(id, ev.getX(idx), ev.getY(idx))
                pointerOwner.remove(id)
            }

            MotionEvent.ACTION_CANCEL -> {
                log("CANCEL")
                pointerOwner.forEach { (id, w) -> runCatching { w.onPointerCancel(id) } }
                pointerOwner.clear()
            }
        }
        return true
    }
}
