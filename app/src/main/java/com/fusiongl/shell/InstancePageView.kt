package com.fusiongl.shell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 单实例管理页（自己的风格：暗色 + 黄金分割双栏 + 右上角分类图标）。
 *
 * 分类：
 *   概览 / 配置 / 模组 / 资源包 / 光影 / 存档 / 截图
 *
 * 每实例偏好存在 /sdcard/MC实例/fusiongl_instance_prefs.json 的 instances.<名称> 下，
 * 与内存设置共用同一份结构（memoryMb 由 Rust 侧读，其余由这里读）。
 */
class InstancePageView(
    context: Context,
    private var instDir: File,
    private var instName: String,
    initCat: Int,
    private val callbacks: Callbacks,
) : FrameLayout(context) {

    private val act: Activity = context as Activity

    interface Callbacks {
        fun onBack()
        fun onHome()
        fun onToast(msg: String)
        fun onPickFile()
        fun onInstanceDeleted()
    }

    private companion object {
        const val GOLDEN = 2.0f   // 左栏权重：2:1，文件列表更宽
        const val C_BG = "#0A1830"
        const val C_PANEL = "#122240"
        const val C_TEXT = "#DBE8F3"
        const val C_SUB = "#9FB8CC"
        const val C_DIM = "#6E8AA4"
        const val C_TEAL = "#4FC3F7"
    }

    private var cat = 0
    private var topHeader: View? = null
    private lateinit var content: FrameLayout
    private var importTarget: String = ""
    private var selPath: String? = null
    private var statsForceOnce = false   // 从后台回来后，统计强制重算一次
    private var animatedPane: View? = null   // 需要果冻动画的左栏容器
    // 文件浏览状态：相对实例根目录的路径（如 "mods"），空串=实例根
    private var fmRel = ""
    // 每个分类最后一次浏览的位置，切回来时保留
    private val fmPaths = mutableMapOf<Int, String>()
    // 分类 → 对应目录（null=非文件类页面）
    private val catDirs = mapOf(2 to "mods", 3 to "resourcepacks", 4 to "shaderpacks", 5 to "saves", 6 to "screenshots")
    // 文件管理视图状态
    private var fmQuery = ""
    private var fmFilter = "all"    // all | enabled | disabled
    private var fmSort = "time"     // name | time，默认按修改时间（最新在前）

    private val cats = listOf(
        "info" to "概览",
        "slider" to "配置",
        "mod" to "模组",
        "pack" to "资源包",
        "spark" to "光影",
        "save" to "存档",
        "shot" to "截图",
    )

    init {
        cat = initCat.coerceIn(0, cats.size - 1)
        catDirs[cat]?.let { fmRel = it; fmPaths[cat] = it }
        // 页面自身背景透明，壁纸由 LauncherActivity 的持久层提供（不重建）
        setBackgroundColor(Color.TRANSPARENT)
        addView(buildRoot(), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** 页面暂停（切走/退后台） */
    fun onPagePause() {
        statsForceOnce = true
    }

    /** 页面恢复（切回来） */
    fun onPageResume() {
        if (statsForceOnce) {
            if (cat == 0) rebuild()
            statsForceOnce = false
        }
    }

    // ================= UI 骨架 =================

    private fun buildRoot(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // 背景透明，让底下的壁纸透出来；卡片自己有底色，文字仍可读
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }

        // 顶部：返回 + 标题 + 分类图标
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(context).apply {
            text = "‹"
            textSize = 26f
            setTextColor(Color.parseColor(C_TEAL))
            setPadding(0, 0, dp(10), 0)
            isClickable = true
            setOnClickListener { callbacks.onBack() }
        })
        head.addView(TextView(context).apply {
            text = instName
            textSize = 19f
            setTextColor(Color.parseColor(C_TEXT))
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val iconRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        cats.forEachIndexed { i, (kind, _) ->
            val iv = CatIconView(context, kind).apply {
                active = (i == cat)
                setOnClickListener {
                    if (cat != i) {
                        cat = i
                        selPath = null      // 切分类时清空选中，避免右栏显示别的分类的文件
                        rebuild()
                    }
                }
            }
            iconRow.addView(iv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(18) })
        }
        head.addView(iconRow)
        topHeader = head
        root.addView(head)

        root.addView(TextView(context).apply {
            text = cats[cat].second
            textSize = 13f
            setTextColor(Color.parseColor(C_SUB))
            setPadding(dp(2), dp(2), 0, dp(6))
        })

        content = FrameLayout(context)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        fillContent()
        return root
    }

    private fun rebuild() {
        // 重建自身内容；壁纸在宿主 Activity 的持久层（rootFrame 第0层），这里不动它
        removeAllViews()
        addView(buildRoot(), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // 果冻感只作用于切换后变化的左栏内容，右栏分类列表和整体界面不动
        animatedPane?.let { pane ->
            pane.alpha = 0f
            pane.scaleX = 0.94f
            pane.scaleY = 0.94f
            pane.post {
                pane.pivotX = pane.width / 2f
                pane.pivotY = pane.height / 2f
                pane.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(340L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.15f))
                    .start()
            }
        }
        animatedPane = null
    }

    private fun fillContent() {
        val cols = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val right = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val leftPane = wrapScroll(left)
        cols.addView(leftPane, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, GOLDEN).apply { marginEnd = dp(12) })
        animatedPane = leftPane
        cols.addView(wrapScroll(right), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        content.addView(cols, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // ===== 右栏：独立返回键 + 7 个分类图标（竖排），不再放介绍 =====
        val backRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        backRow.addView(label("‹ 返回", C_TEAL, 14f).apply {
            setPadding(dp(6), dp(10), dp(12), dp(10))
            setOnClickListener { callbacks.onBack() }
        })
        backRow.addView(label("⌂ 主页", C_TEAL, 14f).apply {
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { callbacks.onHome() }
        })
        right.addView(backRow)
        right.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(0, dp(10)) })
        cats.forEachIndexed { i, (kind, name) ->
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(11), dp(12), dp(11))
                background = rounded(if (i == cat) C_TEAL else C_PANEL,
                    12, if (i == cat) 210 else 150)
                setOnClickListener {
                    if (cat != i) {
                        cat = i
                        // 进入文件类分类时恢复上次浏览位置，否则从目录根开始
                        fmRel = catDirs[i]?.let { fmPaths[i] ?: it } ?: ""
                        rebuild()
                    }
                }
            }
            item.addView(CatIconView(context, kind).apply {
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
                // 用高对比颜色，选中态深色底
                post { invalidate() }
            })
            item.addView(label(name,
                if (i == cat) "#04121E" else C_TEXT, 14f, bold = (i == cat)).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
            })
            right.addView(item, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 0, 0, dp(6))
            })
        }

        // ===== 左栏：内容 =====
        when (cat) {
            0 -> pageOverview(left, right)
            1 -> pageConfig(left, right)
            else -> {
                val base = catDirs[cat] ?: ""
                if (fmRel.isBlank()) fmRel = base
                pageFileManager(left, fmRel)
            }
        }
    }

    /**
     * 给一栏套上滚动容器，并在该栏自身的顶部/底部叠渐变遮罩。
     * 滚动时：顶部内容渐隐、底部内容渐显；停止 260ms 后淡出遮罩恢复正常。
     * 两栏各自独立，互不影响（不是给整个屏幕做渐变）。
     */
    private fun wrapScroll(inner: LinearLayout): View {
        val sv = ScrollView(context)
        val holder = FrameLayout(context)
        holder.addView(sv, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        sv.isFillViewport = false
        sv.addView(inner)

        // 顶部/底部渐变遮罩（属于这一栏）
        val topMask = View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#E60A1830"), Color.TRANSPARENT))
            alpha = 0f
        }
        val botMask = View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.parseColor("#E60A1830"), Color.TRANSPARENT))
            alpha = 0f
        }
        holder.addView(topMask, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(56), Gravity.TOP))
        holder.addView(botMask, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(56), Gravity.BOTTOM))
        topMask.isClickable = false; botMask.isClickable = false

        var stop: Runnable? = null
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        sv.setOnScrollChangeListener { _, _, t, _, oldT ->
            val max = (sv.getChildAt(0)?.height ?: 0) - sv.height
            val canUp = max > 0
            // 该栏顶部渐隐强度：越靠近顶部越淡出遮罩；往下滑顶部遮罩显现
            val topFade = if (canUp) (t.toFloat() / (dp(120).toFloat())).coerceIn(0f, 1f) else 0f
            // 该栏底部渐显强度：越接近底部越淡出；离底部越远越显现
            val bottomDist = max - t
            val botFade = if (canUp) (bottomDist.toFloat() / (dp(120).toFloat())).coerceIn(0f, 1f) else 0f
            topMask.alpha = topFade
            botMask.alpha = botFade
            stop?.let { h.removeCallbacks(it) }
            val r = Runnable {
                topMask.animate().alpha(0f).setDuration(220L).start()
                botMask.animate().alpha(0f).setDuration(220L).start()
            }
            stop = r
            h.postDelayed(r, 260L)
        }
        return holder
    }

    // ================= Rust 文件管理（左栏浏览目录） =================

    /** 用 Rust 列出目录并渲染到左栏。rel="" 表示实例根目录。 */
    private fun pageFileManager(left: LinearLayout, rel: String) {
        // ===== 顶部工具栏（ZL2 风格功能，自己的深色外观）=====
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(8))
        }
        // 返回上级
        val parentRel = if (rel.contains('/')) rel.substringBeforeLast('/') else ""
        bar.addView(label(if (parentRel.isEmpty()) "‹ 根" else "‹ 上级", C_TEAL, 13f, bold = true).apply {
            setPadding(dp(4), dp(6), dp(8), dp(6))
            setOnClickListener {
                if (rel.isNotEmpty()) {
                    fmRel = parentRel; catDirs[cat]?.let { fmPaths[cat] = fmRel }; rebuild()
                }
            }
        })
        val search = EditText(context).apply {
            hint = "搜索…"
            setText(fmQuery)
            textSize = 12f
            setTextColor(Color.parseColor(C_TEXT))
            setHintTextColor(Color.parseColor(C_DIM))
            background = rounded(C_PANEL, 10, 200)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnEditorActionListener { _, _, _ ->
                fmQuery = text.toString(); rebuild(); true
            }
        }
        bar.addView(search, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        // 筛选按钮
        bar.addView(label("筛选", C_TEAL, 12f).apply {
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener {
                val s = FglDialog.create(act); s.title("筛选")
                val filters = listOf("all" to "全部", "enabled" to "已启用", "disabled" to "已禁用")
                s.listItems(filters.map { it.second }, onPick = { i ->
                    fmFilter = filters[i].first; rebuild()
                })
                s.show()
            }
        })
        // 排序按钮
        bar.addView(label("排序", C_TEAL, 12f).apply {
            setPadding(dp(8), dp(6), dp(4), dp(6))
            setOnClickListener {
                val s = FglDialog.create(act); s.title("排序")
                s.listItems(listOf("按修改时间排序（最新在前）", "按文件名称排序"), onPick = { i ->
                    fmSort = if (i == 0) "time" else "name"; rebuild()
                })
                s.show()
            }
        })
        left.addView(bar)

        // ===== 统计 + 导入/刷新行 =====
        val raw = runCatching {
            FglNative.nativeFmListExt("${instDir.absolutePath}|$rel|$fmQuery|$fmFilter|$fmSort")
        }.getOrDefault("ERROR|调用失败")
        if (raw.startsWith("ERROR")) {
            left.addView(label("读取失败: $raw", C_DIM, 12f).apply { setPadding(dp(10), dp(20), 0, 0) })
            return
        }
        val o = org.json.JSONObject(raw)
        val statRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(8))
        }
        statRow.addView(label("全部 ${o.optInt("total")}  ·  启用 ${o.optInt("enabledCount")}  ·  禁用 ${o.optInt("disabledCount")}", C_SUB, 11.5f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        statRow.addView(label("+ 导入", C_TEAL, 12f).apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener {
                importTarget = rel
                callbacks.onPickFile()
            }
        })
        statRow.addView(label("↻ 刷新", C_TEAL, 12f).apply {
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener { rebuild() }
        })
        left.addView(statRow)

        // ===== 文件列表：每项一行，直接显示操作按钮 =====
        val arr = o.optJSONArray("entries") ?: org.json.JSONArray()
        if (arr.length() == 0) {
            left.addView(label("（空文件夹）", C_DIM, 13f).apply { setPadding(dp(10), dp(20), 0, 0) })
        }
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val name = e.optString("name")
            val isDir = e.optBoolean("isDir")
            val disabled = e.optBoolean("disabled")
            val display = e.optString("display").ifBlank { name.removeSuffix(".disabled") }
            val loader = e.optString("loader")
            val size = e.optLong("size")
            val childRel = if (rel.isEmpty()) name else "$rel/$name"

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(9), dp(8), dp(9))
                background = rounded(C_PANEL, 10, 170)
            }
            // 主信息：图标 + 名字 + 副信息（大小 · 加载器标签）
            val info = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(label(display, if (disabled) C_DIM else C_TEXT, 12.5f).apply {
                // 截断超长名字
                maxLines = 1
            })
            val sub = buildString {
                if (isDir) append("文件夹") else append(humanSize(size))
                if (loader.isNotBlank()) append("  ·  ").append(loader)
                if (disabled) append("  ·  已禁用")
            }
            info.addView(label(sub, C_DIM, 10.5f).apply { maxLines = 1 })
            row.addView(info)

            if (!isDir) {
                // 启用/禁用（右侧直接开关）
                row.addView(label(if (disabled) "启用" else "禁用", C_TEAL, 11f).apply {
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    setOnClickListener {
                        runCatching { FglNative.nativeFmToggle("${instDir.absolutePath}|$childRel") }
                        toast(if (disabled) "已启用" else "已禁用"); rebuild()
                    }
                })
                // 删除
                row.addView(label("删除", "#FF8A80", 11f).apply {
                    setPadding(dp(8), dp(6), dp(2), dp(6))
                    setOnClickListener {
                        val s = FglDialog.create(act); s.title("删除 $display?")
                        s.body("删除后无法恢复。")
                        s.buttons("删除", {
                            runCatching { FglNative.nativeFmDelete("${instDir.absolutePath}|$childRel") }
                            toast("已删除"); rebuild()
                        }, "取消", null); s.show()
                    }
                })
            }
            row.setOnClickListener {
                if (isDir) {
                    fmRel = childRel; catDirs[cat]?.let { fmPaths[cat] = fmRel }; rebuild()
                } else {
                    // 点文件主体：显示信息
                    val s = FglDialog.create(act); s.title(display)
                    s.body("大小: ${humanSize(size)}\n加载器: ${loader.ifBlank { "未知" }}\n状态: ${if (disabled) "已禁用" else "已启用"}")
                    s.buttons("关闭", {}, null, null); s.show()
                }
            }
            left.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 0, 0, dp(5))
            })
        }
    }

    private fun showFileMenu(name: String, rel: String, disabled: Boolean) {
        val shell = FglDialog.create(act)
        shell.title(name)
        val acts = mutableListOf<String>()
        val cbs = mutableListOf<() -> Unit>()
        acts += if (disabled) "启用" else "禁用"
        cbs += {
            runCatching { FglNative.nativeFmToggle("${instDir.absolutePath}|$rel") }
            toast(if (disabled) "已启用" else "已禁用"); rebuild()
        }
        acts += "重命名"; cbs += {
            val s2 = FglDialog.create(act)
            s2.title("重命名")
            s2.input(name) { nn ->
                if (nn.isNotBlank()) {
                    runCatching { FglNative.nativeFmRename("${instDir.absolutePath}|$rel|$nn") }
                    toast("已重命名"); rebuild()
                }
            }
            s2.show()
        }
        acts += "删除"; cbs += {
            val s2 = FglDialog.create(act)
            s2.title("删除 $name?")
            s2.body("删除后无法恢复，确定要删除吗？")
            s2.buttons("删除", {
                runCatching { FglNative.nativeFmDelete("${instDir.absolutePath}|$rel") }
                toast("已删除"); rebuild()
            }, "取消", null)
            s2.show()
        }
        shell.listItems(acts, { cbs[it]() }, footer = "取消")
        shell.show()
    }

    // ================= 概览 =================

    private fun pageOverview(left: LinearLayout, right: LinearLayout) {
        val info = card()
        info.addView(label("基本信息", bold = true))
        val tvVer = valueRow(info, "版本", instName)
        divider(info)
        val tvSize = valueRow(info, "目录大小", "计算中…")
        divider(info)
        val tvMods = valueRow(info, "模组", "…")
        divider(info)
        val tvSaves = valueRow(info, "存档", "…")
        divider(info)
        val tvLast = valueRow(info, "上次游玩", "…")
        addCard(left, info, 10, 12)

        // Rust 侧递归遍历（359 个模组能到 1GB+），避免 UI 卡住
        Thread {
            val raw = runCatching { FglNative.nativeInstanceStatsCached("${instDir.absolutePath}|${if (statsForceOnce) 1 else 0}|60") }
                .getOrElse { "ERROR|${it.message}" }
            val o = runCatching { JSONObject(raw) }.getOrNull()
            post {
                if (o == null) {
                    tvSize.text = "读取失败"
                    tvMods.text = "-"; tvSaves.text = "-"; tvLast.text = "-"
                    return@post
                }
                val bytes = o.optLong("sizeBytes", 0)
                tvSize.text = if (bytes > 1024L * 1024 * 1024)
                    String.format(Locale.US, "%.2f GB", bytes / 1024.0 / 1024 / 1024)
                else "${bytes / 1024 / 1024} MB"
                tvMods.text = "${o.optInt("mods")} 个"
                tvSaves.text = "${o.optInt("saves")} 个"
                val last = o.optLong("lastLogMs", 0)
                tvLast.text = if (last <= 0) "无记录" else fmtTime(last)
            }
        }.start()

        val ops = card()
        ops.addView(label("版本管理", bold = true))
        actionRow(ops, small("重命名") { renameInstance() })
        divider(ops)
        actionRow(ops, small("编辑描述") { editDescription() })
        divider(ops)
        actionRow(ops, small("清空日志") {
            File(instDir, "logs").listFiles()?.forEach { it.deleteRecursively() }
            toast("日志已清空")
        })
        divider(ops)
        actionRow(ops, small("删除版本", danger = true) { confirmDelete() })
        addCard(left, ops, 0, 12)

        val dirs = card()
        dirs.addView(label("快捷操作", bold = true))
        val names = listOf(
            "版本文件夹" to instDir,
            "模组文件夹" to File(instDir, "mods"),
            "资源包文件夹" to File(instDir, "resourcepacks"),
            "光影包文件夹" to File(instDir, "shaderpacks"),
            "存档文件夹" to File(instDir, "saves"),
            "截图文件夹" to File(instDir, "screenshots"),
            "日志文件夹" to File(instDir, "logs"),
            "崩溃报告文件夹" to File(instDir, "crash-reports"),
        )
        names.forEachIndexed { i, (n, f) ->
            if (i > 0) divider(dirs)
            row(dirs, n, "打开", C_TEAL, true) {
                f.mkdirs()
                openFolder(f)
            }
        }
        addCard(left, dirs, 0, 12)

        rightIntro(right, "概览看什么", listOf(
            "这里是这个实例的全貌：版本、占多少空间、装了多少模组和存档、最近什么时候玩过。",
            "右上角七个图标对应七块功能，点一下右栏会说明它是干什么的。",
            "下面的文件夹入口可以直接打开对应目录，方便手动塞文件。",
        ))
        rightIntro(right, "关于本页数据", listOf(
            "目录大小、模组数、存档数由 Rust 核心递归统计，先把页面画出来再回填数值。",
            "每个实例的设置都存在 fusiongl_instance_prefs.json 里，互不影响。",
            "改完立即生效，下次启动游戏应用。",
        ), 0)
    }

    /** 带值的行，返回值的 TextView 以便异步更新 */
    private fun valueRow(parent: LinearLayout, title: String, init: String): TextView {
        val r = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(13), dp(2), dp(13))
        }
        r.addView(label(title, C_TEXT, 14f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val v = label(init, C_SUB, 13f).apply { maxLines = 1 }
        r.addView(v)
        parent.addView(r)
        return v
    }

    /** 右栏介绍卡：说明这个分类是干什么的、文件放哪、注意什么 */
    private fun rightIntro(right: LinearLayout, title: String, lines: List<String>, top: Int = 10) {
        val c = card()
        c.addView(label(title, bold = true))
        lines.forEach { t ->
            c.addView(label(t, C_SUB, 11.5f).apply { setPadding(dp(2), dp(6), dp(2), 0) })
        }
        addCard(right, c, top, 12)
    }

    // ================= 配置 =================

    private fun pageConfig(left: LinearLayout, right: LinearLayout) {
        val prefs = instPrefs()

        val memCard = card()
        memCard.addView(label("内存", bold = true))
        memCard.addView(label("没设过就跟随全局", C_SUB, 11.5f))
        val cur = prefs.optInt("memoryMb", 0)
        val eff = if (cur > 0) cur else readGlobalMemory()

        val STEP = 128; val MIN = 512; val MAX = 8192
        // U6 修复：系统 SeekBar → 自绘 FglSlider（先建输入框，滑块回调要用它）
        val input = EditText(context).apply {
            setText(eff.toString()); textSize = 14f
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val slider = FglSlider(context).apply {
            max = (MAX - MIN) / STEP
            progress = (eff.coerceIn(MIN, MAX) - MIN) / STEP
            onProgressChanged = { p ->
                val v = MIN + p * STEP
                input.setText(v.toString()); input.setSelection(input.text.length)
            }
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) {
                val v = e?.toString()?.toIntOrNull() ?: return
                slider.progress = (v.coerceIn(MIN, MAX) - MIN) / STEP
            }
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
        })
        memCard.addView(slider)
        val rowIn = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        rowIn.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rowIn.addView(TextView(context).apply { text = "MB"; textSize = 13f; setTextColor(Color.parseColor(C_SUB)) })
        memCard.addView(rowIn)
        actionRow(memCard, small("保存内存") {
            val mb = input.text.toString().toIntOrNull() ?: eff
            setInstPref("memoryMb", mb)
            toast("本实例内存 = ${mb}MB")
        })
        addCard(left, memCard, 10, 12)

        val sw = card()
        sw.addView(label("启动设置", bold = true))
        var i = 0
        fun toggle(title: String, key: String, def: Boolean = false) {
            if (i++ > 0) divider(sw)
            val on = prefs.optBoolean(key, def)
            row(sw, title, if (on) "开" else "关", if (on) C_TEAL else C_DIM, true) {
                setInstPref(key, !on)
                rebuild()
            }
        }
        // 版本隔离默认开启：每个实例独立 gameDir（mods/config/saves 互不干扰）
        toggle("版本隔离", "isolated", def = true)
        toggle("不检查游戏完整性", "skipIntegrity")
        toggle("宽松上下文", "relaxedSemantics")
        addCard(left, sw, 0, 12)

        val rt = card()
        rt.addView(label("运行时", bold = true))
        row(rt, "渲染器", "FusionGL")
        divider(rt)
        val javaSel = prefs.optString("javaRuntime", "auto")
        val javaLabel = when (javaSel) {
            "jre8v16" -> "Java 8"
            "jre17v2" -> "Java 17"
            "jre21v2" -> "Java 21"
            else -> "自动"
        }
        row(rt, "Java", javaLabel, C_TEAL, true) {
            val opts = listOf("自动", "Java 8", "Java 17", "Java 21")
            val d = FglDialog.create(act); d.title("选择 Java 版本")
            d.listItems(opts, onPick = { w ->
                val v = when (w) { 0 -> "auto"; 1 -> "jre8v16"; 2 -> "jre17v2"; 3 -> "jre21v2"; else -> "auto" }
                setInstPref("javaRuntime", v)
                toast("Java = ${opts[w]}（下次启动生效）")
                rebuild()
            })
            d.show()
        }
        divider(rt)
        row(rt, "图形 API", prefs.optString("gfxApi", "跟随全局"), C_TEAL, true) {
            val opts = arrayOf("跟随全局", "OpenGL", "Vulkan")
            val s2 = FglDialog.create(act); s2.title("图形 API")
            s2.listItems(opts.toList(), onPick = { w -> setInstPref("gfxApi", opts[w]); rebuild() })
            s2.show()
        }
        addCard(right, rt, 10, 12)

        val tip = card()
        tip.addView(label("说明", bold = true))
        tip.addView(label("这些设置只影响当前实例；内存不设就是跟随全局默认值。", C_SUB, 11.5f))
        addCard(right, tip, 0, 12)
    }

    // ================= 文件类（模组/资源包/光影） =================

    private fun pageFiles(
        left: LinearLayout, right: LinearLayout,
        sub: String, title: String, ext: String,
        introTitle: String = title, introLines: List<String> = emptyList(),
    ) {
        val dir = File(instDir, sub).apply { mkdirs() }
        val all = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
        val enabled = all.filter { !it.name.endsWith(".disabled") }
        val disabled = all.filter { it.name.endsWith(".disabled") }

        val head = card()
        head.addView(label("$title（${enabled.size} 启用 / ${disabled.size} 禁用）", bold = true))
        actionRow(head, small("导入 $title") {
            importTarget = sub
            callbacks.onPickFile()
        })
        addCard(left, head, 10, 12)
        val sel = selPath?.let { File(it) }?.takeIf { it.isFile }
        if (sel != null) renderFileDetail(right, sel, dir)
        else if (introLines.isNotEmpty()) rightIntro(right, introTitle, introLines)

        if (all.isEmpty()) {
            val empty = card()
            empty.addView(label("当前版本还没有$title", C_SUB, 12.5f))
            addCard(left, empty, 0, 12)
            return
        }

        val list = card()
        all.forEachIndexed { idx, f ->
            if (idx > 0) divider(list)
            val isOn = !f.name.endsWith(".disabled")
            val r = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(12), dp(2), dp(12))
            }
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            col.addView(label(f.name.removeSuffix(".disabled"), C_TEXT, 12.5f))
            col.addView(label(
                (if (isOn) "已启用" else "已禁用") + " · " + (f.length() / 1024) + "KB",
                if (isOn) C_TEAL else C_DIM, 10.5f
            ))
            r.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.isClickable = true
            if (selPath == f.absolutePath) r.background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat(); setColor(Color.argb(40, 79, 195, 247))
            }
            r.setOnClickListener { selPath = f.absolutePath; rebuild() }
            r.addView(small(if (isOn) "禁用" else "启用") {
                val target = if (isOn) File(dir, f.name + ".disabled") else File(dir, f.name.removeSuffix(".disabled"))
                if (f.renameTo(target)) { toast("已${if (isOn) "禁用" else "启用"}"); rebuild() } else toast("重命名失败")
            })
            r.addView(small("删", danger = true) {
                val s2 = FglDialog.create(act); s2.title("删除 ${f.name}?"); s2.body("删除后无法恢复。")
                s2.buttons("删除", { f.delete(); rebuild() }, "取消", null); s2.show()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            list.addView(r)
        }
        addCard(left, list, 0, 12)
    }

    /** 右栏：单个文件的详情（选中时用） */
    private fun renderFileDetail(right: LinearLayout, f: File, dir: File) {
        right.removeAllViews()
        val on = !f.name.endsWith(".disabled")
        val c = card()
        c.addView(label(f.name.removeSuffix(".disabled"), bold = true))
        c.addView(label(if (on) "已启用" else "已禁用", if (on) C_TEAL else C_DIM, 11.5f).apply {
            setPadding(dp(2), dp(4), 0, 0)
        })
        divider(c)
        row(c, "大小", humanSize(f.length()))
        divider(c)
        row(c, "修改时间", fmtTime(f.lastModified()))
        divider(c)
        row(c, "所在目录", dir.name)
        c.addView(label(f.absolutePath, C_SUB, 10.5f).apply {
            setPadding(dp(2), dp(8), dp(2), dp(2))
            setTextIsSelectable(true)
        })
        actionRow(c, small(if (on) "禁用此项" else "启用此项") {
            val target = if (on) File(dir, f.name + ".disabled") else File(dir, f.name.removeSuffix(".disabled"))
            if (f.renameTo(target)) { selPath = target.absolutePath; toast("已${if (on) "禁用" else "启用"}"); rebuild() }
            else toast("重命名失败")
        })
        actionRow(c, small("删除此项", danger = true) {
            val s2 = FglDialog.create(act); s2.title("删除 ${f.name}?"); s2.body("删除后无法恢复。")
            s2.buttons("删除", { f.delete(); selPath = null; rebuild() }, "取消", null); s2.show()
        })
        actionRow(c, small("返回说明") { selPath = null; rebuild() })
        addCard(right, c, 10, 12)
    }

    private fun humanSize(b: Long): String = when {
        b >= 1024L * 1024 * 1024 -> String.format(Locale.US, "%.2f GB", b / 1024.0 / 1024 / 1024)
        b >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", b / 1024.0 / 1024)
        b >= 1024 -> "${b / 1024} KB"
        else -> "$b B"
    }

    // ================= 存档 =================

    private fun pageSaves(left: LinearLayout, right: LinearLayout) {
        val dir = File(instDir, "saves").apply { mkdirs() }
        val saves = dir.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() } ?: emptyList()
        val head = card()
        head.addView(label("存档（${saves.size}）", bold = true))
        actionRow(head, small("打开文件夹") { openFolder(dir) })
        addCard(left, head, 10, 12)
        rightIntro(right, "存档是什么", listOf(
            "每个世界一个文件夹，复制文件夹就是备份。",
            "换设备时把整个 saves/ 拷过去即可继续玩。",
            "删除前建议先备份，游戏内的删除不一定能找回。",
        ))
        if (saves.isEmpty()) {
            val e = card(); e.addView(label("当前版本还没有存档", C_SUB, 12.5f)); addCard(left, e, 0, 12); return
        }
        val list = card()
        saves.forEachIndexed { i, s ->
            if (i > 0) divider(list)
            row(list, s.name, fmtTime(s.lastModified()), C_SUB)
        }
        addCard(left, list, 0, 12)
    }

    // ================= 截图 =================

    private fun pageScreenshots(left: LinearLayout, right: LinearLayout) {
        val dir = File(instDir, "screenshots").apply { mkdirs() }
        val shots = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()
        val head = card()
        head.addView(label("截图（${shots.size}）", bold = true))
        actionRow(head, small("打开文件夹") { openFolder(dir) })
        addCard(left, head, 10, 12)
        rightIntro(right, "截图是什么", listOf(
            "游戏内按 F2 会在 screenshots/ 生成 png。",
            "手机上可用悬浮按键的截图功能。",
            "这里按修改时间倒序排列，最新的在最上面。",
        ))
        if (shots.isEmpty()) {
            val e = card(); e.addView(label("当前版本还没有截图", C_SUB, 12.5f)); addCard(left, e, 0, 12); return
        }
        val list = card()
        shots.take(60).forEachIndexed { i, s ->
            if (i > 0) divider(list)
            row(list, s.name, fmtTime(s.lastModified()), C_SUB)
        }
        addCard(left, list, 0, 12)
    }

    // ================= 实例配置读写 =================

    private fun prefsFile() = File("/sdcard/MC实例/fusiongl_instance_prefs.json")

    private fun allPrefs(): JSONObject = runCatching {
        val f = prefsFile()
        if (f.isFile) JSONObject(f.readText()) else JSONObject()
    }.getOrDefault(JSONObject())

    private fun instPrefs(): JSONObject = runCatching {
        allPrefs().optJSONObject("instances")?.optJSONObject(instName) ?: JSONObject()
    }.getOrDefault(JSONObject())

    private fun setInstPref(key: String, value: Any) {
        runCatching {
            val all = allPrefs()
            val objs = all.optJSONObject("instances") ?: JSONObject().also { all.put("instances", it) }
            val e = objs.optJSONObject(instName) ?: JSONObject().also { objs.put(instName, it) }
            e.put(key, value)
            val f = prefsFile()
            f.parentFile?.mkdirs()
            f.writeText(all.toString())
            // 内存同步给 Rust 侧（保持与原接口一致）
            if (key == "memoryMb") runCatching { FglNative.nativeSetInstanceMemory("/sdcard/MC实例|$instName|${value}") }
        }
    }

    private fun readGlobalMemory(): Int = runCatching {
        val f = File("/sdcard/MC实例/fusiongl_settings.json")
        if (f.isFile) JSONObject(f.readText()).optInt("memoryMb", 2048) else 2048
    }.getOrDefault(2048)

    // ================= 文件操作 =================

    private fun dirSizeText(): String {
        var total = 0L
        runCatching {
            instDir.walkTopDown().maxDepth(4).forEach { if (it.isFile) total += it.length() }
        }
        return if (total > 1024L * 1024 * 1024) String.format(Locale.US, "%.2f GB", total / 1024.0 / 1024 / 1024)
        else "${total / 1024 / 1024} MB"
    }

    private fun countOf(sub: String, ext: String?): Int {
        val f = File(instDir, sub)
        val l = f.listFiles() ?: return 0
        return if (ext == null) l.count { it.isDirectory } else l.count { it.isFile && it.name.endsWith(ext) }
    }

    private fun lastPlayed(): String {
        val l = File(instDir, "logs")
        val newest = l.listFiles()?.maxByOrNull { it.lastModified() }
        return if (newest == null) "无记录" else fmtTime(newest.lastModified())
    }

    private fun fmtTime(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(ms))

    private fun openFolder(f: File) {
        val ok = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.fromFile(f), "resource/folder")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }.isSuccess
        if (!ok) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("path", f.absolutePath))
            toast("路径已复制：${f.absolutePath}")
        }
    }

    private fun renameInstance() {
        val s2 = FglDialog.create(act); s2.title("重命名版本")
        s2.input(instName) { raw ->
            val nn = raw.trim()
            if (nn.isEmpty() || nn == instName) return@input
            val dst = File(instDir.parentFile, nn)
            if (dst.exists()) { toast("已存在同名实例"); return@input }
            if (instDir.renameTo(dst)) {
                File(dst, "$instName.json").takeIf { it.isFile }?.renameTo(File(dst, "$nn.json"))
                File(dst, "$instName.jar").takeIf { it.isFile }?.renameTo(File(dst, "$nn.jar"))
                instName = nn; instDir = dst
                toast("已重命名"); rebuild()
            } else toast("重命名失败")
        }
        s2.show()
    }

    private fun editDescription() {
        val f = File(instDir, "description.txt")
        val s2 = FglDialog.create(act); s2.title("编辑描述")
        s2.input(if (f.isFile) f.readText() else "") { text ->
            runCatching { f.writeText(text) }; toast("已保存")
        }
        s2.show()
    }

    private fun confirmDelete() {
        val s2 = FglDialog.create(act); s2.title("删除 $instName ?")
        s2.body("整个实例目录会被删除，无法恢复。")
        s2.buttons("删除", {
            if (instDir.deleteRecursively()) { callbacks.onToast("已删除"); callbacks.onInstanceDeleted() } else callbacks.onToast("删除失败")
        }, "取消", null)
        s2.show()
    }

    /** 文件选择结果由宿主 Activity 回传到这里处理 */
    fun onImportResult(data: Intent?) {
        val uri = data?.data ?: return
        val name = queryName(uri) ?: "import_${System.currentTimeMillis()}"
        Thread {
            val tmp = File(context.cacheDir, "fm_import_$name")
            val ok = runCatching {
                context.contentResolver.openInputStream(uri)?.use { ins ->
                    tmp.outputStream().use { out -> ins.copyTo(out) }
                }
                val r = FglNative.nativeFmImport("${instDir.absolutePath}|$importTarget|${tmp.absolutePath}")
                tmp.delete()
                !r.startsWith("ERROR")
            }.getOrDefault(false)
            post {
                callbacks.onToast(if (ok) "已导入 $name" else "导入失败")
                if (ok) rebuild()
            }
        }.start()
    }

    /** 从内部只读选择器导入：直接传绝对路径给 Rust，不经 content:// 拷贝 */
    fun onImportPaths(paths: List<String>) {
        if (paths.isEmpty()) return
        Thread {
            var okCount = 0
            for (src in paths) {
                val f = java.io.File(src)
                if (!f.isFile) continue
                val r = runCatching {
                    FglNative.nativeFmImport("${instDir.absolutePath}|$importTarget|${f.absolutePath}")
                }.getOrDefault("ERROR")
                if (!r.startsWith("ERROR")) okCount++
            }
            post {
                callbacks.onToast(if (okCount > 0) "已导入 $okCount 个文件" else "导入失败")
                if (okCount > 0) rebuild()
            }
        }.start()
    }

    private fun queryName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull()

    // ================= 小组件 =================

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    private fun rounded(color: String, radiusDp: Int, alphaPct: Int = 255): GradientDrawable {
        val c = Color.parseColor(color)
        return GradientDrawable().apply {
            setColor(((alphaPct and 0xFF) shl 24) or (c and 0xFFFFFF))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun card(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor(C_PANEL))
        }
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun label(t: String, color: String = C_TEXT, size: Float = 14f, bold: Boolean = false) =
        TextView(context).apply {
            text = t
            textSize = size
            setTextColor(Color.parseColor(color))
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    private fun divider(parent: LinearLayout) {
        parent.addView(View(context).apply { setBackgroundColor(Color.argb(24, 255, 255, 255)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            })
    }

    private fun row(
        parent: LinearLayout,
        title: String,
        value: String? = null,
        valueColor: String = C_SUB,
        chevron: Boolean = false,
        onClick: (() -> Unit)? = null,
    ) {
        val r = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(13), dp(2), dp(13))
        }
        r.addView(label(title, C_TEXT, 14f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!value.isNullOrEmpty()) r.addView(label(value, valueColor, 13f).apply { maxLines = 1 })
        if (chevron) r.addView(label("›", C_DIM, 16f).apply { setPadding(dp(7), 0, 0, 0) })
        if (onClick != null) { r.isClickable = true; r.setOnClickListener { onClick() } }
        parent.addView(r)
    }

    private fun actionRow(parent: LinearLayout, v: View) {
        val r = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(6), 0, dp(2))
        }
        r.addView(v)
        parent.addView(r)
    }

    private fun small(text: String, danger: Boolean = false, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 12.5f
            setTextColor(Color.parseColor(if (danger) "#FF8A80" else C_TEAL))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor(if (danger) "#7A3B3B" else "#3A6A8A"))
                setColor(Color.argb(if (danger) 34 else 20, if (danger) 255 else 79, if (danger) 138 else 195, if (danger) 128 else 247))
            }
            setPadding(dp(14), dp(7), dp(14), dp(7))
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun addCard(col: LinearLayout, c: View, top: Int, bottom: Int) {
        col.addView(c, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(top), 0, dp(bottom)) })
    }

    private fun toast(m: String) = callbacks.onToast(m)
}
