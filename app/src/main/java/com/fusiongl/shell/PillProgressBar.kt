package com.fusiongl.shell

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * 胶囊进度条：两端半圆 + 中间矩形，填充部分同样两端半圆。
 * 支持在进度条内部左侧绘制文字（百分比 + 当前/总量）。
 */
class PillProgressBar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#26C6A6") }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#33FFFFFF") }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 26f
    }

    var progress: Int = 0
        set(value) { field = value.coerceIn(0, 100); invalidate() }
    var label: String = ""
        set(value) { field = value; invalidate() }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val h = height.toFloat()
        val w = width.toFloat()
        val r = h / 2f
        // 背景胶囊
        c.drawRoundRect(0f, 0f, w, h, r, r, bgPaint)
        // 填充胶囊
        val fw = (w * progress / 100f).coerceAtLeast(if (progress > 0) h else 0f)
        if (fw > 0f) c.drawRoundRect(0f, 0f, fw, h, r, r, fillPaint)
        // 条内左侧文字
        if (label.isNotEmpty()) {
            val fm = textPaint.fontMetrics
            val baseline = h / 2f - (fm.ascent + fm.descent) / 2f
            c.drawText(label, 18f, baseline, textPaint)
        }
    }
}
