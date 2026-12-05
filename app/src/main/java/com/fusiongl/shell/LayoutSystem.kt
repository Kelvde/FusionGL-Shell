package com.fusiongl.shell

import org.json.JSONArray
import org.json.JSONObject

/**
 * 控制布局系统：解析 FCL / ZL2 两种布局 JSON，统一成内部模型供渲染。
 *
 * - FCL 格式：viewGroups[].viewData.buttonList[]，位置 ×10 百分比，outputKeycodes[] 是 FCL 键码
 * - ZL2 格式：layers[].normalButtons[] / joystickButtons[]，位置 0~10000 万分比，clickEvents 用 GLFW 键名
 *
 * 键码统一为 GLFW 键码（与 CallbackBridge.sendKeycode 一致）。
 */

/** 统一布局模型 */
data class FglLayout(
    val name: String,
    val buttons: List<FglButton>,
    val joysticks: List<FglJoystick>
)

/** 按钮：位置/大小是 0~1 屏幕比例。支持 FCL/ZL2 的完整触发与动作 */
data class FglButton(
    val text: String,
    val x: Float, val y: Float, val w: Float, val h: Float,
    val visibility: String,       // always / in_game / in_menu
    // 各触发事件的输出
    val pressKeys: List<Int>, val pressMouse: List<Int>,
    val longPressKeys: List<Int>, val longPressMouse: List<Int>,
    val clickKeys: List<Int>, val doubleClickKeys: List<Int>,
    // 动作标志
    val autoKeep: Boolean, val autoClick: Boolean,
    val openMenu: Boolean, val inputText: Boolean,
    val outputText: String,
    /** 点击时要切换的控件层（可多个；GUI 键就是一次切换多层来实现"隐藏其他按键"） */
    val switchLayers: List<String>,
    val toggleable: Boolean, val swipable: Boolean, val penetrable: Boolean,
    // 样式（编辑器可改，游戏内渲染生效）
    val bgColor: String = "#B31A3352",
    val textColor: String = "#FFFFFF",
    val alpha: Int = 100,
    val shapeStyle: String = "default",
    /** 宽/高百分比参考对象：screen_width / screen_height（ZL2 语义） */
    val widthRef: String = "screen_height",
    val heightRef: String = "screen_height",
    /** 所属控件层（用于切层显示） */
    val layerId: String = "",
)

/** 摇杆：8 向映射到 WASD 等 GLFW 键码 */
data class FglJoystick(
    val x: Float, val y: Float, val size: Float,
    val up: List<Int>, val down: List<Int>, val left: List<Int>, val right: List<Int>,
    val canLock: Boolean = false,
    val deadZone: Float = 0.2f,
    val lockThreshold: Float = 0.8f,
    val layerId: String = "",
    /** 可见场景：always / in_game / in_menu */
    val visibility: String = "always",
)

object LayoutSystem {

    // ===== GLFW 键名 → 键码（ZL2 布局用） =====
    private val glfwNameToCode: Map<String, Int> = buildMap {
        val letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        letters.forEachIndexed { i, c -> put("GLFW_KEY_$c", 65 + i) }
        (0..9).forEach { put("GLFW_KEY_$it", 48 + it) }
        put("GLFW_KEY_SPACE", 32)
        put("GLFW_KEY_APOSTROPHE", 39)
        put("GLFW_KEY_COMMA", 44); put("GLFW_KEY_MINUS", 45); put("GLFW_KEY_PERIOD", 46)
        put("GLFW_KEY_SLASH", 47); put("GLFW_KEY_SEMICOLON", 59); put("GLFW_KEY_EQUAL", 61)
        put("GLFW_KEY_LEFT_BRACKET", 91); put("GLFW_KEY_BACKSLASH", 92); put("GLFW_KEY_RIGHT_BRACKET", 93)
        put("GLFW_KEY_GRAVE_ACCENT", 96)
        put("GLFW_KEY_ESCAPE", 256); put("GLFW_KEY_ENTER", 257); put("GLFW_KEY_TAB", 258)
        put("GLFW_KEY_BACKSPACE", 259); put("GLFW_KEY_INSERT", 260); put("GLFW_KEY_DELETE", 261)
        put("GLFW_KEY_RIGHT", 262); put("GLFW_KEY_LEFT", 263); put("GLFW_KEY_DOWN", 264); put("GLFW_KEY_UP", 265)
        put("GLFW_KEY_PAGE_UP", 266); put("GLFW_KEY_PAGE_DOWN", 267); put("GLFW_KEY_HOME", 268); put("GLFW_KEY_END", 269)
        put("GLFW_KEY_CAPS_LOCK", 280)
        (1..25).forEach { put("GLFW_KEY_F$it", 289 + it) }
        put("GLFW_KEY_LEFT_SHIFT", 340); put("GLFW_KEY_LEFT_CONTROL", 341); put("GLFW_KEY_LEFT_ALT", 342)
        put("GLFW_KEY_RIGHT_SHIFT", 344); put("GLFW_KEY_RIGHT_CONTROL", 345); put("GLFW_KEY_RIGHT_ALT", 346)
    }

