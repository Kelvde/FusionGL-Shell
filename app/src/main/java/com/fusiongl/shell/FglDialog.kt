package com.fusiongl.shell

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.EditText
import android.widget.CheckBox
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import com.google.android.material.button.MaterialButton
import org.json.JSONObject
import java.io.File

/**
 * 统一弹窗外观（纯色 / 毛玻璃 / 自定义图片）。
 *
 * 为什么不用 MaterialAlertDialogBuilder：它的标题/按钮区是固定的，
 * 想做到「卡片自带背景图 + 圆角裁切 + 毛玻璃」必须自己控制 window，
 * 所以这里用 Dialog + 透明外窗 + Material 卡片。
 *
 * 背景模式存在 fusiongl_settings.json：
 *   dialogBg      = solid | blur | custom
 *   dialogBgImage = 图片路径（custom 用）
 */
object FglDialog {

    private const val SETTINGS = "/sdcard/MC实例/fusiongl_settings.json"

    const val MODE_SOLID = "solid"
    const val MODE_BLUR = "blur"
    const val MODE_CUSTOM = "custom"

    val MODES = listOf(MODE_SOLID, MODE_BLUR, MODE_CUSTOM)
    val MODE_NAMES = mapOf(
        MODE_SOLID to "纯色",
        MODE_BLUR to "毛玻璃",
        MODE_CUSTOM to "自定义图片",
    )

    fun mode(): String = runCatching {
        val f = File(SETTINGS)
        if (!f.isFile) MODE_SOLID
        else JSONObject(f.readText()).optString("dialogBg", MODE_SOLID)
            .takeIf { it in MODES } ?: MODE_SOLID
    }.getOrDefault(MODE_SOLID)

    fun imagePath(): String = runCatching {
        val f = File(SETTINGS)
        if (!f.isFile) "" else JSONObject(f.readText()).optString("dialogBgImage", "")
    }.getOrDefault("")

    fun save(mode: String, imagePath: String? = null) {
        runCatching {
            val f = File(SETTINGS)
            val o = if (f.isFile) JSONObject(f.readText()) else JSONObject()
            o.put("dialogBg", mode)
            if (imagePath != null) o.put("dialogBgImage", imagePath)
            f.parentFile?.mkdirs()
            f.writeText(o.toString())
        }
    }

