package com.fusiongl.shell

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/**
 * 下载任务管理中心（夸克直链 32 线程下载）。
 * - 任务分类：整合包 / 模组 / 材质包 / 光影
 * - 暂停：单任务 / 整分类 / 全部
 * - 进度弹窗（深色半透明、无突兀边框）+ 通知栏
 */
object DownloadManager {

    enum class Category(val label: String) {
        PACK("整合包"), MOD("模组"), TEXTURE("材质包"), SHADER("光影"), OTHER("其它")
    }

    data class Task(
        val url: String,
        val dest: File,
        val name: String,
        val category: Category,
        var done: Long = 0,
        var total: Long = 0,
        var speedBps: Long = 0,
        var lastDone: Long = 0,
        var lastTime: Long = 0,
        var finished: Boolean = false,
        var failed: String? = null,
        var paused: Boolean = false,
        var onComplete: (() -> Unit)? = null,
    )

    private val handler = Handler(Looper.getMainLooper())
    val tasks = mutableListOf<Task>()
    // U3 修复：FglDialog 的 dialog 是 android.app.Dialog（不是 AlertDialog），改宽类型
    private var currentDialog: android.app.Dialog? = null
    private var lastDialogTask: Task? = null
    // U3 修复：系统 ProgressBar → 自绘 PillProgressBar
    private var bar: PillProgressBar? = null
    private var infoText: TextView? = null
    private var speedText: TextView? = null

    private val C_BG = Color.parseColor("#CC0E2130")
    private val C_CARD = Color.parseColor("#B31A3352")
    private val C_TEAL = Color.parseColor("#35D0C0")
    private val C_TEXT = Color.parseColor("#E8F1F8")
    private val C_SUB = Color.parseColor("#9FC4D8")

    private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    /** 启动下载 */
    fun start(
        activity: Activity, url: String, dest: File, name: String,
        category: Category, onComplete: (() -> Unit)? = null,
    ) {
        val task = Task(url, dest, name, category, onComplete = onComplete)
        tasks.add(task)
        task.lastTime = System.currentTimeMillis()
        Thread {
            val r = runCatching {
                FglNative.nativeDownloadParallel("$url|${dest.absolutePath}|32")
            }.getOrDefault("ERROR|JNI失败")
            task.finished = true
            if (r.startsWith("ERROR")) task.failed = r.removePrefix("ERROR|")
            handler.post {
                if (task.failed == null) task.onComplete?.invoke()
                onFinished(activity, task)
            }
        }.start()
        showProgressDialog(activity, task)
        poll(activity)
    }

    /** 兼容旧调用（bool isPack → Category） */
    fun start(activity: Activity, url: String, dest: File, name: String, isPack: Boolean) {
        start(activity, url, dest, name, if (isPack) Category.PACK else Category.OTHER, null)
    }

    private fun poll(activity: Activity) {
        handler.postDelayed(object : Runnable {
            override fun run() {
                var anyRunning = false
                var totalDone = 0L
                var totalAll = 0L
                var totalSpeed = 0L
                for (t in tasks) {
                    if (t.finished) continue
                    anyRunning = true
                    runCatching {
                        val p = FglNative.nativeDownloadProgress2(t.dest.absolutePath).split("|")
                        if (p.size >= 3) {
                            t.done = p[0].toLongOrNull() ?: 0
                            t.total = p[1].toLongOrNull() ?: 0
                            val now = System.currentTimeMillis()
                            if (now - t.lastTime >= 500) {
                                if (t.lastDone > 0 && !t.paused) {
                                    t.speedBps = (t.done - t.lastDone) * 1000 / (now - t.lastTime)
                                }
                                t.lastDone = t.done
                                t.lastTime = now
                            }
                            totalDone += t.done
                            totalAll += t.total
                            totalSpeed += t.speedBps
                        }
                    }
                }
                // 更新当前弹窗
                lastDialogTask?.let { updateDialogUI(it) }
                // 更新通知栏（汇总）
                if (anyRunning) {
                    val pct = if (totalAll > 0) (totalDone * 100 / totalAll).toInt().coerceIn(0, 100) else 0
                    DownloadService.update(activity, "下载任务", totalDone, totalAll, totalSpeed, pct)
                    handler.postDelayed(this, 300)
                }
            }
        }, 300)
    }