    // ===== FCL 键码（Linux input.h 风格）→ GLFW 键码 =====
    private val fclToGlfw: Map<Int, Int> = buildMap {
        // 字母（FCLKeycodes: A=30..Z=44 按 QWERTY 扫描码；这里按 LwjglKeycodeMap 逐个映射）
        val fclLetters = mapOf(
            'A' to 30, 'B' to 48, 'C' to 46, 'D' to 32, 'E' to 18, 'F' to 33, 'G' to 34,
            'H' to 35, 'I' to 23, 'J' to 36, 'K' to 37, 'L' to 38, 'M' to 50, 'N' to 49,
            'O' to 24, 'P' to 25, 'Q' to 16, 'R' to 19, 'S' to 31, 'T' to 20, 'U' to 22,
            'V' to 47, 'W' to 17, 'X' to 45, 'Y' to 21, 'Z' to 44
        )
        fclLetters.forEach { (ch, fcl) -> put(fcl, ch.code) }
        // 数字（FCLKeycodes: 0=11..9=10）
        for (i in 1..9) put(i + 1, 48 + i)      // 1=2 -> '1'=49 ... 9=10 -> '9'=57
        put(11, 48)                              // 0=11 -> '0'=48
        put(1, 256)                              // ESC
        put(28, 257)                             // ENTER
        put(15, 258)                             // TAB
        put(14, 259)                             // BACKSPACE
        put(42, 340)                             // LEFT_SHIFT
        put(54, 344)                             // RIGHT_SHIFT
        put(29, 341)                             // LEFT_CTRL
        put(97, 345)                             // RIGHT_CTRL
        put(56, 342)                             // LEFT_ALT
        put(100, 346)                            // RIGHT_ALT
        put(57, 32)                              // SPACE
        put(103, 262); put(105, 263); put(108, 264); put(106, 265) // 方向键
        put(59, 290)                             // F1
        (60..68).forEachIndexed { i, fcl -> put(fcl, 291 + i) } // F2..F10
        put(87, 301); put(88, 302)               // F11 F12
        put(51, 44)                              // COMMA
        put(52, 46)                              // PERIOD
        put(53, 47)                              // SLASH
        put(39, 59)                              // SEMICOLON
        put(41, 96)                              // GRAVE
        put(12, 45)                              // MINUS
        put(13, 61)                              // EQUAL
        put(26, 91); put(27, 93)                 // 左右方括号
        put(43, 92)                              // BACKSLASH
    }