    /** 把用户选的图片复制进私有目录，避免 URI 权限过期 */
    fun importBackground(ctx: Context, uri: android.net.Uri): String? = runCatching {
        val dst = File(ctx.filesDir, "dialog_bg.img")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            dst.outputStream().use { out -> input.copyTo(out) }
        }
        dst.absolutePath
    }.getOrNull()

    /** 从内部选择器导入背景图（直接路径） */
    fun importBackgroundPath(ctx: Context, src: String): String? = runCatching {
        val f = java.io.File(src)
        if (!f.isFile) return null
        val dst = java.io.File(ctx.filesDir, "dialog_bg.img")
        f.copyTo(dst, overwrite = true)
        dst.absolutePath
    }.getOrNull()

    // ===== 对话框构建 =====

    class Shell(val dialog: Dialog, val content: LinearLayout, val card: View) {
        private val ctx get() = content.context
        private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
        private var bodyView: TextView? = null

        /** 更新已显示的正文（进度消息用） */
        fun updateBody(text: String) {
            val v = bodyView ?: run {
                val nv = TextView(ctx).apply {
                    textSize = 14.5f; setTextColor(0xFFCAC4D0.toInt())
                    setLineSpacing(dp(4).toFloat(), 1f); setPadding(0, 0, 0, dp(12))
                }
                content.addView(nv, 0); bodyView = nv; nv
            }
            v.text = text
        }

        fun title(text: String) {
            content.addView(TextView(content.context).apply {
                this.text = text
                textSize = 18f
                setTextColor(0xFFE7E1E5.toInt())
                setPadding(0, 0, 0, dp(10))
            })
        }

        fun body(text: String) {
            updateBody(text)
        }

        /** 突出显示的内容块（比如设备码） */
        fun chip(text: String) {
            content.addView(TextView(content.context).apply {
                this.text = text
                textSize = 26f
                letterSpacing = 0.12f
                gravity = android.view.Gravity.CENTER
                setTextColor(0xFFE8DEF8.toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(0xFF4A4458.toInt())
                }
                val p = dp(18)
                setPadding(p, p, p, p)
            }.also {
                (it.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin = dp(12)
            })
        }

        /** 按钮行：主按钮实心药丸，次按钮文字 */
        fun buttons(
            primary: String,
            onPrimary: () -> Unit,
            secondary: String? = "取消",
            onSecondary: (() -> Unit)? = null,
            dismissOnPrimary: Boolean = true,
        ) {
            val row = LinearLayout(content.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.END
                setPadding(0, dp(14), 0, 0)
            }
            val ctx = content.context
            if (secondary != null) {
                row.addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = secondary
                    textSize = 14f
                    isAllCaps = false
                    setOnClickListener {
                        onSecondary?.invoke()
                        dialog.dismiss()
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(10)
                })
            }
            row.addView(MaterialButton(ctx).apply {
                text = primary
                textSize = 14f
                isAllCaps = false
                setOnClickListener {
                    onPrimary()
                    // 主按钮默认关闭弹窗。之前只调 onPrimary 不关闭，
                    // 导致 alert() 这类「只有一个确认按钮」的弹窗点不动、关不掉。
                    if (dismissOnPrimary) dialog.dismiss()
                }
            })
            content.addView(row)
        }

        /** 塞入自定义 View（列表、进度、日志等） */
        fun custom(v: View) {
            content.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        /** 设置指定高度的自定义 View（日志区需要固定高度） */
        fun customHeight(v: View, heightPx: Int) {
            content.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx))
        }

        /** 仅提示（一个"好"按钮） */
        fun alert(text: String, onOk: (() -> Unit)? = null, okLabel: String = "好") {
            body(text)
            buttons(okLabel, { onOk?.invoke() }, null, null)
        }

        /** 勾选框：返回当前是否勾选（点击完成按钮时读取） */
        fun checkbox(text: String, checked: Boolean): java.util.concurrent.atomic.AtomicBoolean {
            val state = java.util.concurrent.atomic.AtomicBoolean(checked)
            content.addView(CheckBox(ctx).apply {
                this.text = text
                isChecked = checked
                textSize = 14f
                setTextColor(0xFFE7E1E5.toInt())
                buttonTintList = android.content.res.ColorStateList.valueOf(0xFF4FC3F7.toInt())
                setOnCheckedChangeListener { _, v -> state.set(v) }
                setPadding(dp(2), dp(10), dp(2), dp(4))
            })
            return state
        }

        /** 列表选择：条目为自有深色行，点击回调 index */
        fun listItems(items: List<String>, onPick: (Int) -> Unit, footer: String? = null) {
            items.forEachIndexed { idx, text ->
                content.addView(TextView(ctx).apply {
                    this.text = text
                    textSize = 15f
                    setTextColor(0xFFE7E1E5.toInt())
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(16).toFloat(); setColor(0x18FFFFFF)
                    }
                    setOnClickListener { onPick(idx); dialog.dismiss() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(2), 0, dp(10)) })
            }
            if (footer != null) {
                content.addView(TextView(ctx).apply {
                    this.text = footer
                    textSize = 14f
                    setTextColor(0xFF4FC3F7.toInt())
                    gravity = android.view.Gravity.END
                    setPadding(dp(14), dp(12), dp(14), dp(4))
                    setOnClickListener { dialog.dismiss() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(4), 0, 0) })
            }
        }

        /** 输入框 + 确定/取消，返回输入字符串 */
        fun input(initial: String = "", hint: String = "",
                  onOk: (String) -> Unit) {
            val et = EditText(ctx).apply {
                setText(initial)
                this.hint = hint
                textSize = 15f
                setTextColor(0xFFE7E1E5.toInt())
                setHintTextColor(0xFF8C9BB0.toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat(); setColor(0x18FFFFFF)
                    setStroke(dp(1), 0x334FC3F7.toInt())
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
                minLines = 1
            }
            content.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(6), 0, dp(4)) })
            buttons("确定", { onOk(et.text.toString()) }, "取消", null)
        }

        fun show() = dialog.show()
        fun dismiss() = runCatching { dialog.dismiss() }
    }

    private fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()

    fun create(activity: Activity): Shell {
        val themed = ContextThemeWrapper(activity, R.style.FglMaterialDialog)
        val dialog = Dialog(themed, R.style.FglDialogWindow)
        val root = LayoutInflater.from(themed).inflate(R.layout.dialog_shell, null)
        dialog.setContentView(root)
        // 弹窗宽度：横屏固定 ~1100px（约屏幕 43%），竖屏用 88%，避免铺满整个屏幕
        val dm = android.util.DisplayMetrics()
        activity.windowManager.defaultDisplay.getMetrics(dm)
        val w = (dm.widthPixels * 0.42).toInt().coerceIn(dp(activity, 320), dp(activity, 1300))
        dialog.window?.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setDimAmount(0.6f)
        val content = root.findViewById<LinearLayout>(R.id.dlgContent)
        applyBackground(themed, dialog, root)
        return Shell(dialog, content, root.findViewById(R.id.dlgCard))
    }

    /** 按设置应用背景（纯色 / 模糊 / 图片） */
    private fun applyBackground(ctx: Context, dialog: Dialog, root: View) {
        val blurRadius = (28 * ctx.resources.displayMetrics.density).toInt()
        val card = root.findViewById<com.google.android.material.card.MaterialCardView>(R.id.dlgCard)
        val img = root.findViewById<ImageView>(R.id.dlgBgImage)
        val scrim = root.findViewById<View>(R.id.dlgBgScrim)

        when (mode()) {
            MODE_BLUR -> {
                // 系统背景模糊（Android 12+）：由合成层做，不占我们 GPU
                val ok = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        // P2 修复：window 在某些主题下可能为 null，!! 会直接 NPE 闪退
                        dialog.window?.let { w ->
                            w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                            w.setBackgroundBlurRadius(blurRadius)
                        }
                        true
                    } else false
                }.getOrDefault(false)
                // 卡面半透明，能透出后面的模糊
                card.setCardBackgroundColor(if (ok) 0xC8102040.toInt() else 0xF01A3352.toInt())
            }

            MODE_CUSTOM -> {
                val p = imagePath()
                val bmp = decodeScaled(p)
                if (bmp != null) {
                    img.setImageBitmap(bmp)
                    img.visibility = View.VISIBLE
                    scrim.visibility = View.VISIBLE
                    card.setCardBackgroundColor(0x00000000)
                } else {
                    card.setCardBackgroundColor(0xF0102040.toInt())
                }
            }

            else -> card.setCardBackgroundColor(0xF0102040.toInt())
        }
    }

    /** 背景图按屏幕宽度左右降采样，避免 2 亿像素照片把内存爆掉 */
    private fun decodeScaled(path: String): Bitmap? = runCatching {
        val f = File(path)
        if (!f.isFile) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        var scale = 1
        while (opts.outWidth / scale > 1600) scale *= 2
        val opts2 = BitmapFactory.Options().apply { inSampleSize = scale }
        BitmapFactory.decodeFile(path, opts2)
    }.getOrNull()

}
