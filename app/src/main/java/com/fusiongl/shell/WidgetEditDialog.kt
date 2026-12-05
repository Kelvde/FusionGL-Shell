package com.fusiongl.shell

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * 控件编辑对话框（阶段 B/C/D）。
 *
 * 左侧分类导航：基本信息 / 编辑文本 / 点击事件 / 控件样式（摇杆额外：摇杆配置 / 方向事件）
 * 右侧内容区。所有修改直接写入控件的 JSONObject（引用），关闭时通知编辑器重绘。
 */
class WidgetEditDialog(
    private val host: android.app.Activity,
    private val layout: EditableLayout,
    private val widget: JSONObject,
    private val editor: ControlEditorView,
) : Dialog(host) {

    private val dens = host.resources.displayMetrics.density
    private val content = LinearLayout(host)
    private val nav = LinearLayout(host)
    private var currentCat = 0

    private val isJoystick = widget.has("sizePercentage")
    private val isTextBox = !isJoystick && !widget.has("clickEvents")

    private val categories: List<String> = buildList {
        add("基本信息")
        if (!isJoystick) add("编辑文本")
        if (!isJoystick && !isTextBox) add("点击事件")
        if (!isTextBox) add("控件样式")
        if (isJoystick) {
            add("摇杆配置")
            add("方向事件")
        }
    }

    init {
        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 20 * dens
                setColor(Color.parseColor("#F20E2130"))
                setStroke((1.5f * dens).toInt(), Color.parseColor("#5535D0C0"))
            }
            setPadding((14 * dens).toInt(), (14 * dens).toInt(), (14 * dens).toInt(), (10 * dens).toInt())
        }

        root.addView(TextView(host).apply {
            text = when {
                isJoystick -> "编辑摇杆"
                isTextBox -> "编辑文本框"
                else -> "编辑按钮"
            }
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (10 * dens).toInt())
        })

        val mainRow = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
        // 左导航
        nav.orientation = LinearLayout.VERTICAL
        nav.setPadding(0, 0, (12 * dens).toInt(), 0)
        // 右内容
        content.orientation = LinearLayout.VERTICAL
        val scroll = ScrollView(host).apply { addView(content) }
        mainRow.addView(nav, LinearLayout.LayoutParams((108 * dens).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
        // 用固定高度（屏幕高度的 62%）保证 ScrollView 一定能滚动到底；
        // 之前用 0dp+weight 但 Dialog root 没有确定高度 → 算出 0 → 内容变空气。
        val contentH = (host.resources.displayMetrics.heightPixels * 0.62f).toInt()
        mainRow.addView(scroll, LinearLayout.LayoutParams(0, contentH, 1f))
        root.addView(mainRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 底部按钮
        val bottom = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (10 * dens).toInt(), 0, 0)
        }
        bottom.addView(actionBtn("开启预览") { togglePreview() })
        bottom.addView(actionBtn("复制控件") { cloneWidget() })
        bottom.addView(actionBtn("删除") { deleteWidget() })
        bottom.addView(actionBtn("关闭") { dismiss() })
        root.addView(bottom)

        setContentView(root)
        window?.setBackgroundDrawableResource(android.R.color.transparent)
        window?.setLayout(
            (ViewGroup.LayoutParams.MATCH_PARENT),
            (ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        buildNav()
        showCat(0)
    }

    override fun dismiss() {
        super.dismiss()
        editor.renderCanvas()
    }

    // ================= 左侧导航 =================

    private fun buildNav() {
        nav.removeAllViews()
        categories.forEachIndexed { i, name ->
            val active = i == currentCat
            val t = TextView(host).apply {
                text = name
                textSize = 12.5f
                setTextColor(if (active) Color.parseColor("#35D0C0") else Color.parseColor("#AA9FC4D8"))
                setPadding((8 * dens).toInt(), (10 * dens).toInt(), (6 * dens).toInt(), (10 * dens).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 10 * dens
                    if (active) setColor(Color.parseColor("#1A35D0C0"))
                }
                setOnClickListener { showCat(i) }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = (3 * dens).toInt()
            nav.addView(t, lp)
        }
    }

    private fun showCat(index: Int) {
        currentCat = index
        buildNav()
        content.removeAllViews()
        when (categories[index]) {
            "基本信息" -> buildBasic()
            "编辑文本" -> buildText()
            "点击事件" -> buildClickEvent()
            "控件样式" -> buildStyle()
            "摇杆配置" -> buildJoystickConfig()
            "方向事件" -> buildDirectionEvents()
        }
    }

    // ================= 通用 UI 组件 =================

    private fun section(title: String) {
        content.addView(TextView(host).apply {
            text = title
            textSize = 12f
            setTextColor(Color.parseColor("#8835D0C0"))
            setPadding(0, (8 * dens).toInt(), 0, (4 * dens).toInt())
        })
    }

    private fun card(block: LinearLayout.() -> Unit): LinearLayout {
        val c = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * dens).toInt(), (8 * dens).toInt(), (12 * dens).toInt(), (8 * dens).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 12 * dens
                setColor(Color.parseColor("#14FFFFFF"))
            }
        }
        c.block()
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = (6 * dens).toInt()
        content.addView(c, lp)
        return c
    }

    private fun rowLabel(parent: LinearLayout, text: String, value: String = "") {
        val r = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (4 * dens).toInt(), 0, (2 * dens).toInt())
        }
        r.addView(TextView(host).apply {
            this.text = text
            textSize = 13f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (value.isNotEmpty()) r.addView(TextView(host).apply {
            this.text = value
            textSize = 12.5f
            setTextColor(Color.parseColor("#35D0C0"))
        })
        parent.addView(r)
    }

    private fun radioRow(label: String, options: List<String>, current: Int, onPick: (Int) -> Unit) {
        card {
            rowLabel(this, label)
            val r = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
            options.forEachIndexed { i, opt ->
                val t = TextView(host).apply {
                    text = opt
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setTextColor(if (i == current) Color.parseColor("#04121E") else Color.WHITE)
                    setPadding((10 * dens).toInt(), (7 * dens).toInt(), (10 * dens).toInt(), (7 * dens).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 10 * dens
                        setColor(if (i == current) Color.parseColor("#35D0C0") else Color.parseColor("#1AFFFFFF"))
                    }
                    setOnClickListener {
                        onPick(i)
                        showCat(currentCat)
                    }
                }
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                lp.rightMargin = (4 * dens).toInt()
                r.addView(t, lp)
            }
            addView(this, r)
        }
    }

    private fun sliderRow(
        label: String,
        value: Int,
        min: Int,
        max: Int,
        display: (Int) -> String,
        onChange: (Int) -> Unit,
    ) {
        card {
            rowLabel(this, label, display(value))
            // U6 修复：系统 SeekBar → 自绘 FglSlider
            val bar = FglSlider(host).apply {
                this.max = max - min
                progress = (value - min).coerceIn(0, max - min)
                onProgressChanged = { p ->
                    val v = min + p
                    onChange(v)
                    // 更新显示值
                    ((parent as? LinearLayout)?.getChildAt(0) as? LinearLayout)?.let { row ->
                        (row.getChildAt(1) as? TextView)?.text = display(v)
                    }
                }
            }
            addView(this, bar)
        }
    }

    private fun toggleRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
        card {
            val r = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            r.addView(TextView(host).apply {
                text = label
                textSize = 13f
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            r.addView(TextView(host).apply {
                text = if (on) "开" else "关"
                textSize = 12.5f
                gravity = Gravity.CENTER
                setTextColor(if (on) Color.parseColor("#04121E") else Color.WHITE)
                setPadding((14 * dens).toInt(), (6 * dens).toInt(), (14 * dens).toInt(), (6 * dens).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 12 * dens
                    setColor(if (on) Color.parseColor("#35D0C0") else Color.parseColor("#33FFFFFF"))
                }
                setOnClickListener {
                    onChange(!on)
                    showCat(currentCat)
                }
            })
            addView(this, r)
        }
    }

    private fun textRow(label: String, value: String, onChange: (String) -> Unit) {
        card {
            rowLabel(this, label)
            val e = EditText(host).apply {
                setText(value)
                textSize = 13f
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#669FC4D8"))
                setBackgroundColor(Color.TRANSPARENT)
                setOnFocusChangeListener { _, hasFocus ->
                    if (!hasFocus) onChange(text.toString())
                }
            }
            addView(this, e)
        }
    }

    private fun actionBtn(label: String, onClick: () -> Unit): TextView = TextView(host).apply {
        text = label
        textSize = 12.5f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding((12 * dens).toInt(), (9 * dens).toInt(), (12 * dens).toInt(), (9 * dens).toInt())
        background = GradientDrawable().apply {
            cornerRadius = 14 * dens
            setColor(Color.parseColor("#1AFFFFFF"))
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.setMargins((3 * dens).toInt(), 0, (3 * dens).toInt(), 0)
        layoutParams = lp
        setOnClickListener { onClick() }
    }

    // ================= 基本信息 =================

    private fun buildBasic() {
        // 可见场景
        val vis = widget.optString("visibilityType", "always")
        val visIdx = when (vis) { "in_game" -> 1; "in_menu" -> 2; else -> 0 }
        radioRow("可见场景", listOf("总是可见", "游戏内", "游戏外"), visIdx) {
            widget.put("visibilityType", when (it) { 1 -> "in_game"; 2 -> "in_menu"; else -> "always" })
        }

        val pos = widget.optJSONObject("position") ?: JSONObject().also { widget.put("position", it) }
        section("位置（百分比 0~10000）")
        sliderRow("X 坐标", pos.optInt("x", 5000), 0, 10000, { "${"%.2f".format(it / 100.0)}%" }) {
            pos.put("x", it)
        }
        sliderRow("Y 坐标", pos.optInt("y", 5000), 0, 10000, { "${"%.2f".format(it / 100.0)}%" }) {
            pos.put("y", it)
        }

        val size = widget.optJSONObject("buttonSize")
            ?: JSONObject().also { widget.put("buttonSize", it) }
        section("尺寸")
        val typeIdx = when (size.optString("type", "percentage")) {
            "dp" -> 1; "wrap_content" -> 2; else -> 0
        }
        radioRow("尺寸类型", listOf("百分比", "绝对值", "包裹内容"), typeIdx) {
            size.put("type", when (it) { 1 -> "dp"; 2 -> "wrap_content"; else -> "percentage" })
        }
        if (typeIdx == 0) {
            sliderRow("控件宽", size.optInt("widthPercentage", 1000), 100, 10000,
                { "${"%.2f".format(it / 100.0)}%" }) { size.put("widthPercentage", it) }
            sliderRow("控件高", size.optInt("heightPercentage", 1000), 100, 10000,
                { "${"%.2f".format(it / 100.0)}%" }) { size.put("heightPercentage", it) }
            val wRef = size.optString("widthReference", "screen_height")
            radioRow("宽参考", listOf("屏幕宽", "屏幕高"), if (wRef == "screen_width") 0 else 1) {
                size.put("widthReference", if (it == 0) "screen_width" else "screen_height")
            }
            val hRef = size.optString("heightReference", "screen_height")
            radioRow("高参考", listOf("屏幕宽", "屏幕高"), if (hRef == "screen_width") 0 else 1) {
                size.put("heightReference", if (it == 0) "screen_width" else "screen_height")
            }
        } else {
            sliderRow("宽(dp)", size.optInt("widthDp", 50), 10, 400, { "${it}dp" }) {
                size.put("widthDp", it)
            }
            sliderRow("高(dp)", size.optInt("heightDp", 50), 10, 400, { "${it}dp" }) {
                size.put("heightDp", it)
            }
        }
    }

    // ================= 编辑文本 =================

    private fun buildText() {
        val textObj = widget.optJSONObject("text") ?: JSONObject().also { widget.put("text", it) }
        section("文本内容")
        textRow("默认文本", EditableLayout.readTranslatable(textObj)) { v ->
            textObj.put("default", v)
        }

        section("对齐")
        val align = widget.optString("textAlignment", "Center")
        val alignIdx = when (align) { "Left" -> 0; "Right" -> 2; else -> 1 }
        radioRow("文本对齐", listOf("左", "中", "右"), alignIdx) {
            widget.put("textAlignment", when (it) { 0 -> "Left"; 2 -> "Right"; else -> "Center" })
        }

        section("样式")
        toggleRow("启用粗体", widget.optBoolean("textBold", false)) { widget.put("textBold", it) }
        toggleRow("启用斜体", widget.optBoolean("textItalic", false)) { widget.put("textItalic", it) }
        toggleRow("启用下划线", widget.optBoolean("textUnderline", false)) { widget.put("textUnderline", it) }

        section("字号")
        val fsz = widget.optInt("fontSize", 0)
        sliderRow("文本大小", fsz, 0, 60, { if (it == 0) "自动" else "${it}sp" }) {
            widget.put("fontSize", it)
        }
    }

    // ================= 点击事件 =================

    private var eventTab = 0

    private fun buildClickEvent() {
        // 三个子 tab
        val tabs = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (4 * dens).toInt(), 0, (6 * dens).toInt())
        }
        listOf("基础", "启动器事件", "按键").forEachIndexed { i, name ->
            val t = TextView(host).apply {
                text = name
                textSize = 12.5f
                gravity = Gravity.CENTER
                setTextColor(if (i == eventTab) Color.parseColor("#04121E") else Color.WHITE)
                setPadding((10 * dens).toInt(), (7 * dens).toInt(), (10 * dens).toInt(), (7 * dens).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 10 * dens
                    setColor(if (i == eventTab) Color.parseColor("#35D0C0") else Color.parseColor("#1AFFFFFF"))
                }
                setOnClickListener { eventTab = i; showCat(currentCat) }
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.rightMargin = (4 * dens).toInt()
            tabs.addView(t, lp)
        }
        content.addView(tabs)

        when (eventTab) {
            0 -> buildEventBasic()
            1 -> buildEventLauncher()
            2 -> buildEventKeys()
        }
    }

    /** 基础：滑动触发 / 带动鼠标 / 可开关 / 切层可见性 */
    private fun buildEventBasic() {
        section("交互")
        toggleRow("滑动触发", widget.optBoolean("isSwipple", false)) { widget.put("isSwipple", it) }
        toggleRow("带动鼠标", widget.optBoolean("pointerFollow", false)) { widget.put("pointerFollow", it) }
        toggleRow("可开关", widget.optBoolean("isToggleable", false)) { widget.put("isToggleable", it) }
        toggleRow("向下穿透", widget.optBoolean("isPenetrable", false)) { widget.put("isPenetrable", it) }

        section("控件层")
        val layers = layout.layers()
        if (layers.isEmpty()) {
            content.addView(TextView(host).apply {
                text = "暂无其它控件层"
                textSize = 12f
                setTextColor(Color.parseColor("#669FC4D8"))
            })
            return
        }
        val names = layers.map { it.optString("name", "层") }
        // 切换层可见性
        card {
            rowLabel(this, "切换控件层可见性")
            val r = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
            names.take(4).forEach { nm ->
                r.addView(TextView(host).apply {
                    text = nm
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setPadding((8 * dens).toInt(), (6 * dens).toInt(), (8 * dens).toInt(), (6 * dens).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 10 * dens
                        setColor(Color.parseColor("#1AFFFFFF"))
                    }
                    // 显示当前是否已启用该切层事件（开=青色）
                    val target = layers.firstOrNull { it.optString("name") == nm }
                    val uuid = target?.optString("uuid") ?: ""
                    val enabled = widget.optJSONArray("clickEvents")?.let { arr ->
                        (0 until arr.length()).any { i ->
                            val e = arr.optJSONObject(i)
                            e?.optString("type") == "switch_layer" && e.optString("key") == uuid
                        }
                    } ?: false
                    setTextColor(if (enabled) Color.parseColor("#04121E") else Color.WHITE)
                    background = GradientDrawable().apply {
                        cornerRadius = 10 * dens
                        setColor(if (enabled) Color.parseColor("#35D0C0") else Color.parseColor("#1AFFFFFF"))
                    }
                    setOnClickListener {
                        if (uuid.isEmpty()) return@setOnClickListener
                        val arr = ensureClickEvents()
                        val out = JSONArray()
                        var has = false
                        for (i in 0 until arr.length()) {
                            val e = arr.optJSONObject(i) ?: continue
                            if (e.optString("type") == "switch_layer") {
                                if (e.optString("key") == uuid) has = true
                            } else out.put(e)
                        }
                        if (!has) out.put(JSONObject().put("type", "switch_layer").put("key", uuid))
                        widget.put("clickEvents", out)
                        showCat(currentCat)
                    }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(this, r)
        }
    }

    /** 启动器事件：切菜单 / 鼠标键 / 滚轮 / 发送文本 */
    /** 启动器事件：全部改成真正的开关形式（开=添加，关=移除） */
    private fun buildEventLauncher() {
        section("启动器功能")
        eventToggleRow("切换菜单（呼出控制中心）", "menu")
        eventToggleRow("唤起输入法", "switch_ime")
        eventToggleRow("返回键", "switch_back")

        section("鼠标按键")
        eventToggleRow("鼠标左键", "mouse_left")
        eventToggleRow("鼠标中键", "mouse_middle")
        eventToggleRow("鼠标右键", "mouse_right")

        section("鼠标滚轮")
        eventToggleRow("滚轮持续上", "mouse_scroll_up")
        eventToggleRow("滚轮单次上", "mouse_scroll_up_single")
        eventToggleRow("滚轮持续下", "mouse_scroll_down")
        eventToggleRow("滚轮单次下", "mouse_scroll_down_single")

        section("发送文本")
        textRow("点击后发送的文本", "") { v ->
            val arr = ensureClickEvents()
            // 先移除旧的 send_text
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                if (e.optString("type") != "send_text") out.put(e)
            }
            if (v.isNotBlank()) out.put(JSONObject().put("type", "send_text").put("key", v))
            widget.put("clickEvents", out)
        }
    }

    /** 按键：键值列表 + 全键盘添加 */
    private fun buildEventKeys() {
        val events = widget.optJSONArray("clickEvents") ?: JSONArray()
        val keys = mutableListOf<Pair<Int, String>>()
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            if (e.optString("type") == "key") keys.add(i to e.optString("key", ""))
        }

        section("已绑定按键（${keys.size}）")
        if (keys.isEmpty()) {
            content.addView(TextView(host).apply {
                text = "还没有绑定按键，点下面「添加按键」"
                textSize = 12f
                setTextColor(Color.parseColor("#669FC4D8"))
                setPadding(0, (4 * dens).toInt(), 0, (6 * dens).toInt())
            })
        }
        for ((index, keyName) in keys) {
            card {
                val r = LinearLayout(host).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                r.addView(TextView(host).apply {
                    text = LayoutSystem.nameToLabel(keyName) ?: keyName
                    textSize = 13f
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                r.addView(TextView(host).apply {
                    text = "删除"
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#FF7B7B"))
                    setPadding((10 * dens).toInt(), (4 * dens).toInt(), (6 * dens).toInt(), (4 * dens).toInt())
                    setOnClickListener {
                        removeEventAt(index)
                        showCat(currentCat)
                    }
                })
                addView(this, r)
            }
        }

        content.addView(actionBtn("＋ 添加新的触发键值") {
            KeyPickerDialog(host) { keyName ->
                ensureClickEvents().put(JSONObject().put("type", "key").put("key", keyName))
                toast("已添加：${LayoutSystem.nameToLabel(keyName) ?: keyName}")
                showCat(currentCat)
            }.show()
        })
    }

    /** 某个 launcher_event 是否已启用 */
    private fun hasLauncherEvent(key: String): Boolean {
        val arr = widget.optJSONArray("clickEvents") ?: return false
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            if (e.optString("type") == "launcher_event" && e.optString("key") == key) return true
        }
        return false
    }

    /** 开关 launcher_event：开=添加，关=移除 */
    private fun setLauncherEvent(key: String, on: Boolean) {
        val arr = ensureClickEvents()
        if (on) {
            if (!hasLauncherEvent(key)) arr.put(JSONObject().put("type", "launcher_event").put("key", key))
        } else {
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                if (!(e.optString("type") == "launcher_event" && e.optString("key") == key)) out.put(e)
            }
            widget.put("clickEvents", out)
        }
    }

    /** 事件开关行（真正的开/关 toggle） */
    private fun eventToggleRow(label: String, key: String) {
        toggleRow(label, hasLauncherEvent(key)) { on -> setLauncherEvent(key, on) }
    }

    private fun ensureClickEvents(): JSONArray {
        var arr = widget.optJSONArray("clickEvents")
        if (arr == null) { arr = JSONArray(); widget.put("clickEvents", arr) }
        return arr
    }

    private fun removeEventAt(index: Int) {
        val arr = widget.optJSONArray("clickEvents") ?: return
        val out = JSONArray()
        for (i in 0 until arr.length()) if (i != index) out.put(arr.get(i))
        widget.put("clickEvents", out)
    }

    // ================= 控件样式 =================

    private fun buildStyle() {
        section("外观")
        sliderRow("不透明度", widget.optInt("alpha", 100), 0, 100, { "${it}%" }) {
            widget.put("alpha", it)
        }
        section("圆角样式")
        val shapes = listOf("default", "rounded", "topstart", "topend", "bottomstart", "bottomend", "start", "end")
        val cur = widget.optString("shapeStyle", "default")
        radioRow("形状", shapes.take(3), shapes.indexOf(cur).coerceIn(0, 2)) {
            widget.put("shapeStyle", shapes[it])
        }
        section("背景颜色")
        val bgColors = listOf(
            "深蓝" to "#5A1A3352", "青" to "#5A35D0C0", "橙" to "#5AFF9F45",
            "红" to "#5AFF5E5E", "灰" to "#5A4A5A66", "透明" to "#00000000"
        )
        val curBg = widget.optString("bgColor", "#5A1A3352")
        card {
            rowLabel(this, "背景")
            val r = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
            bgColors.forEach { (label, hex) ->
                r.addView(TextView(host).apply {
                    text = label
                    textSize = 10.5f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setPadding((4 * dens).toInt(), (6 * dens).toInt(), (4 * dens).toInt(), (6 * dens).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 10 * dens
                        setColor(runCatching { Color.parseColor(hex) }.getOrDefault(Color.TRANSPARENT))
                        setStroke((if (curBg == hex) 2.5f else 1f).toInt().coerceAtLeast(1),
                            Color.parseColor("#88FFFFFF"))
                    }
                    setOnClickListener {
                        widget.put("bgColor", hex)
                        showCat(currentCat)
                    }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(this, r)
        }

        section("文字颜色")
        val colors = listOf("白" to "#FFFFFF", "青" to "#35D0C0", "黄" to "#FFD75E", "红" to "#FF7B7B", "灰" to "#9FC4D8")
        val curColor = widget.optString("textColor", "#FFFFFF")
        card {
            rowLabel(this, "颜色")
            val r = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
            colors.forEach { (label, hex) ->
                r.addView(TextView(host).apply {
                    text = label
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setPadding((6 * dens).toInt(), (6 * dens).toInt(), (6 * dens).toInt(), (6 * dens).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 10 * dens
                        setColor(Color.parseColor(hex).let { c -> Color.argb(70, Color.red(c), Color.green(c), Color.blue(c)) })
                        setStroke((if (curColor == hex) 2.5f else 1f).toInt() * dens.toInt().coerceAtLeast(1),
                            Color.parseColor(hex))
                    }
                    setOnClickListener {
                        widget.put("textColor", hex)
                        showCat(currentCat)
                    }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(this, r)
        }
    }

    // ================= 摇杆配置 =================

    private fun buildJoystickConfig() {
        section("尺寸")
        sliderRow("摇杆大小", widget.optInt("sizePercentage", 2500), 500, 8000,
            { "${"%.1f".format(it / 100.0)}%" }) {
            widget.put("sizePercentage", it)
            editor.renderCanvas() // 立即生效
        }
        section("手感")
        sliderRow("死区范围", widget.optInt("deadZone", 20), 0, 80, { "${it}%" }) {
            widget.put("deadZone", it)
        }
        sliderRow("锁定阈值", widget.optInt("lockThreshold", 80), 0, 100, { "${it}%" }) {
            widget.put("lockThreshold", it)
        }
        toggleRow("前进锁定", widget.optBoolean("canLock", false)) { widget.put("canLock", it) }
        val trigger = widget.optString("triggerMode", "drag")
        radioRow("操控方式", listOf("拖动触发", "触碰触发"), if (trigger == "touch") 1 else 0) {
            widget.put("triggerMode", if (it == 1) "touch" else "drag")
        }
    }

    // ================= 方向事件 =================

    private fun buildDirectionEvents() {
        val dirs = widget.optJSONObject("directionEvents")
            ?: JSONObject().also { widget.put("directionEvents", it) }
        section("四个方向绑定的按键")
        for ((dir, label) in listOf("up" to "上", "down" to "下", "left" to "左", "right" to "右")) {
            val arr = dirs.optJSONArray(dir) ?: JSONArray()
            val names = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                if (e.optString("type") == "key") names.add(e.optString("key"))
            }
            card {
                val r = LinearLayout(host).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                r.addView(TextView(host).apply {
                    text = "$label: " + (names.joinToString("+") { LayoutSystem.nameToLabel(it) ?: it }
                        .ifBlank { "未绑定" })
                    textSize = 12.5f
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                r.addView(TextView(host).apply {
                    text = "设置"
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#35D0C0"))
                    setPadding((10 * dens).toInt(), (4 * dens).toInt(), (4 * dens).toInt(), (4 * dens).toInt())
                    setOnClickListener {
                        KeyPickerDialog(host) { keyName ->
                            dirs.put(dir, JSONArray().put(
                                JSONObject().put("type", "key").put("key", keyName)))
                            toast("$label → ${LayoutSystem.nameToLabel(keyName) ?: keyName}")
                            showCat(currentCat)
                        }.show()
                    }
                })
                addView(this, r)
            }
        }
    }

    // ================= 底部动作 =================

    private fun togglePreview() {
        editor.previewMode = !editor.previewMode
        editor.renderCanvas()
        toast(if (editor.previewMode) "预览已开启（关闭对话框查看效果）" else "预览已关闭")
        dismiss()
    }

    private fun cloneWidget() {
        val layer = layout.layers().firstOrNull { l ->
            layout.buttons(l).any { it.optString("uuid") == widget.optString("uuid") } ||
                layout.joysticks(l).any { it.optString("uuid") == widget.optString("uuid") } ||
                (l.optJSONArray("textBoxes")?.let { arr ->
                    (0 until arr.length()).any { arr.getJSONObject(it).optString("uuid") == widget.optString("uuid") }
                } ?: false)
        } ?: return
        if (layout.cloneWidget(layer, widget.optString("uuid"), layer)) {
            toast("已复制控件")
            dismiss()
        }
    }

    private fun deleteWidget() {
        val uuid = widget.optString("uuid")
        for (layer in layout.layers()) {
            if (layout.removeWidget(layer, uuid)) {
                toast("已删除控件")
                dismiss()
                return
            }
        }
    }

    private fun toast(msg: String) = host.runOnUiThread {
        FglToast.show(host, msg)
    }

    private fun addView(parent: LinearLayout, v: View) = parent.addView(v)
}

/**
 * 控件层属性对话框：名称 / 默认隐藏 / 鼠标时隐藏 / 手柄时隐藏 / 合并到下层。
 */
class LayerAttrDialog(
    private val host: android.app.Activity,
    private val editable: EditableLayout,
    private val layer: JSONObject,
    private val onChanged: () -> Unit,
) : Dialog(host) {

    private val dens = host.resources.displayMetrics.density

    init {
        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dens).toInt(), (16 * dens).toInt(), (18 * dens).toInt(), (12 * dens).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 20 * dens
                setColor(Color.parseColor("#F20E2130"))
                setStroke((1.5f * dens).toInt(), Color.parseColor("#5535D0C0"))
            }
        }
        root.addView(TextView(host).apply {
            text = "控件层属性"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (12 * dens).toInt())
        })

        fun label(t: String) = root.addView(TextView(host).apply {
            text = t
            textSize = 12.5f
            setTextColor(Color.parseColor("#8835D0C0"))
            setPadding(0, (8 * dens).toInt(), 0, (4 * dens).toInt())
        })

        label("控件层名称")
        root.addView(EditText(host).apply {
            setText(layer.optString("name", ""))
            textSize = 14f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) { layer.put("name", text.toString()); onChanged() }
            }
        })

        label("可见性")
        fun toggle(labelText: String, key: String) {
            val on = layer.optBoolean(key, false)
            root.addView(TextView(host).apply {
                text = "$labelText：${if (on) "开" else "关"}"
                textSize = 13f
                setTextColor(if (on) Color.parseColor("#35D0C0") else Color.WHITE)
                setPadding((10 * dens).toInt(), (9 * dens).toInt(), (10 * dens).toInt(), (9 * dens).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 10 * dens
                    setColor(Color.parseColor("#1AFFFFFF"))
                }
                setOnClickListener {
                    layer.put(key, !on)
                    onChanged()
                    dismiss()
                    LayerAttrDialog(host, editable, layer, onChanged).show()
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (5 * dens).toInt() })
        }
        toggle("默认隐藏", "hide")
        toggle("实体鼠标时隐藏", "hideWhenMouse")
        toggle("手柄操作时隐藏", "hideWhenGamepad")

        label("可见场景")
        val vis = layer.optString("visibilityType", "always")
        val opts = listOf("always" to "总是", "in_game" to "游戏内", "in_menu" to "游戏外")
        root.addView(LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            opts.forEach { (key, name) ->
                addView(TextView(host).apply {
                    text = name
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setTextColor(if (vis == key) Color.parseColor("#04121E") else Color.WHITE)
                    setPadding((8 * dens).toInt(), (7 * dens).toInt(), (8 * dens).toInt(), (7 * dens).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 10 * dens
                        setColor(if (vis == key) Color.parseColor("#35D0C0") else Color.parseColor("#1AFFFFFF"))
                    }
                    setOnClickListener {
                        layer.put("visibilityType", key)
                        onChanged()
                        dismiss()
                        LayerAttrDialog(host, editable, layer, onChanged).show()
                    }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
        })

        // 合并到下层（把本层所有控件移到下面一层，然后删除本层）
        val layers = editable.layers()
        val idx = layers.indexOfFirst { it.optString("uuid") == layer.optString("uuid") }
        if (idx > 0) {
            root.addView(TextView(host).apply {
                text = "合并控件至下层"
                textSize = 13f
                setTextColor(Color.parseColor("#FFD75E"))
                gravity = Gravity.CENTER
                setPadding(0, (12 * dens).toInt(), 0, (6 * dens).toInt())
                setOnClickListener {
                    val below = layers[idx - 1]
                    var moved = 0
                    for (key in listOf("normalButtons", "textBoxes", "joystickButtons")) {
                        val src = layer.optJSONArray(key) ?: continue
                        if (!below.has(key)) below.put(key, JSONArray())
                        val dst = below.getJSONArray(key)
                        for (i in 0 until src.length()) {
                            dst.put(src.getJSONObject(i))
                            moved++
                        }
                        layer.put(key, JSONArray())
                    }
                    editable.removeLayer(idx)
                    onChanged()
                    dismiss()
                    FglToast.show(host, "已合并 $moved 个控件到下层")
                }
            })
        }

        root.addView(TextView(host).apply {
            text = "关闭"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, (14 * dens).toInt(), 0, (2 * dens).toInt())
            setOnClickListener { dismiss() }
        })

        setContentView(ScrollView(host).apply { addView(root) })
        window?.setBackgroundDrawableResource(android.R.color.transparent)
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
