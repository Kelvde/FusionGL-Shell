package com.fusiongl.shell

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import java.io.File

/**
 * 虚拟鼠标光标渲染器。
 *
 * 设计成「皮肤」体系，方便以后接入美化包：
 *  - 内置形状：圆点 / 空心圈 / 十字 / 箭头 / 方形 / 描边圆
 *  - 自定义图片：把 PNG/WebP 丢进 /sdcard/FGL/cursor/ 就能选（美化包直接放图）
 *  - 尺寸 / 填充色 / 边框色 / 边框宽度 / 整体透明度 都可调
 *
 * 所有参数来自 settings JSON，key 见 [CursorStyle]。
 */
class CursorRenderer(context: Context) : View(context) {

    companion object {
        /** 内置形状（顺序即索引，settings 里存索引） */
        val SHAPES = listOf("Win11", "圆点", "空心圈", "十字", "箭头", "方形", "描边圆")
        /** 自定义光标图片目录（美化包放这里） */
        val IMAGE_DIR = File("/sdcard/FGL/cursor")

        fun shapeIndex(name: String): Int = SHAPES.indexOf(name).coerceAtLeast(0)

        /** 列出可用自定义图片 */
        fun listImages(): List<File> {
            IMAGE_DIR.mkdirs()
            return IMAGE_DIR.listFiles()
                ?.filter { it.isFile && (it.name.endsWith(".png", true) ||
                    it.name.endsWith(".webp", true) || it.name.endsWith(".jpg", true)) }
                ?.sortedBy { it.name.lowercase() } ?: emptyList()
        }
    }

    /** 当前形状名（SHAPES 之一）；有 imagePath 时优先画图 */
    var shape: String = "Win11"
    var fillColor: Int = Color.WHITE
    var borderColor: Int = Color.BLACK
    var borderWidthDp: Float = 3f
    var overallAlpha: Int = 100
    /** 自定义图片路径（空=用内置形状） */
    var imagePath: String = ""
        set(v) { field = v; reloadBitmap() }

    private var bitmap: Bitmap? = null

