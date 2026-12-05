package com.fusiongl.shell

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * 设置分类小图标（纯 Canvas 绘制，不依赖矢量资源）。
 *
 * 图标语言跟示意图一致：
 *   slider 三行滑块 / tri 三角(渲染) / bolt 闪电(性能)
 *   pic 图片(外观) / term 终端(诊断) / info 信息(关于)
 */
class CatIconView(context: Context, private val kind: String) : View(context) {

    var active: Boolean = false
        set(v) { field = v; invalidate() }

    private val accent = Color.parseColor("#4FC3F7")
    private val idleBg = Color.parseColor("#1C3454")
    private val idleFg = Color.parseColor("#DBE8F3")
    private val onAccent = Color.parseColor("#061E2E")
    private val dp = resources.displayMetrics.density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = (30 * dp).toInt()
        setMeasuredDimension(size, size)
    }

    // 极简线条风格：无底板，只有线条本身；30dp 盘面
    private val ringDp = 30f
    private val glyphRatio = 0.618f

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2f; val cy = h / 2f
        val R = ringDp * dp / 2f

        val fg = if (active) accent else Color.parseColor("#8FA6B8")
        fgPaint.color = fg
        fgPaint.strokeWidth = 1.5f * dp
        fgPaint.strokeCap = Paint.Cap.ROUND
        fgPaint.strokeJoin = Paint.Join.ROUND
        fgPaint.style = Paint.Style.STROKE
        fillPaint.color = fg
        fillPaint.style = Paint.Style.FILL

        val g = R * glyphRatio * 1.15f

        when (kind) {
            "slider" -> {
                val gap = g * 0.618f
                for (i in -1..1) {
                    val y = cy + i * gap
                    canvas.drawLine(cx - g, y, cx + g, y, fgPaint)
                    val kx = cx + when (i) { -1 -> -g * 0.382f; 0 -> g * 0.382f; else -> -g * 0.1f }
                    canvas.drawCircle(kx, y, 1.5f * dp, fillPaint)
                }
            }
            "download" -> {
                canvas.drawPath(Path().apply {
                    moveTo(cx - g * 0.8f, cy + g * 0.15f)
                    lineTo(cx - g * 0.8f, cy + g * 0.62f)
                    lineTo(cx + g * 0.8f, cy + g * 0.62f)
                    lineTo(cx + g * 0.8f, cy + g * 0.15f)
                }, fgPaint)
                canvas.drawLine(cx, cy - g * 0.8f, cx, cy + g * 0.08f, fgPaint)
                canvas.drawPath(Path().apply {
                    moveTo(cx - g * 0.36f, cy - g * 0.26f)
                    lineTo(cx, cy + g * 0.1f)
                    lineTo(cx + g * 0.36f, cy - g * 0.26f)
                }, fgPaint)
            }
            "tri" -> {
                val t = g * 0.95f
                val top = cy - t * 0.62f
                val bot = cy + t * 0.62f
                val lx = cx - t * 0.87f
                val rx = cx + t * 0.87f
                val my = (top + bot) / 2f
                canvas.drawPath(Path().apply {
                    moveTo(cx, top)
                    lineTo(rx, top + (my - top) * 0.5f)
                    lineTo(rx, bot - (bot - my) * 0.5f)
                    lineTo(cx, bot)
                    lineTo(lx, bot - (bot - my) * 0.5f)
                    lineTo(lx, top + (my - top) * 0.5f)
                    close()
                }, fgPaint)
                canvas.drawLine(cx, top, cx, bot, fgPaint)
                canvas.drawLine(cx, bot, lx, bot - (bot - my) * 0.5f, fgPaint)
                canvas.drawLine(cx, bot, rx, bot - (bot - my) * 0.5f, fgPaint)
            }
            "spark" -> {
                val R1 = g * 1.05f
                val R2 = R1 * 0.382f
                val p = Path()
                for (i in 0 until 8) {
                    val a = Math.toRadians(-90.0 + i * 45.0)
                    val rr = if (i % 2 == 0) R1 else R2
                    val x = cx + (rr * Math.cos(a)).toFloat()
                    val y = cy + (rr * Math.sin(a)).toFloat()
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                p.close()
                canvas.drawPath(p, fgPaint)
            }
            "chip" -> {
                val b = g * 0.62f
                canvas.drawRoundRect(RectF(cx - b, cy - b, cx + b, cy + b), 2f * dp, 2f * dp, fgPaint)
                val pin = g * 0.2f
                for (i in -1..1) {
                    val off = i * g * 0.34f
                    canvas.drawLine(cx + off, cy - b, cx + off, cy - b - pin, fgPaint)
                    canvas.drawLine(cx + off, cy + b, cx + off, cy + b + pin, fgPaint)
                    canvas.drawLine(cx - b, cy + off, cx - b - pin, cy + off, fgPaint)
                    canvas.drawLine(cx + b, cy + off, cx + b + pin, cy + off, fgPaint)
                }
            }
            "code" -> {
                canvas.drawPath(Path().apply {
                    moveTo(cx - g * 0.3f, cy - g * 0.45f)
                    lineTo(cx - g * 0.68f, cy)
                    lineTo(cx - g * 0.3f, cy + g * 0.45f)
                }, fgPaint)
                canvas.drawPath(Path().apply {
                    moveTo(cx + g * 0.3f, cy - g * 0.45f)
                    lineTo(cx + g * 0.68f, cy)
                    lineTo(cx + g * 0.3f, cy + g * 0.45f)
                }, fgPaint)
                canvas.drawLine(cx + g * 0.12f, cy - g * 0.52f, cx - g * 0.12f, cy + g * 0.52f, fgPaint)
            }
            "pic" -> {
                canvas.drawRoundRect(RectF(cx - g, cy - g * 0.74f, cx + g, cy + g * 0.74f), 2f * dp, 2f * dp, fgPaint)
                canvas.drawCircle(cx - g * 0.4f, cy - g * 0.28f, 1.4f * dp, fillPaint)
                canvas.drawPath(Path().apply {
                    moveTo(cx - g * 0.72f, cy + g * 0.5f)
                    lineTo(cx - g * 0.05f, cy - g * 0.12f)
                    lineTo(cx + g * 0.75f, cy + g * 0.5f)
                }, fgPaint)
            }
            "term" -> {
                canvas.drawRoundRect(RectF(cx - g, cy - g * 0.74f, cx + g, cy + g * 0.74f), 2f * dp, 2f * dp, fgPaint)
                canvas.drawPath(Path().apply {
                    moveTo(cx - g * 0.46f, cy - g * 0.28f)
                    lineTo(cx - g * 0.1f, cy + g * 0.04f)
                    lineTo(cx - g * 0.46f, cy + g * 0.36f)
                }, fgPaint)
                canvas.drawLine(cx + g * 0.12f, cy + g * 0.36f, cx + g * 0.5f, cy + g * 0.36f, fgPaint)
            }
            "mod" -> {      // 模组：拼图块
                canvas.drawRoundRect(RectF(cx - g * 0.95f, cy - g * 0.75f, cx + g * 0.1f, cy + g * 0.75f), 2f * dp, 2f * dp, fgPaint)
                canvas.drawCircle(cx + g * 0.1f, cy - g * 0.18f, g * 0.28f, fgPaint)
                canvas.drawCircle(cx - g * 0.42f, cy + g * 0.75f, g * 0.28f, fgPaint)
                canvas.drawRoundRect(RectF(cx - g * 0.15f, cy - g * 0.15f, cx + g * 0.95f, cy + g * 0.45f), 2f * dp, 2f * dp, fgPaint)
            }
            "pack" -> {     // 资源包：箱子
                canvas.drawRoundRect(RectF(cx - g, cy - g * 0.7f, cx + g, cy + g * 0.7f), 2f * dp, 2f * dp, fgPaint)
                canvas.drawLine(cx - g, cy - g * 0.2f, cx + g, cy - g * 0.2f, fgPaint)
                canvas.drawLine(cx, cy - g * 0.7f, cx, cy - g * 0.2f, fgPaint)
                fillPaint.color = fg
                canvas.drawRect(cx - g * 0.16f, cy - g * 0.14f, cx + g * 0.16f, cy + g * 0.2f, fillPaint)
            }
            "save" -> {     // 存档：软盘/书
                canvas.drawRoundRect(RectF(cx - g * 0.85f, cy - g * 0.85f, cx + g * 0.85f, cy + g * 0.85f), 2f * dp, 2f * dp, fgPaint)
                canvas.drawRect(cx - g * 0.5f, cy - g * 0.85f, cx + g * 0.5f, cy - g * 0.42f, fgPaint)
                canvas.drawLine(cx - g * 0.42f, cy + g * 0.1f, cx + g * 0.42f, cy + g * 0.1f, fgPaint)
                canvas.drawLine(cx - g * 0.42f, cy + g * 0.45f, cx + g * 0.42f, cy + g * 0.45f, fgPaint)
            }
            "grid" -> {     // 布局：九宫格
                val cell = g * 0.42f
                val gap = g * 0.12f
                for (row in 0..1) for (col in 0..1) {
                    val l = cx - cell - gap / 2 + col * (cell + gap)
                    val t = cy - cell - gap / 2 + row * (cell + gap)
                    canvas.drawRoundRect(RectF(l, t, l + cell, t + cell), 1.6f * dp, 1.6f * dp, fgPaint)
                }
            }
            "shot" -> {     // 截图：相机
                canvas.drawRoundRect(RectF(cx - g, cy - g * 0.6f, cx + g, cy + g * 0.75f), 2.2f * dp, 2.2f * dp, fgPaint)
                canvas.drawPath(Path().apply {
                    moveTo(cx - g * 0.42f, cy - g * 0.6f)
                    lineTo(cx - g * 0.2f, cy - g * 0.95f)
                    lineTo(cx + g * 0.2f, cy - g * 0.95f)
                    lineTo(cx + g * 0.42f, cy - g * 0.6f)
                }, fgPaint)
                canvas.drawCircle(cx, cy + g * 0.06f, g * 0.36f, fgPaint)
            }
            else -> {
                canvas.drawCircle(cx, cy, g * 0.95f, fgPaint)
                fillPaint.color = fg
                canvas.drawCircle(cx, cy - g * 0.42f, 1.4f * dp, fillPaint)
                canvas.drawLine(cx, cy - g * 0.02f, cx, cy + g * 0.5f, fgPaint)
            }
        }
    }

    companion object {
        /** 分类定义：key 用于画图标，title 是分类名 */
        val CATS = listOf(
            "slider" to "界面",
            "download" to "下载",
            "tri" to "渲染",
            "spark" to "画质",
            "chip" to "性能",
            "code" to "Java",
            "pic" to "外观",
            "term" to "诊断",
            "info" to "关于",
            "grid" to "布局",
        )
    }
}
