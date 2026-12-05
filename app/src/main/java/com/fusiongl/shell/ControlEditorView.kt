package com.fusiongl.shell

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 控制布局编辑器（阶段 A/B/E 的载体）。
 *
 * 排版模仿 ZL2：左侧菜单栏（可收起）+ 右侧画布 + 悬浮球。
 * 视觉用我们自己的深色风格。
 *
 * 画布上的控件可拖动、可双角缩放；选中后出现浮动工具条（设置/复制/删除）。
 */
class ControlEditorView(
    private val host: android.app.Activity,
    private val layout: EditableLayout,
    private val onExit: (saved: Boolean) -> Unit,
) : FrameLayout(host) {

    companion object {
        /** 层配色（编辑时区分不同层的控件） */
        private val LAYER_COLORS = intArrayOf(
            0xFF35D0C0.toInt(), 0xFF4FA0F0.toInt(), 0xFFFFB74D.toInt(),
            0xFFBA68C8.toInt(), 0xFF81C784.toInt(), 0xFFE57373.toInt()
        )
    }

    private val dens = resources.displayMetrics.density
    private val screenW = resources.displayMetrics.widthPixels
    private val screenH = resources.displayMetrics.heightPixels

    private val canvas = FrameLayout(host)
    private val menuPanel = LinearLayout(host)
    private val ball = TextView(host)
    private val toolbar = LinearLayout(host)
    private val statusBar = TextView(host)

    private var currentLayer: JSONObject? = null
    private var selectedUuid: String? = null
    private var selectedView: View? = null
    /** 选中控件的 4 个缩放手柄 */
    private val resizeHandles = mutableListOf<View>()

    /** 吸附开关 */
    var snapEnabled = true
    /** 吸附范围：true=全屏，false=小范围 */
    var snapFullScreen = false
    /** 吸附阈值（dp） */
    private val snapThreshold = 12f * dens
    /** 预览模式 */
    var previewInGame = true
    var previewMouse = false
    var previewGamepad = false
    var previewMode = false
    private var dirty = false

    init {
        setBackgroundColor(Color.parseColor("#CC04121E"))
        buildCanvas()
        buildMenu()
        buildBall()
        buildToolbar()
        buildStatus()
        // 默认选中第一个有控件的层（否则空层会让用户以为没有控件）
        currentLayer = layout.layers().firstOrNull { ly ->
            layout.buttons(ly).isNotEmpty() || textBoxes(ly).isNotEmpty() || layout.joysticks(ly).isNotEmpty()
        } ?: layout.layers().firstOrNull() ?: layout.addLayer("控件层 1")
        renderCanvas()
    }

    // ================= 画布 =================

    private fun buildCanvas() {
        canvas.setBackgroundColor(Color.parseColor("#66000000"))
        addView(canvas, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** 重绘画布（切换层/预览模式时） */
    fun renderCanvas() {
        clearResizeHandles()
        canvas.removeAllViews()
        // 预览模式：隐藏菜单/工具条，只看控件效果
        menuPanel.visibility = if (previewMode) View.GONE else View.VISIBLE
        if (previewMode) { selectedUuid = null; selectedView = null; clearResizeHandles() }
        // ZL2 语义：控件层只是"可见性分组"，编辑时应看到所有层的控件，
        // 否则像「新控件层」这种空层会导致画布一片空白（之前就是这个 bug）
        val showInGame = !previewMode || previewInGame
        val showInMenu = !previewMode || !previewInGame
        for ((layerIdx, layer) in layout.layers().withIndex()) {
            val layerHidden = layer.optBoolean("hide", false)
            if (layerHidden && !previewMode) {
                // 默认隐藏的层在编辑器里仍然显示（否则没法编辑），用虚线感标记
            }
            for (b in layout.buttons(layer)) {
                if (!isVisible(b.optString("visibilityType", "always"), showInGame, showInMenu)) continue
                addWidgetView(b, WidgetKind.BUTTON, layerIdx)
            }
            for (t in textBoxes(layer)) {
                if (!isVisible(t.optString("visibilityType", "always"), showInGame, showInMenu)) continue
                addWidgetView(t, WidgetKind.TEXT, layerIdx)
            }
            for (j in layout.joysticks(layer)) {
                addJoystickView(j, layerIdx)
            }
        }
        applyToolbarState()
    }

    private fun isVisible(type: String, showInGame: Boolean, showInMenu: Boolean): Boolean = when (type) {
        "in_game" -> showInGame
        "in_menu" -> showInMenu
        else -> true
    }

    private fun textBoxes(layer: JSONObject): List<JSONObject> {
        val arr = layer.optJSONArray("textBoxes") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private enum class WidgetKind { BUTTON, TEXT }

    /**
     * 取控件在屏幕上的像素矩形。
     * 位置公式对齐 ZL2：left = (屏幕宽 - 控件宽) × xPercent，
     * 即百分比是「可用空间」的比例，天然不会越界（x=100% 就是贴右边缘）。
     */
    private fun rectOf(o: JSONObject): IntArray {
        val pos = o.optJSONObject("position") ?: JSONObject()
        val size = o.optJSONObject("buttonSize") ?: JSONObject()
        val xPct = pos.optInt("x", 5000) / 10000.0
        val yPct = pos.optInt("y", 5000) / 10000.0
        val wRef = size.optString("widthReference", "screen_height")
        val hRef = size.optString("heightReference", "screen_height")
        val wBase = if (wRef == "screen_width") screenW else screenH
        val hBase = if (hRef == "screen_width") screenW else screenH
        var w: Int
        var h: Int
        when (size.optString("type", "percentage")) {
            "dp" -> {
                w = (size.optDouble("widthDp", 50.0) * dens).toInt()
                h = (size.optDouble("heightDp", 50.0) * dens).toInt()
            }
            "wrap_content" -> {
                w = (size.optDouble("widthDp", 80.0) * dens).toInt()
                h = (size.optDouble("heightDp", 30.0) * dens).toInt()
            }
            else -> {
                w = (size.optInt("widthPercentage", 1000) / 10000.0 * wBase).toInt()
                h = (size.optInt("heightPercentage", 1000) / 10000.0 * hBase).toInt()
            }
        }
        w = w.coerceAtLeast((28 * dens).toInt())
        h = h.coerceAtLeast((28 * dens).toInt())
        val left = ((screenW - w) * xPct).toInt().coerceIn(0, (screenW - w).coerceAtLeast(0))
        val top = ((screenH - h) * yPct).toInt().coerceIn(0, (screenH - h).coerceAtLeast(0))
        return intArrayOf(left, top, w, h)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addWidgetView(o: JSONObject, kind: WidgetKind, layerIdx: Int = 0) {
        val r = rectOf(o)
        val text = EditableLayout.readTranslatable(o.optJSONObject("text"))
        val bgHex = o.optString("bgColor", "#5A1A3352")
        val fgHex = o.optString("textColor", "#FFFFFF")
        val alpha = o.optInt("alpha", 100).coerceIn(0, 100)
        val v = TextView(host).apply {
            this.text = text
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(runCatching { Color.parseColor(fgHex) }.getOrDefault(Color.WHITE))
            background = GradientDrawable().apply {
                cornerRadius = 8 * dens
                setColor(runCatching { Color.parseColor(bgHex) }.getOrDefault(Color.parseColor("#B31A3352")))
                // 描边用层的颜色，一眼看出控件属于哪一层
                setStroke((2f * dens).toInt(), LAYER_COLORS[layerIdx % LAYER_COLORS.size])
            }
            this.alpha = alpha / 100f
            isClickable = true
        }
        v.tag = o
        val lp = LayoutParams(r[2], r[3])
        lp.leftMargin = r[0]
        lp.topMargin = r[1]
        canvas.addView(v, lp)
        attachDrag(v, o)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addJoystickView(j: JSONObject, layerIdx: Int = 0) {
        val pos = j.optJSONObject("position") ?: JSONObject()
        val size = (j.optInt("sizePercentage", 2500) / 10000.0 * screenW).toInt().coerceAtLeast(60)
        val x = ((screenW - size) * (pos.optInt("x", 2000) / 10000.0)).toInt()
        val y = ((screenH - size) * (pos.optInt("y", 7000) / 10000.0)).toInt()
        val v = TextView(host).apply {
            text = "◎"
            gravity = Gravity.CENTER
            textSize = 22f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#441A3352"))
                setStroke((2.5f * dens).toInt(), LAYER_COLORS[layerIdx % LAYER_COLORS.size])
            }
            isClickable = true
        }
        v.tag = j
        val lp = LayoutParams(size, size)
        lp.leftMargin = x
        lp.topMargin = y
        canvas.addView(v, lp)
        attachDrag(v, j)
    }

    /** 拖动（含吸附）+ 点击选中 */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(v: View, o: JSONObject) {
        var downX = 0f
        var downY = 0f
        var origX = 0
        var origY = 0
        var moved = false
        v.setOnTouchListener { view, ev ->
            val lp = view.layoutParams as LayoutParams
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    origX = lp.leftMargin; origY = lp.topMargin
                    moved = false
                    select(o, view)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    var nx = origX + dx
                    var ny = origY + dy
                    if (snapEnabled) {
                        val snapped = snap(nx.toInt(), ny.toInt(), lp.width, lp.height, o)
                        nx = snapped[0].toFloat()
                        ny = snapped[1].toFloat()
                    }
                    lp.leftMargin = nx.toInt()
                    lp.topMargin = ny.toInt()
                    view.layoutParams = lp
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved) {
                        // 回写百分比坐标
                        val pos = o.optJSONObject("position") ?: JSONObject().also { o.put("position", it) }
                        val availW = (screenW - lp.width).coerceAtLeast(1)
                        val availH = (screenH - lp.height).coerceAtLeast(1)
                        pos.put("x", (lp.leftMargin.toDouble() / availW * 10000).roundToInt().coerceIn(0, 10000))
                        pos.put("y", (lp.topMargin.toDouble() / availH * 10000).roundToInt().coerceIn(0, 10000))
                        dirty = true
                        applyToolbarState()
                    }
                    true
                }
                else -> false
            }
        }
        // 长按进入编辑
        v.setOnLongClickListener {
            WidgetEditDialog(host, layout, o, this).show()
            true
        }
    }

    /** 吸附计算：与其他控件中心线/屏幕边缘对齐 */
    private fun snap(x: Int, y: Int, w: Int, h: Int, self: JSONObject): IntArray {
        var nx = x.toFloat()
        var ny = y.toFloat()
        val cx = x + w / 2f
        val cy = y + h / 2f
        // 目标点来自其它控件中心（rectOf 已按 ZL2 公式换算）
        val targetsX = mutableListOf<Float>()
        val targetsY = mutableListOf<Float>()
        // 屏幕边缘与中线
        targetsX += listOf(0f, screenW / 2f, screenW.toFloat())
        targetsY += listOf(0f, screenH / 2f, screenH.toFloat())
        // 其他控件中心
        val layer = currentLayer
        if (layer != null) {
            for (b in layout.buttons(layer) + textBoxes(layer)) {
                if (b.optString("uuid") == self.optString("uuid")) continue
                val r = rectOf(b)
                targetsX += (r[0] + r[2] / 2f)
                targetsY += (r[1] + r[3] / 2f)
            }
            for (j in layout.joysticks(layer)) {
                if (j.optString("uuid") == self.optString("uuid")) continue
                val pos = j.optJSONObject("position") ?: continue
                val js = (j.optInt("sizePercentage", 2500) / 10000.0 * screenW).toInt()
                targetsX += ((screenW - js) * (pos.optInt("x", 0) / 10000.0)).toFloat() + js / 2f
                targetsY += ((screenH - js) * (pos.optInt("y", 0) / 10000.0)).toFloat() + js / 2f
            }
        }
        val range = if (snapFullScreen) snapThreshold * 3 else snapThreshold
        for (t in targetsX) {
            if (abs(cx - t) < range) { nx = t - w / 2f; break }
        }
        for (t in targetsY) {
            if (abs(cy - t) < range) { ny = t - h / 2f; break }
        }
        // 限制在屏幕内
        nx = nx.coerceIn(0f, (screenW - w).toFloat())
        ny = ny.coerceIn(0f, (screenH - h).toFloat())
        return intArrayOf(nx.toInt(), ny.toInt())
    }

    // ================= 选中与工具条 =================

    private fun select(o: JSONObject, v: View) {
        selectedView?.background?.let { bg ->
            if (bg is GradientDrawable) {
                bg.setStroke((1.5f * dens).toInt(), Color.parseColor("#88FFFFFF"))
            }
        }
        selectedUuid = o.optString("uuid")
        selectedView = v
        showResizeHandles(o, v)
        v.background = GradientDrawable().apply {
            val isJoy = o.has("sizePercentage")
            if (isJoy) shape = GradientDrawable.OVAL
            cornerRadius = 8 * dens
            setColor(Color.parseColor("#5A1A3352"))
            setStroke((2.5f * dens).toInt(), Color.parseColor("#FF35D0C0"))
        }
        applyToolbarState()
    }

    /** 取控件在屏幕上的矩形：摇杆按 sizePercentage，其它按 buttonSize */
    private fun rectOfAny(o: JSONObject): IntArray {
        if (o.has("sizePercentage")) {
            val size = (o.optInt("sizePercentage", 2500) / 10000.0 * screenW)
                .toInt().coerceAtLeast((60 * dens).toInt())
            val pos = o.optJSONObject("position") ?: JSONObject()
            val left = ((screenW - size) * (pos.optInt("x", 2000) / 10000.0)).toInt()
            val top = ((screenH - size) * (pos.optInt("y", 7000) / 10000.0)).toInt()
            return intArrayOf(left, top, size, size)
        }
        return rectOf(o)
    }

    /** 移除缩放手柄 */
    private fun clearResizeHandles() {
        resizeHandles.forEach { h ->
            runCatching { h.setOnTouchListener(null) }
            runCatching { (h.parent as? android.view.ViewGroup)?.removeView(h) }
        }
        resizeHandles.clear()
    }

    /** 在选中控件四角显示缩放手柄，拖动即可改尺寸（不用进对话框） */
    private fun showResizeHandles(o: JSONObject, v: View) {
        clearResizeHandles()
        if (previewMode) return
        val r = rectOfAny(o)
        val hs = (18 * dens).toInt()
        val half = hs / 2
        val corners = listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1)
        for ((fx, fy) in corners) {
            val h = View(host).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#FF35D0C0"))
                    setStroke((2 * dens).toInt(), Color.WHITE)
                }
                isClickable = true
            }
            val lp = LayoutParams(hs, hs)
            lp.leftMargin = r[0] + (r[2] * fx) - half
            lp.topMargin = r[1] + (r[3] * fy) - half
            canvas.addView(h, lp)
            resizeHandles.add(h)
            attachResizeDrag(h, o, v, fx, fy)
        }
    }

    /** 拖动手柄改尺寸：实时写回 buttonSize（百分比） */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachResizeDrag(h: View, o: JSONObject, v: View, fx: Int, fy: Int) {
        var startW = 0
        var startH = 0
        var startLeft = 0
        var startTop = 0
        var downRawX = 0f
        var downRawY = 0f
        h.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val vlp = v.layoutParams as LayoutParams
                    startW = vlp.width
                    startH = vlp.height
                    startLeft = vlp.leftMargin
                    startTop = vlp.topMargin
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downRawX).toInt()
                    val dy = (ev.rawY - downRawY).toInt()
                    // 右下角：宽高增加；左上角：宽高减少
                    val signX = if (fx == 1) 1 else -1
                    val signY = if (fy == 1) 1 else -1
                    val newW = (startW + dx * signX).coerceAtLeast((24 * dens).toInt())
                    val newH = (startH + dy * signY).coerceAtLeast((24 * dens).toInt())
                    // 更新控件 View 尺寸（左上角拖动时同时移动位置，保证对角固定）
                    val vlp = v.layoutParams as LayoutParams
                    vlp.width = newW
                    vlp.height = newH
                    if (fx == 0) vlp.leftMargin = startLeft + (startW - newW)
                    if (fy == 0) vlp.topMargin = startTop + (startH - newH)
                    v.layoutParams = vlp
                    // 同步手柄位置
                    syncHandlesTo(v, o)
                    dirty = true
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // 把像素尺寸写回布局 JSON（包 try-catch，尺寸异常不该崩编辑器）
                    runCatching { writeSizeFromView(o, v) }
                    // 延迟重建手柄：不能在事件处理中移除正在处理触摸的 View
                    canvas.post { runCatching { showResizeHandles(o, v) } }
                    runCatching { updateStatus() }
                    true
                }
                else -> false
            }
        }
    }

    /** 手柄跟随控件当前位置 */
    private fun syncHandlesTo(v: View, o: JSONObject) {
        val vlp = v.layoutParams as? LayoutParams ?: return
        val hs = (18 * dens).toInt()
        val half = hs / 2
        val corners = listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1)
        resizeHandles.forEachIndexed { i, h ->
            val (fx, fy) = corners[i]
            val lp = h.layoutParams as LayoutParams
            lp.leftMargin = vlp.leftMargin + (vlp.width * fx) - half
            lp.topMargin = vlp.topMargin + (vlp.height * fy) - half
            h.layoutParams = lp
        }
    }

    /** 把 View 的像素尺寸换算成 buttonSize 百分比写回 JSON */
    private fun writeSizeFromView(o: JSONObject, v: View) {
        val vlp = v.layoutParams as? LayoutParams ?: return
        // 摇杆：写 sizePercentage
        if (o.has("sizePercentage")) {
            val pct = (vlp.width.toDouble() / screenW * 10000).roundToInt().coerceIn(500, 10000)
            o.put("sizePercentage", pct)
            val pos = o.optJSONObject("position") ?: JSONObject().also { o.put("position", it) }
            pos.put("x", (vlp.leftMargin.toDouble() / (screenW - vlp.width).coerceAtLeast(1) * 10000).roundToInt().coerceIn(0, 10000))
            pos.put("y", (vlp.topMargin.toDouble() / (screenH - vlp.height).coerceAtLeast(1) * 10000).roundToInt().coerceIn(0, 10000))
            return
        }
        val size = o.optJSONObject("buttonSize") ?: JSONObject().also { o.put("buttonSize", it) }
        val wRef = size.optString("widthReference", "screen_height")
        val hRef = size.optString("heightReference", "screen_height")
        val wBase = if (wRef == "screen_width") screenW else screenH
        val hBase = if (hRef == "screen_width") screenW else screenH
        if (size.optString("type", "percentage") == "percentage") {
            size.put("widthPercentage", (vlp.width.toDouble() / wBase * 10000).roundToInt().coerceIn(100, 10000))
            size.put("heightPercentage", (vlp.height.toDouble() / hBase * 10000).roundToInt().coerceIn(100, 10000))
        } else {
            size.put("widthDp", (vlp.width / dens).roundToInt().coerceIn(8, 400))
            size.put("heightDp", (vlp.height / dens).roundToInt().coerceIn(8, 400))
        }
        // 位置：同样用可用空间比例
        val pos = o.optJSONObject("position") ?: JSONObject().also { o.put("position", it) }
        val availW = (screenW - vlp.width).coerceAtLeast(1)
        val availH = (screenH - vlp.height).coerceAtLeast(1)
        pos.put("x", (vlp.leftMargin.toDouble() / availW * 10000).roundToInt().coerceIn(0, 10000))
        pos.put("y", (vlp.topMargin.toDouble() / availH * 10000).roundToInt().coerceIn(0, 10000))
    }

    private fun buildToolbar() {
        toolbar.orientation = LinearLayout.HORIZONTAL
        toolbar.gravity = Gravity.CENTER
        toolbar.setPadding((8 * dens).toInt(), (6 * dens).toInt(), (8 * dens).toInt(), (6 * dens).toInt())
        toolbar.background = GradientDrawable().apply {
            cornerRadius = 20 * dens
            setColor(Color.parseColor("#EE0E2130"))
            setStroke((1.5f * dens).toInt(), Color.parseColor("#5535D0C0"))
        }
        fun btn(label: String, onClick: () -> Unit) {
            val t = TextView(host).apply {
                text = label
                textSize = 13f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding((14 * dens).toInt(), (8 * dens).toInt(), (14 * dens).toInt(), (8 * dens).toInt())
                setOnClickListener { onClick() }
            }
            toolbar.addView(t)
        }
        btn("设置") {
            val o = selectedObject() ?: return@btn
            WidgetEditDialog(host, layout, o, this).show()
        }
        btn("复制") {
            val o = selectedObject() ?: return@btn
            val layer = currentLayer ?: return@btn
            if (layout.cloneWidget(layer, o.optString("uuid"), layer)) {
                dirty = true; renderCanvas(); toast("已复制控件")
            }
        }
        btn("删除") {
            val o = selectedObject() ?: return@btn
            val layer = currentLayer ?: return@btn
            if (layout.removeWidget(layer, o.optString("uuid"))) {
                selectedUuid = null; selectedView = null
                dirty = true; renderCanvas(); toast("已删除控件")
            }
        }
        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.bottomMargin = (110 * dens).toInt()
        addView(toolbar, lp)
    }

    private fun applyToolbarState() {
        toolbar.visibility = if (selectedObject() != null && !previewMode) View.VISIBLE else View.GONE
    }

    /** 当前选中的控件对象（按钮/文本/摇杆） */
    private fun selectedObject(): JSONObject? {
        val uuid = selectedUuid ?: return null
        for (layer in layout.layers()) {
            for (b in layout.buttons(layer) + textBoxes(layer) + layout.joysticks(layer)) {
                if (b.optString("uuid") == uuid) return b
            }
        }
        return null
    }

    // ================= 状态条 =================

    private fun buildStatus() {
        statusBar.textSize = 11f
        statusBar.setTextColor(Color.parseColor("#AA9FC4D8"))
        statusBar.setPadding((16 * dens).toInt(), (8 * dens).toInt(), (16 * dens).toInt(), (8 * dens).toInt())
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.TOP
        addView(statusBar, lp)
        updateStatus()
    }

    private fun updateStatus() {
        val layerName = currentLayer?.optString("name", "-") ?: "-"
        val cnt = currentLayer?.let { layout.buttons(it).size + textBoxes(it).size + layout.joysticks(it).size } ?: 0
        statusBar.text = "层: $layerName · 控件 $cnt" +
            (if (snapEnabled) " · 吸附${if (snapFullScreen) "(全屏)" else ""}" else "") +
            (if (previewMode) " · 预览中" else "") +
            (if (dirty) " · 未保存" else "")
    }

    // ================= 左侧菜单 =================

    private fun buildMenu() {
        menuPanel.removeAllViews() // 防止重复构建时子 View 累积
        menuPanel.orientation = LinearLayout.VERTICAL
        menuPanel.background = GradientDrawable().apply {
            cornerRadius = 18 * dens
            setColor(Color.parseColor("#F20E2130"))
            setStroke((1.5f * dens).toInt(), Color.parseColor("#4435D0C0"))
        }
        menuPanel.setPadding((14 * dens).toInt(), (14 * dens).toInt(), (14 * dens).toInt(), (14 * dens).toInt())

        val scroll = ScrollView(host)
        val inner = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(inner)

        fun title(t: String) {
            inner.addView(TextView(host).apply {
                text = t
                textSize = 12f
                setTextColor(Color.parseColor("#8835D0C0"))
                setPadding(0, (10 * dens).toInt(), 0, (4 * dens).toInt())
            })
        }
        fun item(label: String, sub: String = "", onClick: () -> Unit) {
            val row = LinearLayout(host).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((10 * dens).toInt(), (10 * dens).toInt(), (10 * dens).toInt(), (10 * dens).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 12 * dens
                    setColor(Color.parseColor("#1AFFFFFF"))
                }
                setOnClickListener { onClick() }
            }
            row.addView(TextView(host).apply {
                text = label; textSize = 14f; setTextColor(Color.WHITE)
            })
            if (sub.isNotEmpty()) row.addView(TextView(host).apply {
                text = sub; textSize = 10.5f; setTextColor(Color.parseColor("#AA9FC4D8"))
            })
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = (6 * dens).toInt()
            inner.addView(row, lp)
        }
        fun toggle(label: String, on: Boolean, onClick: () -> Unit) {
            item(label, if (on) "开" else "关", onClick)
        }

        title("布局")
        inner.addView(TextView(host).apply {
            text = this@ControlEditorView.layout.name
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, (8 * dens).toInt())
        })

        title("添加控件")
        item("＋ 添加按钮", "按下输出按键") {
            val layer = currentLayer ?: return@item
            layout.addButton(layer); dirty = true; renderCanvas(); updateStatus()
        }
        item("＋ 添加文本框", "仅显示文字") {
            val layer = currentLayer ?: return@item
            layout.addTextBox(layer); dirty = true; renderCanvas(); updateStatus()
        }
        item("＋ 添加摇杆", "8 向移动") {
            val layer = currentLayer ?: return@item
            layout.addJoystick(layer); dirty = true; renderCanvas(); updateStatus()
        }

        title("控件层")
        item("＋ 新建控件层") {
            currentLayer = layout.addLayer("控件层 ${layout.layers().size + 1}")
            dirty = true; renderCanvas(); updateStatus(); buildMenuContent(inner)
        }
        for ((idx, layer) in layout.layers().withIndex()) {
            val nm = layer.optString("name", "层${idx + 1}")
            val active = layer == currentLayer
            item((if (active) "● " else "○ ") + nm, if (active) "当前层" else "点击切换") {
                currentLayer = layer
                selectedUuid = null; selectedView = null
                renderCanvas(); updateStatus(); buildMenuContent(inner)
            }
            item("　层属性: $nm", "隐藏/可见场景/合并") {
                LayerAttrDialog(host, layout, layer) { dirty = true; renderCanvas(); updateStatus() }.show()
            }
            item("　排序: $nm", "↑上移 ↓下移") {
                val total = layout.layers().size
                val opts = mutableListOf<String>()
                if (idx > 0) opts.add("上移")
                if (idx < total - 1) opts.add("下移")
                if (opts.isEmpty()) { toast("只有一层"); return@item }
                // U2 修复：系统白底 → FglDialog 深色
                val od = FglDialog.create(host)
                od.title("调整层顺序")
                od.listItems(opts, onPick = { w ->
                    val to = if (opts[w] == "上移") idx - 1 else idx + 1
                    layout.moveLayer(idx, to)
                    dirty = true; renderCanvas(); updateStatus(); buildMenuContent(inner)
                })
                od.show()
            }
            if (layout.layers().size > 1) {
                item("　删除层: $nm") {
                    layout.removeLayer(idx)
                    currentLayer = layout.layers().firstOrNull()
                    dirty = true; renderCanvas(); updateStatus(); buildMenuContent(inner)
                }
            }
        }

        title("吸附")
        toggle("控件吸附", snapEnabled) {
            snapEnabled = !snapEnabled; updateStatus(); buildMenuContent(inner)
        }
        if (snapEnabled) {
            toggle("吸附范围", snapFullScreen) {
                snapFullScreen = !snapFullScreen; updateStatus(); buildMenuContent(inner)
            }
        }

        title("预览")
        toggle("预览模式", previewMode) {
            previewMode = !previewMode
            if (!previewMode) { selectedUuid = null; selectedView = null }
            renderCanvas(); updateStatus(); buildMenuContent(inner)
        }
        if (previewMode) {
            toggle("场景：游戏内", previewInGame) {
                previewInGame = true; renderCanvas(); buildMenuContent(inner)
            }
            toggle("场景：游戏外", !previewInGame) {
                previewInGame = false; renderCanvas(); buildMenuContent(inner)
            }
            toggle("模拟实体鼠标", previewMouse) {
                previewMouse = !previewMouse; buildMenuContent(inner)
            }
            toggle("模拟手柄", previewGamepad) {
                previewGamepad = !previewGamepad; buildMenuContent(inner)
            }
        }

        title("保存")
        item("保存") { saveNow(false) }
        item("保存并退出") { saveNow(true) }

        val lp = LayoutParams((230 * dens).toInt(), LayoutParams.MATCH_PARENT)
        lp.leftMargin = (10 * dens).toInt()
        lp.topMargin = (48 * dens).toInt()
        lp.bottomMargin = (10 * dens).toInt()
        // 关键修复：menuPanel 是成员变量，buildMenu 会被多次调用（点开关就重建）。
        // 之前每次都 addView(menuPanel)，第二次起它已有 parent，直接抛
        // "The specified child already has a parent" 崩溃。
        // 只有首次（无 parent）才挂载，之后内容已在 menuPanel.removeAllViews 后重建。
        if (menuPanel.parent == null) addView(menuPanel, lp)
        menuPanel.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
    }

    /** 重建菜单内容（开关状态变化后刷新） */
    @Suppress("UNUSED_PARAMETER")
    private fun buildMenuContent(inner: LinearLayout) {
        buildMenu() // menuPanel 内部已 removeAllViews，原地重建
    }

    private fun saveNow(exit: Boolean) {
        val f = runCatching { layout.save() }.getOrNull()
        if (f == null) { toast("保存失败"); return }
        dirty = false
        toast("已保存: ${f.name}")
        if (exit) onExit(true)
        else updateStatus()
    }

    // ================= 悬浮球 =================

    @SuppressLint("ClickableViewAccessibility")
    private fun buildBall() {
        ball.text = "◉"
        ball.gravity = Gravity.CENTER
        ball.textSize = 18f
        ball.setTextColor(Color.WHITE)
        ball.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#DD35D0C0"))
            setStroke((2 * dens).toInt(), Color.parseColor("#88FFFFFF"))
        }
        val size = (48 * dens).toInt()
        val lp = LayoutParams(size, size)
        lp.gravity = Gravity.TOP or Gravity.END
        lp.topMargin = (60 * dens).toInt()
        lp.rightMargin = (12 * dens).toInt()
        addView(ball, lp)

        var downX = 0f
        var downY = 0f
        var ox = 0
        var oy = 0
        var moved = false
        ball.setOnTouchListener { v, ev ->
            val p = v.layoutParams as LayoutParams
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    ox = p.leftMargin; oy = p.topMargin
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    p.leftMargin = ox + dx.toInt()
                    p.topMargin = oy + dy.toInt()
                    p.gravity = Gravity.TOP or Gravity.START
                    v.layoutParams = p
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleMenu()
                    true
                }
                else -> false
            }
        }
    }

    private fun toggleMenu() {
        menuPanel.visibility = if (menuPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun toast(msg: String) = host.runOnUiThread {
        FglToast.show(host, msg)
    }

    /** 返回键：有未保存改动时提示 */
    fun onBackPressed(): Boolean {
        if (dirty) {
            // U2 修复：三按钮改为 listItems（FglDialog 的 buttons 只支持两键）
            val bd = FglDialog.create(host)
            bd.title("未保存")
            bd.body("布局有改动，要保存吗？")
            bd.listItems(listOf("保存并退出", "放弃修改", "取消"), onPick = { w ->
                when (w) {
                    0 -> saveNow(true)
                    1 -> onExit(false)
                    else -> { /* 取消：什么都不做 */ }
                }
            })
            bd.show()
            return true
        }
        onExit(false)
        return true
    }
}