    /** 内置光标图（assets 里的 Win11 箭头），imagePath 为空时用它 */
    var builtinAsset: String = "cursor_win11.png"
        set(v) { field = v; reloadBitmap() }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
        isDither = true
    }
    private val path = Path()
    private val oval = RectF()

    init {
        setWillNotDraw(false)
        reloadBitmap()
        // 兜底底色：即使 onDraw 出问题也能看到一块（避免完全"空气"）
        setBackgroundColor(0x00000000)
    }

    /** 绘制次数（排查用） */
    var drawCount = 0
        private set

    private fun reloadBitmap() {
        bitmap = runCatching {
            // 1) 自定义图片（美化包）优先
            if (imagePath.isNotBlank()) {
                val f = File(imagePath)
                if (f.isFile) return@runCatching BitmapFactory.decodeFile(f.absolutePath)
            }
            // 2) 内置 assets 图片（Win11 箭头）
            if (builtinAsset.isNotBlank()) {
                return@runCatching context.assets.open(builtinAsset).use {
                    BitmapFactory.decodeStream(it)
                }
            }
            null
        }.getOrNull()
    }

    /** 宽高比（宽/高）：图片按原图比例，矢量形状按类型 */
    fun aspectRatio(): Float {
        bitmap?.let { return it.width.toFloat() / it.height.toFloat().coerceAtLeast(1f) }
        return when (shape) {
            "Win11", "箭头" -> 0.47f
            else -> 1f
        }
    }

    /** 热点（相对自身尺寸 0~1）：箭头类尖端在左上，其它居中 */
    fun hotspot(): Pair<Float, Float> {
        // 有图片（内置 Win11 或自定义）时热点在左上；矢量形状按类型
        if (bitmap != null) return 0f to 0f
        return when (shape) {
            "Win11", "箭头" -> 0f to 0f
            else -> 0.5f to 0.5f
        }
    }

    override fun onDraw(canvas: Canvas) {
        drawCount++
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val stroke = borderWidthDp * resources.displayMetrics.density
        val a = (overallAlpha.coerceIn(0, 100) * 255 / 100)

        fillPaint.color = fillColor
        fillPaint.alpha = a
        strokePaint.color = borderColor
        strokePaint.alpha = a
        strokePaint.strokeWidth = stroke
        imgPaint.alpha = a

        // 有自定义图片就直接画图（美化包路径）
        val bmp = bitmap
        if (bmp != null) {
            canvas.drawBitmap(bmp, null, RectF(0f, 0f, w, h), imgPaint)
            return
        }

        val inset = stroke / 2f
        when (shape) {
            "Win11" -> {
                // Windows 11 经典鼠标指针：左上尖端 + 右下尾巴，白底黑边
                path.reset()
                path.moveTo(0f, 0f)
                path.lineTo(0f, h * 0.72f)
                path.lineTo(w * 0.17f, h * 0.56f)
                path.lineTo(w * 0.29f, h * 0.83f)
                path.lineTo(w * 0.43f, h * 0.77f)
                path.lineTo(w * 0.31f, h * 0.50f)
                path.lineTo(w * 0.52f, h * 0.50f)
                path.close()
                strokePaint.strokeJoin = Paint.Join.ROUND
                strokePaint.strokeWidth = maxOf(stroke, 1.5f * resources.displayMetrics.density)
                canvas.drawPath(path, strokePaint)
                canvas.drawPath(path, fillPaint)
            }
            SHAPES[1] -> { // 空心圈
                val r = (minOf(w, h) / 2f) - inset - stroke / 2f
                canvas.drawCircle(cx, cy, r, strokePaint)
            }
            SHAPES[2] -> { // 十字
                val arm = minOf(w, h) / 2f - inset
                strokePaint.strokeWidth = maxOf(stroke, 2f)
                canvas.drawLine(cx - arm, cy, cx + arm, cy, strokePaint)
                canvas.drawLine(cx, cy - arm, cx, cy + arm, strokePaint)
                canvas.drawCircle(cx, cy, maxOf(2f, arm * 0.18f), fillPaint)
            }
            SHAPES[3] -> { // 箭头
                path.reset()
                path.moveTo(cx - w * 0.22f, cy - h * 0.34f)
                path.lineTo(cx + w * 0.30f, cy - h * 0.02f)
                path.lineTo(cx - w * 0.22f, cy + h * 0.34f)
                path.close()
                canvas.drawPath(path, fillPaint)
                canvas.drawPath(path, strokePaint)
            }
            SHAPES[4] -> { // 方形
                oval.set(inset, inset, w - inset, h - inset)
                canvas.drawRoundRect(oval, w * 0.12f, h * 0.12f, fillPaint)
                canvas.drawRoundRect(oval, w * 0.12f, h * 0.12f, strokePaint)
            }
            SHAPES[5] -> { // 描边圆（外圈边框 + 内圈细线）
                val r = (minOf(w, h) / 2f) - inset - stroke / 2f
                canvas.drawCircle(cx, cy, r, fillPaint)
                canvas.drawCircle(cx, cy, r * 0.55f, strokePaint)
            }
            else -> { // 圆点
                val r = (minOf(w, h) / 2f) - inset - stroke / 2f
                canvas.drawCircle(cx, cy, r, fillPaint)
                canvas.drawCircle(cx, cy, r, strokePaint)
            }
        }
    }

    /** 从 settings 应用样式 */
    fun applyStyle(shapeName: String, sizeDp: Int, fill: String, border: String,
                   borderWidth: Int, alpha: Int, image: String) {
        shape = if (SHAPES.contains(shapeName)) shapeName else SHAPES[0]
        fillColor = runCatching { Color.parseColor(fill) }.getOrDefault(Color.WHITE)
        borderColor = runCatching { Color.parseColor(border) }.getOrDefault(Color.BLACK)
        borderWidthDp = borderWidth.toFloat()
        overallAlpha = alpha
        imagePath = image
        invalidate()
    }
}
