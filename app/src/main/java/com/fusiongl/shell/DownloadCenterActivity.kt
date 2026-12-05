package com.fusiongl.shell

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 下载管理中心（横向全屏页面，黄金比例布局）。
 * 左栏：分类导航 + 组进度；右栏：任务列表。
 */
class DownloadCenterActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() { render(); handler.postDelayed(this, 500) }
    }

    private val C_BG = Color.parseColor("#0E1C2E")
    private val C_CARD = Color.parseColor("#1A2E45")
    private val C_TEAL = Color.parseColor("#35D0C0")
    private val C_TEXT = Color.parseColor("#E8F1F8")
    private val C_SUB = Color.parseColor("#9FC4D8")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // 视图缓存：避免每 500ms setContentView 导致闪烁/滚动丢失
    private var rootView: LinearLayout? = null
    private var totalText: TextView? = null
    private var totalBar: PillProgressBar? = null
    private var taskCountText: TextView? = null
    private var allPauseText: TextView? = null
    private val catPercents = HashMap<DownloadManager.Category, TextView>()
    private val taskRows = HashMap<String, Triple<PillProgressBar, TextView, TextView>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                window.attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        render()
        handler.postDelayed(refresh, 500)
    }

    override fun onDestroy() {
        handler.removeCallbacks(refresh)
        super.onDestroy()
    }

    override fun onBackPressed() {
        startActivity(Intent(this, LauncherActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("goto_download", true)
        })
        finish()
    }

    private fun render() {
        if (rootView != null) { updateViews(); return }
        val active = DownloadManager.tasks.filter { !it.finished }
        val done = active.sumOf { it.done }
        val total = active.sumOf { it.total }
        val speed = active.sumOf { it.speedBps }
        val pct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0

        // ===== 横向主体 =====
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(C_BG)
            setPadding(dp(24), dp(16), dp(24), dp(16))
        }

        // ===== 左栏（25%）：标题 + 组进度 + 分类导航 =====
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // U7 修复：纯色直角块 → 圆角卡片，与其它页面统一
            background = roundedPlain(C_CARD, 16)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        left.addView(TextView(this).apply {
            text = "⬅ 返回"
            textSize = 13f; setTextColor(C_TEAL)
            setOnClickListener { onBackPressed() }
        })
        left.addView(TextView(this).apply {
            text = "下载中心"
            textSize = 22f; setTextColor(C_TEXT); typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(12), 0, dp(4))
        })
        totalText = TextView(this).apply {
            text = "总进度 $pct%  ·  ${fmt(speed)}"
            textSize = 14f; setTextColor(C_TEAL)
            setPadding(0, dp(4), 0, dp(8))
        }
        left.addView(totalText)
        // U7 修复：系统 ProgressBar（浅色）→ 自绘 PillProgressBar（青色胶囊）
        totalBar = PillProgressBar(this).apply { progress = pct }
        left.addView(totalBar, LinearLayout.LayoutParams(-1, dp(8)))
        taskCountText = TextView(this).apply {
            text = "共 ${active.size} 个任务"
            textSize = 11f; setTextColor(C_SUB)
            setPadding(0, dp(8), 0, dp(16))
        }
        left.addView(taskCountText)
        // 全部暂停/继续
        allPauseText = TextView(this).apply {
            text = if (active.isNotEmpty() && active.all { it.paused }) "▶ 全部继续" else "⏸ 全部暂停"
            textSize = 13f; setTextColor(C_TEAL); gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = roundedPlain(C_TEAL, 12)
            setOnClickListener {
                val target = !active.all { it.paused }
                active.forEach { DownloadManager.setPausedPublic(it, target) }
            }
        }
        left.addView(allPauseText)
        // 分类快捷入口（横向列表）
        val catScroll = ScrollView(this)
        val catList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, 0) }
        catScroll.addView(catList)
        for (cat in DownloadManager.Category.values()) {
            val group = active.filter { it.category == cat }
            val cd = group.sumOf { it.done }
            val ct = group.sumOf { it.total }
            val cp = if (ct > 0) (cd * 100 / ct).toInt() else 0
            val allPaused = group.isNotEmpty() && group.all { it.paused }
            catList.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(9), dp(10), dp(9))
                addView(TextView(this@DownloadCenterActivity).apply {
                    text = "${cat.label}  $cp%"
                    textSize = 12.5f; setTextColor(C_TEXT)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                if (group.isNotEmpty()) addView(TextView(this@DownloadCenterActivity).apply {
                    text = if (allPaused) "▶" else "⏸"
                    textSize = 13f; setTextColor(C_TEAL)
                    setOnClickListener { group.forEach { DownloadManager.setPausedPublic(it, !allPaused) } }
                })
            })
        }
        left.addView(catScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(left, LinearLayout.LayoutParams(0, -1, 0.32f).apply { marginEnd = dp(16) })

        // ===== 右栏（75%）：任务卡片列表 =====
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val rScroll = ScrollView(this)
        val rList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(8)) }
        rScroll.addView(rList)

        for (cat in DownloadManager.Category.values()) {
            val group = active.filter { it.category == cat }
            if (group.isEmpty()) continue
            rList.addView(TextView(this).apply {
                text = "━━ ${cat.label} ━━"
                textSize = 12f; setTextColor(C_TEAL); gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(6))
            })
            for (t in group) {
                val tp = if (t.total > 0) (t.done * 100 / t.total).toInt() else 0
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundedPlain(C_CARD, 14)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                }
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                row.addView(TextView(this).apply {
                    text = t.name
                    textSize = 13f; setTextColor(C_TEXT)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                card.addView(row)
                val bar = PillProgressBar(this).apply { progress = tp }
                card.addView(bar, LinearLayout.LayoutParams(-1, dp(7)).apply { topMargin = dp(10) })
                val statusText = TextView(this).apply {
                    text = "$tp%   ${if (t.paused) "已暂停" else fmt(t.speedBps)}"
                    textSize = 11f; setTextColor(C_SUB)
                    setPadding(0, dp(6), 0, 0)
                }
                card.addView(statusText)
                val pauseText = TextView(this).apply {
                    text = if (t.paused) "▶ 继续" else "⏸ 暂停"
                    textSize = 11.5f; setTextColor(C_TEAL)
                    setOnClickListener { DownloadManager.setPausedPublic(t, !t.paused) }
                }
                row.addView(pauseText)
                taskRows[t.dest.absolutePath] = Triple(bar, statusText, pauseText)
                rList.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
        }
        if (active.isEmpty()) {
            rList.addView(TextView(this).apply {
                text = "暂无下载任务"
                textSize = 15f; setTextColor(C_SUB); gravity = Gravity.CENTER
                setPadding(0, dp(120), 0, 0)
            })
        }
        right.addView(rScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(right, LinearLayout.LayoutParams(0, -1, 0.68f))

        rootView = root
        setContentView(root)
    }

    /** 只更新数值，不重建视图 */
    private fun updateViews() {
        val active = DownloadManager.tasks.filter { !it.finished }
        val done = active.sumOf { it.done }
        val total = active.sumOf { it.total }
        val speed = active.sumOf { it.speedBps }
        val pct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
        totalText?.text = "总进度 $pct%  ·  ${fmt(speed)}"
        totalBar?.progress = pct
        taskCountText?.text = "共 ${active.size} 个任务"
        allPauseText?.text = if (active.isNotEmpty() && active.all { it.paused }) "▶ 全部继续" else "⏸ 全部暂停"
        for (t in active) {
            val tp = if (t.total > 0) (t.done * 100 / t.total).toInt() else 0
            val refs = taskRows[t.dest.absolutePath] ?: continue
            refs.first.progress = tp
            refs.second.text = "$tp%   ${if (t.paused) "已暂停" else fmt(t.speedBps)}"
            refs.third.text = if (t.paused) "▶ 继续" else "⏸ 暂停"
        }
    }

    private fun roundedPlain(color: Int, r: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(Color.TRANSPARENT); setStroke(dp(1), color); cornerRadius = dp(r).toFloat()
    }

    private fun fmt(bps: Long): String = when {
        bps >= 1024 * 1024 -> String.format("%.1f MB/s", bps / 1048576.0)
        bps >= 1024 -> String.format("%.0f KB/s", bps / 1024.0)
        else -> "$bps B/s"
    }
}
