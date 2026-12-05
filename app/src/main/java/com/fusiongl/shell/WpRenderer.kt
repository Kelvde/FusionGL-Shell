package com.fusiongl.shell

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Wallpaper Engine .mpkg 场景壁纸渲染器（高性能版）。
 *
 * 效率设计（针对"电脑上都很卡"的低效问题）：
 *  1. 顶点数据一次性预分配到一个 FloatBuffer，逐层用 offset 指向 —— 每帧零内存分配。
 *  2. MVP 矩阵只在 viewport 变化时重算并缓存，不再每层每帧重算。
 *  3. 帧率按质量档位控制（ WHEN_DIRTY + 定时 requestRender），静止壁纸不空转 60fps。
 *  4. 特效按质量档位分级：性能档关 UV 特效，普通档开 UV 特效，高质档再加 bloom。
 *
 * 分工：Rust 解 mpkg/tex/LZ4 并把 ETC2 解码成 RGBA；这里只做上传 + 合成 + 特效。
 */
class WpRenderer(
    private val ctx: Context,
    private val dir: File,
    private val onInfo: (String) -> Unit = {},
) : GLSurfaceView.Renderer {

    private companion object {
        const val GL_COMPRESSED_RGBA8_ETC2_EAC = 0x9278

        // ---------- 主图层 shader ----------
        const val VS = """
            attribute vec2 aPos;
            attribute vec2 aUv;
            uniform mat4 uMvp;
            varying vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
            }
        """
        // 场景动画 fragment shader（对齐 Wallpaper Engine 的 effect 管线）。
        // uFx   = (scrollX, scrollY, shakeX, shakeY)  ← 每帧由 Kotlin 根据图层 fx 算出
        // uExtra= (repeatX, repeatY, rotCos, rotSin)  ← repeat 与 spin 旋转
        // uTime = 秒（用于 pulse 呼吸）；uPulse=(amount, speed, phase, 保留)
        // 稳定策略：所有 uv 变换都在采样前完成，不动顶点数据、不动 MVP。
        const val FS = """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            uniform vec4 uColor;
            uniform vec4 uFx;
            uniform vec4 uExtra;
            uniform float uTime;
            uniform vec4 uPulse;
            void main() {
                vec2 uv = vUv;
                // 1) 旋转（spin）：绕 UV 中心旋转
                if (uExtra.z != 1.0 || uExtra.w != 0.0) {
                    vec2 c = uv - 0.5;
                    uv = vec2(c.x * uExtra.z - c.y * uExtra.w,
                              c.x * uExtra.w + c.y * uExtra.z) + 0.5;
                }
                // 2) 平铺（repeat）
                uv = uv * uExtra.xy;
                // 3) 滚动（scroll）：时间驱动
                uv += uFx.xy;
                // 4) 抖动（shake）：时间驱动的高频位移，已在 Kotlin 侧算好
                uv += uFx.zw;
                // repeat>1 才用 fract 平铺；否则 clamp 到边缘，避免滚动时接缝闪烁
                vec2 sampleUv = (uExtra.x > 1.0 || uExtra.y > 1.0) ? fract(uv) : clamp(uv, 0.0, 1.0);
                vec4 tex = texture2D(uTex, sampleUv);
                // 5) 呼吸（pulse）：alpha 随时间正弦变化
                float a = uColor.a;
                if (uPulse.x != 0.0) {
                    a *= 1.0 - uPulse.x * (0.5 + 0.5 * sin(uTime * uPulse.y + uPulse.z));
                }
                // 保持原有语义：纹理 RGBA × uColor（原来就是 texture2D * uColor）
                gl_FragColor = tex * vec4(uColor.rgb, a);
            }
        """

        // ---------- 全屏后处理 shader ----------
        const val FQ_VS = """
            attribute vec2 aPos;
            varying vec2 vUv;
            void main() {
                vUv = (aPos + 1.0) * 0.5;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """
        // 亮度提取
        const val BRIGHT_FS = """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            uniform float uThreshold;
            void main() {
                vec4 c = texture2D(uTex, vUv);
                float l = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722));
                float k = max(0.0, l - uThreshold) / max(l, 0.0001);
                gl_FragColor = vec4(c.rgb * k, 1.0);
            }
        """
        // 5-tap 线性采样高斯模糊（横/纵由 uDir 控制）
        const val BLUR_FS = """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            uniform vec2 uDir;
            void main() {
                vec3 s = texture2D(uTex, vUv).rgb * 0.227027;
                s += texture2D(uTex, vUv + uDir * 1.3846).rgb * 0.316216;
                s += texture2D(uTex, vUv - uDir * 1.3846).rgb * 0.316216;
                s += texture2D(uTex, vUv + uDir * 3.2307).rgb * 0.070270;
                s += texture2D(uTex, vUv - uDir * 3.2307).rgb * 0.070270;
                gl_FragColor = vec4(s, 1.0);
            }
        """
        // 合成：原图 + bloom
        const val COMPOSITE_FS = """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uScene;
            uniform sampler2D uBloom;
            uniform float uStrength;
            void main() {
                vec4 base = texture2D(uScene, vUv);
                vec3 bloom = texture2D(uBloom, vUv).rgb;
                gl_FragColor = vec4(base.rgb + bloom * uStrength, base.a);
            }
        """

        // 全屏三角带顶点
        val QUAD = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    }

    /** 质量档位：0=性能 1=普通 2=高质 */
    enum class Quality(val fps: Int) {
        PERFORMANCE(24), NORMAL(30), HIGH(60);

        companion object {
            fun of(v: Int): Quality = values().getOrElse(v) { NORMAL }
        }
    }

    private class Fx(
        val kind: String,
        val speedx: Float, val speedy: Float,
        val strength: Float, val speed: Float,
        val alpha: Float, val angle: Float,
        val amount: Float, val phase: Float,
        val repeatX: Float = 1f, val repeatY: Float = 1f,
    )

    private class Layer(
        val texture: String,
        val ox: Float, val oy: Float,
        val sx: Float, val sy: Float,
        val w: Float, val h: Float,
        val alpha: Float,
        val order: Int,
        val fx: List<Fx> = emptyList(),
    )

    private class Tex(
        val file: String, val width: Int, val height: Int,
        val format: String, val compressed: Boolean,
    )

    private var layers: List<Layer> = emptyList()
    private var texes: Map<String, Tex> = emptyMap()
    private val glIds = HashMap<String, Int>()
    private val ready = HashMap<String, Boolean>()

    // 主程序
    private var prog = 0
    private var aPos = 0
    private var aUv = 0
    private var uMvp = 0
    private var uTex = 0
    private var uColor = 0
    private var uFx = 0
    private var uExtra = 0
    private var uTime = 0
    private var uPulse = 0

    // 后处理程序
    private var brightProg = 0
    private var blurProg = 0
    private var compProg = 0
    private var fqPos = 0
    // bloom 后处理 uniform 缓存（避免每帧 glGetUniformLocation 字符串查找）
    private var bTex = 0; private var bThreshold = 0
    private var blurTex = 0; private var blurDir = 0
    private var cScene = 0; private var cBloom = 0; private var cStrength = 0

    // 顶点数据（一次性预分配，零 GC）
    private var vertexData: FloatBuffer? = null
    private var quadBuf: FloatBuffer = ByteBuffer.allocateDirect(QUAD.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(QUAD); position(0) }

    // MVP 缓存（只在 viewport 变化时重算）
    private val mvpCache = FloatArray(16)
    private var mvpDirty = true

    // FBO（高质档 bloom）
    private var sceneTex = 0; private var sceneFb = 0
    private var bloomTexA = 0; private var bloomFbA = 0
    private var bloomTexB = 0; private var bloomFbB = 0
    private var fboW = 0; private var fboH = 0

    private var worldW = 3840f
    private var worldH = 2160f
    // 图层包围盒（用户认可的构图基准）：ortho 会被个别装饰图拉偏，bbox 更稳
    private var bboxMinX = 0f; private var bboxMinY = 0f
    private var bboxMaxX = 3840f; private var bboxMaxY = 2160f
    // 用 scene.json 的正交投影（中心固定 width/2,height/2）—— WE 标准做法，对所有场景壁纸通用。
    // 不要用最大图层包围盒：背景图偏一点就会把整个构图带歪。
    private var useBbox = false
    private var worldZoom = 1f
    private var startNs = 0L
    private var vw = 1
    private var vh = 1

    private var quality = Quality.NORMAL
    private var surfaceReady = false
    private var supported = 0
    private var skipped = 0

    fun setQuality(q: Int) {
        quality = Quality.of(q)
        mvpDirty = true
    }

    fun setParallax(nx: Float, ny: Float) { /* 保留接口；场景壁纸不需要视差 */ }

    /** 载入 manifest（Rust 已经解好贴图） */
    fun load() {
        val mf = File(dir, "manifest.json")
        if (!mf.isFile) { onInfo("manifest.json 不存在"); return }
        val o = org.json.JSONObject(mf.readText())

        val texMap = HashMap<String, Tex>()
        val tj = o.optJSONArray("textures") ?: org.json.JSONArray()
        for (i in 0 until tj.length()) {
            val t = tj.getJSONObject(i)
            val name = t.optString("source").removePrefix("materials/").removeSuffix(".tex")
            texMap[name] = Tex(
                t.optString("file"), t.optInt("width"), t.optInt("height"),
                t.optString("format"), t.optBoolean("gpuCompressed"),
            )
        }
        texes = texMap

        val lj = o.optJSONArray("layers") ?: org.json.JSONArray()
        val out = ArrayList<Layer>()
        for (i in 0 until lj.length()) {
            val l = lj.getJSONObject(i)
            val org = l.optJSONArray("origin") ?: continue
            val scl = l.optJSONArray("scale") ?: continue
            val sz = l.optJSONArray("size") ?: continue
            val fxList = ArrayList<Fx>()
            l.optJSONArray("fx")?.let { fa ->
                for (k in 0 until fa.length()) {
                    val f = fa.getJSONObject(k)
                    fxList += Fx(
                        f.optString("kind"),
                        f.optDouble("speedx").toFloat(), f.optDouble("speedy").toFloat(),
                        f.optDouble("strength").toFloat(), f.optDouble("speed").toFloat(),
                        f.optDouble("alpha").toFloat(), f.optDouble("angle").toFloat(),
                        f.optDouble("amount").toFloat(), f.optDouble("phase").toFloat(),
                        f.optString("repeat", "1 1").split(Regex("\\s+")).getOrNull(0)?.toFloatOrNull() ?: 1f,
                        f.optString("repeat", "1 1").split(Regex("\\s+")).getOrNull(1)?.toFloatOrNull() ?: 1f,
                    )
                }
            }
            out += Layer(
                l.optString("texture"),
                org.optDouble(0).toFloat(), org.optDouble(1).toFloat(),
                scl.optDouble(0, 1.0).toFloat(), scl.optDouble(1, 1.0).toFloat(),
                sz.optDouble(0).toFloat(), sz.optDouble(1).toFloat(),
                l.optDouble("alpha", 1.0).toFloat(), l.optInt("order", i), fxList,
            )
        }
        layers = out.sortedBy { it.order }
        runCatching {
            o.optJSONObject("ortho")?.let { og ->
                val w = og.optInt("width", 3840); val h = og.optInt("height", 2160)
                if (w > 0 && h > 0) { worldW = w.toFloat(); worldH = h.toFloat() }
            }
            worldZoom = o.optDouble("zoom", 1.0).toFloat()
        }

        // 顶点数据一次性构建：图层位置是静态的，动画全在 UV 空间
        buildVertices()
        mvpDirty = true
        onInfo("壁纸: ${layers.size} 层, ${texes.size} 张贴图")
        if (surfaceReady && glIds.isEmpty()) uploadAll()
    }

    /** 一次性把所有图层顶点写进一个 FloatBuffer —— 每帧零分配 */
    private fun buildVertices() {
        val cap = layers.size * 16
        vertexData = ByteBuffer.allocateDirect(cap * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        val vb = vertexData ?: return
        layers.forEachIndexed { i, l ->
            val hw = l.w * l.sx * 0.5f
            val hh = l.h * l.sy * 0.5f
            val cx = l.ox; val cy = l.oy
            val b = i * 16
            // TRIANGLE_STRIP: 左下、右下、左上、右上 (pos.xy + uv.xy)
            vb.put(b + 0, cx - hw); vb.put(b + 1, cy - hh); vb.put(b + 2, 0f); vb.put(b + 3, 1f)
            vb.put(b + 4, cx + hw); vb.put(b + 5, cy - hh); vb.put(b + 6, 1f); vb.put(b + 7, 1f)
            vb.put(b + 8, cx - hw); vb.put(b + 9, cy + hh); vb.put(b + 10, 0f); vb.put(b + 11, 0f)
            vb.put(b + 12, cx + hw); vb.put(b + 13, cy + hh); vb.put(b + 14, 1f); vb.put(b + 15, 0f)
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.03f, 0.05f, 0.10f, 1f)
        surfaceReady = true
        glIds.clear(); ready.clear()
        prog = buildProgram(VS, FS)
        aPos = GLES30.glGetAttribLocation(prog, "aPos")
        aUv = GLES30.glGetAttribLocation(prog, "aUv")
        uMvp = GLES30.glGetUniformLocation(prog, "uMvp")
        uTex = GLES30.glGetUniformLocation(prog, "uTex")
        uColor = GLES30.glGetUniformLocation(prog, "uColor")
        uFx = GLES30.glGetUniformLocation(prog, "uFx")
        uExtra = GLES30.glGetUniformLocation(prog, "uExtra")
        uTime = GLES30.glGetUniformLocation(prog, "uTime")
        uPulse = GLES30.glGetUniformLocation(prog, "uPulse")
        brightProg = buildProgram(FQ_VS, BRIGHT_FS)
        blurProg = buildProgram(FQ_VS, BLUR_FS)
        compProg = buildProgram(FQ_VS, COMPOSITE_FS)
        fqPos = GLES30.glGetAttribLocation(brightProg, "aPos")
        bTex = GLES30.glGetUniformLocation(brightProg, "uTex")
        bThreshold = GLES30.glGetUniformLocation(brightProg, "uThreshold")
        blurTex = GLES30.glGetUniformLocation(blurProg, "uTex")
        blurDir = GLES30.glGetUniformLocation(blurProg, "uDir")
        cScene = GLES30.glGetUniformLocation(compProg, "uScene")
        cBloom = GLES30.glGetUniformLocation(compProg, "uBloom")
        cStrength = GLES30.glGetUniformLocation(compProg, "uStrength")
        startNs = System.nanoTime()
    }

    private fun buildProgram(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) onInfo("shader 编译失败: ${GLES30.glGetShaderInfoLog(s)}")
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        return p
    }

    private fun uploadAll() {
        glIds.clear(); ready.clear()
        supported = 0; skipped = 0
        for ((name, t) in texes) {
            val f = File(dir, t.file)
            val raw = runCatching { if (f.isFile) f.readBytes() else null }.getOrNull()
            if (raw == null) { skipped++; continue }
            val buf = ByteBuffer.allocateDirect(raw.size).order(ByteOrder.nativeOrder())
            buf.put(raw); buf.position(0)
            val id = IntArray(1)
            GLES30.glGenTextures(1, id, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            val ok = runCatching {
                when {
                    t.compressed -> GLES30.glCompressedTexImage2D(
                        GLES30.GL_TEXTURE_2D, 0, GL_COMPRESSED_RGBA8_ETC2_EAC,
                        t.width, t.height, 0, buf.capacity(), buf)
                    t.format == "ARGB8888" || t.format == "RGB888" -> GLES30.glTexImage2D(
                        GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, t.width, t.height, 0,
                        GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
                    t.format == "RG88" -> GLES30.glTexImage2D(
                        GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG8, t.width, t.height, 0,
                        GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, buf)
                    t.format == "R8" -> GLES30.glTexImage2D(
                        GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, t.width, t.height, 0,
                        GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
                    else -> throw IllegalStateException("不支持的格式 ${t.format}")
                }
            }
            if (ok.isSuccess) { glIds[name] = id[0]; ready[name] = true; supported++ }
            else { skipped++; onInfo("贴图上传失败 $name(${t.format}): ${ok.exceptionOrNull()?.message}") }
        }
        onInfo("贴图: 成功 $supported, 跳过 $skipped")
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        GLES30.glViewport(0, 0, w, h)
        vw = maxOf(w, 1); vh = maxOf(h, 1)
        mvpDirty = true
    }

    /** 创建/重建 bloom FBO（尺寸变化或首次） */
    private fun ensureFbo(w: Int, h: Int) {
        if (fboW == w && fboH == h && sceneFb != 0) return
        releaseFbo()
        fboW = w; fboH = h
        sceneTex = createFboTex(w, h); sceneFb = attachFbo(sceneTex)
        val hw = maxOf(w / 2, 1); val hh = maxOf(h / 2, 1)
        bloomTexA = createFboTex(hw, hh); bloomFbA = attachFbo(bloomTexA)
        bloomTexB = createFboTex(hw, hh); bloomFbB = attachFbo(bloomTexB)
    }

    private fun createFboTex(w: Int, h: Int): Int {
        val t = IntArray(1); GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private fun attachFbo(tex: Int): Int {
        val f = IntArray(1); GLES30.glGenFramebuffers(1, f, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, tex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return f[0]
    }

    private fun releaseFbo() {
        if (sceneFb != 0) { GLES30.glDeleteFramebuffers(1, intArrayOf(sceneFb), 0); sceneFb = 0 }
        if (bloomFbA != 0) { GLES30.glDeleteFramebuffers(1, intArrayOf(bloomFbA), 0); bloomFbA = 0 }
        if (bloomFbB != 0) { GLES30.glDeleteFramebuffers(1, intArrayOf(bloomFbB), 0); bloomFbB = 0 }
        if (sceneTex != 0) { GLES30.glDeleteTextures(1, intArrayOf(sceneTex), 0); sceneTex = 0 }
        if (bloomTexA != 0) { GLES30.glDeleteTextures(1, intArrayOf(bloomTexA), 0); bloomTexA = 0 }
        if (bloomTexB != 0) { GLES30.glDeleteTextures(1, intArrayOf(bloomTexB), 0); bloomTexB = 0 }
    }

    override fun onDrawFrame(gl: GL10?) {
        if (prog == 0 || layers.isEmpty()) return
        if (prog != 0 && glIds.isEmpty() && texes.isNotEmpty()) uploadAll()
        if (mvpDirty) { recomputeMvp(); mvpDirty = false }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, vw, vh)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        drawLayers()
    }

    /** 主图层合成（输出到当前绑定的 framebuffer） */
    private fun drawLayers() {
        val vb = vertexData ?: return
        GLES30.glUseProgram(prog)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvpCache, 0)
        GLES30.glUniform1i(uTex, 0)

        // 场景动画：每帧从 startNs 算时间，驱动所有图层的 effect。
        // 与 Wallpaper Engine 的 CScene::renderFrame 一致：g_Time 全局时间 → 各 effect。
        val t = if (startNs == 0L) 0f else (System.nanoTime() - startNs) / 1_000_000_000f
        GLES30.glUniform1f(uTime, t)

        for (i in layers.indices) {
            val l = layers[i]
            val tid = glIds[l.texture] ?: continue

            // ---- 默认参数（静态图层零开销）----
            var scrollX = 0f; var scrollY = 0f
            var shakeX = 0f;  var shakeY = 0f
            var repeatX = 1f; var repeatY = 1f
            var rotCos = 1f;  var rotSin = 0f
            var pulseAmount = 0f; var pulseSpeed = 0f; var pulsePhase = 0f

            // ---- 按图层 fx 列表累加速度（对齐 WE：effect 可叠加）----
            for (fx in l.fx) {
                when (fx.kind.lowercase()) {
                    "scroll" -> {
                        // WE scroll：uv 随时间线性滚动，speed 单位≈每秒纹理倍数
                        scrollX += fx.speedx * fx.speed * t * 0.1f
                        scrollY += fx.speedy * fx.speed * t * 0.1f
                    }
                    "shake" -> {
                        // WE shake：高频正弦位移，strength 为幅度
                        val sp = if (fx.speed == 0f) 1f else fx.speed
                        shakeX += Math.sin((t * sp + fx.phase) * 6.0).toFloat() * fx.strength * 0.01f
                        shakeY += Math.cos((t * sp + fx.phase) * 7.3).toFloat() * fx.strength * 0.01f
                    }
                    "spin" -> {
                        // WE spin：绕中心旋转，angle 为初始角，speed 为角速度
                        val a = Math.toRadians((fx.angle + fx.speed * t * 20.0).toDouble()).toFloat()
                        // 多个 spin 时相乘合并旋转
                        val nc = Math.cos(a.toDouble()).toFloat(); val ns = Math.sin(a.toDouble()).toFloat()
                        val tc = rotCos * nc - rotSin * ns
                        val ts = rotCos * ns + rotSin * nc
                        rotCos = tc; rotSin = ts
                    }
                    "opacity", "pulse", "glow" -> {
                        // WE opacity/pulse：alpha 呼吸
                        pulseAmount = maxOf(pulseAmount, if (fx.amount != 0f) fx.amount else fx.strength)
                        pulseSpeed = if (fx.speed == 0f) 1f else fx.speed
                        pulsePhase = fx.phase
                    }
                }
            }
            // repeat 取第一个有效值。
            // 关键：Rust Effect::default() 的 repeat=[0,0]（没显式配置时），
            // 若直接用 0 乘 UV 会把整张图采样到同一像素 → 画面损毁。
            // 稳定防线：<=0 一律视为 1（不重复）。
            l.fx.firstOrNull { it.repeatX > 0f || it.repeatY > 0f }?.let {
                if (it.repeatX > 0f) repeatX = it.repeatX
                if (it.repeatY > 0f) repeatY = it.repeatY
            }

            GLES30.glUniform4f(uColor, 1f, 1f, 1f, l.alpha.coerceIn(0f, 1f))
            GLES30.glUniform4f(uFx, scrollX, scrollY, shakeX, shakeY)
            GLES30.glUniform4f(uExtra, repeatX, repeatY, rotCos, rotSin)
            GLES30.glUniform4f(uPulse, pulseAmount, pulseSpeed, pulsePhase, 0f)

            // 用绝对 position 指向预分配的顶点数据 —— 零分配
            val b = i * 16
            vb.position(b)
            GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 16, vb)
            vb.position(b + 2)
            GLES30.glVertexAttribPointer(aUv, 2, GLES30.GL_FLOAT, false, 16, vb)
            GLES30.glEnableVertexAttribArray(aPos)
            GLES30.glEnableVertexAttribArray(aUv)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tid)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
    }

    /** 重算 MVP 并缓存（只在 viewport 变化时调用） */
    private fun recomputeMvp() {
        val sw = vw.toFloat(); val sh = vh.toFloat()
        val w: Float
        val h: Float
        val cx: Float
        val cy: Float
        if (useBbox && bboxMaxX > bboxMinX && bboxMaxY > bboxMinY) {
            w = bboxMaxX - bboxMinX; h = bboxMaxY - bboxMinY
            cx = (bboxMinX + bboxMaxX) / 2f; cy = (bboxMinY + bboxMaxY) / 2f
        } else {
            w = worldW / worldZoom; h = worldH / worldZoom
            cx = worldW / 2f; cy = worldH / 2f
        }
        if (sw <= 1f || sh <= 1f || w <= 0f || h <= 0f) {
            mvpCache[0] = 1f; mvpCache[5] = 1f; mvpCache[10] = 1f; mvpCache[15] = 1f
            return
        }
        val px = maxOf(sw / w, sh / h)
        val nx = 2f / sw * px
        val ny = 2f / sh * px
        mvpCache[0] = nx; mvpCache[5] = ny; mvpCache[10] = 1f; mvpCache[15] = 1f
        mvpCache[12] = -cx * nx
        mvpCache[13] = -cy * ny
    }
}