    /**
     * GLFW 键码 → LWJGL2/Linux keycode。
     * MC 1.7~1.12 通过 lwjglx 的 Keyboard.isKeyDown 读 GLFWInputImplementation.key_down_buffer，
     * 索引是 LWJGL2 键码，必须转换后调 putKeyboardEvent 才能生效。
     */
    val glfwToLwjgl2: Map<Int, Int> = buildMap {
        // 字母 A-Z
        put(65, 30); put(66, 48); put(67, 46); put(68, 32); put(69, 18); put(70, 33)
        put(71, 34); put(72, 35); put(73, 23); put(74, 36); put(75, 37); put(76, 38)
        put(77, 50); put(78, 49); put(79, 24); put(80, 25); put(81, 16); put(82, 19)
        put(83, 31); put(84, 20); put(85, 22); put(86, 47); put(87, 17); put(88, 45)
        put(89, 21); put(90, 44)
        // 数字 0-9
        put(48, 11); put(49, 2); put(50, 3); put(51, 4); put(52, 5)
        put(53, 6); put(54, 7); put(55, 8); put(56, 9); put(57, 10)
        // 功能键
        put(32, 57); put(256, 1); put(257, 28); put(258, 15); put(259, 14)
        put(340, 42); put(344, 54); put(341, 29); put(345, 97); put(342, 56); put(346, 100)
        put(280, 58)
        // F1-F12
        put(290, 59); put(291, 60); put(292, 61); put(293, 62); put(294, 63); put(295, 64)
        put(296, 65); put(297, 66); put(298, 67); put(299, 68); put(300, 87); put(301, 88)
        // 方向键
        put(265, 103); put(264, 108); put(263, 105); put(262, 106)
        // 编辑键
        put(268, 102); put(269, 107); put(266, 104); put(267, 109); put(260, 110); put(261, 111)
        // 符号
        put(44, 51); put(46, 52); put(47, 53); put(59, 39); put(61, 13)
        put(45, 12); put(39, 40); put(96, 41); put(91, 26); put(93, 27); put(92, 43)
    }

    /** GLFW 键名 → 键码（无匹配返回 0） */
    fun glfwCode(name: String): Int = glfwNameToCode[name] ?: 0

    private val codeToGlfwName: Map<Int, String> by lazy {
        glfwNameToCode.entries.associate { (k, v) -> v to k }
    }

    /** GLFW 键码 → 键名（无匹配返回 null），用于回写布局 JSON */
    fun glfwName(code: Int): String? = codeToGlfwName[code]

    /** 全部键名（供全键盘选键器展示，按分组） */
    fun allKeyNames(): List<Pair<String, String>> =
        glfwNameToCode.entries
            .sortedBy { it.value }
            .map { (name, code) -> name to (nameToLabel(name) ?: name) }

    /** GLFW 键名 → 显示用短标签 */
    fun nameToLabel(name: String): String? {
        if (!name.startsWith("GLFW_KEY_")) return null
        val raw = name.removePrefix("GLFW_KEY_")
        return when (raw) {
            "LEFT_SHIFT" -> "Shift"
            "RIGHT_SHIFT" -> "Shift"
            "LEFT_CONTROL" -> "Ctrl"
            "RIGHT_CONTROL" -> "Ctrl"
            "LEFT_ALT" -> "Alt"
            "RIGHT_ALT" -> "Alt"
            "ESCAPE" -> "Esc"
            "ENTER" -> "Enter"
            "TAB" -> "Tab"
            "SPACE" -> "Space"
            "BACKSPACE" -> "Backspace"
            "CAPS_LOCK" -> "CapsLock"
            "GRAVE_ACCENT" -> "`"
            "MINUS" -> "-"
            "EQUAL" -> "="
            "LEFT_BRACKET" -> "["
            "RIGHT_BRACKET" -> "]"
            "BACKSLASH" -> "\\"
            "SEMICOLON" -> ";"
            "APOSTROPHE" -> "'"
            "COMMA" -> ","
            "PERIOD" -> "."
            "SLASH" -> "/"
            "UP" -> "↑"
            "DOWN" -> "↓"
            "LEFT" -> "←"
            "RIGHT" -> "→"
            "PAGE_UP" -> "PgUp"
            "PAGE_DOWN" -> "PgDn"
            "INSERT" -> "Insert"
            "DELETE" -> "Delete"
            "HOME" -> "Home"
            "END" -> "End"
            else -> raw
        }
    }

    /** FCL 键码 → GLFW 键码；1000~1004 是鼠标键，返回负数标记 */
    fun fclCodeToGlfw(fcl: Int): Int = fclToGlfw[fcl] ?: fcl

    fun isMouseButton(fcl: Int): Boolean = fcl in 1000..1004
    fun mouseButton(fcl: Int): Int = when (fcl) {
        1000 -> 0   // 左
        1001 -> 1   // 中
        1002 -> 2   // 右
        1003 -> 3   // 滚轮上
        1004 -> 4   // 滚轮下
        else -> -1
    }

