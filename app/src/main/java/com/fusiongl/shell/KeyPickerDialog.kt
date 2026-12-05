package com.fusiongl.shell

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 全键盘选键器：两页（主键盘 / 小键盘+功能键）。
 * 点某个键 → 回调该键的 GLFW 键名（如 "GLFW_KEY_W"）。
 */
class KeyPickerDialog(
    private val host: android.app.Activity,
    private val onPick: (keyName: String) -> Unit,
) : Dialog(host) {

    private val dens = host.resources.displayMetrics.density
    // 必须显式设为 VERTICAL：LinearLayout 默认是 HORIZONTAL，
    // 之前没设，导致 6 行键盘被横向挤成一长条，完全没法用。
    private val body = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }

    init {
        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dens).toInt(), (16 * dens).toInt(), (18 * dens).toInt(), (16 * dens).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 24 * dens
                setColor(Color.parseColor("#FFF7F9FC"))
            }
        }

        // 标题 + 两页 tab
        root.addView(TextView(host).apply {
            text = "选择按键"
            textSize = 18f
            setTextColor(Color.parseColor("#FF1B1B1F"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (6 * dens).toInt())
        })

        val tabs = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            setPadding(0, (6 * dens).toInt(), 0, (8 * dens).toInt())
        }
        val tab1 = TextView(host)
        val tab2 = TextView(host)
        fun styleTab(t: TextView, label: String) {
            t.text = label
            t.textSize = 16f
            t.gravity = Gravity.CENTER
            t.setPadding((26 * dens).toInt(), (12 * dens).toInt(), (26 * dens).toInt(), (12 * dens).toInt())
            t.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            tabs.addView(t)
        }
        styleTab(tab1, "①")
        styleTab(tab2, "②")
        root.addView(tabs)

        root.addView(body, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        tab1.setOnClickListener { renderPage(1, tab1, tab2) }
        tab2.setOnClickListener { renderPage(2, tab1, tab2) }
        renderPage(1, tab1, tab2)

        // 关闭
        val close = TextView(host).apply {
            text = "关闭"
            textSize = 15f
            setTextColor(Color.parseColor("#FF1565C0"))
            gravity = Gravity.CENTER
            setPadding(0, (12 * dens).toInt(), 0, (4 * dens).toInt())
            setOnClickListener { dismiss() }
        }
        root.addView(close)

        setContentView(ScrollView(host).apply { addView(root) })
        window?.setBackgroundDrawableResource(android.R.color.transparent)
        window?.setLayout(
            (ViewGroup.LayoutParams.MATCH_PARENT),
            (ViewGroup.LayoutParams.WRAP_CONTENT)
        )
    }

    private fun renderPage(page: Int, t1: TextView, t2: TextView) {
        fun paint(t: TextView, active: Boolean) {
            t.setTextColor(if (active) Color.parseColor("#FF1565C0") else Color.parseColor("#FF6B7280"))
            t.background = GradientDrawable().apply {
                cornerRadius = 0f
                if (active) setColor(Color.parseColor("#141565C0"))
            }
        }
        paint(t1, page == 1); paint(t2, page == 2)

        body.removeAllViews()
        if (page == 1) renderMainPage() else renderNumPage()
    }

    // ================= 页1：主键盘 =================

    /** 键定义：label + GLFW 键名 + 宽度权重（1 = 标准键宽） */
    private data class K(val label: String, val key: String, val w: Float = 1f)

    private fun renderMainPage() {
        // 对齐 ZL2：标准 US 键盘布局，长键按真实比例加宽
        val rows = listOf(
            listOf(
                K("Esc", "GLFW_KEY_ESCAPE", 1.5f),
                K("F1", "GLFW_KEY_F1"), K("F2", "GLFW_KEY_F2"), K("F3", "GLFW_KEY_F3"),
                K("F4", "GLFW_KEY_F4"), K("F5", "GLFW_KEY_F5"), K("F6", "GLFW_KEY_F6"),
                K("F7", "GLFW_KEY_F7"), K("F8", "GLFW_KEY_F8"), K("F9", "GLFW_KEY_F9"),
                K("F10", "GLFW_KEY_F10"), K("F11", "GLFW_KEY_F11"), K("F12", "GLFW_KEY_F12")
            ),
            listOf(
                K("`", "GLFW_KEY_GRAVE_ACCENT"),
                K("1", "GLFW_KEY_1"), K("2", "GLFW_KEY_2"), K("3", "GLFW_KEY_3"),
                K("4", "GLFW_KEY_4"), K("5", "GLFW_KEY_5"), K("6", "GLFW_KEY_6"),
                K("7", "GLFW_KEY_7"), K("8", "GLFW_KEY_8"), K("9", "GLFW_KEY_9"),
                K("0", "GLFW_KEY_0"),
                K("-", "GLFW_KEY_MINUS"), K("=", "GLFW_KEY_EQUAL"),
                K("Backspace", "GLFW_KEY_BACKSPACE", 2.0f)
            ),
            listOf(
                K("Tab", "GLFW_KEY_TAB", 1.7f),
                K("Q", "GLFW_KEY_Q"), K("W", "GLFW_KEY_W"), K("E", "GLFW_KEY_E"),
                K("R", "GLFW_KEY_R"), K("T", "GLFW_KEY_T"), K("Y", "GLFW_KEY_Y"),
                K("U", "GLFW_KEY_U"), K("I", "GLFW_KEY_I"), K("O", "GLFW_KEY_O"),
                K("P", "GLFW_KEY_P"),
                K("[", "GLFW_KEY_LEFT_BRACKET"), K("]", "GLFW_KEY_RIGHT_BRACKET"),
                K("\\\\", "GLFW_KEY_BACKSLASH", 1.3f)
            ),
            listOf(
                K("Capslock", "GLFW_KEY_CAPS_LOCK", 1.9f),
                K("A", "GLFW_KEY_A"), K("S", "GLFW_KEY_S"), K("D", "GLFW_KEY_D"),
                K("F", "GLFW_KEY_F"), K("G", "GLFW_KEY_G"), K("H", "GLFW_KEY_H"),
                K("J", "GLFW_KEY_J"), K("K", "GLFW_KEY_K"), K("L", "GLFW_KEY_L"),
                K(";", "GLFW_KEY_SEMICOLON"), K("'", "GLFW_KEY_APOSTROPHE"),
                K("Enter", "GLFW_KEY_ENTER", 2.2f)
            ),
            listOf(
                K("Shift", "GLFW_KEY_LEFT_SHIFT", 2.5f),
                K("Z", "GLFW_KEY_Z"), K("X", "GLFW_KEY_X"), K("C", "GLFW_KEY_C"),
                K("V", "GLFW_KEY_V"), K("B", "GLFW_KEY_B"), K("N", "GLFW_KEY_N"),
                K("M", "GLFW_KEY_M"),
                K(",", "GLFW_KEY_COMMA"), K(".", "GLFW_KEY_PERIOD"), K("/", "GLFW_KEY_SLASH"),
                K("Shift", "GLFW_KEY_RIGHT_SHIFT", 2.5f)
            ),
            listOf(
                K("Ctrl", "GLFW_KEY_LEFT_CONTROL", 1.4f),
                K("Alt", "GLFW_KEY_LEFT_ALT", 1.4f),
                K("Space", "GLFW_KEY_SPACE", 7.2f),
                K("Alt", "GLFW_KEY_RIGHT_ALT", 1.4f),
                K("Ctrl", "GLFW_KEY_RIGHT_CONTROL", 1.4f)
            )
        )
        for (row in rows) {
            val r = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            for (k in row) {
                val btn = keyButton(k.label, k.key)
                btn.layoutParams = LinearLayout.LayoutParams(
                    0, (46 * dens).toInt(), k.w
                ).apply {
                    setMargins((1.5f * dens).toInt(), (1.5f * dens).toInt(),
                        (1.5f * dens).toInt(), (1.5f * dens).toInt())
                }
                r.addView(btn)
            }
            body.addView(r)
        }

        // 自定义键名（用于测试任意键）
        body.addView(TextView(host).apply {
            text = "自定义键名（如 GLFW_KEY_F13）"
            textSize = 13f
            setTextColor(Color.parseColor("#FF1565C0"))
            gravity = Gravity.CENTER
            setPadding(0, (12 * dens).toInt(), 0, (4 * dens).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnClickListener { askCustomKey() }
        })
    }

    private fun askCustomKey() {
        val input = android.widget.EditText(host).apply {
            hint = "GLFW_KEY_X"
            setSingleLine(true)
            setTextColor(Color.parseColor("#FF1B1B1F"))
            setHintTextColor(Color.parseColor("#FF9CA3AF"))
            setPadding((12 * dens).toInt(), (10 * dens).toInt(),
                (12 * dens).toInt(), (10 * dens).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 10 * dens
                setColor(Color.parseColor("#FFF1F4F9"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(0, (8 * dens).toInt(), 0, (8 * dens).toInt()) }
        }
        // U2 修复：系统白底弹窗 → FglDialog 深色输入框
        val d = FglDialog.create(host)
        d.title("输入 GLFW 键名")
        d.custom(input)
        d.buttons("确定", {
            val t = input.text.toString().trim().uppercase()
            if (t.startsWith("GLFW_KEY_")) {
                onPick(t); dismiss()
            }
        }, "取消", null)
        d.show()
    }

    // ================= 页2：小键盘 + 功能键 =================

    private fun renderNumPage() {
        // 左区：Printf/Scroll/Pause、Insert/Home/PgUp、Delete/End/PgDn、方向键
        val left = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        fun rowOf(vararg items: Pair<String, String>): LinearLayout {
            val r = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for ((label, key) in items) r.addView(keyButton(label, key))
            return r
        }
        left.addView(rowOf(
            "Printf" to "GLFW_KEY_PRINT_SCREEN",
            "Scroll" to "GLFW_KEY_SCROLL_LOCK",
            "Pause" to "GLFW_KEY_PAUSE"
        ))
        left.addView(rowOf(
            "Insert" to "GLFW_KEY_INSERT",
            "Home" to "GLFW_KEY_HOME",
            "PgUp" to "GLFW_KEY_PAGE_UP"
        ))
        left.addView(rowOf(
            "Delete" to "GLFW_KEY_DELETE",
            "End" to "GLFW_KEY_END",
            "PgDn" to "GLFW_KEY_PAGE_DOWN"
        ))
        left.addView(LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(spaceKey())
            addView(keyButton("↑", "GLFW_KEY_UP"))
            addView(spaceKey())
        })
        left.addView(rowOf(
            "←" to "GLFW_KEY_LEFT",
            "↓" to "GLFW_KEY_DOWN",
            "→" to "GLFW_KEY_RIGHT"
        ))

        // 右区：小键盘
        val right = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        right.addView(rowOf(
            "NumLk" to "GLFW_KEY_NUM_LOCK",
            "/" to "GLFW_KEY_KP_DIVIDE",
            "*" to "GLFW_KEY_KP_MULTIPLY",
            "-" to "GLFW_KEY_KP_SUBTRACT"
        ))
        right.addView(rowOf(
            "7" to "GLFW_KEY_KP_7", "8" to "GLFW_KEY_KP_8", "9" to "GLFW_KEY_KP_9",
            "+" to "GLFW_KEY_KP_ADD"
        ))
        right.addView(rowOf(
            "4" to "GLFW_KEY_KP_4", "5" to "GLFW_KEY_KP_5", "6" to "GLFW_KEY_KP_6"
        ))
        right.addView(rowOf(
            "1" to "GLFW_KEY_KP_1", "2" to "GLFW_KEY_KP_2", "3" to "GLFW_KEY_KP_3",
            "Enter" to "GLFW_KEY_KP_ENTER"
        ))
        right.addView(rowOf(
            "0" to "GLFW_KEY_KP_0", "." to "GLFW_KEY_KP_DECIMAL"
        ))

        val wrap = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        wrap.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        wrap.addView(LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * dens).toInt(), 0, 0, 0)
            addView(right)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        body.addView(wrap)
    }

    private fun spaceKey(): View = TextView(host).apply {
        text = ""
        setPadding((26 * dens).toInt(), (8 * dens).toInt(), (26 * dens).toInt(), (8 * dens).toInt())
    }

    private fun keyButton(label: String, keyName: String): TextView = TextView(host).apply {
        text = label
        textSize = if (label.length > 6) 11f else 13f
        setTextColor(Color.parseColor("#FF1B1B1F"))
        gravity = Gravity.CENTER
        setPadding((2 * dens).toInt(), (12 * dens).toInt(), (2 * dens).toInt(), (12 * dens).toInt())
        setSingleLine(true)
        ellipsize = android.text.TextUtils.TruncateAt.END
        background = GradientDrawable().apply {
            cornerRadius = 12 * dens
            setColor(Color.parseColor("#FFEDF1F7"))
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.setMargins((2 * dens).toInt(), (2 * dens).toInt(), (2 * dens).toInt(), (2 * dens).toInt())
        layoutParams = lp
        setOnClickListener {
            onPick(keyName)
            dismiss()
        }
    }
}
