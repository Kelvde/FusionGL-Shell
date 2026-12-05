package com.fusiongl.shell

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Minecraft 风格 3D 小人（方块 Steve）。
 *
 * - 无皮肤：用内置的经典 Steve 配色画一个等轴测方块人
 * - 有皮肤：读取皮肤 PNG 的头部 8×8 区域贴在脸上
 *
 * 长按由外部处理（隐藏 / 换皮肤）。
 */
class PlayerFigureView(context: Context) : View(context) {

    var skinPath: String? = null
        set(value) { field = value; loadSkin(); invalidate() }
    var visibleFigure: Boolean = true
        set(value) { field = value; invalidate() }

    private var skinBitmap: Bitmap? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun loadSkin() {
        skinBitmap = null
        val p = skinPath ?: return
        runCatching {
            val b = BitmapFactory.decodeFile(p) ?: return
            // 经典皮肤 64×64，头在 (8,8)-(16,16)
            if (b.width >= 16 && b.height >= 16) skinBitmap = b
        }
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (!visibleFigure) {
            // 隐藏状态：画一个淡的虚线框，表示"这里被隐藏了"
            paint.style = Paint.Style.STROKE
            paint.color = Color.argb(90, 159, 184, 204)
            paint.strokeWidth = 2f
            paint.setPathEffect(null)
            c.drawRoundRect(RectF(4f, 4f, width - 4f, height - 4f), 8f, 8f, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(140, 159, 184, 204)
            paint.textSize = 11f
            paint.textAlign = Paint.Align.CENTER
            c.drawText("已隐藏", width / 2f, height / 2f + 4f, paint)
            return
        }
        val s = minOf(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val u = s / 16f // 单位像素

        // --- 身体（正面 + 侧面阴影，做出立体感） ---
        val bodyW = 3.4f * u
        val bodyH = 4.0f * u
        val bodyTop = cy + 0.2f * u
        // 侧面（暗）
        paint.color = Color.parseColor("#2E4A63")
        c.drawRect(RectF(cx - bodyW / 2, bodyTop, cx + bodyW / 2 - 0.6f * u, bodyTop + bodyH), paint)
        // 正面（亮）
        paint.color = Color.parseColor("#3C7FB1")
        c.drawRect(RectF(cx - bodyW / 2 + 0.3f * u, bodyTop, cx + bodyW / 2, bodyTop + bodyH), paint)

        // --- 头 ---
        val headS = 3.8f * u
        val headTop = bodyTop - headS - 0.2f * u
        paint.color = Color.parseColor("#C68C53")
        c.drawRect(RectF(cx - headS / 2, headTop, cx + headS / 2, headTop + headS), paint)
        // 侧面暗部
        paint.color = Color.argb(60, 0, 0, 0)
        c.drawRect(RectF(cx + headS / 2 - 0.7f * u, headTop, cx + headS / 2, headTop + headS), paint)

        // 自定义皮肤：取头部正面 8×8 像素贴上去
        val sb = skinBitmap
        if (sb != null) {
            val face = Bitmap.createBitmap(sb, 8, 8, 8, 8)
            paint.isFilterBitmap = false
            c.drawBitmap(face, null, RectF(cx - headS / 2, headTop, cx + headS / 2, headTop + headS), paint)
        } else {
            // 默认 Steve 脸：眼睛 + 嘴
            paint.color = Color.parseColor("#3F2A1B")
            val eyeY = headTop + headS * 0.38f
            val eyeS = 0.55f * u
            c.drawRect(RectF(cx - headS * 0.28f, eyeY, cx - headS * 0.28f + eyeS, eyeY + eyeS), paint)
            c.drawRect(RectF(cx + headS * 0.10f, eyeY, cx + headS * 0.10f + eyeS, eyeY + eyeS), paint)
            paint.color = Color.parseColor("#8A5A32")
            c.drawRect(RectF(cx - headS * 0.16f, headTop + headS * 0.62f,
                cx + headS * 0.16f, headTop + headS * 0.70f), paint)
        }

        // --- 手臂 ---
        paint.color = Color.parseColor("#C68C53")
        val armW = 0.9f * u
        c.drawRect(RectF(cx - bodyW / 2 - armW, bodyTop, cx - bodyW / 2, bodyTop + bodyH), paint)
        c.drawRect(RectF(cx + bodyW / 2, bodyTop, cx + bodyW / 2 + armW, bodyTop + bodyH), paint)

        // --- 腿 ---
        paint.color = Color.parseColor("#3B3B6D")
        val legH = 2.6f * u
        val legW = bodyW * 0.42f
        c.drawRect(RectF(cx - bodyW / 2, bodyTop + bodyH, cx - bodyW / 2 + legW, bodyTop + bodyH + legH), paint)
        c.drawRect(RectF(cx + bodyW / 2 - legW, bodyTop + bodyH, cx + bodyW / 2, bodyTop + bodyH + legH), paint)
    }
}