    /** 自动识别 FCL / ZL2 格式并解析 */
    fun parse(json: String): FglLayout {
        val obj = JSONObject(json)
        return when {
            obj.has("viewGroups") -> parseFcl(obj)
            obj.has("layers") -> parseZl2(obj)
            else -> throw IllegalArgumentException("无法识别的布局格式")
        }
    }

    // ===== FCL 解析 =====
    private fun parseFcl(obj: JSONObject): FglLayout {
        val buttons = mutableListOf<FglButton>()
        val joysticks = mutableListOf<FglJoystick>()
        val name = obj.optString("name", "FCL 布局")
        val groups = obj.optJSONArray("viewGroups") ?: return FglLayout(name, emptyList(), emptyList())
        for (g in 0 until groups.length()) {
            val grp = groups.getJSONObject(g)
            val vd = grp.optJSONObject("viewData") ?: continue
            val vis = grp.optString("visibility", "VISIBLE")
            val visType = if (vis == "INVISIBLE") "in_menu" else "always"
            val bl = vd.optJSONArray("buttonList")
            if (bl != null) for (i in 0 until bl.length()) {
                val b = bl.getJSONObject(i)
                val bi = b.optJSONObject("baseInfo") ?: continue
                val ev = b.optJSONObject("event")
                val press = parseFclEvent(ev?.optJSONObject("pressEvent"))
                val longPress = parseFclEvent(ev?.optJSONObject("longPressEvent"))
                val click = parseFclEvent(ev?.optJSONObject("clickEvent"))
                val doubleClick = parseFclEvent(ev?.optJSONObject("doubleClickEvent"))
                val x = bi.optDouble("xPosition", 0.0) / 1000.0
                val y = bi.optDouble("yPosition", 0.0) / 1000.0
                var w = 0.10; var h = 0.10
                if (bi.optString("sizeType", "PERCENTAGE") == "PERCENTAGE") {
                    val pw = bi.optJSONObject("percentageWidth")
                    val ph = bi.optJSONObject("percentageHeight")
                    w = (pw?.optDouble("size", 100.0) ?: 100.0) / 1000.0
                    h = (ph?.optDouble("size", 100.0) ?: 100.0) / 1000.0
                }
                val text = b.optString("text", "")
                buttons.add(FglButton(
                    text, x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), visType,
                    press.keys, press.mouse, longPress.keys, longPress.mouse,
                    click.keys, doubleClick.keys,
                    press.autoKeep, press.autoClick,
                    press.openMenu || click.openMenu, press.input || click.input,
                    press.outputText, listOfNotNull(press.switchLayer.takeIf { it.isNotEmpty() }),
                    false, ev?.optBoolean("swipable", false) ?: false, false,
                    b.optString("bgColor", "#B31A3352"),
                    b.optString("textColor", "#FFFFFF"),
                    b.optInt("alpha", 100),
                    b.optString("shapeStyle", "default"),
                    bi.optJSONObject("percentageWidth")?.optString("reference", "SCREEN_HEIGHT")
                        ?.let { r -> if (r.contains("WIDTH", true)) "screen_width" else "screen_height" }
                        ?: "screen_height",
                    bi.optJSONObject("percentageHeight")?.optString("reference", "SCREEN_HEIGHT")
                        ?.let { r -> if (r.contains("WIDTH", true)) "screen_width" else "screen_height" }
                        ?: "screen_height"
                ))
            }
            val dl = vd.optJSONArray("directionList")
            if (dl != null) for (i in 0 until dl.length()) {
                val d = dl.getJSONObject(i)
                val bi = d.optJSONObject("baseInfo") ?: continue
                val ev = d.optJSONObject("event")
                val up = keyArr(ev?.optJSONArray("upKeycodes"))
                val dn = keyArr(ev?.optJSONArray("downKeycodes"))
                val lf = keyArr(ev?.optJSONArray("leftKeycodes"))
                val rt = keyArr(ev?.optJSONArray("rightKeycodes"))
                val x = bi.optDouble("xPosition", 0.0) / 1000.0
                val y = bi.optDouble("yPosition", 0.0) / 1000.0
                var s = 0.20
                if (bi.optString("sizeType", "PERCENTAGE") == "PERCENTAGE") {
                    s = (bi.optJSONObject("percentageWidth")?.optDouble("size", 200.0) ?: 200.0) / 1000.0
                }
                joysticks.add(FglJoystick(
                    x.toFloat(), y.toFloat(), s.toFloat(), up, dn, lf, rt,
                    layerId = "fcl_group_$g",
                    visibility = bi.optString("visibilityType", "always"),
                ))
            }
        }
        return FglLayout(name, buttons, joysticks)
    }

    private data class FclEvent(
        val keys: List<Int>, val mouse: List<Int>,
        val autoKeep: Boolean, val autoClick: Boolean,
        val openMenu: Boolean, val input: Boolean,
        val outputText: String, val switchLayer: String
    )

    private fun parseFclEvent(ev: JSONObject?): FclEvent {
        if (ev == null) return FclEvent(emptyList(), emptyList(), false, false, false, false, "", "")
        val codes = ev.optJSONArray("outputKeycodes")
        val keys = mutableListOf<Int>()
        val mouse = mutableListOf<Int>()
        if (codes != null) for (k in 0 until codes.length()) {
            val c = codes.getInt(k)
            if (isMouseButton(c)) mouse.add(mouseButton(c)) else keys.add(fclCodeToGlfw(c))
        }
        val layer = ev.optJSONArray("bindViewGroup")?.let { arr -> if (arr.length() > 0) arr.optString(0) else "" } ?: ""
        return FclEvent(
            keys, mouse,
            ev.optBoolean("autoKeep", false), ev.optBoolean("autoClick", false),
            ev.optBoolean("openMenu", false), ev.optBoolean("input", false) || ev.optBoolean("quickInput", false),
            ev.optString("outputText", ""), layer
        )
    }

    private fun keyArr(arr: JSONArray?): List<Int> {
        if (arr == null) return emptyList()
        val out = mutableListOf<Int>()
        for (i in 0 until arr.length()) out.add(fclCodeToGlfw(arr.getInt(i)))
        return out
    }

    // ===== ZL2 解析 =====
    private fun parseZl2(obj: JSONObject): FglLayout {
        val buttons = mutableListOf<FglButton>()
        val joysticks = mutableListOf<FglJoystick>()
        val name = obj.optJSONObject("info")?.optJSONObject("name")?.optString("default", "ZL2 布局") ?: "ZL2 布局"
        val layers = obj.optJSONArray("layers") ?: return FglLayout(name, emptyList(), emptyList())
        for (li in 0 until layers.length()) {
            val layer = layers.getJSONObject(li)
            val vis = layer.optString("visibilityType", "always")
            // 层标识：switch_layer 事件的 key 是 uuid，必须优先用它，
            // 否则事件永远匹配不到层（曾因此「点 GUI 只隐藏摇杆」）。
            val layerId = layer.optString("uuid",
                layer.optString("id", layer.optString("name", "")))
            val nb = layer.optJSONArray("normalButtons")
            if (nb != null) for (i in 0 until nb.length()) {
                val b = nb.getJSONObject(i)
                val pos = b.optJSONObject("position")
                val x = (pos?.optDouble("x", 0.0) ?: 0.0) / 10000.0
                val y = (pos?.optDouble("y", 0.0) ?: 0.0) / 10000.0
                val sz = b.optJSONObject("buttonSize")
                var w = 0.10; var h = 0.10
                if (sz?.optString("type", "percentage") == "percentage") {
                    w = (sz.optDouble("widthPercentage", 1000.0)) / 10000.0
                    h = (sz.optDouble("heightPercentage", 1000.0)) / 10000.0
                }
                val text = b.optJSONObject("text")?.optString("default", "") ?: ""
                val keys = mutableListOf<Int>()
                val mice = mutableListOf<Int>()
                var openMenu = false; var inputText = false; var outputText = ""
                val switchLayers = mutableListOf<String>()
                val events = b.optJSONArray("clickEvents")
                if (events != null) for (e in 0 until events.length()) {
                    val ev = events.getJSONObject(e)
                    when (ev.optString("type")) {
                        "key" -> { val code = glfwCode(ev.optString("key", "")); if (code != 0) keys.add(code) }
                        "launcher_event" -> {
                            val k = ev.optString("key", "").lowercase()
                            when {
                                k.contains("switch_menu") || k == "menu" -> openMenu = true
                                k.contains("switch_ime") || k.contains("ime") || k.contains("input") -> inputText = true
                                k.contains("switch_back") || k == "back" -> keys.add(256) // ESC/返回
                                // GLFW 鼠标键常量：LEFT=0, RIGHT=1, MIDDLE=2
                                // （之前把 right 映射成 2 = 中键，导致右键完全失效）
                                k.contains("mouse_button_left") -> mice.add(0)
                                k.contains("mouse_button_right") -> mice.add(1)
                                k.contains("mouse_button_middle") -> mice.add(2)
                                // 滚轮：3=单次上 4=单次下 5=持续上 6=持续下
                                k.contains("scroll_up") && k.contains("single") -> mice.add(3)
                                k.contains("scroll_down") && k.contains("single") -> mice.add(4)
                                k.contains("scroll_up") -> mice.add(5)
                                k.contains("scroll_down") -> mice.add(6)
                            }
                        }
                        "switch_layer", "show_layer", "hide_layer" -> {
                            val key = ev.optString("key", "")
                            if (key.isNotEmpty()) switchLayers.add(key)
                        }
                        "send_text" -> outputText = ev.optString("key", "")
                    }
                }
                buttons.add(FglButton(
                    text, x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), vis,
                    keys, mice, emptyList(), emptyList(), emptyList(), emptyList(),
                    false, false, openMenu, inputText, outputText, switchLayers,
                    b.optBoolean("isToggleable", false), b.optBoolean("isSwipple", false), b.optBoolean("isPenetrable", false),
                    b.optString("bgColor", "#B31A3352"),
                    b.optString("textColor", "#FFFFFF"),
                    b.optInt("alpha", 100),
                    b.optString("shapeStyle", "default"),
                    sz?.optString("widthReference", "screen_height") ?: "screen_height",
                    sz?.optString("heightReference", "screen_height") ?: "screen_height",
                    layerId
                ))
            }
            val jb = layer.optJSONArray("joystickButtons")
            if (jb != null) for (i in 0 until jb.length()) {
                val j = jb.getJSONObject(i)
                val pos = j.optJSONObject("position")
                val x = (pos?.optDouble("x", 0.0) ?: 0.0) / 10000.0
                val y = (pos?.optDouble("y", 0.0) ?: 0.0) / 10000.0
                val s = (j.optDouble("sizePercentage", 2000.0)) / 10000.0
                // 8 向事件：MVP 用默认 WASD（若 directionEvents 缺失）
                var up = listOf(87); var dn = listOf(83); var lf = listOf(65); var rt = listOf(68)
                val de = j.optJSONObject("directionEvents")
                if (de != null) {
                    up = zl2Dir(de, "up"); dn = zl2Dir(de, "down"); lf = zl2Dir(de, "left"); rt = zl2Dir(de, "right")
                }
                joysticks.add(FglJoystick(
                    x.toFloat(), y.toFloat(), s.toFloat(), up, dn, lf, rt,
                    canLock = j.optBoolean("canLock", false),
                    deadZone = (j.optInt("deadZone", 20) / 100f).coerceIn(0f, 0.9f),
                    lockThreshold = (j.optInt("lockThreshold", 80) / 100f).coerceIn(0.1f, 1f),
                    layerId = layerId,
                    visibility = j.optString("visibilityType", "always"),
                ))
            }
        }
        return FglLayout(name, buttons, joysticks)
    }

    private fun zl2Dir(de: JSONObject, dir: String): List<Int> {
        val arr = de.optJSONArray(dir) ?: return emptyList()
        val out = mutableListOf<Int>()
        for (i in 0 until arr.length()) {
            val ev = arr.getJSONObject(i)
            if (ev.optString("type") == "key") {
                val c = glfwCode(ev.optString("key", ""))
                if (c != 0) out.add(c)
            }
        }
        return out
    }
}