    private fun fmtSpeed(bps: Long): String = when {
        bps >= 1024 * 1024 -> String.format("%.1f MB/s", bps / 1048576.0)
        bps >= 1024 -> String.format("%.0f KB/s", bps / 1024.0)
        else -> "$bps B/s"
    }

    private fun onFinished(activity: Activity, task: Task) {
        lastDialogTask?.let {
            if (it === task && currentDialog?.isShowing == true) {
                currentDialog?.dismiss()
                currentDialog = null
            }
        }
        val msg = if (task.failed != null) "失败: ${task.failed}" else "已完成\n${task.dest.name}"
        // U3 修复：系统白底 → FglDialog 深色
        val doneDlg = FglDialog.create(activity)
        doneDlg.title(if (task.failed == null) "下载完成" else "下载失败")
        doneDlg.body(msg)
        doneDlg.buttons("确定", {}, null, null)
        doneDlg.show()
        if (tasks.none { !it.finished }) DownloadService.stop(activity)
    }

    /** 单任务进度弹窗（深色半透明风格，无突兀边框） */
    fun showProgressDialog(activity: Activity, task: Task) {
        lastDialogTask = task
        val d = dp(activity, 16)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_BG)
            setPadding(d * 2, d * 2, d * 2, d * 2)
        }
        val title = TextView(activity).apply {
            text = "下载中 · ${task.name}"
            textSize = 15f; setTextColor(C_TEXT); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        infoText = TextView(activity).apply {
            textSize = 12f; setTextColor(C_SUB); gravity = Gravity.CENTER
            setPadding(0, dp(activity, 12), 0, 0)
        }
        bar = PillProgressBar(activity).apply {
            setPadding(0, dp(activity, 10), 0, 0)
        }
        speedText = TextView(activity).apply {
            textSize = 22f; setTextColor(C_TEAL); gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(activity, 12), 0, 0)
        }
        box.addView(title)
        box.addView(infoText)
        box.addView(bar, LinearLayout.LayoutParams(-1, dp(activity, 8)))
        box.addView(speedText)

        // U3 修复：用 FglDialog 容器（原来借 AlertDialog 当容器，边框和背景是系统样式）
        val shell = FglDialog.create(activity)
        shell.custom(box)
        shell.buttons("后台下载", { currentDialog?.dismiss() }, "下载中心", {
            try {
                activity.startActivity(android.content.Intent(activity, DownloadCenterActivity::class.java))
            } catch (_: Throwable) {}
        })
        shell.dialog.setCancelable(false)
        val dialog = shell.dialog
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        currentDialog = dialog
        dialog.show()
        updateDialogUI(task)
    }

    private fun updateDialogUI(task: Task) {
        val b = bar ?: return
        val i = infoText ?: return
        val s = speedText ?: return
        val pct = if (task.total > 0) (task.done * 100 / task.total).toInt().coerceIn(0, 100) else 0
        b.progress = pct
        i.text = String.format("%.1f / %.1f MB  ·  %d%%", task.done / 1048576.0, task.total / 1048576.0, pct)
        s.text = if (task.paused) "已暂停" else fmtSpeed(task.speedBps)
    }

    /** 下载管理中心：分类 + 任务列表 + 单任务/分类暂停 */
    fun showCenter(activity: Activity) {
        val dens = activity.resources.displayMetrics.density
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_BG)
            setPadding((16 * dens).toInt(), (16 * dens).toInt(), (16 * dens).toInt(), (16 * dens).toInt())
        }
        // 顶部组进度
        val totalDone = tasks.filter { !it.finished }.sumOf { it.done }
        val totalAll = tasks.filter { !it.finished }.sumOf { it.total }
        val pct = if (totalAll > 0) (totalDone * 100 / totalAll).toInt() else 0
        root.addView(TextView(activity).apply {
            text = "下载中心  ·  总进度 $pct%  ·  ${fmtSpeed(tasks.filter { !it.finished }.sumOf { it.speedBps })}"
            textSize = 15f; setTextColor(C_TEAL); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        // U3 修复：系统 ProgressBar → 自绘 PillProgressBar
        root.addView(PillProgressBar(activity).apply {
            progress = pct; setPadding(0, (8 * dens).toInt(), 0, 0)
        }, LinearLayout.LayoutParams(-1, (8 * dens).toInt()))
        root.addView(TextView(activity).apply {
            text = "↓ 分类暂停        → 单任务暂停/继续"
            textSize = 10.5f; setTextColor(C_SUB); gravity = Gravity.CENTER
            setPadding(0, (10 * dens).toInt(), 0, (6 * dens).toInt())
        })

        val scroll = ScrollView(activity)
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // 按分类分组
        for (cat in Category.values()) {
            val group = tasks.filter { it.category == cat && !it.finished }
            if (group.isEmpty()) continue
            val catDone = group.sumOf { it.done }
            val catAll = group.sumOf { it.total }
            val catPct = if (catAll > 0) (catDone * 100 / catAll).toInt() else 0
            val catAllPaused = group.all { it.paused }
            val head = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(C_CARD)
                setPadding((10 * dens).toInt(), (8 * dens).toInt(), (10 * dens).toInt(), (8 * dens).toInt())
            }
            head.addView(TextView(activity).apply {
                text = "${cat.label}  $catPct%  (${group.size})"
                textSize = 13f; setTextColor(C_TEXT)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            head.addView(TextView(activity).apply {
                text = if (catAllPaused) "▶ 全部继续" else "⏸ 全部暂停"
                textSize = 11f; setTextColor(C_TEAL)
                setOnClickListener {
                    val target = !catAllPaused
                    group.forEach { setPaused(it, target) }
                    showCenter(activity)
                    currentDialog?.dismiss()
                }
            })
            list.addView(head)
            for (t in group) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((12 * dens).toInt(), (10 * dens).toInt(), (12 * dens).toInt(), (10 * dens).toInt())
                }
                val tp = if (t.total > 0) (t.done * 100 / t.total).toInt() else 0
                row.addView(TextView(activity).apply {
                    text = "${t.name}\n${tp}%  ${if (t.paused) "⏸已暂停" else fmtSpeed(t.speedBps)}"
                    textSize = 11.5f; setTextColor(C_SUB)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                row.addView(TextView(activity).apply {
                    text = if (t.paused) "▶" else "⏸"
                    textSize = 14f; setTextColor(C_TEAL); gravity = Gravity.CENTER
                    setPadding((12 * dens).toInt(), (8 * dens).toInt(), (12 * dens).toInt(), (8 * dens).toInt())
                    setOnClickListener { setPaused(t, !t.paused); showCenter(activity); currentDialog?.dismiss() }
                })
                list.addView(row)
            }
        }
        if (tasks.none { !it.finished }) {
            list.addView(TextView(activity).apply {
                text = "暂无下载任务"; textSize = 12f; setTextColor(C_SUB); gravity = Gravity.CENTER
                setPadding(0, (40 * dens).toInt(), 0, 0)
            })
        }

        // U3 修复：下载中心弹窗同样换成 FglDialog 容器
        val shell = FglDialog.create(activity)
        shell.custom(root)
        val d = shell.dialog
        currentDialog = d
        d.show()
    }

    fun setPausedPublic(task: Task, paused: Boolean) = setPaused(task, paused)

    private fun setPaused(task: Task, paused: Boolean) {
        task.paused = paused
        runCatching { FglNative.nativeDownloadPause("${task.dest.absolutePath}|${if (paused) 1 else 0}") }
        DownloadService.updatePause(paused)
    }

    fun stop(activity: Activity) {
        DownloadService.stop(activity)
        tasks.filter { !it.finished }.forEach { setPaused(it, true) }
    }
}
