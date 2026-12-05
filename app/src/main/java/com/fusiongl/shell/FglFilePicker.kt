package com.fusiongl.shell

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/**
 * 全屏只读文件选择器（我们自己的风格）。
 *
 * 按功能适配：
 *  - MODPACK：默认强过滤 zip/mrpack，可切「全部文件」，起始 /sdcard，确认「安装选中」
 *  - WALLPAPER：默认强过滤 mpkg，可切「全部文件」，起始 /sdcard，确认「设为壁纸」
 *  - BACKGROUND：默认强过滤图片，可切「全部文件」，起始 /sdcard，确认「设为背景」
 *  - IMPORT：全部文件（不过滤），起始 /sdcard，确认「导入选中」
 *
 * 整机浏览（内核目录由 Rust 屏蔽）、搜索、排序、路径、快捷目录、多选。
 * 只读，无删除/重命名/新建。关闭即释放引用，避免内存泄漏。
 */
class FglFilePicker(
    private val act: Activity,
    private val kind: Kind,
    private val onConfirm: (List<String>) -> Unit,
) {
    enum class Kind { MODPACK, WALLPAPER, BACKGROUND, IMPORT, LAYOUT }

    private val selected = LinkedHashMap<String, String>() // path -> name
    private var currentPath: String
    private var query = ""
    private var sort = "time"   // 默认按修改时间降序（最新在前）
    private var showAll = false // false=按后缀强过滤，true=显示全部文件
    private var suppressWatch = false // 程序清搜索框时抑制 TextWatcher，避免递归 load
    private var overlay: View? = null

    // 按功能适配的配置
    private val config: Config = when (kind) {
        Kind.MODPACK -> Config("选择整合包", listOf(".zip", ".mrpack", ".zip64"), "/sdcard/Download", "安装选中")
        Kind.WALLPAPER -> Config("选择壁纸（.mpkg）", listOf(".mpkg"), "/sdcard/Download", "设为壁纸")
        Kind.BACKGROUND -> Config("选择背景图片", listOf(".png", ".jpg", ".jpeg", ".webp", ".gif"), "/sdcard/DCIM", "设为背景")
        Kind.IMPORT -> Config("选择要导入的文件", emptyList(), "/sdcard/Download", "导入选中")
        Kind.LAYOUT -> Config("选择控制布局（.json）", listOf(".json"), "/sdcard/FGL/control", "导入布局")
    }
    private data class Config(val title: String, val exts: List<String>, val start: String, val confirmLabel: String)

    private val cText = "#DBE8F3"
    private val cSub = "#9FB8CC"
    private val cTeal = "#4FC3F7"
    private val cPanel = "#122240"

    init {
        // 从内部存储根开始，用户任何目录的文件都能浏览到；快捷入口辅助快速跳转
        // 初始路径不存在时退回到 Download，避免一进来是空目录找不到文件
        currentPath = if (java.io.File(config.start).isDirectory) config.start
                      else "/sdcard/Download"
    }

    private fun dp(v: Int) = (v * act.resources.displayMetrics.density).toInt()

    private fun rounded(color: String, r: Int, alpha: Int = 255) = android.graphics.drawable.GradientDrawable().apply {
        val c = Color.parseColor(color)
        setColor(((alpha and 0xFF) shl 24) or (c and 0xFFFFFF))
        cornerRadius = dp(r).toFloat()
    }

    private fun label(t: String, color: String = cText, size: Float = 13f, bold: Boolean = false) = TextView(act).apply {
        text = t; textSize = size
        setTextColor(Color.parseColor(color))
        if (bold) setTypeface(null, Typeface.BOLD)
    }

    fun show() {
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#060E1A"))
            setPadding(dp(18), dp(8), dp(18), dp(10))
        }

        // ===== 顶部标题栏：标题 + 关闭 =====
        val titleBar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleBar.addView(label(config.title, cTeal, 24f, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        titleBar.addView(TextView(act).apply {
            text = "关闭"; textSize = 17f; setTextColor(Color.parseColor(cSub))
            background = rounded(cPanel, 12, 220); setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener { close() }
        })
        root.addView(titleBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(10)) })

        // ===== 主体：左浏览 72% / 右已选 28% =====
        val body = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }

        // ---------- 左栏 ----------
        val left = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        pathView = label(currentPath, cSub, 16f)
        left.addView(pathView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(4), 0, 0, dp(8)) })

        val toolRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val search = EditText(act).apply {
            hint = "搜索文件名…"; textSize = 15f
            setTextColor(Color.parseColor(cText)); setHintTextColor(Color.parseColor(cSub))
            background = rounded(cPanel, 12, 230); setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val searchHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val searchRun = Runnable { load(listBox, selHint, btnOk) }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (suppressWatch) return
                query = s?.toString() ?: ""
                searchHandler.removeCallbacks(searchRun)
                searchHandler.postDelayed(searchRun, 300L) // 防抖，避免每字重建
            }
        })
        toolRow.addView(search, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toolRow.addView(smallBtn("排序:时间") {
            sort = when (sort) { "time" -> "name"; "name" -> "size"; else -> "time" }
            (it as TextView).text = "排序:${when (sort) { "time" -> "时间"; "name" -> "名称"; else -> "大小" }}"
            load(listBox, selHint, btnOk)
        })
        toolRow.addView(smallBtn("↑ 上级") {
            currentPath = java.io.File(currentPath).parent ?: "/"
            pathView.text = currentPath; query = ""
            suppressWatch = true; search.setText(""); suppressWatch = false
            load(listBox, selHint, btnOk)
        })
        left.addView(toolRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(8)) })

        val quickScroll = android.widget.HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false }
        val quick = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(2)) }
        for ((name, path) in listOf(
            "存储" to "/sdcard", "下载" to "/sdcard/Download", "图片" to "/sdcard/DCIM",
            "整合包" to "/sdcard/MC实例/modpacks", "壁纸" to "/sdcard/MC实例/wallpapers", "实例" to "/sdcard/MC实例")) {
            quick.addView(TextView(act).apply {
                text = name; textSize = 14f; setTextColor(Color.parseColor(cTeal))
                background = rounded(cPanel, 14, 200); setPadding(dp(16), dp(8), dp(16), dp(8))
                setOnClickListener { currentPath = path; pathView.text = path; query = ""; suppressWatch = true; search.setText(""); suppressWatch = false; load(listBox, selHint, btnOk) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, dp(10), 0) })
        }
        if (kind != Kind.IMPORT) {
            quick.addView(TextView(act).apply {
                text = "全部文件"; textSize = 14f; setTextColor(Color.parseColor(cSub))
                background = rounded(cPanel, 14, 200); setPadding(dp(16), dp(8), dp(16), dp(8))
                setOnClickListener {
                    showAll = !showAll
                    (it as TextView).text = if (showAll) "只看类型" else "全部文件"
                    (it as TextView).setTextColor(Color.parseColor(if (showAll) cTeal else cSub))
                    load(listBox, selHint, btnOk)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, dp(10), 0) })
        }
        quickScroll.addView(quick)
        left.addView(quickScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(8)) })

        listBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(act).apply { addView(listBox) }
        left.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        body.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 2.57f).apply { marginEnd = dp(14) })

        // ---------- 右栏 ----------
        val right = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(cPanel, 18, 230)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        right.addView(label("已选文件", cTeal, 20f, true).apply { setPadding(dp(2), 0, 0, dp(10)) })

        selBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val selScroll = ScrollView(act).apply { addView(selBox) }
        right.addView(selScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        selHint = label("未选择任何文件", cSub, 14f).apply { setPadding(dp(2), dp(6), dp(2), dp(6)) }
        right.addView(selHint)

        btnOk = TextView(act).apply {
            text = "${config.confirmLabel}(0)"; textSize = 20f; gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#04121E")); typeface = Typeface.DEFAULT_BOLD
            background = rounded(cTeal, 16, 235); setPadding(dp(16), dp(16), dp(16), dp(16))
            setOnClickListener {
                if (selected.isEmpty()) return@setOnClickListener
                val result = selected.keys.toList()
                close()
                onConfirm(result)
            }
        }
        right.addView(btnOk, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(10), 0, 0) })

        body.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ===== 真正全屏：直接挂到 Activity 的 decorView 根，铺满整个窗口 =====
        overlay = root
        root.fitsSystemWindows = false
        root.isFocusableInTouchMode = true
        root.requestFocus()
        root.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                close(); true
            } else false
        }
        val decor = act.window.decorView as? ViewGroup ?: act.findViewById<View>(android.R.id.content).rootView as ViewGroup
        decor.addView(root, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(0, 0, 0, 0)
        })
        // 隐藏系统栏，内容延伸到挖孔/状态栏区域
        root.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )
        // 顶部留状态栏安全区，避免标题被状态栏遮挡
        root.setPadding(dp(18), dp(8), dp(18), dp(12))
        load(listBox, selHint, btnOk)
    }

    private fun smallBtn(text: String, onClick: (View) -> Unit) = TextView(act).apply {
        this.text = text; textSize = 14f; setTextColor(Color.parseColor(cTeal))
        background = rounded(cPanel, 12, 220); setPadding(dp(14), dp(10), dp(14), dp(10))
        setOnClickListener { onClick(it) }
    }

    private lateinit var pathView: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var selBox: LinearLayout
    private lateinit var selHint: TextView
    private lateinit var btnOk: TextView

    private fun close() {
        selected.clear()
        overlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        overlay = null
    }

    private fun accepts(name: String): Boolean {
        if (config.exts.isEmpty()) return true
        val n = name.lowercase()
        return config.exts.any { n.endsWith(it) }
    }

    private var loadGen = 0   // 防止旧的后台结果覆盖新的

    /** 调度加载：主线程只显示提示，JNI 全部放后台线程 */
    private fun load(box: LinearLayout, hint: TextView, ok: TextView) {
        val gen = ++loadGen
        val isSearch = query.isNotBlank()
        // 主线程先显示提示
        box.removeAllViews()
        val msg = if (isSearch) "全机搜索中…" else "加载中…"
        box.addView(label(msg, cSub, 14f).apply {
            setPadding(dp(10), dp(12), dp(10), dp(12))
        })
        // 后台线程执行 JNI（递归搜索/列目录都是重活，绝不能占主线程）
        Thread {
            val raw = if (isSearch) {
                runCatching { FglNative.nativeFmSearchGlobal("/sdcard|$query|$sort|300") }
                    .getOrDefault("ERROR|搜索失败")
            } else {
                runCatching { FglNative.nativeFmListGlobal("$currentPath||$sort") }
                    .getOrDefault("ERROR|读取失败")
            }
            act.runOnUiThread {
                if (gen != loadGen) return@runOnUiThread // 旧结果丢弃
                renderEntries(box, hint, ok, raw, isSearch)
            }
        }.start()
    }

    /** 主线程渲染列表 */
    private fun renderEntries(box: LinearLayout, hint: TextView, ok: TextView, raw: String, isSearch: Boolean) {
        box.removeAllViews()
        if (raw.startsWith("ERROR")) {
            box.addView(label("读取失败：$raw", cSub, 14f).apply { setPadding(dp(10), dp(10), dp(10), dp(10)) })
            return
        }
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val arr: JSONArray = o.optJSONArray("entries") ?: JSONArray()
        val truncated = o.optBoolean("truncated", false)
        var shown = 0
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val path = e.optString("path", "")
            val name = e.optString("name", "")
            val isDir = e.optBoolean("isDir", false)
            val size = e.optLong("size", 0)
            // 强过滤：只显示对应后缀的文件（IMPORT 不过滤）；showAll 可切回全部
            if (!isDir && !showAll && !accepts(name)) continue
            shown++
            val isSel = selected.containsKey(path)
            val row = TextView(act).apply {
                text = if (isDir) "📁  $name/" else "📄  $name   ${fmtSize(size)}"
                textSize = 16f
                setTextColor(Color.parseColor(if (isSel) "#04121E" else cText))
                background = rounded(if (isSel) cTeal else cPanel, 12, if (isSel) 235 else 150)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setOnClickListener {
                    if (isDir) {
                        currentPath = path
                        pathView.text = currentPath
                        load(box, hint, ok)
                    } else {
                        if (selected.containsKey(path)) {
                            selected.remove(path)
                            (it as TextView).setTextColor(Color.parseColor(cText))
                            (it as TextView).background = rounded(cPanel, 12, 150)
                        } else {
                            selected[path] = name
                            (it as TextView).setTextColor(Color.parseColor("#04121E"))
                            (it as TextView).background = rounded(cTeal, 12, 235)
                        }
                        refreshSel(hint, ok)
                    }
                }
            }
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(6)) })
        }
        if (truncated) {
            box.addView(label("结果过多，仅显示前 300 个——请输入更精确的关键词", cSub, 13f).apply { setPadding(dp(10), dp(6), dp(10), dp(6)) })
        }
        if (shown == 0) {
            val tip = if (isSearch) "全机未找到匹配文件，换个关键词试试"
                      else "此目录没有匹配的文件\n试试上方快捷目录，或输入文件名全机搜索"
            box.addView(label(tip, cSub, 14f).apply { setPadding(dp(10), dp(12), dp(10), dp(12)) })
        }
    }

    private fun refreshSel(hint: TextView, ok: TextView) {
        hint.text = if (selected.isEmpty()) "未选择任何文件"
        else selected.values.joinToString("\n") { "📦  $it" }
        ok.text = "${config.confirmLabel}(${selected.size})"
    }

    private fun fmtSize(n: Long): String = when {
        n >= 1L shl 30 -> "${n / (1L shl 30)}GB"
        n >= 1L shl 20 -> "${n / (1L shl 20)}MB"
        n >= 1L shl 10 -> "${n / (1L shl 10)}KB"
        else -> "${n}B"
    }
}
