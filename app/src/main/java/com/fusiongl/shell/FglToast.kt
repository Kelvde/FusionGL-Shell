package com.fusiongl.shell

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * U5 修复：全项目统一的深色圆角 Toast。
 *
 * 原来各页面直接用 android.widget.Toast.makeText —— 系统 Toast 是浅色/白底，
 * 和深色 UI 完全不搭；而且散落在 6 个文件里，样式无法统一。
 *
 * 现在所有 toast() 包装函数内部调用这里，改样式只改这一个文件。
 */
object FglToast {
    private const val BG = 0xE61A2338.toInt()      // 深蓝黑，88% 不透明
    private const val TEXT = 0xFFE7E1E5.toInt()    // 浅灰白
    private const val STROKE = 0x33FFFFFF         // 细描边

    @SuppressLint("ShowToast")
    fun show(ctx: Context, msg: String, long: Boolean = false) {
        if (msg.isBlank()) return
        runCatching {
            val dens = ctx.resources.displayMetrics.density
            fun dp(v: Int) = (v * dens).toInt()

            val tv = TextView(ctx).apply {
                text = msg
                textSize = 13.5f
                setTextColor(TEXT)
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(11), dp(18), dp(11))
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(BG)
                    setStroke(dp(1), STROKE)
                }
            }
            val box = LinearLayout(ctx).apply {
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(40), dp(24), dp(40))
                addView(tv)
            }
            val t = Toast(ctx.applicationContext).apply {
                duration = if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                setGravity(Gravity.BOTTOM, 0, dp(90))
            }
            @Suppress("DEPRECATION")
            t.view = box
            t.show()
        }.onFailure {
            // 兜底：自定义 View 失败时退回系统 Toast，保证消息不丢
            runCatching {
                Toast.makeText(ctx, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
            }
        }
    }
}
