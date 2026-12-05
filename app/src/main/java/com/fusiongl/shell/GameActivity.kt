package com.fusiongl.shell

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.SurfaceTexture
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.graphics.drawable.GradientDrawable
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.fusiongl.shell.core.path.PathManager
import com.fusiongl.shell.fcl.FclLaunchBridge
import org.lwjgl.glfw.CallbackBridge
import java.io.File

/**
 * 游戏画面容器：渲染 Surface + JVM 启动 + 虚拟按键（掌机模式）+ 实时日志浮层。
 *
 * 对齐游戏 Activity 架构：onSurfaceTextureAvailable → setupBridgeWindow → launchJVM。
 * 虚拟按键经 CallbackBridge.sendKeyPress / sendMouseButton 进入游戏（GLFW 事件通道）。
 */
class GameActivity : Activity(), TextureView.SurfaceTextureListener {

    private var gameSurface: Surface? = null
    /** 保存 SurfaceTexture 引用（分辨率切换时改 buffer 尺寸） */
    private var surfaceTextureRef: SurfaceTexture? = null
    private var launched = false
    private var logView: TextView? = null
    private var instance: McInstance? = null
    private var surfWidth = 0
    private var surfHeight = 0
    private var handheld = false
    private var virtualKeysLayer: android.widget.FrameLayout? = null
    private var floatingBall: android.widget.TextView? = null
    private var controlCenter: android.widget.LinearLayout? = null
    private var mouseMode = 1 // 0=关 1=滑动控制(默认) 2=点击控制
    private var mouseSensitivity = 1.5f
    private var panelAlpha = 0.6f
    private var showFpsOverlay = false
    private var fpsOverlay: android.widget.TextView? = null
    private var mouseBtnLayer: LinearLayout? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var gestureEnabled = false
    private var gestureDelayMs = 600L
    private var gestureSlot = -1
    private var lastGestureSlot = -1
    private var lastGestureTime = 0L
    private var gestureLongFired = false
    private val gestureHandler = android.os.Handler(android.os.Looper.getMainLooper())
    /** Activity 是否已销毁：所有循环回调用它停止，避免退出后继续空转/持有 Activity */
    @Volatile private var destroyed = false
    private class BtnState { var longFired = false; var toggleOn = false; var lastClick = 0L; var autoR: Runnable? = null; var longR: Runnable? = null }
    private val btnStates = HashMap<FglButton, BtnState>()
    private var showLogOverlay = true
    private lateinit var fglBridge: com.fusiongl.shell.bridge.FglBridge

    /** 音频诊断探针（native，libfcl 里） */
    private external fun nativeAudioProbe(oalPath: String, sdlPath: String): String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.fusiongl.shell.AppContext.init(this)
        trace("GameActivity.onCreate")
        installCrashGuard()
        // 用启动器传来的基础字段直接重建 McInstance：
        // 不做 Serializable 跨进程传输（会 BadParcelable），
        // 也不重扫 /sdcard（onCreate 里扫盘会 ANR 导致 Activity 被销毁）。
        val instDir = intent.getStringExtra("instDir")
        instance = if (!instDir.isNullOrEmpty()) {
            McInstance(
                name = intent.getStringExtra("instName") ?: File(instDir).name,
                dir = File(instDir),
                versionName = intent.getStringExtra("instVersion"),
                source = intent.getStringExtra("instSource") ?: "共享目录"
            )
        } else {
            @Suppress("DEPRECATION")
            intent.getSerializableExtra("instance") as? McInstance
        }
        trace("instance=${instance?.name ?: "NULL"} dir=$instDir")
        handheld = readSettings().optString("uiMode", "normal") == "handheld"
        showLogOverlay = readSettings().optBoolean("showLogOverlay", true)

        // 沉浸式全屏（消除状态栏/导航栏黑边）
        runCatching {
            val flags = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
            window.decorView.systemUiVisibility = flags
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.setFlags(
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                val lp = window.attributes
                lp.layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                window.attributes = lp
            }
        }

        // logcat 捕获已禁用：ProcessBuilder 在 JVM 启动窗口期 fork 会复制 JVM 的
        // native 状态（锁/线程），exec 失败后子进程会继承 JVM 继续跑 → 变成第二个
        // ":game" 进程（实测 CPU 100%、父进程 do_wait 永久阻塞、Activity 失去渲染）。
        // 诊断改用 jli-stderr / exit-trace 文件，不再依赖子进程 logcat。

        trace("before root layout")
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        gameRoot = root
        val texture = TextureView(this).apply { surfaceTextureListener = this@GameActivity }
        textureView = texture
        root.addView(texture, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        if (showLogOverlay) {
            val log = TextView(this).apply {
                text = "等待渲染窗口…"
                textSize = 10f
                setTextColor(Color.parseColor("#B8D4E2"))
                typeface = Typeface.MONOSPACE
                setBackgroundColor(Color.parseColor("#66000E1C"))
                setPadding(12, 6, 12, 6)
            }
            logView = log
            root.addView(log, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        // 虚拟按键：永远创建（有布局用布局，没有就用内置默认按键），不再依赖 uiMode
        runCatching { ensureDefaultLayoutHere() }
        trace("before virtualKeys (handheld=$handheld)")
        virtualKeysLayer = buildVirtualKeys()
        root.addView(virtualKeysLayer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        updateVirtualKeysVisibility()
        addFloatingBall(root)
        registerInputDeviceListener()
        updateMouseButtons()
        runCatching { updateFpsOverlay() }
        runCatching { initControlSettings() }
        trace("before setContentView")
        setContentView(root)
        trace("after setContentView")
        // 独立创建光标：不依赖 initControlSettings 是否中途抛异常
        runCatching { updateMouseCursor() }
            .onFailure { cursorLog("post-setContentView updateMouseCursor failed: ${it.message}") }
        // 对齐标准答案 VMActivity.onCreate：
        // 先触碰 CallbackBridge（static 块 loadPojavLib + native 缓冲创建），
        // 让 pojavexec 的 JNI_OnLoad 在正确时机完成；之后才建立日志桥。
        runCatching {
            org.lwjgl.glfw.CallbackBridge.setGraphicOutputListener { }
            trace("early CallbackBridge init done")
        }
        runCatching {
            fglBridge = com.fusiongl.shell.bridge.FglBridge()
            trace("early FglBridge init done")
        }
    }

    // ============ 生命周期日志（诊断 Activity 何时被销毁）============
    override fun onResume() {
        super.onResume()
        trace("GameActivity.onResume")
    }

    override fun onPause() {
        trace("GameActivity.onPause")
        runCatching { flushSettings() }
        super.onPause()
    }

    override fun onStop() {
        trace("GameActivity.onStop")
        super.onStop()
    }

    override fun onDestroy() {
        trace("GameActivity.onDestroy isFinishing=$isFinishing")
        destroyed = true
        // 停掉所有循环 Runnable（fps / 放大镜抓帧 / 滚轮重复 / 设置写盘 / 光标）
        runCatching { fpsUpdater?.let { gestureHandler.removeCallbacks(it) } }
        runCatching { magnifierCaptureR?.let { gestureHandler.removeCallbacks(it) } }
        runCatching { scrollRepeat.values.forEach { gestureHandler.removeCallbacks(it) }; scrollRepeat.clear() }
        runCatching { gestureHandler.removeCallbacks(settingsWriter) }
        runCatching { gestureHideR?.let { gestureHandler.removeCallbacks(it) } }
        runCatching { mouseLongPressR?.let { gestureHandler.removeCallbacks(it) } }
        runCatching { scaleDebounceR?.let { gestureHandler.removeCallbacks(it) } }
        runCatching {
            inputDeviceListener?.let {
                (getSystemService(android.content.Context.INPUT_SERVICE)
                    as android.hardware.input.InputManager).unregisterInputDeviceListener(it)
            }
        }
        // 清理光标轮询 / 陀螺仪 / 待落盘设置，避免泄漏
        runCatching { gestureHandler.removeCallbacksAndMessages(null) }
        // 断开所有持有 Activity 的 View / 回调引用，防止退出后仍被循环/监听器持有
        runCatching {
            mouseCursorView?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
            mouseCursorView = null
        }
        runCatching {
            inputMagnifier?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
            inputMagnifier = null
        }
        runCatching {
            softEdit?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
            softEdit = null
        }
        runCatching { hotbarView = null; gestureAreaView = null }
        runCatching { virtualButtonHost = null; virtualKeysLayerRef = null; virtualKeysLayer = null }
        runCatching { floatingBall = null; fpsOverlay = null; logView = null; textureView = null }
        runCatching { gameSurface?.release(); gameSurface = null }
        runCatching { stopGyro() }
        runCatching { flushSettings() }
        runCatching { stopService(Intent(this, GameService::class.java)) }
        super.onDestroy()
    }

    // ============ 虚拟按键层（掌机模式）============

    /** GLFW 键码（对齐 LwjglGlfwKeycode 核心值） */
    private object G {
        const val W = 87; const val A = 65; const val S = 83; const val D = 68
        const val SPACE = 32; const val SHIFT_L = 340; const val ESC = 256; const val E = 69
        const val Q = 81; const val F = 70; const val T = 84; const val ENTER = 257
        const val CTRL_L = 341
        const val MOD_SHIFT = 1; const val MOD_CTRL = 2
    }

    /** 按钮容器（控制中心打开时只隐藏它，光标/浮层保留） */
    private var virtualButtonHost: FrameLayout? = null
    /** 控制层容器（多指针路由） */
    private var virtualKeysLayerRef: ControlLayerView? = null

    private fun buildVirtualKeys(): FrameLayout {
        // 照搬 ZL2 架构：ControlLayerView 自己做多指针路由，
        // 空白区的手指交给 fallback（虚拟鼠标），控件上的手指交给控件。
        val layer = ControlLayerView(this)
        virtualButtonHost = layer
        virtualKeysLayerRef = layer

        layer.fallback = MouseWidget(
            modeProvider = { mouseMode },
            sensitivityProvider = {
                val touchpad = gs("touchpadMode", false) as Boolean
                val grabbing = runCatching { CallbackBridge.isGrabbing() }.getOrDefault(false)
                val captureSens = (gs("mouseCaptureSens", 100) as Int) / 100f
                val base = if (grabbing) mouseSensitivity * captureSens else mouseSensitivity
                if (touchpad) base * 1.6f else base
            },
            onMove = { dx, dy ->
                // 游戏内转视角：相对位移无限累加，绝不 clamp（否则滑到边缘转不动）
                vMouseX += dx
                vMouseY += dy
                runCatching { sendCursorScaled(vMouseX, vMouseY) }
                // 游戏内把游戏侧鼠标位置拉回窗口中心：SDL 用相对位移，
                // 中心基准能保证连续转视角不撞边界（原本的"瓶颈"就是这样修的）
                if (runCatching { CallbackBridge.isGrabbing() }.getOrDefault(false)) {
                    runCatching {
                        CallbackBridge.mouseX = (CallbackBridge.windowWidth / 2).toFloat()
                        CallbackBridge.mouseY = (CallbackBridge.windowHeight / 2).toFloat()
                    }
                }
            },
            onTap = { x, y ->
                vMouseX = x; vMouseY = y
                outsideCursorX = x
                outsideCursorY = y
                runCatching { sendCursorScaled(x, y) }
                val down = runCatching {
                    CallbackBridge.sendMouseKeycode(0, 0, true)
                    true
                }.getOrDefault(false)
                runCatching { CallbackBridge.sendMouseKeycode(0, 0, false) }
                cursorLog("MOUSE TAP xy=(${x.toInt()},${y.toInt()}) mode=$mouseMode " +
                    "hideCursor=$hideMouseCursor leftDownSent=$down")
            },
            onLongPress = {
                runCatching { CallbackBridge.sendMouseKeycode(1, 0, true) }   // GLFW 右键 = 1
                runCatching { CallbackBridge.sendMouseKeycode(1, 0, false) }
            },
            longPressMsProvider = { (gs("mouseLongPress", 300) as Int).toLong() },
            postDelayed = { r, ms -> gestureHandler.postDelayed(r, ms) },
            removeCallbacks = { r -> gestureHandler.removeCallbacks(r) },
        )

        val layout = loadLayout()
        if (layout != null && (layout.buttons.isNotEmpty() || layout.joysticks.isNotEmpty())) {
            trace("layout loaded: ${layout.name} buttons=${layout.buttons.size} joysticks=${layout.joysticks.size}")
            toast("布局「${layout.name}」: ${layout.buttons.size} 按钮 / ${layout.joysticks.size} 摇杆")
            buildControlsInto(layer, layout)
        } else {
            trace("layout NULL -> default keys")
            toast("未找到布局，使用内置默认按键")
            buildDefaultKeysInto(layer)
        }
        addKeyboardButton(layer)
        return layer
    }

    private fun addKeyboardButton(layer: FrameLayout) {
        val dens = resources.displayMetrics.density
        val s = (44 * dens).toInt()
        // 键盘按钮
        val kb = TextView(this).apply {
            text = "⌨"
            gravity = Gravity.CENTER
            textSize = 18f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#5A1565C0"))
            alpha = 0.7f
            setOnClickListener { showSoftKeyboard() }
        }
        val lpKb = FrameLayout.LayoutParams(s, s)
        lpKb.gravity = Gravity.BOTTOM or Gravity.RIGHT
        lpKb.setMargins(0, 0, (16 * dens).toInt(), (16 * dens).toInt())
        layer.addView(kb, lpKb)
    }

    /** 悬浮小球（操作系统终端入口）：可拖动，点击进入控制中心 */
    private var ballX = 0
    private var ballY = 0
    private var ballSizePx = 0

    private fun addFloatingBall(root: FrameLayout) {
        val dens = resources.displayMetrics.density
        val s = (28 * dens).toInt()
        ballSizePx = s
        val ball = TextView(this).apply {
            text = "●"
            gravity = Gravity.CENTER
            textSize = 15f
            setTextColor(Color.WHITE)
            val gd = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.parseColor("#CC1565C0"))
                setStroke((2 * dens).toInt(), Color.parseColor("#66FFFFFF"))
            }
            background = gd
            alpha = 0.9f
        }
        val lp = FrameLayout.LayoutParams(s, s)
        // 顶部居中偏下：避开左下摇杆（圆心74%高/半径13.6%）、顶部 F3/F5/F4/IME、
        // 以及右侧按钮群，这是布局里唯一稳定空白区
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.topMargin = (resources.displayMetrics.heightPixels * 0.12f).toInt()
        lp.leftMargin = 0
        lp.rightMargin = 0
        root.addView(ball, lp)
        ball.bringToFront() // 悬浮球永远在最上层，优先级高于虚拟按键
        floatingBall = ball
        ballX = lp.leftMargin
        ballY = lp.topMargin
        // 悬浮球也要登记矩形，否则点它会被当成虚拟鼠标
        ball.post { runCatching { addWidgetRect(ball.left, ball.top, ball.width, ball.height) } }
        if (!(gs("showFloatingBall", true) as Boolean)) {
            ball.visibility = android.view.View.GONE
        }
        // 拖动 + 点击（短按=点击进控制中心，拖动=移动小球）
        var downX = 0f; var downY = 0f; var origX = 0; var origY = 0; var moved = false
        ball.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    val bl = v.layoutParams as FrameLayout.LayoutParams
                    origX = bl.leftMargin; origY = bl.topMargin
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (Math.abs(dx) > 24 || Math.abs(dy) > 24) moved = true
                    val bl = v.layoutParams as FrameLayout.LayoutParams
                    // 拖动时必须切成 TOP|START，否则 CENTER_HORIZONTAL 会忽略 leftMargin（拖不动）
                    bl.gravity = Gravity.TOP or Gravity.START
                    bl.leftMargin = origX + dx
                    bl.topMargin = origY + dy
                    v.layoutParams = bl
                    ballX = bl.leftMargin
                    ballY = bl.topMargin
                    followBallToOverlay()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        runCatching { showControlCenter() }
                            .onFailure {
                                toast("打开控制中心失败: ${it.message}")
                                runCatching {
                                    File("/sdcard/Download/FusionGL-Launcher/game-crash.txt")
                                        .appendText("\n[showControlCenter] ${android.util.Log.getStackTraceString(it)}\n")
                                }
                            }
                    }
                    true
                }
                else -> false
            }
        }
    }

    // ============ 控制中心（ZL2 风格双浮动面板） ============

    private var ccTab = 0
    private var inGameEditor: ControlEditorView? = null
    private val ccTabs = listOf("通用", "鼠标", "手柄", "触控", "陀螺仪")

    /** 设置内存缓存（避免频繁读盘） */
    private var settingsCache: org.json.JSONObject? = null
    private val settingsDirty = java.util.concurrent.atomic.AtomicBoolean(false)
    private val settingsWriter = Runnable { flushSettings() }

    private fun settingsObj(): org.json.JSONObject {
        settingsCache?.let { return it }
        val o = runCatching {
            org.json.JSONObject(File("/sdcard/MC实例/fusiongl_settings.json").readText())
        }.getOrElse { org.json.JSONObject() }
        settingsCache = o
        return o
    }

    private fun flushSettings() {
        if (!settingsDirty.getAndSet(false)) return
        runCatching {
            val f = File("/sdcard/MC实例/fusiongl_settings.json")
            f.parentFile?.mkdirs()
            f.writeText(settingsObj().toString())
        }
    }

    /** 读设置项（默认值） */
    private fun gs(key: String, def: Any): Any {
        val o = settingsObj()
        return when (def) {
            is Boolean -> o.optBoolean(key, def)
            is Int -> o.optInt(key, def)
            is Float -> o.optDouble(key, def.toDouble()).toFloat()
            else -> o.optString(key, def.toString())
        }
    }

    /** 写设置项（内存立即生效，落盘延迟 400ms 合并） */
    private fun ss(key: String, value: Any) {
        runCatching {
            settingsObj().put(key, value)
            settingsDirty.set(true)
            gestureHandler.removeCallbacks(settingsWriter)
            gestureHandler.postDelayed(settingsWriter, 400L)
        }
    }

    /**
     * 崩溃兜底：控制面板里的任何开关出问题都不该让游戏闪退。
     * 捕获后写日志 + toast，保持进程存活。
     */
    private fun installCrashGuard() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val stack = android.util.Log.getStackTraceString(e)
            runCatching {
                val f = File("/sdcard/Download/FusionGL-Launcher/game-crash.txt")
                f.parentFile?.mkdirs()
                f.appendText("\n===== ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())} [${t.name}] =====\n$stack\n")
            }
            runCatching {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching {
                        FglToast.show(this,
                            "控制面板出错: ${e.message ?: e.javaClass.simpleName}（已记录）", long = true)
                    }
                }
            }
            // UI 线程崩溃交回系统（否则界面状态已坏），子线程崩溃直接吞掉保住进程
            if (t === android.os.Looper.getMainLooper().thread) {
                prev?.uncaughtException(t, e)
            }
        }
    }

    /**
     * 重建虚拟按键层：切换布局 / 编辑保存后调用。
     * 光标和帧率浮层都挂在这一层里，重建后必须重新创建，否则会一起消失。
     */
    private fun rebuildVirtualKeyLayer() {
        runCatching {
            val old = virtualKeysLayer
            val parent = (old?.parent as? android.view.ViewGroup) ?: gameRoot
                ?: findViewById(android.R.id.content)
            // 摘掉旧层里的光标/浮层引用（它们会随旧层被移除）
            mouseCursorView = null
            fpsOverlay = null
            gestureAreaView = null
            if (old != null) parent.removeView(old)
            virtualKeysLayer = buildVirtualKeys()
            parent.addView(virtualKeysLayer, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            // 重新创建
            updateMouseCursor()
            updateFpsOverlay()
            cursorLog("virtual key layer rebuilt")
        }.onFailure { cursorLog("rebuildVirtualKeyLayer failed: ${it.message}") }
    }

    /**
     * 动态应用游戏窗口分辨率（百分比）。
     * 渲染缓冲按比例缩小（省性能），画面再放大填满屏幕（不留黑边）。
     * 注意：只在拖动结束后调用（防抖），否则每帧发 native 会卡。
     */
    private fun applyWindowScale(scalePct: Int) {
        runCatching {
            val pct = scalePct.coerceIn(25, 100)
            val vw = viewWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val vh = viewHeight.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            // 渲染缓冲按比例缩小（省性能），TextureView 本身保持全屏 MATCH_PARENT，
            // SurfaceTexture 的 buffer 变小后画面自动拉伸填满，不留黑边、不偏移。
            val w = (vw * pct / 100).coerceAtLeast(320)
            val h = (vh * pct / 100).coerceAtLeast(240)
            surfWidth = w
            surfHeight = h
            surfaceTextureRef?.setDefaultBufferSize(w, h)
            org.lwjgl.glfw.CallbackBridge.windowWidth = w
            org.lwjgl.glfw.CallbackBridge.windowHeight = h
            org.lwjgl.glfw.CallbackBridge.nativeSendScreenSize(w, h)
            // 通知 SDL 同步窗口尺寸
            runCatching {
                com.fusiongl.shell.sdl.SdlBridge.syncResolution(w, h)
            }
            // 关键：绝不能缩放 TextureView 本身（scaleX/scaleY），那会让 View 偏移、留黑边
            textureView?.scaleX = 1f
            textureView?.scaleY = 1f
            trace("window scale applied: ${w}x$h ($pct%), buffer=${w}x${h}, view fullscreen")
            cursorLog("RESOLUTION set ${pct}% buffer=${w}x${h} view=${vw}x${vh}")
        }.onFailure { cursorLog("applyWindowScale failed: ${it.message}") }
    }

    /** 分辨率滑块防抖：拖动过程中不应用，停手 400ms 后才生效 */
    private var scaleDebounceR: Runnable? = null

    private fun applyWindowScaleDebounced(scalePct: Int) {
        scaleDebounceR?.let { gestureHandler.removeCallbacks(it) }
        val r = Runnable {
            applyWindowScale(scalePct)
            runOnUiThread { toast("分辨率: ${scalePct}%") }
        }
        scaleDebounceR = r
        gestureHandler.postDelayed(r, 400L)
    }

    /** 确保 /sdcard/FGL/control/default.json 存在（不依赖启动器页面是否走过） */
    private fun ensureDefaultLayoutHere() {
        val dir = EditableLayout.DIR.apply { mkdirs() }
        val target = File(dir, "default.json")
        if (target.isFile && target.length() > 100) return
        assets.open("default_layout.json").use { ins ->
            target.outputStream().use { out -> ins.copyTo(out) }
        }
        trace("default layout released: ${target.length()} bytes")
    }

    /** 从设置初始化所有控制字段（否则重启游戏后设置丢失） */
    private fun initControlSettings() {
        // 配置迁移：v0 → v1。早期版本 mouseMode 默认 0（关闭），导致看不到光标。
        // 升级后强制迁到「滑动控制」，用户后续仍可在控制中心改。
        val cfgVer = gs("cfgVersion", 0) as Int
        if (cfgVer < 1) {
            ss("mouseMode", 1)
            ss("cfgVersion", 1)
        }
        // 光标初始位置：优先取游戏侧真实鼠标位置（否则相对滑动会跳变），失败退回屏幕中心
        if (vMouseX <= 0f || vMouseY <= 0f) {
            val real = runCatching {
                val mx = org.lwjgl.glfw.CallbackBridge.mouseX
                val my = org.lwjgl.glfw.CallbackBridge.mouseY
                if (mx > 0f && my > 0f) mx to my else null
            }.getOrNull()
            if (real != null) {
                vMouseX = real.first; vMouseY = real.second
            } else {
                vMouseX = resources.displayMetrics.widthPixels / 2f
                vMouseY = resources.displayMetrics.heightPixels / 2f
            }
        }
        mouseMode = gs("mouseMode", 1) as Int
        mouseSensitivity = (gs("mouseSensitivity", 150) as Int) / 100f
        gestureEnabled = gs("gestureEnabled", true) as Boolean
        gestureDelayMs = (gs("gestureDelay", 300) as Int).toLong()
        // 快捷栏范围：进游戏直接显示，不依赖手势开关/自定义
        gestureHandler.postDelayed({ showGestureAreaHint() }, 300L)
        panelAlpha = (gs("layoutAlpha", 60) as Int) / 100f
        virtualKeysLayer?.alpha = panelAlpha
        // 光标大小/隐藏
        mouseCursorSize = (gs("cursorSize", 10) as Int).coerceIn(6, 96)
        hideMouseCursor = gs("hideMouseCursor", false) as Boolean
        // 阻止触摸区域
        blockTouchMode = gs("blockTouchMode", 0) as Int
        // 陀螺仪
        if (gs("gyroEnabled", false) as Boolean) startGyro()
        // 最高刷新率
        if (gs("requestMaxRefresh", true) as Boolean) requestMaxRefreshRate()
        updateMouseButtons()
        // 光标初始放屏幕中心，避免停在 (0,0) 看不见
        if (vMouseX == 0f && vMouseY == 0f) {
            vMouseX = resources.displayMetrics.widthPixels / 2f
            vMouseY = resources.displayMetrics.heightPixels / 2f
        }
        updateMouseCursor()
    }

    /**
     * 请求最高刷新率：遍历设备支持的显示模式，切到刷新率最高的那个。
     * OPPO 等机型默认可能锁 60Hz，必须显式指定 preferredDisplayModeId 才会上高刷。
     */
    private fun requestMaxRefreshRate() {
        runCatching {
            val d = if (android.os.Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay
            val modes = d?.supportedModes
            if (modes.isNullOrEmpty()) return@runCatching
            val maxMode = modes.maxByOrNull { it.refreshRate } ?: return@runCatching
            val lp = window.attributes
            lp.preferredDisplayModeId = maxMode.modeId
            lp.preferredRefreshRate = maxMode.refreshRate
            window.attributes = lp
            trace("max refresh: ${maxMode.refreshRate}Hz (modeId=${maxMode.modeId}, ${maxMode.physicalWidth}x${maxMode.physicalHeight})")
            cursorLog("refresh modes=${modes.joinToString { "${it.refreshRate}Hz" }} -> 选 ${maxMode.refreshRate}Hz")
        }.onFailure { cursorLog("requestMaxRefreshRate failed: ${it.message}") }
    }

    // ===== 虚拟鼠标光标 =====
    private var mouseCursorSize = 13
    /** 虚拟鼠标坐标（本地跟踪，不依赖 CallbackBridge 静态字段） */
    private var vMouseX = 0f
    private var vMouseY = 0f
    private var cursorToastShown = false
    private var mouseLongPressR: Runnable? = null
    private var hideMouseCursor = false
    private var mouseCursorView: CursorRenderer? = null
    private var gameRoot: FrameLayout? = null
    private var textureView: TextureView? = null
    /** TextureView 原始尺寸（触摸事件坐标的基准，不能用 displayMetrics：后者不含导航栏） */
    private var viewWidth = 0
    private var viewHeight = 0

    /** 显示/更新虚拟鼠标光标（跟随 CallbackBridge.mouseX/mouseY） */
    private fun updateMouseCursor() {
        // 光标显示：只要模式开启就创建（游戏内由 grabbing 强制隐藏，游戏外显示）。
        // hideMouseCursor 只作为"全局隐藏"的可选项，默认关。
        val show = mouseMode > 0 && !hideMouseCursor
        cursorLog("updateMouseCursor: mouseMode=$mouseMode hideMouseCursor=$hideMouseCursor show=$show size=$mouseCursorSize")
        if (!show) {
            mouseCursorView?.visibility = android.view.View.GONE
            return
        }
        runCatching {
            val dens = resources.displayMetrics.density
            val style = readCursorStyle()
            val dp = style.sizeDp
            val size = (dp * dens).toInt().coerceAtLeast((16 * dens).toInt())
            val v = mouseCursorView ?: CursorRenderer(this).apply {
                applyStyle(
                    style.shape, style.sizeDp, style.fill, style.border,
                    style.borderWidth, style.alpha, style.image
                )
                // 加到虚拟按键层（与按键同一层，已验证能显示）；
                // 加到 root/content 会被 TextureView 盖住（实测看不到）。
                val root: android.view.ViewGroup = virtualKeysLayer
                    ?: gameRoot
                    ?: findViewById<android.view.ViewGroup>(android.R.id.content)
                val ratio = aspectRatio().coerceIn(0.2f, 3f)
                val cw = (size * ratio).toInt().coerceAtLeast((8 * dens).toInt())
                val lp = FrameLayout.LayoutParams(cw, size)
                lp.leftMargin = vMouseX.toInt()
                lp.topMargin = vMouseY.toInt()
                root.addView(this, lp)
                bringToFront()
                mouseCursorView = this
                cursorLog("cursor view added: size=${size}px at (${lp.leftMargin},${lp.topMargin})")

                // 用 Choreographer 跟随屏幕刷新率（185Hz 屏即 185fps），
                // 比 postDelayed 定时更准，也不会在掉帧时堆积任务。
                val choreographer = android.view.Choreographer.getInstance()
                val updater = object : android.view.Choreographer.FrameCallback {
                    override fun doFrame(frameTimeNanos: Long) {
                        if (destroyed) return // 退出后彻底停止，不再 post，避免持有 Activity
                        var nextFrame = true
                        runCatching {
                            val cv = mouseCursorView ?: run {
                                nextFrame = false
                                return@runCatching
                            }
                            // 游戏内鼠标被捕获（准心显示）时，隐藏光标——真实鼠标此时也不显示
                            val grabbing = runCatching { CallbackBridge.isGrabbing() }.getOrDefault(false)
                            // 游戏内→游戏外（背包/工作台/炼药锅/模组界面等任意释放鼠标的界面）：
                            // 真正调用 native 把游戏侧鼠标发到窗口中心，
                            // 这样光标图标和游戏真实鼠标位置一致，直接能操作 GUI。
                            if (lastGrabbing && !grabbing) {
                                val cx = (CallbackBridge.windowWidth / 2).toFloat()
                                val cy = (CallbackBridge.windowHeight / 2).toFloat()
                                runCatching { CallbackBridge.sendCursorPos(cx, cy) }
                                vMouseX = viewWidth / 2f
                                vMouseY = viewHeight / 2f
                                cursorLog("GUI OPEN: cursor sent to center ($cx,$cy)")
                            }
                            // 鼠标捕获状态变化 = 进/出游戏世界。
                            // 按键的 in_game / in_menu 可见性按这个状态切换。
                            if (lastGrabbing != grabbing) {
                                runCatching { virtualKeysLayerRef?.updateInGame(grabbing) }
                            }
                            lastGrabbing = grabbing
                            // 游戏内（鼠标被捕获/准心显示）绝对不显示光标；
                            // 游戏外（背包、主菜单、设置、模组页面）一律显示。
                            if (grabbing) {
                                if (cv.visibility != android.view.View.GONE) {
                                    cv.visibility = android.view.View.GONE
                                    cursorLog("cursor hidden (grabbing=true, in-game)")
                                }
                                return@runCatching
                            }
                            if (cv.visibility != android.view.View.VISIBLE) {
                                cv.visibility = android.view.View.VISIBLE
                                cursorLog("cursor shown (grabbing=false, menu/gui)")
                            }
                            val s2 = cv.layoutParams as FrameLayout.LayoutParams
                            val (hx, hy) = cv.hotspot()
                            val sw = viewWidth.toFloat().let { if (it > 0f) it else resources.displayMetrics.widthPixels.toFloat() }
                            val sh = viewHeight.toFloat().let { if (it > 0f) it else resources.displayMetrics.heightPixels.toFloat() }
                            // 用游戏侧真实鼠标坐标反算回屏幕位置：
                            // 这样"光标画在哪"严格等于"游戏里鼠标在哪"，缩放分辨率也不会偏
                            val gw = CallbackBridge.windowWidth.toFloat().let { if (it > 0f) it else sw }
                            val gh = CallbackBridge.windowHeight.toFloat().let { if (it > 0f) it else sh }
                            // 游戏外：用我们自己的位置（游戏侧 mouseX 在转视角后会被 SDL 重置到中心，
                            // 直接读它会导致光标跳到屏幕中央，还得手动拖回来）
                            // 游戏外：直接用游戏侧真实鼠标位置。游戏内转视角时我们已把
                            // 游戏侧坐标拉回中心，所以切到游戏外时光标正好在屏幕中心，
                            // 可以直接操作 GUI，不用从边缘拖回来。
                            val dispX = CallbackBridge.mouseX / gw * sw
                            val dispY = CallbackBridge.mouseY / gh * sh
                            // 诊断：每 500ms 记录一次坐标，用于定位"光标位置与实际不一致"
                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastCursorLogMs > 500L) {
                                lastCursorLogMs = nowMs
                                cursorLog("cursor: vMouse=(${vMouseX.toInt()},${vMouseY.toInt()}) " +
                                    "game=(${CallbackBridge.mouseX.toInt()},${CallbackBridge.mouseY.toInt()}) " +
                                    "win=(${gw.toInt()}x${gh.toInt()}) screen=(${sw.toInt()}x${sh.toInt()}) " +
                                    "disp=(${dispX.toInt()},${dispY.toInt()})")
                            }
                            s2.leftMargin = (dispX - cv.width * hx).toInt().coerceIn(0, (sw.toInt() - cv.width).coerceAtLeast(0))
                            s2.topMargin = (dispY - cv.height * hy).toInt().coerceIn(0, (sh.toInt() - cv.height).coerceAtLeast(0))
                            cv.layoutParams = s2
                        }
                        if (nextFrame && !destroyed) {
                            runCatching { choreographer.postFrameCallback(this) }
                        }
                    }
                }
                choreographer.postFrameCallback(updater)
            }
            (v as? CursorRenderer)?.apply {
                applyStyle(style.shape, style.sizeDp, style.fill, style.border,
                    style.borderWidth, style.alpha, style.image)
            }
            v.visibility = android.view.View.VISIBLE
            val cr = v as CursorRenderer
            val ratio2 = cr.aspectRatio().coerceIn(0.2f, 3f)
            val cw2 = (size * ratio2).toInt().coerceAtLeast((8 * dens).toInt())
            val lp2 = FrameLayout.LayoutParams(cw2, size)
            val (hx0, hy0) = cr.hotspot()
            lp2.leftMargin = (vMouseX - cw2 * hx0).toInt()
            lp2.topMargin = (vMouseY - size * hy0).toInt()
            v.layoutParams = lp2
            v.bringToFront()
            cursorLog("cursor sized: dp=$dp px=${cw2}x$size  view=${v.width}x${v.height}")
            if (!cursorToastShown) {
                cursorToastShown = true
                toast("虚拟鼠标光标已显示（${dp}dp）")
            }
        }.onFailure {
            cursorLog("cursor FAILED: ${android.util.Log.getStackTraceString(it)}")
            if (!cursorToastShown) {
                cursorToastShown = true
                toast("光标创建失败: ${it.message}")
            }
        }
    }

    /** 光标皮肤配置 */
    private data class CursorStyle(
        val shape: String, val sizeDp: Int, val fill: String,
        val border: String, val borderWidth: Int, val alpha: Int, val image: String
    )

    private fun readCursorStyle(): CursorStyle = CursorStyle(
        shape = gs("cursorShape", "Win11") as String,
        sizeDp = (gs("cursorSize", 10) as Int).coerceIn(6, 96),
        fill = gs("cursorFill", "#FFFFFF") as String,
        border = gs("cursorBorder", "#000000") as String,
        borderWidth = (gs("cursorBorderWidth", 3) as Int).coerceIn(0, 12),
        alpha = (gs("cursorAlpha", 100) as Int).coerceIn(10, 100),
        image = gs("cursorImage", "") as String,
    )

    /** 光标相关日志（排查用） */
    private fun cursorLog(msg: String) {
        runCatching {
            val f = File("/sdcard/Download/FusionGL-Launcher/cursor.log")
            f.parentFile?.mkdirs()
            f.appendText("${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())} $msg\n")
        }
    }

    // ===== 阻止触摸虚拟鼠标输入（半边屏蔽） =====
    private var blockTouchMode = 0

    private fun isTouchBlocked(x: Float): Boolean {
        val w = resources.displayMetrics.widthPixels
        return when (blockTouchMode) {
            1 -> x < w / 2f   // 阻止左半屏
            2 -> x > w / 2f   // 阻止右半屏
            else -> false
        }
    }

    // ===== 陀螺仪 =====
    private var gyroListener: android.hardware.SensorEventListener? = null

    private fun startGyro() {
        if (gyroListener != null) return
        runCatching {
            val sm = getSystemService(android.content.Context.SENSOR_SERVICE) as android.hardware.SensorManager
            val gyro = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE) ?: return
            val sens = (gs("gyroSensitivity", 100) as Int) / 100f
            val invX = gs("gyroInvertX", false) as Boolean
            val invY = gs("gyroInvertY", false) as Boolean
            var ax = 0f; var ay = 0f
            val l = object : android.hardware.SensorEventListener {
                // 平滑窗口缓冲
                val smoothBuf = ArrayDeque<FloatArray>()
                val smoothOn = gs("gyroSmooth", true) as Boolean
                val smoothWin = (gs("gyroSmoothWindow", 2) as Int).coerceIn(1, 10)
                override fun onSensorChanged(e: android.hardware.SensorEvent) {
                    // 陀螺仪角速度 → 视角增量
                    var rx = e.values[0]
                    var ry = e.values[1]
                    if (smoothOn) {
                        smoothBuf.addLast(floatArrayOf(rx, ry))
                        while (smoothBuf.size > smoothWin) smoothBuf.removeFirst()
                        var sx = 0f; var sy = 0f
                        smoothBuf.forEach { sx += it[0]; sy += it[1] }
                        rx = sx / smoothBuf.size
                        ry = sy / smoothBuf.size
                    }
                    ax += rx
                    ay += ry
                    val dx = ax * sens * 8f * (if (invX) -1 else 1)
                    val dy = ay * sens * 8f * (if (invY) -1 else 1)
                    if (kotlin.math.abs(dx) > 0.01f || kotlin.math.abs(dy) > 0.01f) {
                        vMouseX += dx
                        vMouseY += dy
                        runCatching {
                            sendCursorScaled(vMouseX, vMouseY)
                        }
                    }
                    ax = 0f; ay = 0f
                }
                override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
            }
            sm.registerListener(l, gyro, (gs("gyroSampleRate", 16) as Int) * 1000)
            gyroListener = l
            toast("陀螺仪已启用")
        }
    }

    private fun stopGyro() {
        runCatching {
            val sm = getSystemService(android.content.Context.SENSOR_SERVICE) as android.hardware.SensorManager
            gyroListener?.let { sm.unregisterListener(it) }
        }
        gyroListener = null
    }

    /** 打开控制中心：左设置面板 + 右游戏菜单，浮在画面上，点空白关闭 */
    private fun showControlCenter() {
        // 注意：virtualButtonHost 就是整个 ControlLayerView，
        // 不能隐藏它 —— 否则光标/帧率浮层/快捷栏会一起消失。
        // 只隐藏控件按钮，保留光标/浮层/快捷栏
        (virtualKeysLayer as? ControlLayerView)?.setWidgetsVisible(false)
        controlCenter?.let { it.visibility = android.view.View.VISIBLE; return }
        val dens = resources.displayMetrics.density
        fun d(v: Number) = (v.toFloat() * dens).toInt()

        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#99000000"))
            setPadding(d(10), d(10), d(10), d(10))
            isClickable = true
            setOnClickListener { hideControlCenter() }
        }

        // ===== 左面板：控制设置 =====
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 20 * dens
                setColor(Color.parseColor("#F20E2130"))
                setStroke(d(1.5), Color.parseColor("#4435D0C0"))
            }
            setPadding(d(12), d(12), d(12), d(10))
            isClickable = true
        }
        // tab 行
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, d(8))
        }
        ccTabs.forEachIndexed { i, name ->
            val active = i == ccTab
            tabRow.addView(TextView(this).apply {
                text = name
                textSize = 11.5f
                gravity = Gravity.CENTER
                setTextColor(if (active) Color.parseColor("#04121E") else Color.parseColor("#AA9FC4D8"))
                setPadding(d(6), d(7), d(6), d(7))
                background = GradientDrawable().apply {
                    cornerRadius = 10 * dens
                    if (active) setColor(Color.parseColor("#35D0C0"))
                }
                setOnClickListener { ccTab = i; rebuildControlCenter() }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        left.addView(tabRow)

        val leftScroll = ScrollView(this)
        val leftBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        leftScroll.addView(leftBody)
        left.addView(leftScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // 底部动作
        val leftActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, d(8), 0, 0)
        }
        fun miniBtn(label: String, onClick: () -> Unit) {
            leftActions.addView(TextView(this).apply {
                text = label
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setPadding(d(6), d(8), d(6), d(8))
                background = GradientDrawable().apply {
                    cornerRadius = 10 * dens
                    setColor(Color.parseColor("#1AFFFFFF"))
                }
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        miniBtn("ESC") { hideControlCenter(); sendKey(256, true); sendKey(256, false) }
        miniBtn("输入法") { hideControlCenter(); showSoftKeyboard() }
        miniBtn("换布局") { hideControlCenter(); pickLayoutInGame() }
        miniBtn("编辑布局") { hideControlCenter(); openLayoutEditorInGame() }
        miniBtn("清内存") {
            // 游戏内清理：只释放堆 + 清旧日志/崩溃报告。
            // gameRunning=true → 不碰 cacheDir（LWJGL 解压路径）和 LWJGL 版本目录，
            // 否则运行中的 native 会被删掉。
            Thread {
                val r = runCatching {
                    MemoryCleaner.cleanSystemMemory(this) { trace(it) }
                }.getOrNull()
                runOnUiThread {
                    toast(if (r != null) "已清理 · ${MemoryCleaner.summary(r)}" else "清理失败")
                }
            }.start()
        }
        left.addView(leftActions)

        // 内容构建器
        fun section(title: String) {
            leftBody.addView(TextView(this).apply {
                text = title
                textSize = 11f
                setTextColor(Color.parseColor("#8835D0C0"))
                setPadding(d(2), d(9), 0, d(4))
            })
        }
        fun cardRow(block: LinearLayout.() -> Unit) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(d(10), d(7), d(10), d(7))
                background = GradientDrawable().apply {
                    cornerRadius = 12 * dens
                    setColor(Color.parseColor("#14FFFFFF"))
                }
                block()
            }
            leftBody.addView(c, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = d(5) })
        }
        fun toggle(key: String, label: String, def: Boolean = false) {
            val on = gs(key, def) as Boolean
            cardRow {
                val r = LinearLayout(this@GameActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                r.addView(TextView(this@GameActivity).apply {
                    text = label
                    textSize = 12.5f
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                r.addView(TextView(this@GameActivity).apply {
                    text = if (on) "开" else "关"
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(if (on) Color.parseColor("#04121E") else Color.WHITE)
                    setPadding(d(12), d(5), d(12), d(5))
                    background = GradientDrawable().apply {
                        cornerRadius = 12 * dens
                        setColor(if (on) Color.parseColor("#35D0C0") else Color.parseColor("#33FFFFFF"))
                    }
                    setOnClickListener {
                        ss(key, !on)
                        when (key) {
                            "showMemOverlay", "showFpsOverlay" -> updateFpsOverlay()
                            "gestureEnabled" -> {
                                gestureEnabled = !on
                                if (gestureEnabled && controlCenter?.visibility == android.view.View.VISIBLE) {
                                    showGestureAreaHint()
                                } else if (!gestureEnabled) {
                                    hotbarView?.visibility = android.view.View.GONE
                                }
                            }
                            "imeMagnifierEnabled" -> {
                                // 关掉时立即隐藏放大镜；开启后下次呼出输入法生效
                                if (!on) inputMagnifier?.visibility = android.view.View.GONE
                            }
                            "hideMouseCursor" -> { hideMouseCursor = !on; updateMouseCursor() }
                            "gyroEnabled" -> if (!on) startGyro() else stopGyro()
                            "mouseMode" -> updateMouseButtons()
                            "showFloatingBall" -> {
                                floatingBall?.visibility = if (on) android.view.View.GONE else android.view.View.VISIBLE
                                if (on && (gs("hideOverlayWithBall", false) as Boolean)) {
                                    fpsOverlay?.visibility = android.view.View.GONE
                                } else {
                                    updateFpsOverlay()
                                }
                            }
                            "hideOverlayWithBall" -> {
                                if (!(gs("showFloatingBall", true) as Boolean)) {
                                    fpsOverlay?.visibility = if (on) android.view.View.GONE else android.view.View.VISIBLE
                                }
                            }
                        }
                        rebuildControlCenter()
                    }
                })
                addView(r)
            }
        }
        fun slider(key: String, label: String, def: Int, min: Int, max: Int, suffix: String = "%", onChange: ((Int) -> Unit)? = null) {
            val cur = gs(key, def) as Int
            cardRow {
                val r = LinearLayout(this@GameActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                r.addView(TextView(this@GameActivity).apply {
                    text = label
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                r.addView(TextView(this@GameActivity).apply {
                    text = "$cur$suffix"
                    textSize = 12f
                    setTextColor(Color.parseColor("#35D0C0"))
                })
                addView(r)
                // U6 修复：系统 SeekBar → 自绘深色 FglSlider
                addView(FglSlider(this@GameActivity).apply {
                    this.max = max - min
                    progress = (cur - min).coerceIn(0, max - min)
                    onProgressChanged = { p ->
                        val v = min + p
                        ((parent as? LinearLayout)?.getChildAt(0) as? LinearLayout)?.let { row ->
                            (row.getChildAt(1) as? TextView)?.text = "$v$suffix"
                        }
                        onChange?.invoke(v)
                    }
                    onProgressCommitted = { p ->
                        val v = min + p
                        ss(key, v)
                        onChange?.invoke(v)
                    }
                })
            }
        }
        fun radio(key: String, label: String, def: Int, options: List<String>, onChange: ((Int) -> Unit)? = null) {
            val cur = gs(key, def) as Int
            cardRow {
                addView(TextView(this@GameActivity).apply {
                    text = label
                    textSize = 12f
                    setTextColor(Color.WHITE)
                })
                val r = LinearLayout(this@GameActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, d(4), 0, 0)
                }
                options.forEachIndexed { i, name ->
                    r.addView(TextView(this@GameActivity).apply {
                        text = name
                        textSize = 10.5f
                        gravity = Gravity.CENTER
                        setTextColor(if (i == cur) Color.parseColor("#04121E") else Color.WHITE)
                        setPadding(d(4), d(6), d(4), d(6))
                        background = GradientDrawable().apply {
                            cornerRadius = 10 * dens
                            setColor(if (i == cur) Color.parseColor("#35D0C0") else Color.parseColor("#1AFFFFFF"))
                        }
                        setOnClickListener {
                            ss(key, i)
                            onChange?.invoke(i)
                            rebuildControlCenter()
                        }
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                }
                addView(r)
            }
        }

        when (ccTab) {
            0 -> { // 通用
                section("悬浮球")
                toggle("showFloatingBall", "显示悬浮球", true)
                if (!(gs("showFloatingBall", true) as Boolean)) {
                    toggle("hideOverlayWithBall", "隐藏小球时同时隐藏帧率/内存", false)
                }
                section("显示")
                toggle("showMemOverlay", "内存显示", true)
                toggle("showFpsOverlay", "帧率显示", true)
                radio("fpsMode", "帧率显示模式", 0, listOf("数字", "图表"))
                slider("menuOpacity", "菜单悬浮窗不透明度", 90, 20, 100)
                section("性能")
                toggle("requestMaxRefresh", "请求最高刷新率", true)
                section("画面")
                radio("resRule", "分辨率规则", 0, listOf("百分比", "绝对值"))
                slider("windowScale", "游戏窗口分辨率", 100, 50, 200) { v ->
                    applyWindowScaleDebounced(v)
                }
                section("控制布局")
                slider("layoutAlpha", "控制布局不透明度", 60, 10, 100) { v ->
                    virtualKeysLayer?.alpha = v / 100f
                }
            }
            1 -> { // 鼠标
                section("虚拟鼠标")
                radio("mouseMode", "控制模式", 1, listOf("关闭", "滑动控制", "点击控制")) { i ->
                    mouseMode = i
                    updateMouseButtons()
                    updateMouseCursor()
                }
                // ===== 光标皮肤（为美化包预留：形状/大小/颜色/自定义图片） =====
                cardRow {
                    addView(TextView(this@GameActivity).apply {
                        text = "光标形状"
                        textSize = 12f
                        setTextColor(Color.WHITE)
                    })
                    val r = LinearLayout(this@GameActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, d(4), 0, 0)
                    }
                    val curShape = gs("cursorShape", "Win11") as String
                    CursorRenderer.SHAPES.forEach { name ->
                        r.addView(TextView(this@GameActivity).apply {
                            text = name
                            textSize = 9.5f
                            gravity = Gravity.CENTER
                            setTextColor(if (curShape == name) Color.parseColor("#04121E") else Color.WHITE)
                            setPadding(d(2), d(6), d(2), d(6))
                            background = GradientDrawable().apply {
                                cornerRadius = 8 * dens
                                setColor(if (curShape == name) Color.parseColor("#35D0C0")
                                    else Color.parseColor("#1AFFFFFF"))
                            }
                            setOnClickListener {
                                ss("cursorShape", name)
                                ss("cursorImage", "") // 换内置形状时清掉自定义图
                                updateMouseCursor()
                                rebuildControlCenter()
                            }
                        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    }
                    addView(r)
                }
                // 实时预览（改形状/颜色/大小时立刻能看到效果）
                cardRow {
                    addView(TextView(this@GameActivity).apply {
                        text = "预览"
                        textSize = 12f
                        setTextColor(Color.WHITE)
                    })
                    val st = readCursorStyle()
                    val pv = CursorRenderer(this@GameActivity).apply {
                        applyStyle(st.shape, st.sizeDp, st.fill, st.border,
                            st.borderWidth, st.alpha, st.image)
                    }
                    val pw = d(64 * pv.aspectRatio().coerceIn(0.2f, 3f))
                    val lp = LinearLayout.LayoutParams(pw, d(64)).apply { setMargins(0, d(4), 0, 0) }
                    addView(pv, lp)
                }
                slider("cursorSize", "光标大小", 10, 6, 96, "dp") { v ->
                    mouseCursorSize = v
                    updateMouseCursor()
                }
                cardRow {
                    addView(TextView(this@GameActivity).apply {
                        text = "光标颜色"
                        textSize = 12f
                        setTextColor(Color.WHITE)
                    })
                    val r = LinearLayout(this@GameActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, d(4), 0, 0)
                    }
                    val curFill = gs("cursorFill", "#FFFFFF") as String
                    listOf("#FFFFFF", "#35D0C0", "#FFD75E", "#FF7B7B", "#8FD0FF", "#000000").forEach { hex ->
                        r.addView(TextView(this@GameActivity).apply {
                            text = ""
                            setBackgroundColor(runCatching { Color.parseColor(hex) }.getOrDefault(Color.WHITE))
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(runCatching { Color.parseColor(hex) }.getOrDefault(Color.WHITE))
                                if (curFill == hex) setStroke(d(3), Color.parseColor("#35D0C0"))
                            }
                            setOnClickListener {
                                ss("cursorFill", hex)
                                updateMouseCursor()
                                rebuildControlCenter()
                            }
                        }, LinearLayout.LayoutParams(d(26), d(26)).apply {
                            setMargins(d(3), 0, d(3), 0)
                        })
                    }
                    addView(r)
                }
                slider("cursorBorderWidth", "光标边框粗细", 3, 0, 12, "dp") {
                    updateMouseCursor()
                }
                slider("cursorAlpha", "光标不透明度", 100, 10, 100) {
                    updateMouseCursor()
                }
                // 自定义图片（美化包）：把 PNG/WebP 丢进 /sdcard/FGL/cursor/
                cardRow {
                    val imgs = CursorRenderer.listImages()
                    addView(TextView(this@GameActivity).apply {
                        text = if (imgs.isEmpty()) "自定义光标图（把 PNG 放到 FGL/cursor/）"
                        else "自定义光标图（${imgs.size} 个可用）"
                        textSize = 12f
                        setTextColor(Color.WHITE)
                    })
                    val curImg = gs("cursorImage", "") as String
                    if (imgs.isNotEmpty()) {
                        addView(TextView(this@GameActivity).apply {
                            text = if (curImg.isBlank()) "点这里选择" else "当前: ${File(curImg).name}（点这里换）"
                            textSize = 11f
                            setTextColor(Color.parseColor("#35D0C0"))
                            setPadding(0, d(4), 0, 0)
                            setOnClickListener {
                                val items = imgs.map { it.name }.toMutableList()
                                items.add(0, "不用图片（用内置形状）")
                                // U1 修复：系统白底弹窗 → 自绘深色 FglDialog
                                val cd = FglDialog.create(this@GameActivity)
                                cd.title("选择光标图片")
                                cd.listItems(items, onPick = { w ->
                                    ss("cursorImage", if (w == 0) "" else imgs[w - 1].absolutePath)
                                    updateMouseCursor()
                                    rebuildControlCenter()
                                })
                                cd.show()
                            }
                        })
                    }
                }
                slider("mouseSensitivity", "虚拟鼠标灵敏度", 150, 30, 400) { v ->
                    mouseSensitivity = v / 100f
                }
                slider("mouseCaptureSens", "捕获鼠标滑动灵敏度", 100, 30, 400)
                slider("mouseLongPress", "长按触发延迟", 300, 100, 1500, "ms")
                toggle("touchpadMode", "触控板式操作")
                radio("blockTouchMode", "阻止触摸虚拟鼠标输入", 0, listOf("关闭", "阻止左半屏", "阻止右半屏")) { i ->
                    blockTouchMode = i
                }
                toggle("hideMouseCursor", "隐藏虚拟鼠标", hideMouseCursor)
                toggle("hideCursorWhenGrabbing", "游戏内(准心)时隐藏光标", false)
            }
            2 -> { // 手柄
                section("手柄")
                toggle("gamepadEnabled", "手柄控制", true)
                radio("gamepadMode", "输入模式", 0, listOf("映射(虚拟按键)", "直通(SDL)"))
                section("手感")
                slider("gamepadDeadZone", "死区缩放", 100, 0, 200)
                slider("gamepadPointerSens", "摇杆指针灵敏度", 100, 20, 400)
                slider("gamepadViewSens", "摇杆视角灵敏度", 100, 20, 400)
                section("映射")
                cardRow {
                    addView(TextView(this@GameActivity).apply {
                        text = "手柄按键映射: ABXY/肩键/十字键已内置\n（自定义映射后续版本支持）"
                        textSize = 11f
                        setTextColor(Color.parseColor("#AA9FC4D8"))
                    })
                }
            }
            3 -> { // 触控
                section("输入法")
                toggle("imeMagnifierEnabled", "输入放大镜", true)
                section("手势控制")
                toggle("gestureEnabled", "手势控制", gestureEnabled)
                radio("gestureClickType", "点击触发的操作类型", 1, listOf("左键", "右键"))
                radio("gestureLongType", "长按触发的操作类型", 0, listOf("左键", "右键"))
                slider("gestureDelay", "手势长按触发延迟", 300, 100, 1500, "ms") { v ->
                    gestureDelayMs = v.toLong()
                }
                section("快捷栏")
                radio("hotbarRule", "快捷栏定位规则", 0, listOf("自适应", "自定义")) { _ ->
                    showGestureAreaHint()
                }
                slider("hotbarWidth", "快捷栏宽度", 50, 10, 100) { _ ->
                    hotbarDebugShowing = true
                    showGestureAreaHint()
                }
                slider("hotbarHeight", "快捷栏高度", 10, 5, 30) { _ ->
                    hotbarDebugShowing = true
                    showGestureAreaHint()
                }
                // 快捷栏独立透明度（不进全局透明度系统）；默认 0 = 完全透明但可点击
                slider("hotbarAlpha", "快捷栏可见度(独立)", 0, 0, 100) { v ->
                    runCatching {
                        hotbarView?.setHotbarAlpha(v)
                        // 调这个滑块时也临时显示，方便看到效果
                        hotbarView?.setForceVisible(v > 0)
                    }
                }
                cardRow {
                    addView(TextView(this@GameActivity).apply {
                        text = "绿色框 = 手势区（横向居中、纵向贴底），调参数时常驻显示"
                        textSize = 10.5f
                        setTextColor(Color.parseColor("#8835D0C0"))
                    })
                }
                toggle("doubleClickSwap", "双击与副手交换物品", true)
                toggle("longPressDrop", "长按丢弃所选物品", true)
            }
            4 -> { // 陀螺仪
                section("陀螺仪")
                toggle("gyroEnabled", "陀螺仪控制")
                slider("gyroSensitivity", "陀螺仪控制灵敏度", 100, 10, 400)
                slider("gyroSampleRate", "陀螺仪采样率", 16, 4, 100, "ms")
                toggle("gyroSmooth", "陀螺仪数值平滑", true)
                slider("gyroSmoothWindow", "平滑处理窗口大小", 2, 1, 10, "")
                toggle("gyroInvertX", "反转 X 轴")
                toggle("gyroInvertY", "反转 Y 轴")
            }
        }

        // ===== 右面板：游戏菜单 =====
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 20 * dens
                setColor(Color.parseColor("#F20E2130"))
                setStroke(d(1.5), Color.parseColor("#4435D0C0"))
            }
            setPadding(d(12), d(12), d(12), d(12))
            isClickable = true
        }
        right.addView(TextView(this).apply {
            text = "游戏菜单"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, d(10))
        })
        val rightScroll = ScrollView(this)
        val rightBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rightScroll.addView(rightBody)
        right.addView(rightScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        fun menuItem(label: String, value: String = "", onClick: () -> Unit) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(d(10), d(11), d(10), d(11))
                background = GradientDrawable().apply {
                    cornerRadius = 12 * dens
                    setColor(Color.parseColor("#14FFFFFF"))
                }
                setOnClickListener { onClick() }
            }
            r.addView(TextView(this).apply {
                text = label
                textSize = 12.5f
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (value.isNotEmpty()) r.addView(TextView(this).apply {
                text = value
                textSize = 11.5f
                setTextColor(Color.parseColor("#35D0C0"))
            })
            rightBody.addView(r, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = d(5) })
        }
        menuItem("内存显示", if (gs("showMemOverlay", true) as Boolean) "开" else "关") {
            ss("showMemOverlay", !(gs("showMemOverlay", true) as Boolean)); updateFpsOverlay(); rebuildControlCenter()
        }
        menuItem("请求最高刷新率", if (gs("requestMaxRefresh", true) as Boolean) "开" else "关") {
            ss("requestMaxRefresh", !(gs("requestMaxRefresh", true) as Boolean)); rebuildControlCenter()
        }
        menuItem("帧率显示", if (gs("showFpsOverlay", true) as Boolean) "开" else "关") {
            ss("showFpsOverlay", !(gs("showFpsOverlay", true) as Boolean)); updateFpsOverlay(); rebuildControlCenter()
        }
        menuItem("分辨率规则", if ((gs("resRule", 0) as Int) == 0) "百分比" else "绝对值") {
            ss("resRule", if ((gs("resRule", 0) as Int) == 0) 1 else 0); rebuildControlCenter()
        }
        menuItem("游戏窗口分辨率", "${gs("windowScale", 100)}%") { ccTab = 0; rebuildControlCenter() }
        menuItem("控制布局不透明度", "${gs("layoutAlpha", 60)}%") { ccTab = 0; rebuildControlCenter() }
        menuItem("日志输出") { hideControlCenter(); showLogOverlay = true; logView?.visibility = android.view.View.VISIBLE }
        menuItem("联机菜单") { hideControlCenter(); showTerracottaMenu() }
        menuItem("强制关闭") {
            val qd = FglDialog.create(this)
            qd.title("强制关闭游戏？")
            qd.body("未保存的游戏进度会丢失。")
            qd.buttons("关闭", { exitGame() }, "取消", null)
            qd.show()
        }
        menuItem("退出游戏") { exitGame() }


        // 组装：两栏各占一侧、中间留大空隙（像 ZL2 那样能看见游戏画面）
        val panelH = (resources.displayMetrics.heightPixels * 0.78f).toInt()
        val screenW = resources.displayMetrics.widthPixels
        val leftW = (screenW * 0.34f).toInt()
        val rightW = (screenW * 0.24f).toInt()
        overlay.addView(left, LinearLayout.LayoutParams(leftW, panelH))
        // 中间弹性空隙（占满剩余宽度）
        overlay.addView(android.view.View(this), LinearLayout.LayoutParams(0, 1, 1f))
        overlay.addView(right, LinearLayout.LayoutParams(rightW, panelH))
        // 菜单悬浮窗不透明度
        val mo = (gs("menuOpacity", 90) as Int).coerceIn(20, 100) / 100f
        left.alpha = mo
        right.alpha = mo
        overlay.gravity = Gravity.CENTER_VERTICAL

        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        (findViewById<FrameLayout>(android.R.id.content)).addView(overlay, lp)
        controlCenter = overlay
    }

    private fun rebuildControlCenter() {
        controlCenter?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        controlCenter = null
        showControlCenter()
    }

    private fun hideControlCenter() {
        controlCenter?.visibility = android.view.View.GONE
        virtualButtonHost?.visibility = android.view.View.VISIBLE
        (virtualKeysLayer as? ControlLayerView)?.setWidgetsVisible(true)
        updateVirtualKeysVisibility() // 关闭后恢复虚拟按键
    }

    /** 游戏内切换控制布局 */
    private fun pickLayoutInGame() {
        val files = EditableLayout.listLayouts()
        if (files.isEmpty()) { toast("还没有布局，先新建"); return }
        val ld = FglDialog.create(this)
        ld.title("选择控制布局")
        ld.listItems(files.map { it.nameWithoutExtension }, onPick = { w ->
            ss("controlLayout", files[w].name)
            rebuildVirtualKeyLayer()
            toast("已切换: ${files[w].nameWithoutExtension}")
        })
        ld.show()
    }

    /** 游戏内打开布局编辑器 */
    private fun openLayoutEditorInGame() {
        val files = EditableLayout.listLayouts()
        val open = { f: File? ->
            val lay = runCatching {
                if (f != null) EditableLayout.load(f) else EditableLayout()
            }.getOrNull()
            if (lay == null) { toast("打开失败") }
            else {
                lateinit var ed: ControlEditorView
                ed = ControlEditorView(this, lay) { saved ->
                    (ed.parent as? android.view.ViewGroup)?.removeView(ed)
                    inGameEditor = null
                    if (saved) {
                        toast("已保存，重新加载布局")
                        rebuildVirtualKeyLayer()
                    }
                }
                inGameEditor = ed
                (findViewById<FrameLayout>(android.R.id.content)).addView(ed,
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
        }
        // 直接编辑"当前正在用的布局"，不再先弹列表
        val chosen = gs("controlLayout", "default.json") as String
        val current = File(EditableLayout.DIR, chosen).takeIf { it.isFile }
            ?: files.firstOrNull()
        open(current)
    }

    /** FPS/内存浮层 */
    // ===== 手势区指示框（调节快捷栏大小时显示示例范围） =====
    private var gestureAreaView: View? = null
    /** 快捷物品栏（真实 View，点击/滑动发 1-9 数字键） */
    private var hotbarView: HotbarView? = null
    /** 是否处于"调快捷栏大小"的调试显示状态 */
    private var hotbarDebugShowing = false
    private var gestureHideR: Runnable? = null

    /** 显示手势区示例边框，3 秒后自动隐藏 */
    /**
     * 创建/更新快捷物品栏（真实可点击的 View）。
     * 只要手势功能开启就常驻显示——它就是玩家点 1-9 切物品栏的控件。
     */
    private fun showGestureAreaHint() {
        // 不再依赖「手势控制」开关：调快捷栏参数时就必须显示边界（FCL 行为）
        runCatching {
            val a = gestureArea()
            val w = viewWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val h = viewHeight.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            val dens = resources.displayMetrics.density
            val v = hotbarView ?: HotbarView(
                this,
                onKey = { key -> sendKey(key, true); sendKey(key, false) },
                onSwapHands = {
                    if (gs("doubleClickSwap", true) as Boolean) {
                        sendKey(70, true); sendKey(70, false)
                    }
                },
            ).apply {
                // 必须加到 virtualKeysLayer（与光标/浮层同层，已验证能显示在游戏画面上）。
                // 注意：控制中心隐藏的是 virtualButtonHost，不是 layer 本身；
                // HotbarView 直接挂在 layer 下，所以不受影响。
                val parent: android.view.ViewGroup = virtualKeysLayer
                    ?: gameRoot ?: findViewById(android.R.id.content)
                parent.addView(this, FrameLayout.LayoutParams(1, 1))
                hotbarView = this
                gestureAreaView = this
                (parent as? ControlLayerView)?.hotbarChild = this
            }
            val lp = FrameLayout.LayoutParams(
                (a[2] * w).toInt(), (a[3] * h).toInt())
            lp.leftMargin = (a[0] * w).toInt()
            lp.topMargin = (a[1] * h).toInt()
            v.layoutParams = lp
            // 功能层永远在（VISIBLE 才能接收点击）；可见性由独立透明度控制
            v.visibility = View.VISIBLE
            v.bringToFront()
            v.setHotbarAlpha(gs("hotbarAlpha", 0) as Int)
            // 调参数（宽/高）时才强制显示 + 高亮边界，1.8 秒后恢复透明度
            if (hotbarDebugShowing) {
                v.setForceVisible(true)
                v.post {
                    v.flashBoundary()
                    gestureHandler.postDelayed({
                        hotbarDebugShowing = false
                        runCatching {
                            v.setForceVisible(false)
                        }
                    }, 1800L)
                }
            }
            cursorLog("HOTBAR shown: rect=(${lp.leftMargin},${lp.topMargin},${lp.width},${lp.height}) " +
                "parent=${v.parent?.javaClass?.simpleName} gesture=$gestureEnabled")
        }
    }

    /** 让帧率/内存浮层跟着悬浮球走（贴在小球下方） */
    private fun followBallToOverlay() {
        val tv = fpsOverlay ?: return
        val lp = tv.layoutParams as? FrameLayout.LayoutParams ?: return
        val dens = resources.displayMetrics.density
        lp.gravity = Gravity.TOP or Gravity.START
        // 与小球同一水平线，放在右侧
        lp.leftMargin = ballX + ballSizePx + (6 * dens).toInt()
        lp.topMargin = ballY + (ballSizePx - tv.height.coerceAtLeast(0)) / 2
        tv.layoutParams = lp
    }

    private var fpsUpdater: Runnable? = null

    private fun updateFpsOverlay() {
        runCatching {
            val showFps = gs("showFpsOverlay", true) as Boolean
            val showMem = gs("showMemOverlay", true) as Boolean
            if (!showFps && !showMem) {
                fpsOverlay?.visibility = android.view.View.GONE
                fpsUpdater?.let { gestureHandler.removeCallbacks(it) }
                return
            }
            val dens = resources.displayMetrics.density
            val tv = fpsOverlay ?: TextView(this).apply {
                textSize = 11f
                setTextColor(Color.parseColor("#B8D4E2"))
                setBackgroundColor(Color.parseColor("#77000E1C"))
                setPadding((8 * dens).toInt(), (4 * dens).toInt(), (8 * dens).toInt(), (4 * dens).toInt())
                typeface = Typeface.MONOSPACE
                val lp = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
                lp.gravity = Gravity.TOP or Gravity.START
                lp.leftMargin = ballX + ballSizePx + (6 * dens).toInt()
                lp.topMargin = ballY
                // 加到虚拟按键层（content/root 会被 TextureView 盖住）
                val parent: android.view.ViewGroup = virtualKeysLayer
                    ?: gameRoot
                    ?: findViewById(android.R.id.content)
                parent.addView(this, lp)
                bringToFront()
                fpsOverlay = this
            }
            tv.visibility = android.view.View.VISIBLE
            refreshFpsText()
            // 每秒刷新
            if (fpsUpdater == null) {
                val r = object : Runnable {
                    override fun run() {
                        runCatching { refreshFpsText() }
                        gestureHandler.postDelayed(this, 1000L)
                    }
                }
                fpsUpdater = r
                gestureHandler.postDelayed(r, 1000L)
            }
        }.onFailure { cursorLog("updateFpsOverlay failed: ${it.message}") }
    }

    private fun refreshFpsText() {
        val tv = fpsOverlay ?: return
        if (tv.visibility != android.view.View.VISIBLE) return
        val showFps = gs("showFpsOverlay", true) as Boolean
        val showMem = gs("showMemOverlay", true) as Boolean
        // 系统内存（不是 JVM 堆上限 —— 之前显示 512MB 是因为读了 maxMemory）
        val memInfo = android.app.ActivityManager.MemoryInfo()
        var totalMb: Long = 0
        var usedMb: Long = 0
        runCatching {
            val am = getSystemService(android.content.Context.ACTIVITY_SERVICE)
                as android.app.ActivityManager
            am.getMemoryInfo(memInfo)
            totalMb = memInfo.totalMem / 1024 / 1024
            usedMb = (memInfo.totalMem - memInfo.availMem) / 1024 / 1024
        }.onFailure {
            // 兜底：退回 JVM 堆
            val rt = Runtime.getRuntime()
            totalMb = rt.maxMemory() / 1024 / 1024
            usedMb = (rt.totalMemory() - rt.freeMemory()) / 1024 / 1024
        }
        val fps: Int = runCatching { org.lwjgl.glfw.CallbackBridge.getCurrentFps() }.getOrDefault(0)
        val chartMode = (gs("fpsMode", 0) as Int) == 1
        tv.text = buildString {
            if (showFps) {
                if (chartMode) {
                    // 图表模式：用方块条表示帧率（0~120）
                    val bars = (fps.coerceIn(0, 120) / 6)
                    append("FPS ").append("▮".repeat(bars)).append("▯".repeat(20 - bars))
                    append(" ").append(fps)
                } else {
                    append("FPS: ").append(fps)
                }
            }
            if (showFps && showMem) append("   ")
            if (showMem) append("${usedMb}MB/${totalMb}MB")
        }
    }

    private fun showTerracottaMenu() {
        FglTerracotta.initialize(this)
        val nodes = listOf("tcp://183.66.27.22:39409", "https://etnode.zkitefly.eu.org/node1")
        val items = arrayOf("创建房间(房主)", "加入房间", "离开联机")
        val td = FglDialog.create(this)
        td.title("Terracotta 联机")
        td.listItems(items.toList(), onPick = { which ->
                when (which) {
                    0 -> promptInput("玩家名") { name ->
                        FglTerracotta.createRoom(name.ifBlank { "匿名玩家" }, nodes)
                        toast("已开始创建房间")
                    }
                    1 -> promptInput("房间码") { code ->
                        if (code.isNotBlank()) {
                            FglTerracotta.joinRoom(code, "匿名玩家", nodes)
                            toast("已尝试加入房间")
                        }
                    }
                    2 -> { FglTerracotta.leave(); toast("已离开联机") }
                }
            })
        td.show()
    }

    /** 简单文本输入框（U1 修复：系统白底 → FglDialog 深色输入框） */
    private fun promptInput(title: String, onOk: (String) -> Unit) {
        val d = FglDialog.create(this)
        d.title(title)
        d.input("", title) { text -> onOk(text) }
        d.show()
    }

    private fun toast(msg: String) {
        runOnUiThread { FglToast.show(this, msg) }
    }

    /** 防误触退出：滑动屏幕边缘返回 → 呼出控制中心，不直接退出 */
    override fun onBackPressed() {
        val ed = inGameEditor
        if (ed != null) {
            if (ed.onBackPressed()) return
            return
        }
        val cc = controlCenter
        if (cc != null && cc.visibility == android.view.View.VISIBLE) {
            hideControlCenter()
            return
        }
        showControlCenter()
    }

    /** 从 /sdcard/FGL/control/ 加载布局（先读实例 version.config 的 control，否则目录第一个 json） */
    private fun loadLayout(): FglLayout? {
        // 0) 控制中心里选择的布局（最高优先级），默认 default.json
        runCatching {
            val chosen = gs("controlLayout", "default.json") as String
            if (chosen.isNotBlank()) {
                val f = File("/sdcard/FGL/control", chosen)
                if (f.isFile) return LayoutSystem.parse(f.readText())
            }
        }
        // 0.5) 内置默认布局
        runCatching {
            val d = File("/sdcard/FGL/control/default.json")
            if (d.isFile) return LayoutSystem.parse(d.readText())
        }
        // 1) 实例 version.config 指定的布局
        val inst = instance
        if (inst != null) {
            val cfg = java.io.File(inst.dir, "FusionGLLauncher/version.config")
            if (cfg.isFile) {
                runCatching {
                    val o = org.json.JSONObject(cfg.readText())
                    val ctl = o.optString("control", "").trim()
                    if (ctl.isNotEmpty()) {
                        val f = java.io.File("/sdcard/FGL/control", ctl)
                        if (f.isFile && f.name.endsWith(".json")) return LayoutSystem.parse(f.readText())
                    }
                }
            }
        }
        // 2) 目录下第一个布局 json
        val dir = java.io.File("/sdcard/FGL/control")
        if (dir.isDirectory) {
            val f = dir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".json") } ?: return null
            return runCatching { LayoutSystem.parse(f.readText()) }.getOrNull()
        }
        return null
    }

    /** 渲染布局：按钮 + 摇杆（复用 CallbackBridge 桥接） */
    /**
     * 把 libopenal.so 从 APK 解压到 filesDir/nativelib/（与 ZL2 同样的做法）。
     *
     * 不能依赖 applicationInfo.nativeLibraryDir：APK 里 .so 是压缩的，
     * extractNativeLibs 未显式设置时该目录可能为空/不可用，
     * 导致 dlopen 与 -Dorg.lwjgl.openal.libname 都指向不存在的文件
     * → alcOpenDevice 失败 → 全程无声。
     */
    /** 从 APK 的 lib/ 里解压指定 .so 到 filesDir/nativelib/（不依赖 nativeLibraryDir） */
    private fun ensureLibExtracted(soName: String, minSize: Long = 10_000): String {
        val dir = File(filesDir, "nativelib").apply { mkdirs() }
        val out = File(dir, soName)
        if (out.isFile && out.length() >= minSize) return out.absolutePath
        runCatching {
            java.util.zip.ZipFile(applicationInfo.sourceDir).use { zip ->
                val entry = zip.entries().asSequence()
                    .firstOrNull { it.name.endsWith("/$soName") || it.name == soName } ?: return@use
                zip.getInputStream(entry).use { input ->
                    out.outputStream().use { input.copyTo(it) }
                }
            }
            out.setReadable(true, false)
            out.setExecutable(true, false)
            cursorLog("$soName extracted -> ${out.absolutePath} (${out.length()} bytes)")
        }.onFailure { cursorLog("$soName extract FAILED: ${it.message}") }
        return out.absolutePath
    }

    private fun ensureOpenalExtracted(): String = ensureLibExtracted("libopenal.so", 100_000)

    /**
     * 发送鼠标位置：内部用屏幕坐标，游戏用窗口坐标。
     * 基准是 TextureView 尺寸（触摸坐标就是这个空间）。
     */
    private fun sendCursorScaled(screenX: Float, screenY: Float) {
        runCatching {
            val vw = viewWidth.toFloat().let { if (it > 0f) it else resources.displayMetrics.widthPixels.toFloat() }.coerceAtLeast(1f)
            val vh = viewHeight.toFloat().let { if (it > 0f) it else resources.displayMetrics.heightPixels.toFloat() }.coerceAtLeast(1f)
            val gw = CallbackBridge.windowWidth.toFloat().let { if (it > 0f) it else vw }
            val gh = CallbackBridge.windowHeight.toFloat().let { if (it > 0f) it else vh }
            CallbackBridge.sendCursorPos(screenX / vw * gw, screenY / vh * gh)
        }
    }

    /** 写入 GLFW gamepad 模拟轴值（装了手柄模组时是真模拟力度） */
    private fun sendGamepadAxis(nx: Float, ny: Float) {
        runCatching {
            val axes = org.lwjgl.glfw.CallbackBridge.sGamepadAxisBuffer
            if (axes != null && axes.capacity() >= 2) {
                axes.put(0, nx)
                axes.put(1, ny)
                org.lwjgl.glfw.CallbackBridge.sGamepadDirectInput = true
            }
        }
    }

    /** 内置默认按键（没有布局文件时用），同样注册为 Widget */
    private fun buildDefaultKeysInto(container: ControlLayerView) {
        val dens = resources.displayMetrics.density
        val wPx = resources.displayMetrics.widthPixels
        val hPx = resources.displayMetrics.heightPixels
        data class DK(val label: String, val key: Int, val x: Float, val y: Float, val w: Float, val h: Float)
        val keys = listOf(
            DK("Esc", 256, 0.01f, 0.02f, 0.06f, 0.10f),
            DK("Tab", 258, 0.01f, 0.14f, 0.06f, 0.10f),
            DK("T", 84, 0.01f, 0.26f, 0.06f, 0.10f),
            DK("F3", 292, 0.08f, 0.02f, 0.06f, 0.10f),
            DK("F5", 294, 0.15f, 0.02f, 0.06f, 0.10f),
            DK("Shift", 340, 0.08f, 0.14f, 0.06f, 0.10f),
            DK("Ctrl", 341, 0.15f, 0.14f, 0.06f, 0.10f),
            DK("GUI", 344, 0.88f, 0.02f, 0.10f, 0.12f)
        )
        for (d in keys) {
            val b = FglButton(
                text = d.label, x = d.x, y = d.y, w = d.w, h = d.h,
                visibility = "always",
                pressKeys = listOf(d.key), pressMouse = emptyList(),
                longPressKeys = emptyList(), longPressMouse = emptyList(),
                clickKeys = emptyList(), doubleClickKeys = emptyList(),
                autoKeep = false, autoClick = false,
                openMenu = false, inputText = false,
                outputText = "", switchLayers = emptyList(),
                toggleable = false, swipable = false, penetrable = false,
                bgColor = "#B31A3352", textColor = "#FFFFFF", alpha = 85,
                widthRef = "screen_width", heightRef = "screen_height"
            )
            val v = createButtonView(b, (2 * dens).toInt())
            val w = (d.w * wPx).toInt().coerceAtLeast(44)
            val h = (d.h * hPx).toInt().coerceAtLeast(44)
            val lp = FrameLayout.LayoutParams(w, h)
            lp.leftMargin = ((wPx - w) * d.x).toInt()
            lp.topMargin = ((hPx - h) * d.y).toInt()
            container.addView(v, lp)
            container.addWidget(ButtonWidget(this, b, v, layerId = b.layerId,
                rect = floatArrayOf(lp.leftMargin.toFloat(), lp.topMargin.toFloat(),
                    lp.width.toFloat(), lp.height.toFloat())), b.layerId)
        }
    }

    /** 把布局里的按钮/摇杆建到 ControlLayerView 里，并注册为 Widget（多指由容器路由） */
    private fun buildControlsInto(container: ControlLayerView, layout: FglLayout) {
        clearWidgetRects()
        // 重建控件时把所有层恢复为可见，避免上次的隐藏状态残留
        runCatching { container.resetLayers() }
        val wPx = resources.displayMetrics.widthPixels
        val hPx = resources.displayMetrics.heightPixels
        val expand = (2 * resources.displayMetrics.density).toInt()

        for (b in layout.buttons) {
            // 不再在构建时按 visibility 过滤：in_game / in_menu 是运行时状态
            // （鼠标是否被游戏捕获），由 container.updateInGame() 统一控制显示。
            val v = createButtonView(b, expand)
            val wBase = if (b.widthRef == "screen_width") wPx else hPx
            val hBase = if (b.heightRef == "screen_width") wPx else hPx
            val w = (b.w * wBase).toInt().coerceAtLeast(44)
            val h = (b.h * hBase).toInt().coerceAtLeast(44)
            val lp = FrameLayout.LayoutParams(w + expand * 2, h + expand * 2)
            lp.leftMargin = (((wPx - w) * b.x).toInt() - expand).coerceIn(0, (wPx - w).coerceAtLeast(0))
            lp.topMargin = (((hPx - h) * b.y).toInt() - expand).coerceIn(0, (hPx - h).coerceAtLeast(0))
            container.addView(v, lp)
            container.addWidget(ButtonWidget(this, b, v, layerId = b.layerId), b.layerId)
            addWidgetRect(lp.leftMargin, lp.topMargin, lp.width, lp.height)
            buttonViews[b] = v
        }

        for (j in layout.joysticks) {
            val sizePx = (j.size * wPx).toInt().coerceAtLeast((80 * resources.displayMetrics.density).toInt())
            val left = ((wPx - sizePx) * j.x).toInt()
            val top = ((hPx - sizePx) * j.y).toInt()
            val joy = JoystickView(
                context = this,
                upKeys = j.up, downKeys = j.down, leftKeys = j.left, rightKeys = j.right,
                canLock = j.canLock,
                deadZone = j.deadZone,
                lockThreshold = j.lockThreshold,
                onKey = { key, down -> sendKey(key, down) },
                onAxis = { ax, ay -> sendGamepadAxis(ax, ay) },
            )
            val lp = FrameLayout.LayoutParams(sizePx, sizePx)
            lp.leftMargin = left
            lp.topMargin = top
            container.addView(joy, lp)
            container.addWidget(JoystickWidget(j, joy, layerId = j.layerId,
                rect = floatArrayOf(left.toFloat(), top.toFloat(), sizePx.toFloat(), sizePx.toFloat())), j.layerId)
            joystickAreas.add(floatArrayOf(left + sizePx / 2f, top + sizePx / 2f, sizePx / 2f))
        }
    }

    /** 创建按钮 View（只负责外观，触摸交给 ButtonWidget） */
    private fun createButtonView(b: FglButton, expand: Int): TextView {
        val dens = resources.displayMetrics.density
        return TextView(this).apply {
            text = b.text
            gravity = Gravity.CENTER
            textSize = 15f
            setTextColor(runCatching { Color.parseColor(b.textColor) }.getOrDefault(Color.WHITE))
            val gd = GradientDrawable().apply {
                cornerRadius = 8 * dens
                setColor(runCatching { Color.parseColor(b.bgColor) }
                    .getOrDefault(Color.parseColor("#B31A3352")))
                setStroke((1.2f * dens).toInt(), Color.parseColor("#66FFFFFF"))
            }
            background = if (expand > 0) android.graphics.drawable.InsetDrawable(
                gd, expand, expand, expand, expand) else gd
            alpha = ((b.alpha / 100f) * panelAlpha).coerceIn(0.55f, 1f)
        }
    }

    /** 真摇杆：圆盘 + 可拖摇杆头，按方向输出按键（不再是 4 个假按钮） */
    private fun renderJoystick(layer: FrameLayout, j: FglJoystick, wPx: Int, hPx: Int) {
        val sizePx = (j.size * wPx).toInt().coerceAtLeast((80 * resources.displayMetrics.density).toInt())
        // ZL2 公式：左上角 = (可用空间) × 百分比
        val left = ((wPx - sizePx) * j.x).toInt()
        val top = ((hPx - sizePx) * j.y).toInt()
        val joy = JoystickView(
            context = this,
            upKeys = j.up, downKeys = j.down, leftKeys = j.left, rightKeys = j.right,
            canLock = j.canLock,
            deadZone = j.deadZone,
            lockThreshold = j.lockThreshold,
            onKey = { key, down -> sendKey(key, down) },
            onAxis = { ax, ay -> sendGamepadAxis(ax, ay) },
        )
        val lp = FrameLayout.LayoutParams(sizePx, sizePx)
        lp.leftMargin = left
        lp.topMargin = top
        layer.addView(joy, lp)
        // 用圆形区域（半径 = 尺寸的一半）
        joystickAreas.add(floatArrayOf(
            left + sizePx / 2f, top + sizePx / 2f, sizePx / 2f))
    }

    private fun buildDefaultKeys(): FrameLayout {
        val layer = FrameLayout(this)

        // 左侧：方向 WASD 十字
        val dpad = FrameLayout(this).apply { alpha = 0.6f }
        fun keyBtn(text: String, keyCode: Int): TextView {
            return TextView(this).apply {
                this.text = text
                gravity = Gravity.CENTER
                textSize = 16f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#5A1A3352"))
                setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> sendKey(keyCode, true)
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> sendKey(keyCode, false)
                    }
                    v.performClick()
                    true
                }
            }
        }
        val up = keyBtn("▲", G.W); val down = keyBtn("▼", G.S)
        val left = keyBtn("◀", G.A); val right = keyBtn("▶", G.D)
        dpad.addView(up, lp(150, 150, Gravity.CENTER, 0, -160))
        dpad.addView(down, lp(150, 150, Gravity.CENTER, 0, 160))
        dpad.addView(left, lp(150, 150, Gravity.CENTER, -160, 0))
        dpad.addView(right, lp(150, 150, Gravity.CENTER, 160, 0))
        layer.addView(dpad, FrameLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.42f).toInt(), FrameLayout.LayoutParams.MATCH_PARENT))

        // 右侧：跳跃/潜行/功能 + 鼠标点击
        val actions = FrameLayout(this).apply { alpha = 0.6f }
        fun actionBtn(text: String, keyCode: Int, xOff: Int, yOff: Int) {
            actions.addView(keyBtn(text, keyCode), lp(150, 150, Gravity.CENTER or Gravity.RIGHT, xOff, yOff))
        }
        actionBtn("跳", G.SPACE, 40, 300)
        actionBtn("蹲", G.SHIFT_L, 40, 120)
        actionBtn("包", G.E, 40, -60)
        actionBtn("Q", G.Q, 200, 240)
        actionBtn("F", G.F, 200, 60)
        actionBtn("≡", G.ESC, 40, -240)
        layer.addView(actions, FrameLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.42f).toInt(), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.RIGHT))

        // 中下：鼠标左键（挖掘/攻击）/右键（放置）
        val mouseBar = FrameLayout(this)
        fun mouseBtn(text: String, button: Int, btnGravity: Int): TextView {
            val v = TextView(this).apply {
                this.text = text
                gravity = Gravity.CENTER
                textSize = 14f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#5A1565C0"))
                setOnTouchListener { _, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> sendMouseButtonEv(button, true)
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> sendMouseButtonEv(button, false)
                    }
                    true
                }
            }
            mouseBar.addView(v, lp(220, 110, btnGravity, 0, 20))
            return v
        }
        mouseBtn("挖/攻", 0, Gravity.BOTTOM or Gravity.CENTER)
        mouseBtn("放", 2, Gravity.BOTTOM or Gravity.LEFT)
        layer.addView(mouseBar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        return layer
    }

    private fun lp(w: Int, h: Int, gravity: Int, x: Int, y: Int): FrameLayout.LayoutParams {
        val l = FrameLayout.LayoutParams((w * resources.displayMetrics.density).toInt(),
            (h * resources.displayMetrics.density).toInt())
        l.gravity = gravity
        l.setMargins(x, y, 0, 0)
        return l
    }

    private var sendKeyLogCount = 0

    private fun sendKey(keyCode: Int, isDown: Boolean) {
        // 诊断：记录前 40 次按键发送（排查"按键亮但游戏没反应"）
        if (sendKeyLogCount < 40) {
            sendKeyLogCount++
            cursorLog("sendKey key=$keyCode down=$isDown")
        }
        val mods = when (keyCode) {
            G.SHIFT_L -> G.MOD_SHIFT
            G.CTRL_L -> G.MOD_CTRL
            else -> 0
        }
        // ===== 完全对齐 FCL 的按键路径 =====
        // FCL 只有一个入口：pushEventKey -> CallbackBridge.sendKeycode，
        // 内部依次 nativeSendKey -> (Cleanroom 且缺字符时按键反查) -> charMods -> char。
        // FCL 源码里根本没有 sendLwjgl2Key 这条路。
        // 我们之前同时发 GLFW 和 LWJGL2，两条都汇入 lwjglxx 的同一个 Keyboard.queue，
        // 一次按键排队两次、release 也重复，队列错乱就表现为
        // 「按过 W 之后一直走，换成别的键还在触发之前的键」。
        // 现在只保留 sendKeyPressEv 单路径，Cleanroom 的字符补发由
        // CallbackBridge.sendKeycode 内部处理（顺序与 FCL 一致）。
        runCatching { sendKeyPressEv(keyCode, mods, isDown) }
            .onFailure { android.util.Log.w("FGLInput", "sendKeyPressEv 失败 key=$keyCode: ${it.message}") }
    }

    /** GLFW 键事件（走 CallbackBridge nativeSendKey） */
    private var sendCharLogCount = 0

    private fun sendKeyPressEv(keyCode: Int, mods: Int, isDown: Boolean) {
        runCatching { CallbackBridge.sendKeycode(keyCode, '\u0000', 0, mods, isDown) }
            .onFailure { android.util.Log.w("FGLInput", "sendKey fallback: ${it.message}") }
    }

    /** GLFW 鼠标事件（走 CallbackBridge nativeSendMouseButton） */
    private fun sendMouseButtonEv(button: Int, isDown: Boolean) {
        if (button <= 2) cursorLog("mouse btn=$button down=$isDown")
        // 3/4 = 单次滚轮上下；5/6 = 持续滚轮（按住时由 scrollRepeat 反复发）
        when (button) {
            3 -> { if (isDown) runCatching { CallbackBridge.sendScroll(0.0, 1.0) }; return }
            4 -> { if (isDown) runCatching { CallbackBridge.sendScroll(0.0, -1.0) }; return }
            5, 6 -> {
                val dy = if (button == 5) 1.0 else -1.0
                if (isDown) {
                    val r = object : Runnable {
                        override fun run() {
                            runCatching { CallbackBridge.sendScroll(0.0, dy) }
                            gestureHandler.postDelayed(this, 80L)
                        }
                    }
                    scrollRepeat[button] = r
                    gestureHandler.post(r)
                } else {
                    scrollRepeat.remove(button)?.let { gestureHandler.removeCallbacks(it) }
                }
                return
            }
        }
        runCatching { CallbackBridge.sendMouseKeycode(button, 0, isDown) }
            .onFailure { android.util.Log.w("FGLInput", "sendMouse fallback: ${it.message}") }
    }

    /** 持续滚轮的定时器 */
    private val scrollRepeat = HashMap<Int, Runnable>()

    // ============ 物理键鼠识别（蓝牙键盘/鼠标） ============
    private var inputDeviceListener: android.hardware.input.InputManager.InputDeviceListener? = null

    /** 检测是否有物理键盘/鼠标（排除虚拟设备，蓝牙键鼠 isVirtual=false） */
    private fun hasPhysicalKeyboardMouse(): Boolean {
        val ids = android.view.InputDevice.getDeviceIds()
        for (id in ids) {
            val d = android.view.InputDevice.getDevice(id) ?: continue
            if (d.isVirtual) continue
            val src = d.sources
            // 触摸屏跳过（很多手机的触摸屏也会上报 SOURCE_KEYBOARD，会把虚拟按键误隐藏）
            if (src and android.view.InputDevice.SOURCE_TOUCHSCREEN != 0) continue
            if (src and android.view.InputDevice.SOURCE_MOUSE != 0) return true
            if (d.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC) return true
        }
        return false
    }

    /** 物理键鼠连接时自动隐藏虚拟按键 */
    private fun updateVirtualKeysVisibility() {
        virtualKeysLayer?.visibility = if (hasPhysicalKeyboardMouse()) android.view.View.GONE else android.view.View.VISIBLE
    }

    private fun registerInputDeviceListener() {
        runCatching {
            val im = getSystemService(android.content.Context.INPUT_SERVICE) as android.hardware.input.InputManager
            val listener = object : android.hardware.input.InputManager.InputDeviceListener {
                override fun onInputDeviceAdded(deviceId: Int) { runOnUiThread { updateVirtualKeysVisibility() } }
                override fun onInputDeviceRemoved(deviceId: Int) { runOnUiThread { updateVirtualKeysVisibility() } }
                override fun onInputDeviceChanged(deviceId: Int) { runOnUiThread { updateVirtualKeysVisibility() } }
            }
            inputDeviceListener = listener
            im.registerInputDeviceListener(listener, null)
        }
    }

    // ============ 物理键鼠识别（蓝牙键盘/鼠标） ============

    /** Android KeyEvent 键码 → GLFW 键码（参考 ZL2 EfficientAndroidLWJGLKeycode 映射） */
    private fun androidKeyToGlfw(keyCode: Int): Int = when (keyCode) {
        android.view.KeyEvent.KEYCODE_A -> 65; android.view.KeyEvent.KEYCODE_B -> 66
        android.view.KeyEvent.KEYCODE_C -> 67; android.view.KeyEvent.KEYCODE_D -> 68
        android.view.KeyEvent.KEYCODE_E -> 69; android.view.KeyEvent.KEYCODE_F -> 70
        android.view.KeyEvent.KEYCODE_G -> 71; android.view.KeyEvent.KEYCODE_H -> 72
        android.view.KeyEvent.KEYCODE_I -> 73; android.view.KeyEvent.KEYCODE_J -> 74
        android.view.KeyEvent.KEYCODE_K -> 75; android.view.KeyEvent.KEYCODE_L -> 76
        android.view.KeyEvent.KEYCODE_M -> 77; android.view.KeyEvent.KEYCODE_N -> 78
        android.view.KeyEvent.KEYCODE_O -> 79; android.view.KeyEvent.KEYCODE_P -> 80
        android.view.KeyEvent.KEYCODE_Q -> 81; android.view.KeyEvent.KEYCODE_R -> 82
        android.view.KeyEvent.KEYCODE_S -> 83; android.view.KeyEvent.KEYCODE_T -> 84
        android.view.KeyEvent.KEYCODE_U -> 85; android.view.KeyEvent.KEYCODE_V -> 86
        android.view.KeyEvent.KEYCODE_W -> 87; android.view.KeyEvent.KEYCODE_X -> 88
        android.view.KeyEvent.KEYCODE_Y -> 89; android.view.KeyEvent.KEYCODE_Z -> 90
        android.view.KeyEvent.KEYCODE_0 -> 48; android.view.KeyEvent.KEYCODE_1 -> 49
        android.view.KeyEvent.KEYCODE_2 -> 50; android.view.KeyEvent.KEYCODE_3 -> 51
        android.view.KeyEvent.KEYCODE_4 -> 52; android.view.KeyEvent.KEYCODE_5 -> 53
        android.view.KeyEvent.KEYCODE_6 -> 54; android.view.KeyEvent.KEYCODE_7 -> 55
        android.view.KeyEvent.KEYCODE_8 -> 56; android.view.KeyEvent.KEYCODE_9 -> 57
        android.view.KeyEvent.KEYCODE_SPACE -> 32
        android.view.KeyEvent.KEYCODE_ENTER -> 257; android.view.KeyEvent.KEYCODE_ESCAPE -> 256
        // 注意：BACK 不映射 ESC，否则返回键会被游戏吃掉、走不到控制中心
        android.view.KeyEvent.KEYCODE_TAB -> 258
        android.view.KeyEvent.KEYCODE_DEL -> 259; android.view.KeyEvent.KEYCODE_MOVE_HOME -> 268
        android.view.KeyEvent.KEYCODE_MOVE_END -> 269
        android.view.KeyEvent.KEYCODE_DPAD_UP -> 265; android.view.KeyEvent.KEYCODE_DPAD_DOWN -> 264
        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> 263; android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 262
        android.view.KeyEvent.KEYCODE_SHIFT_LEFT -> 340; android.view.KeyEvent.KEYCODE_SHIFT_RIGHT -> 344
        android.view.KeyEvent.KEYCODE_CTRL_LEFT -> 341; android.view.KeyEvent.KEYCODE_CTRL_RIGHT -> 345
        android.view.KeyEvent.KEYCODE_ALT_LEFT -> 342; android.view.KeyEvent.KEYCODE_ALT_RIGHT -> 346
        android.view.KeyEvent.KEYCODE_F1 -> 290; android.view.KeyEvent.KEYCODE_F2 -> 291
        android.view.KeyEvent.KEYCODE_F3 -> 292; android.view.KeyEvent.KEYCODE_F4 -> 293
        android.view.KeyEvent.KEYCODE_F5 -> 294; android.view.KeyEvent.KEYCODE_F6 -> 295
        android.view.KeyEvent.KEYCODE_F7 -> 296; android.view.KeyEvent.KEYCODE_F8 -> 297
        android.view.KeyEvent.KEYCODE_F9 -> 298; android.view.KeyEvent.KEYCODE_F10 -> 299
        android.view.KeyEvent.KEYCODE_F11 -> 300; android.view.KeyEvent.KEYCODE_F12 -> 301
        // 手柄按键默认映射（ABXY/肩键/START）
        android.view.KeyEvent.KEYCODE_BUTTON_A -> 32      // A = 跳
        android.view.KeyEvent.KEYCODE_BUTTON_B -> 340     // B = 潜行(Shift)
        android.view.KeyEvent.KEYCODE_BUTTON_X -> 69      // X = 背包(E)
        android.view.KeyEvent.KEYCODE_BUTTON_Y -> 81      // Y = Q
        android.view.KeyEvent.KEYCODE_BUTTON_L1 -> -1000  // L1 = 左键(攻击) 特殊标记
        android.view.KeyEvent.KEYCODE_BUTTON_R1 -> -1002  // R1 = 右键(放置) 特殊标记
        android.view.KeyEvent.KEYCODE_BUTTON_START -> 256 // START = ESC
        android.view.KeyEvent.KEYCODE_BUTTON_SELECT -> 258 // SELECT = TAB
        android.view.KeyEvent.KEYCODE_BUTTON_L2 -> 67     // L2 = C
        android.view.KeyEvent.KEYCODE_BUTTON_R2 -> 70     // R2 = F
        else -> -1
    }

    /** 返回键：优先关编辑器/控制中心，否则打开控制中心（绝不退出游戏、也不发给游戏） */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK) {
            if (event.action == android.view.KeyEvent.ACTION_UP) {
                val ed = inGameEditor
                val cc = controlCenter
                when {
                    ed != null -> { if (!ed.onBackPressed()) { /* 编辑器内部处理 */ } }
                    cc != null && cc.visibility == android.view.View.VISIBLE -> hideControlCenter()
                    else -> showControlCenter()
                }
            }
            return true // 消费掉，不传给游戏
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        val override = gamepadKeyOverride(keyCode)
        val glfw = if (override > 0) override else androidKeyToGlfw(keyCode)
        if (glfw == -1000) { sendMouseButtonEv(0, true); return true }
        if (glfw == -1002) { sendMouseButtonEv(2, true); return true }
        if (glfw > 0) {
            sendKey(glfw, true)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean {
        val override = gamepadKeyOverride(keyCode)
        val glfw = if (override > 0) override else androidKeyToGlfw(keyCode)
        if (glfw == -1000) { sendMouseButtonEv(0, false); return true }
        if (glfw == -1002) { sendMouseButtonEv(2, false); return true }
        if (glfw > 0) {
            sendKey(glfw, false)
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /** 物理鼠标：移动 + 滚轮（蓝牙鼠标） */
    override fun onGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        if (event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) {
            val dx = event.getAxisValue(android.view.MotionEvent.AXIS_RELATIVE_X)
            val dy = event.getAxisValue(android.view.MotionEvent.AXIS_RELATIVE_Y)
            val scroll = event.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL)
            if (dx != 0f || dy != 0f) {
                runCatching { sendCursorScaled(dx, dy) }
            }
            if (scroll != 0f) {
                runCatching { CallbackBridge.sendScroll(0.0, scroll.toDouble()) }
            }
            return true
        }
        // 手柄：HAT 十字键 + 左右摇杆（默认映射 WASD + 视角）
        if (event.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK) || event.isFromSource(android.view.InputDevice.SOURCE_GAMEPAD)) {
            handleGamepadMotion(event)
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    /**
     * 手柄按键映射表（预留接口）。
     * 设置项 gamepadMapping 存 JSON：{"BUTTON_A":32, "BUTTON_B":340, ...}
     * 默认映射见 androidKeyToGlfw；这里允许覆盖，方便以后接自定义映射配置。
     */
    private fun gamepadKeyOverride(keyCode: Int): Int {
        val raw = gs("gamepadMapping", "") as String
        if (raw.isBlank()) return -1
        return runCatching {
            val o = org.json.JSONObject(raw)
            val name = android.view.KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
            if (o.has(name)) o.optInt(name, -1) else -1
        }.getOrDefault(-1)
    }

    /** 手柄摇杆/HAT 轴 → WASD（移动）+ 右摇杆视角 */
    private fun handleGamepadMotion(event: android.view.MotionEvent) {
        val hatX = event.getAxisValue(android.view.MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(android.view.MotionEvent.AXIS_HAT_Y)
        val lx = event.getAxisValue(android.view.MotionEvent.AXIS_X)
        val ly = event.getAxisValue(android.view.MotionEvent.AXIS_Y)
        val rx = event.getAxisValue(android.view.MotionEvent.AXIS_RX)
        val ry = event.getAxisValue(android.view.MotionEvent.AXIS_RY)
        if (!(gs("gamepadEnabled", true) as Boolean)) return
        // 死区缩放（设置里 0~200%，100% = 基础死区 0.3）
        val dead = 0.3f * ((gs("gamepadDeadZone", 100) as Int).coerceIn(0, 200) / 100f)
        val ptrSens = (gs("gamepadPointerSens", 100) as Int) / 100f
        val viewSens = (gs("gamepadViewSens", 100) as Int) / 100f
        // 左摇杆 + HAT → WASD
        val moveX = if (lx != 0f) lx else hatX
        val moveY = if (ly != 0f) ly else hatY
        if (moveX != 0f || moveY != 0f) {
            val mx = if (kotlin.math.abs(moveX) > dead) moveX else 0f
            val my = if (kotlin.math.abs(moveY) > dead) moveY else 0f
            setMoveKey(87, mx > 0f)   // W
            setMoveKey(83, my > 0f)   // S
            setMoveKey(65, mx < 0f)   // A
            setMoveKey(68, my < 0f)   // D
        }
        // 右摇杆 → 视角（鼠标移动），带视角灵敏度
        if (rx != 0f || ry != 0f) {
            runCatching { sendCursorScaled(rx * 20f * viewSens * ptrSens, ry * 20f * viewSens * ptrSens) }
        }
    }

    private val moveKeyState = HashMap<Int, Boolean>()
    private fun setMoveKey(glfw: Int, down: Boolean) {
        if (moveKeyState[glfw] == down) return
        moveKeyState[glfw] = down
        sendKey(glfw, down)
    }

    // ============ 虚拟手势（物品栏快捷选择/丢弃） ============
    /** 手势区（快捷栏）：x/y/w/h 屏幕比例，由设置里的 hotbarWidth/hotbarHeight 控制 */
    private fun gestureArea(): FloatArray {
        val auto = (gs("hotbarRule", 0) as Int) == 0
        // 自适应：固定 46% 宽；自定义：用用户设的宽度
        val w = if (auto) 0.46f else (gs("hotbarWidth", 46) as Int).coerceIn(10, 100) / 100f
        val h = (gs("hotbarHeight", 8) as Int).coerceIn(5, 30) / 100f
        val x = (1f - w) / 2f     // 横向：居中
        val y = 1f - h            // 纵向：贴屏幕最底端向上
        return floatArrayOf(x, y, w, h)
    }

    private fun isInGestureArea(x: Float, y: Float): Boolean {
        val w = viewWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = viewHeight.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val a = gestureArea()
        val gx = a[0] * w; val gy = a[1] * h
        val gw = a[2] * w; val gh = a[3] * h
        return x >= gx && x <= gx + gw && y >= gy && y <= gy + gh
    }

    /** 物品栏 9 格：点击=数字键选物品，长按=数字键+延迟后 Q 丢弃 */
    private fun handleGesture(ev: android.view.MotionEvent) {
        val w = resources.displayMetrics.widthPixels
        val ga = gestureArea()
        val gx = ga[0] * w
        val gw = ga[2] * w
        val slot = ((ev.x - gx) / (gw / 9f)).toInt().coerceIn(0, 8)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            cursorLog("gesture: x=${ev.x.toInt()} area=(${gx.toInt()},w=${gw.toInt()}) slot=${slot + 1}")
        }
        val key = 49 + slot // GLFW '1'=49 ... '9'=57
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 双击检测（同一格，间隔 < 300ms）→ 与副手交换
                val now = System.currentTimeMillis()
                if (gs("doubleClickSwap", true) as Boolean &&
                    slot == lastGestureSlot && now - lastGestureTime < 300L) {
                    sendKey(70, true); sendKey(70, false) // F 交换副手
                    lastGestureTime = 0L
                    return
                }
                lastGestureSlot = slot
                lastGestureTime = now
                sendKey(key, true)   // 按下数字键（选中该格物品）
                gestureSlot = slot
                gestureLongFired = false
                gestureHandler.postDelayed({
                    if (gestureSlot == slot && !gestureLongFired) {
                        sendKey(key, false)
                        // 长按动作：丢弃（Q）或按设置的类型发鼠标键
                        if (gs("longPressDrop", true) as Boolean) {
                            sendKey(81, true); sendKey(81, false) // Q 丢弃
                        } else {
                            val btn = if ((gs("gestureLongType", 0) as Int) == 1) 2 else 0
                            sendMouseButtonEv(btn, true); sendMouseButtonEv(btn, false)
                        }
                        gestureLongFired = true
                    }
                }, gestureDelayMs)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gestureHandler.removeCallbacksAndMessages(null)
                if (!gestureLongFired) {
                    sendKey(key, false)
                    // 点击动作：按设置的类型发鼠标键
                    val btn = if ((gs("gestureClickType", 1) as Int) == 0) 0 else 2
                    sendMouseButtonEv(btn, true); sendMouseButtonEv(btn, false)
                }
                gestureSlot = -1
            }
        }
    }

    // ============ 多指支持：控件矩形表 ============
    /** 虚拟按键/摇杆在屏幕上的矩形（用于判断某根手指是否落在控件上） */
    private val widgetRects = mutableListOf<android.graphics.RectF>()
    /** 按钮对象 → View，用于多指时手动兜底分发 */
    private val buttonViews = LinkedHashMap<FglButton, View>()
    /** 当前用于驱动虚拟鼠标的那根手指（-1 = 没有） */
    private var mousePointerId = -1
    private var mouseInited = false
    private var lastCursorLogMs = 0L
    /** 上一帧的抓取状态：用于检测"游戏内→游戏外"的切换瞬间 */
    private var lastGrabbing = false
    /** 游戏外光标的最后屏幕位置（不依赖游戏侧 mouseX，避免转视角后跳回中心） */
    private var outsideCursorX = -1f
    private var outsideCursorY = -1f
    private var mouseLastX = 0f
    private var mouseLastY = 0f

    /** 摇杆圆形区域（cx, cy, r）：四角不是摇杆，不能挡住虚拟鼠标 */
    private val joystickAreas = mutableListOf<FloatArray>()

    private fun clearWidgetRects() {
        widgetRects.clear()
        joystickAreas.clear()
        buttonViews.clear()
    }

    private fun addWidgetRect(l: Int, t: Int, w: Int, h: Int) {
        widgetRects.add(android.graphics.RectF(l.toFloat(), t.toFloat(),
            (l + w).toFloat(), (t + h).toFloat()))
    }

    /** 这个点是否落在任何虚拟控件上 */
    private fun isOnAnyWidget(x: Float, y: Float): Boolean {
        for (r in widgetRects) if (r.contains(x, y)) return true
        // 摇杆按圆形判定：正方形四角是空的，不该阻止滑动
        for (a in joystickAreas) {
            val dx = x - a[0]
            val dy = y - a[1]
            if (dx * dx + dy * dy <= a[2] * a[2]) return true
        }
        return false
    }

    // ===== 供 ControlWidget 调用的公开接口 =====

    fun sendKeyPublic(keyCode: Int, isDown: Boolean) = sendKey(keyCode, isDown)
    /**
     * 发送一个字符。
     *
     * 关键：优先用**键码模拟**（和虚拟按键同一条已验证的路径），
     * 因为 native 的 GLFW_invoke_Char 在部分环境是 NULL，
     * 直接 sendChar 会静默失败 —— 这就是"输入法能打字但游戏收不到"的原因。
     * 中文等无法映射的字符才回退到 sendChar。
     */
    fun sendCharPublic(ch: Char) {
        // 照搬 FCL：聊天栏输入必须走 char 通道（Char → CharMods 回退），
        // 不能用 keydown 键码模拟 —— 键码只能触发按键绑定，打不出字符。
        runCatching { CallbackBridge.sendChar(ch) }
            .onFailure { cursorLog("sendChar FAILED '${ch}': ${it.message}") }
    }

    /** 字符 → (GLFW 键码, 是否需要 Shift) */
    private fun charToGlfwKey(ch: Char): Pair<Int, Boolean>? = when (ch) {
        in 'a'..'z' -> Pair(65 + (ch - 'a'), false)
        in 'A'..'Z' -> Pair(65 + (ch - 'A'), true)
        in '0'..'9' -> Pair(48 + (ch - '0'), false)
        ' ' -> Pair(32, false)
        '\n' -> Pair(257, false)          // Enter
        '\t' -> Pair(258, false)          // Tab
        '.' -> Pair(46, false)
        ',' -> Pair(44, false)
        '/' -> Pair(47, false)
        ';' -> Pair(59, false)
        '\'' -> Pair(39, false)
        '[' -> Pair(91, false)
        ']' -> Pair(93, false)
        '\\' -> Pair(92, false)
        '-' -> Pair(45, false)
        '=' -> Pair(61, false)
        '`' -> Pair(96, false)
        '!' -> Pair(49, true)
        '@' -> Pair(50, true)
        '#' -> Pair(51, true)
        '$' -> Pair(52, true)
        '%' -> Pair(53, true)
        '^' -> Pair(54, true)
        '&' -> Pair(55, true)
        '*' -> Pair(56, true)
        '(' -> Pair(57, true)
        ')' -> Pair(48, true)
        '_' -> Pair(45, true)
        '+' -> Pair(61, true)
        ':' -> Pair(59, true)
        '"' -> Pair(39, true)
        '<' -> Pair(44, true)
        '>' -> Pair(46, true)
        '?' -> Pair(47, true)
        '{' -> Pair(91, true)
        '}' -> Pair(93, true)
        '|' -> Pair(92, true)
        '~' -> Pair(96, true)
        else -> null   // 中文等 → 回退 sendChar
    }
    fun showControlCenterPublic() { showControlCenter() }
    /** 退出游戏：主动结束 JVM 进程，彻底释放内存（不能只 finish()，那会留下 JVM 线程） */
    private fun exitGame() {
        runCatching {
            fglBridge.forceExit()   // nominal_exit(0) → onExit 回调 → System.exit(0)
        }.onFailure {
            android.os.Process.killProcess(android.os.Process.myPid())
        }
        finish()
    }

    fun showSoftKeyboardPublic() { showSoftKeyboard() }

    /** 切换控件层（ZL2 的 layer 语义） */
    fun switchControlLayer(layerId: String) {
        runCatching { virtualKeysLayerRef?.switchLayer(layerId) }
        cursorLog("switch layer -> $layerId")
    }
    fun sendMousePublic(button: Int, isDown: Boolean) = sendMouseButtonEv(button, isDown)
    fun postDelayedPublic(r: Runnable, ms: Long) { gestureHandler.postDelayed(r, ms) }
    fun removeCallbacksPublic(r: Runnable) { gestureHandler.removeCallbacks(r) }

    /** 按钮按下：视觉反馈 + 各种动作 + 按键输出 */
    fun controlButtonDown(b: FglButton, v: View) {
        runCatching {
            v.alpha = 1f
            if (b.openMenu) showControlCenter()
            if (b.inputText) showSoftKeyboard()
            if (b.outputText.isNotEmpty()) b.outputText.forEach { CallbackBridge.sendChar(it) }
            if (b.toggleable) {
                val st = btnStates.getOrPut(b) { BtnState() }
                st.toggleOn = !st.toggleOn
                b.pressKeys.forEach { sendKey(it, st.toggleOn) }
                b.pressMouse.forEach { sendMouseButtonEv(it, st.toggleOn) }
            } else {
                b.pressKeys.forEach { sendKey(it, true) }
                b.pressMouse.forEach { sendMouseButtonEv(it, true) }
            }
            cursorLog("btn DOWN ${b.text} keys=${b.pressKeys} mice=${b.pressMouse}")
        }
    }

    /** 按钮抬起：恢复视觉 + 释放按键 */
    fun controlButtonUp(b: FglButton, v: View) {
        runCatching {
            v.alpha = ((b.alpha / 100f) * panelAlpha).coerceIn(0.55f, 1f)
            if (!b.toggleable) {
                b.pressKeys.forEach { sendKey(it, false) }
                b.pressMouse.forEach { sendMouseButtonEv(it, false) }
            }
            cursorLog("btn UP ${b.text}")
        }
    }

    /** 找出落在某点的按钮（多指兜底分发用） */
    private fun findButtonAt(x: Float, y: Float): Pair<FglButton, View>? {
        for ((b, v) in buttonViews) {
            val l = v.left.toFloat()
            val t = v.top.toFloat()
            if (x >= l && x <= l + v.width && y >= t && y <= t + v.height) return b to v
        }
        return null
    }

    /**
     * 多指虚拟鼠标：只处理"没有落在控件上"的那根手指。
     * 这样一指推摇杆、一指滑屏幕、多指点按键可以同时进行，互不干扰。
     * @return 是否消费了事件
     */
    private fun handleVirtualMouseMulti(ev: MotionEvent): Boolean {
        if (mouseMode <= 0) return false
        if (controlCenter?.visibility == android.view.View.VISIBLE) return false
        if (inGameEditor != null) return false

        var consumed = false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = ev.actionIndex
                val x = ev.getX(idx)
                val y = ev.getY(idx)
                if (mousePointerId == -1 && !isOnAnyWidget(x, y)) {
                    mousePointerId = ev.getPointerId(idx)
                    mouseLastX = x
                    mouseLastY = y
                    // 首次触摸：以触点为基准，避免初始值错误导致光标整体偏移
                    if (!mouseInited) {
                        mouseInited = true
                        vMouseX = x
                        vMouseY = y
                        runCatching { sendCursorScaled(vMouseX, vMouseY) }
                    }
                    consumed = true
                    if (mouseMode == 2) {
                        // 点击控制：绝对定位 + 自动左键
                        vMouseX = x; vMouseY = y
                        runCatching { sendCursorScaled(x, y) }
                        runCatching { CallbackBridge.sendMouseKeycode(0, 0, true) }
                        runCatching { CallbackBridge.sendMouseKeycode(0, 0, false) }
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(mousePointerId)
                if (idx >= 0) {
                    val x = ev.getX(idx)
                    val y = ev.getY(idx)
                    if (mouseMode == 1) {
                        val touchpad = gs("touchpadMode", false) as Boolean
                        val grabbing = runCatching { CallbackBridge.isGrabbing() }.getOrDefault(false)
                        val captureSens = (gs("mouseCaptureSens", 100) as Int) / 100f
                        val baseSens = if (grabbing) mouseSensitivity * captureSens else mouseSensitivity
                        val sens = if (touchpad) baseSens * 1.6f else baseSens
                        vMouseX += (x - mouseLastX) * sens
                        vMouseY += (y - mouseLastY) * sens
                        runCatching { sendCursorScaled(vMouseX, vMouseY) }
                    }
                    mouseLastX = x
                    mouseLastY = y
                    consumed = true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val idx = ev.actionIndex.coerceIn(0, ev.pointerCount - 1)
                if (ev.getPointerId(idx) == mousePointerId || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    mousePointerId = -1
                    consumed = true
                }
            }
        }
        return consumed
    }

    // ============ 虚拟鼠标（两种形态） ============

    /** 虚拟鼠标两种形态：
     *  点击模式(1)：点到哪鼠标跳到哪 + 自动左键点击一次
     *  跟随模式(2)：滑动屏幕，鼠标按灵敏度相对位移（不点击，点击靠左/右键按钮） */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        // 照搬 FCL 架构：不在 Activity 里手动拦截/分发触摸。
        // 虚拟鼠标是独立的 TouchPadView（铺在最底层），按钮/摇杆在上层，
        // 多指由 Android 原生分发处理 → 天然互不干扰。
        return super.dispatchTouchEvent(ev)
    }

    /**
     * FCL 没有独立的"左键/右键"悬浮按钮 —— 点击交给点击模式自身，
     * 右键用虚拟按键布局里的鼠标键（GLFW button 1）。
     * 这里保留空实现仅为兼容旧调用点。
     */
    private fun updateMouseButtons() { }

    // 软键盘输入框（照搬 FCL TouchCharInput）
    private var softEdit: TouchCharInput? = null
    /** 输入放大镜 */
    private var inputMagnifier: InputMagnifierView? = null

    /** 输入放大镜抓帧循环 */
    private var magnifierCaptureR: Runnable? = null

    /** 唤起系统输入法（照搬 FCL TouchCharInput + 放大镜） */
    private fun showSoftKeyboard() {
        cursorLog("SHOW KEYBOARD called")
        val edit = softEdit ?: TouchCharInput(this).also { input ->
            input.setCharacterSender(object : TouchCharInput.CharacterSender {
                override fun sendBackspace() {
                    runCatching { CallbackBridge.sendKeycode(259, '\u0000', 0, 0, true) }
                    runCatching { CallbackBridge.sendKeycode(259, '\u0000', 0, 0, false) }
                }
                override fun sendEnter() {
                    runCatching { CallbackBridge.sendKeycode(257, '\u0000', 0, 0, true) }
                    runCatching { CallbackBridge.sendKeycode(257, '\u0000', 0, 0, false) }
                }
                override fun sendChar(character: Char) {
                    if (sendCharLogCount < 20) {
                        sendCharLogCount++
                        val diag = runCatching {
                            org.lwjgl.glfw.CallbackBridge.nativeCharDiag()
                        }.getOrDefault("diag-failed")
                        cursorLog("sendChar '${character}' code=${character.code} $diag")
                    }
                    sendCharPublic(character)
                }
            })
            input.onKeyboardHidden = {
                // 输入法收起 → 把焦点还给游戏视图
                runCatching {
                    textureView?.requestFocus()
                    textureView?.requestPointerCapture()
                }
                stopMagnifierCapture()
            }
            softEdit = input
        }
        if (edit.parent == null) {
            // 关键：不能是 1x1！很多系统输入法对极小输入框拒绝弹出软键盘。
            // 用正常尺寸 + alpha=0（FCL 同款：看不见但能正常唤起 IME）。
            val dens = resources.displayMetrics.density
            val lp = FrameLayout.LayoutParams((200 * dens).toInt(), (48 * dens).toInt())
            lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            edit.alpha = 0f
            edit.isFocusable = true
            edit.isFocusableInTouchMode = true
            val parent: android.view.ViewGroup = virtualKeysLayer ?: gameRoot
                ?: findViewById(android.R.id.content)
            parent.addView(edit, lp)
            cursorLog("IME view added: ${lp.width}x${lp.height} alpha=0")
        }

        // 放大镜：总开关关闭时不启用
        if (!(gs("imeMagnifierEnabled", true) as Boolean)) {
            inputMagnifier?.visibility = android.view.View.GONE
            edit.switchKeyboardState()
            return
        }
        // 放大镜：加到 content 顶层，输入时浮在画面上
        val mag = inputMagnifier ?: InputMagnifierView(this).also { m ->
            (findViewById<FrameLayout>(android.R.id.content)).addView(m, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            inputMagnifier = m
        }
        textureView?.let { tv ->
            mag.setup(tv, edit, gs("imeMagnifierAutoShow", true) as Boolean)
            mag.autoShowCallback = { on ->
                ss("imeMagnifierAutoShow", on)
            }
        }
        startMagnifierCapture()

        edit.switchKeyboardState()
    }

    /** 放大镜抓帧循环（可见时 30fps，隐藏时不抓） */
    private fun startMagnifierCapture() {
        stopMagnifierCapture()
        val r = object : Runnable {
            override fun run() {
                if (destroyed) return
                runCatching { inputMagnifier?.captureFrame() }
                gestureHandler.postDelayed(this, 33L)
            }
        }
        magnifierCaptureR = r
        gestureHandler.postDelayed(r, 33L)
    }

    private fun stopMagnifierCapture() {
        magnifierCaptureR?.let { gestureHandler.removeCallbacks(it) }
        magnifierCaptureR = null
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        surfaceTextureRef = surface
        trace("onSurfaceTextureAvailable enter")
        // 渲染分辨率缩放：MobileGL 有 2 秒 GPU 看门狗，首帧负载过大（尤其纯解释执行时）
        // 会被判定为设备丢失。按比例降低渲染分辨率可显著降低首帧 GPU 时间。
        viewWidth = width
        viewHeight = height
        val scale = readSettings().optDouble("renderScale", 1.0).takeIf { it in 0.25..1.0 } ?: 1.0
        val rw = (width * scale).toInt().coerceAtLeast(320)
        val rh = (height * scale).toInt().coerceAtLeast(240)
        runCatching { surface.setDefaultBufferSize(rw, rh) }
        trace("renderScale=$scale 渲染分辨率=${rw}x${rh} (视图 ${width}x${height})")
        val nativeSurface = Surface(surface)
        gameSurface = nativeSurface
        surfWidth = rw
        surfHeight = rh
        //关键：把渲染窗口交给 native 层（对齐 onSurfaceTextureAvailable）
        trace("before setupBridgeWindow")
        org.lwjgl.glfw.CallbackBridge.setupBridgeWindow(nativeSurface)
        trace("after setupBridgeWindow")
        // 白屏根因：SDLSurface.surfaceChanged() 用 CallbackBridge.windowWidth/windowHeight
        // 静态字段做窗口尺寸，之前一直没设（=0）→ SDL 窗口 0x0 → 渲染 buffer 空 → 白屏。
        // FCL 金标准在 prepareSurface 之前显式赋值。
        org.lwjgl.glfw.CallbackBridge.windowWidth = rw
        org.lwjgl.glfw.CallbackBridge.windowHeight = rh
        // 对齐 FCL/ZL2：surface 就绪时必须把游戏 Surface 绑定进 SDL 桥。
        // 之前缺这一步 → sdl-init.txt 显示 step7 surface=null → 游戏窗口无渲染目标 → 黑屏。
        runCatching {
            com.fusiongl.shell.sdl.SdlBridge.prepareSurface(
                this, nativeSurface, window.decorView as? android.view.ViewGroup, this
            )
            com.fusiongl.shell.sdl.SdlBridge.syncResolution(rw, rh)
            trace("SdlBridge.prepareSurface done")
        }.onFailure { trace("prepareSurface 失败: ${it.message}") }
        if (launched) {
            // 从后台切回：JVM 已在跑，但 EGL 窗口 surface 还指向已销毁的旧 Surface
            // → 必须重绑，否则全黑。等一帧再绑，确保 Surface 已真正就绪。
            trace("surface 重建：重绑 EGL 窗口")
            window.decorView.postDelayed({
                runCatching { FglNative.nativeRebindSurface() }
                    .onFailure { trace("nativeRebindSurface 失败: ${it.message}") }
            }, 120)
            return
        }
        launched = true
        val inst = instance ?: return
        post("渲染窗口就绪，启动 ${inst.name}…")
        trace("before launchGame")
        launchGame(inst)
        trace("after launchGame called")
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        // 横竖屏切换（sensorLandscape）后必须同步 buffer 尺寸 + SDL 窗口尺寸，
        // 否则游戏仍按旧尺寸渲染，画面只占屏幕一角、其余白屏。
        trace("onSurfaceTextureSizeChanged enter ${width}x${height}")
        val scale = readSettings().optDouble("renderScale", 1.0).takeIf { it in 0.25..1.0 } ?: 1.0
        val rw = (width * scale).toInt().coerceAtLeast(320)
        val rh = (height * scale).toInt().coerceAtLeast(240)
        runCatching { surface.setDefaultBufferSize(rw, rh) }
        surfWidth = rw
        surfHeight = rh
        org.lwjgl.glfw.CallbackBridge.windowWidth = rw
        org.lwjgl.glfw.CallbackBridge.windowHeight = rh
        runCatching {
            com.fusiongl.shell.sdl.SdlBridge.syncResolution(rw, rh)
        }.onFailure { trace("sizeChanged syncResolution 失败: ${it.message}") }
        trace("onSurfaceTextureSizeChanged 渲染分辨率=${rw}x${rh}")
    }
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (surfaceTextureRef === surface) surfaceTextureRef = null
        return true
    }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    private fun readSettings(): org.json.JSONObject {
        return runCatching {
            org.json.JSONObject(File("/sdcard/MC实例/fusiongl_settings.json").readText())
        }.getOrElse { org.json.JSONObject() }
    }

    private fun startGameService() {
        runCatching { startService(Intent(this, GameService::class.java)) }
    }

    private fun launchGame(inst: McInstance) {
        startGameService()
        // 大栈线程启动 JVM：ZL2/Pojav 标准做法。默认 Java Thread 栈仅 1MB，
        // JVM 初始化 + 信号处理链需要更大栈，否则地址计算溢出触发
        // "Field too big for insn" 崩在 JNI_CreateJavaVM。
        Thread(null, {
            try {
                val gameRoot = File("/sdcard/MC实例")
                val nativeLibDir = applicationInfo.nativeLibraryDir ?: ""

                // JRE 选择
                val jsonFile = File(inst.dir, "${inst.dir.name}.json")
                    .takeIf { it.isFile }
                    ?: throw IllegalArgumentException("版本 JSON 不存在")
                val json = org.json.JSONObject(jsonFile.readText())
                val jsonJavaMajor = json.optJSONObject("javaVersion")?.optInt("majorVersion", 0) ?: 0
                var javaMajor = jsonJavaMajor
                // Cleanroom（1.12.2，class 69）必须用 Java 25。
                // 判定统一走 RuntimeInstaller.pickForLaunch（与预检共用），
                // 覆盖 Nova（继承链）和本体（Foundation 主类）两种情况。
                val isCleanroomForJre = LoaderDetector.detect(inst.dir) == LoaderKind.CLEANROOM
                if (isCleanroomForJre) {
                    javaMajor = 25
                    trace("Cleanroom 实例：强制 Java 25（json javaMajor=$jsonJavaMajor）")
                } else if (javaMajor == 0) {
                    javaMajor = 8
                }
                // Cleanroom 锁定 jre25v2（绕过手选残留）；其余走统一入口
                val jreName = RuntimeInstaller.pickForLaunch(this@GameActivity, inst.dir)
                trace("JRE 选择: name=$jreName (json javaMajor=$javaMajor cleanroom=$isCleanroomForJre)")
                val jreMaybe = RuntimeInstaller.install(this, jreName) { msg ->
                    post(msg); trace("JRE install: $msg")
                }
                val jre = jreMaybe ?: run { post("JRE $jreName 未就绪"); trace("JRE $jreName 未就绪"); return@Thread }
                // 已安装的 JRE 也要补装 cacio 需要的 AWT 桩 so（幂等）
                RuntimeInstaller.installJreNativeLibs(this, jre.dir)
                post("JRE: $jreName")
                // 启动前自动修复损坏的游戏库（.jar 开头非 PK → 重新下载）
                // 只检查当前实例，避免影响其它实例
                if (true) {  // 扫描 libraries，损坏的 jar 自动重下
                    post("检查游戏文件完整性…")
                    val repair = runCatching {
                        FglNative.nativeRepairCorruptJars(gameRoot.absolutePath)
                    }.getOrDefault("ERROR|跳过")
                    trace("repairCorruptJars: $repair")
                    if (repair.startsWith("OK") && !repair.contains("修复 0 个")) {
                        post("已修复损坏的文件: $repair")
                    }
                }
                // 配置自愈：启动前修掉会让 mod 初始化崩溃的配置问题
                // （TOML 重复表头 / 已知优化开关冲突），不依赖崩溃报告也能发现
                runCatching {
                    val cfgFixes = ConfigAutoFix.run(inst.dir) { trace(it) }
                    if (cfgFixes.isNotEmpty()) {
                        post("已修复配置问题: ${cfgFixes.size} 项")
                    }
                }.onFailure { trace("ConfigAutoFix 异常: $it") }
                // 默认中文：只在玩家没选过语言时补 lang:zh_cn
                runCatching {
                    val runDir = com.fusiongl.shell.fcl.FglGameRepository(gameRoot)
                        .getRunDirectory(inst.dir.name)
                    ConfigAutoFix.ensureDefaultLanguage(runDir) { trace(it) }?.let { trace("ConfigAutoFix: $it") }
                }.onFailure { trace("ensureDefaultLanguage 异常: $it") }
                // 启动前清理：只清磁盘垃圾。
                // 杀后台进程（cleanSystemMemory）默认**不在启动时自动做**——
                // 实测会误伤依赖进程导致进游戏后被系统杀掉，改为设置页手动触发。
                runCatching {
                    if (readSettings().optBoolean("autoCleanBeforeLaunch", false)) {
                        post("清理系统内存…")
                        val r = MemoryCleaner.cleanSystemMemory(this@GameActivity) { trace(it) }
                        trace("MemoryCleaner: ${MemoryCleaner.summary(r)}")
                    }
                    // 磁盘清理只给 Cleanroom 做：它会按「保留最新 N 个」删除
                    // /sdcard/MC实例/logs 和 crash-reports，属于全局目录，
                    // 对其它实例来说是不该发生的副作用。
                    // 注意：这里在 loaderKind 计算之前，直接就地检测一次。
                    val crForDisk = LoaderDetector.detect(inst.dir) == LoaderKind.CLEANROOM
                    if (crForDisk) {
                        MemoryCleaner.cleanDisk(this@GameActivity, deep = false) { trace(it) }
                    }
                }.onFailure { trace("MemoryCleaner 异常: $it") }
                // libjli 的 SetExecName 补丁把 JRE home 兜底到 /data/data/<pkg>/storage/jvm，
                // 建一层软链让 JLI 真能找到 <home>/lib/jvm.cfg（否则 Error: no known VMs）
                trace("before ensureStorageJvm")
                trace("storage/jvm: " + ensureStorageJvm(jre.dir))
                trace("after ensureStorageJvm")

                // 渲染器：优先用系统里已安装的插件（MGL / FusionGL），找不到才用内置副本
                // 用户要求：渲染器固定用我们自己的 FusionGL（top.fusiongl.plugin），插针必开
                val preferPkg = readSettings().optString("rendererPackage", "top.fusiongl.plugin")
                val pluginDir = RendererInstaller.findPluginDir(this, preferPkg)
                val rendererDir = pluginDir ?: RendererInstaller.install(this) { post(it) }
                trace("渲染器目录: ${rendererDir?.absolutePath} (插件=${pluginDir != null})")

                // FusionGL 渲染器是双内核：libng_gl4es.so 是入口/调度层
                // （EGL + 插针 + 按 DRIVER_PATH 选择后端），libMobileGL.so 是纯 GL 层。
                // GTNH(1.7.10 + Angelica) 必须走 gl4es 入口（与 ZL2 一致），
                // 配合 DRIVER_PATH 指向 Vulkan 驱动插件才能拿到 GL 4.x。
                // FusionGL 渲染器是双内核入口（libng_gl4es.so）：
                // 它自己按 GPU/驱动判断走 "MobileGL G720-tuned DirectVulkan"
                // 还是 "NG-GL4ES" 内核（字符串里有 FUSION_FORCE_LEGACY/MODERN 开关）。
                // 启动器绝不能替它选 libMobileGL.so —— 那会绕过入口层，
                // 导致插针/后端调度全部失效（GTNH 白屏的直接原因）。
                val glLibName = RendererInstaller.GL_LIBRARY
                // 按 ZL2 的方式：渲染器的 gl/egl 名字和全部环境变量都来自插件 manifest。
                // 启动器不替渲染器选后端，也不硬编码 LIB_MESA_NAME/FUSION_* 等。
                val rendererPlugin = RendererPluginReader.find(this@GameActivity, RendererInstaller.RENDERER_PACKAGES)
                trace("插件渲染器: ${rendererPlugin?.packageName} id=${rendererPlugin?.rendererId} gl=${rendererPlugin?.glName} egl=${rendererPlugin?.eglName}")
                val rendererSo = rendererDir?.let { File(it, glLibName) }
                trace("GL 库: $glLibName")

                unzipComponents()
                // stdio 重定向：FCL 的 execute() 第一步就是 redirectStdio，
                // 不重定向的话游戏 JVM 的 stdout/stderr 无处可去，可能直接 abort。
                val logDir = File(android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher/game-log")
                logDir.mkdirs()
                // 按实例名隔离日志：测多个实例时不再互相覆盖
                val safeName = inst.dir.name.map { if (it.isLetterOrDigit() || it == '_' || it == '-' || it == '.') it else '_' }.joinToString("")
                val logFile = File(logDir, "latestlog-$safeName.txt")
                if (!logFile.exists()) logFile.createNewFile()
                trace("before redirectStdio")
                runCatching { android.system.Os.setenv("FGL_INSTANCE", safeName, true) }
                runCatching { android.system.Os.setenv("FGL_JAVA_MAJOR", RuntimeInstaller.majorOf(jreName).toString(), true) }
                runCatching { fglBridge.redirectStdio(logFile.absolutePath) }
                trace("after redirectStdio")

                // ===== 启动计划全部由 Rust 生成=====
                val planInput = listOf(
                    jre.dir.absolutePath, jre.libDir.absolutePath, jre.serverDir.absolutePath,
                    jre.jliDir.absolutePath, gameRoot.absolutePath, nativeLibDir,
                    rendererDir?.absolutePath ?: "", cacheDir.absolutePath,
                    surfWidth.toString(), surfHeight.toString()
                ).joinToString("|")
                trace("before nativePlanLaunch")
                val plan = FglNative.nativePlanLaunch(planInput)
                trace("after nativePlanLaunch")
                if (plan.startsWith("ERROR|")) throw IllegalArgumentException(plan)

                // 渲染环境：插件 manifest 的 pojavEnv 先应用（对齐 ZL2 的插件加载），
                // 随后按 ZL2 金标准覆盖后端类型：MOBILEGL_BACKEND_TYPE=DirectVulkan。
                // 插件默认是 DirectGLES（Krypton，GL 3.1），Angelica 要 GL 3.3 core 会崩：
                // "requires an OpenGL 3.3 core profile context, driver returned 3.1 Krypton"。
                runCatching {
                    rendererPlugin?.env?.forEach { (k, v) ->
                        android.system.Os.setenv(k, v, true)
                        trace("插件env $k=$v")
                    }
                    // 按版本区分 EGL 绑定 API（渲染器 bug 根因修复）：
                    // - 1.7.10/1.12.1（jre8，LWJGL 2）需要 desktop OpenGL（EGL_OPENGL_API），
                    //   统一 opengles3（GLES）会让 LWJGL 2 的 desktop GL 调用失败，
                    //   gl_bridge.c 里 "No context is current" -> SIGSEGV 崩在 Mali 驱动。
                    // - 现代版本（LWJGL 3 / lwjgl3ify）用 opengles3（GLES）已验证可进。
                    // 音频：OpenAL Soft 在 Android 上必须显式指定 OpenSL ES 后端。
                    // 不设时它按默认顺序探测（AAudio/Oboe），在这台设备上探测失败
                    // → alcOpenDevice 返回 NULL → MC 报 "Failed to open OpenAL device"
                    // → 全程静音。ZL2 同样硬编码这一项。
                    runCatching {
                        // 依次尝试：OpenSL → AAudio → Oboe。全部失败才彻底无声。
                        // 优先 oboe（不依赖 SDL3），再 opensl（需要 SDL3 已加载）
                        android.system.Os.setenv("ALSOFT_DRIVERS", "oboe,opensl", true)
                        // 打开 OpenAL 自身的详细日志（输出到 stderr，会进 jli-stderr）
                        android.system.Os.setenv("ALSOFT_LOGLEVEL", "3", true)
                        // 禁用 HRTF/效果器，减少初始化依赖
                        android.system.Os.setenv("ALSOFT_NO_CONFIG_UTIL", "1", true)
                        trace("ALSOFT_DRIVERS=opensl,aaudio,oboe LOGLEVEL=3")
                    }.onFailure { trace("ALSOFT setenv 失败: ${it.message}") }

                    val legacyGl = jreName.contains("8")
                    val glApi = if (legacyGl) "opengles3_desktopgl" else "opengles3"
                    android.system.Os.setenv("SDL_OPENGL_LIBRARY", glApi, true)
                    android.system.Os.setenv("POJAV_RENDERER", glApi, true)
                    // 关键：强制分派层（dispatch.c）选对内核。
                    // 分派层读 zalith-game.cfg（ZL2 硬编码路径），我们的启动器不写它
                    // 会读到 ZL2 残留误判，所以用 FUSION_FORCE_* 强制：
                    //  - 1.7.10/1.12.1（java8）→ LEGACY → DirectGLES（固定管线需要）
                    //  - 现代（1.17+）→ MODERN → DirectVulkan
                    if (legacyGl) {
                        android.system.Os.setenv("FUSION_FORCE_LEGACY", "1", true)
                    } else {
                        android.system.Os.setenv("FUSION_FORCE_MODERN", "1", true)
                    }
                    trace("EGL API: $glApi (legacy=$legacyGl, 后端=${if (legacyGl) "DirectGLES" else "DirectVulkan"})")
                    // 后端：java8 自动 DirectGLES（固定管线），现代 DirectVulkan
                    android.system.Os.setenv("MOBILEGL_BACKEND_TYPE", if (legacyGl) "DirectGLES" else "DirectVulkan", true)
                    // ZL2 金标准关键项：DRIVER_PATH 指向 Vulkan 驱动插件。
                    // FusionGL 的 G720-tuned MobileGL kernel 靠它加载 Vulkan 后端；
                    // 缺了就 fallback 到 NG-GL4ES(Krypton GL 3.1)，
                    // Angelica 要 GL 3.3 core 会崩 "driver returned 3.1 Krypton"。
                    runCatching {
                        val vkPkg = "com.mio.plugin.renderer.purplevk2500d.r27.sdk30.a6xx"
                        val ai = packageManager.getApplicationInfo(vkPkg, 0)
                        val vkDir = ai.nativeLibraryDir
                        if (!vkDir.isNullOrEmpty()) {
                            android.system.Os.setenv("DRIVER_PATH", vkDir, true)
                            trace("DRIVER_PATH=$vkDir")
                        }
                    }.onFailure { trace("DRIVER_PATH 设置失败: ${it.message}") }
                    val eglAbs = rendererPlugin?.eglName ?: rendererSo?.absolutePath
                    if (!eglAbs.isNullOrEmpty()) {
                        android.system.Os.setenv("POJAVEXEC_EGL", eglAbs, true)
                        android.system.Os.setenv("SDL_EGL_LIBRARY", eglAbs, true)
                    }
                    // java8(1.7.10) 必须 DirectGLES：DirectVulkan 会卡在 LWJGL 初始化（实测）。
                    if (legacyGl) {
                        android.system.Os.setenv("MOBILEGL_BACKEND_TYPE", "DirectGLES", true)
                        trace("java8 强制 MOBILEGL_BACKEND_TYPE=DirectGLES")
                    }
                    if (rendererPlugin?.env?.containsKey("LIB_MESA_NAME") != true && eglAbs != null) {
                        android.system.Os.setenv("LIB_MESA_NAME", eglAbs, true)
                    }
                    // 渲染器快捷设置：插针倍数 / 超分比例（默认 2倍 + 87.5%，对齐 ZL2）。
                    // 用 RendererConfig 统一生成，面板里改的值会真正生效。
                    val rcfg = RendererConfig.read(readSettings())
                    RendererConfig.applyEnv(rcfg) { k, v ->
                        android.system.Os.setenv(k, v, true)
                        trace("渲染配置 $k=$v")
                    }
                }

                val jvmArgs = mutableListOf<String>()
                var nativeLdApplied = false
                plan.lines().forEach { line ->
                    val seg = line.split("|", limit = 3)
                    when (seg[0]) {
                        "ENV" -> {
                            // 两套 ld path 严格分开（env_dlopen 审计结论）：
                            //  - LD_LIBRARY_PATH 是给子进程/JVM 用的环境变量版（lwjgl natives 优先、不含 JRE），
                            //    用 Os.setenv 即可，绝不喂给 native linker。
                            //  - __FGL_NATIVE_LD_PATH 是 native linker 版（含 jli + server），
                            //    只有它才交给 FglBridge.setLdLibraryPath。
                            runCatching { android.system.Os.setenv(seg[1], seg[2], true) }
                            when (seg[1]) {
                                "__FGL_NATIVE_LD_PATH" -> if (!nativeLdApplied) {
                                    fglBridge.setLdLibraryPath(seg[2])
                                    nativeLdApplied = true
                                }
                                "HOME" -> {
                                    // 主启动器 HOME 对齐 external files 目录；Kotlin 侧可覆盖 Rust plan 的取值。
                                    val externalFiles = getExternalFilesDir(null)?.absolutePath
                                    if (!externalFiles.isNullOrEmpty()) {
                                        runCatching { android.system.Os.setenv("HOME", externalFiles, true) }
                                    }
                                }
                                "MOD_ANDROID_RUNTIME" -> {
                                    // 真实 app_runtime_mod 路径（getDir("runtime_mod", 0)），可空但主启动器有值。
                                    val runtimeMod = getDir("runtime_mod", 0).absolutePath
                                    runCatching { android.system.Os.setenv("MOD_ANDROID_RUNTIME", runtimeMod, true) }
                                }
                            }
                        }
                        "DLOPEN" -> fglBridge.dlopen(seg[1])
                        "ARG" -> jvmArgs.add(seg[1])
                    }
                }

                // ===== 启动层之外：对齐 launchJvm 的完整 native 链 =====
                // DALVIK_JAVAVM / DALVIK_APPLICATION：libpojavexec 靠这两个把 ART JVM
                // 与 Application 传给 JNI 层，缺了 JLI_Launch 后 JVM 初始化直接崩。
                // 关键：egl_bridge.c 的 pojavInitOpenGL 直接 strcmp(getenv("FORCE_VSYNC"),...)
                // 没设就是 NULL → SIGSEGV（实测崩在 pojavInit+0x2c）。
                runCatching { android.system.Os.setenv("FORCE_VSYNC", "false", true) }
                runCatching { android.system.Os.setenv("POJAV_VSYNC_IN_ZINK", "false", true) }
                runCatching {
                    val vmPtr = com.fusiongl.shell.bridge.FglBridge.getJavaVMPointer()
                    val appObj = com.fusiongl.shell.bridge.FglBridge.jObjectToString(applicationContext)
                    android.system.Os.setenv("DALVIK_JAVAVM", vmPtr.toString(), true)
                    android.system.Os.setenv("DALVIK_APPLICATION", appObj ?: "", true)
                }
                // launchJvm 调用顺序（严格遵守）：
                //   setupExitMethod → initializeGameExitHook → chdir → launchJVM
                // 上面的 LoggerBridge.startLogger 与 plan ENV/DLOPEN 已完成，
                // 所以这里从 setupExitMethod 开始，紧接着初始化 exit hook。
                trace("before setupExitMethod")
                fglBridge.setupExitTrap(fglBridge)
                trace("after setupExitMethod")
                trace("before initExitHook")
                // native_hooks/{exit_hook,sdl_hook,sdl_dlopen_hook,chmod_hook}.c 都编译在 libpojavexec.so 里，
                // FglBridge.initializeHooks() 就是 FCL 的 FCLBridge.initializeHooks()。
                // GTNH（lwjgl3ify → LWJGL 3.4 → SDL3）依赖 create_sdl_hooks/create_sdl_dlopen_hooks，
                // 不调用会在 org.lwjglx.SDLException: Could not initialize SDL 处失败。
                // 纯原版 1.7.10 走 RFB（jre21）时 FMLCorePlugin 读 binary patch 会被
                // bytehook 干扰卡死；ZL2 原生层无 hook，对齐它跳过全部 hook。
                val skipNativeHooks = jreName.contains("8") ||
                    (jreName.contains("21") && inst.dir.name.contains("1.7.10", true))
                if (!skipNativeHooks) {
                    runCatching { com.fusiongl.shell.bridge.FglBridge.initializeHooks() }
                        .onFailure { trace("initializeHooks 失败: ${it.message}") }
                } else {
                    trace("跳过 initializeHooks（java8 或 RFB 1.7.10，避免 bytehook 干扰）")
                }
                trace("after initExitHook")
                // ===== 版本隔离：工作目录必须是「实例目录」而不是 game_root =====
                // 原来 chdir(game_root) 会让所有实例共用同一个 config/scripts/saves，
                // 即版本隔离完全失效。实测后果：
                //   Nova 的 scripts/（117 个 .zs，含 contenttweaker/block.zs）
                //   永远读不到 -> ContentTweaker 物品未注册 ->
                //   ArtisanWorktables 注册配方抛
                //   "Unable to find registered item: contenttweaker:extrememachineblock"
                //   启动直接失败。
                // 每个实例目录都有自己的 config（实测全部存在），因此改回实例目录。
                // 实例目录不可用时回退 game_root，避免影响异常情况。
                // 工作目录统一为「实例目录」，所有加载器一致（真正的版本隔离）。
                // 之前固定用 game_root，导致所有实例共用同一份 config/scripts/saves：
                // Nova 的 117 个 ZenScript 读不到 -> ContentTweaker 物品未注册 ->
                // ArtisanWorktables 报 "Unable to find registered item" 启动失败。
                // 其它实例本来也是用别的启动器按实例目录隔离跑过的，
                // 各自都有完整 config（GTNH 17269 个），因此统一隔离是正确的。
                val workDir = if (inst.dir.isDirectory) inst.dir else gameRoot
                fglBridge.chdir(workDir.absolutePath)
                trace("工作目录(版本隔离): ${workDir.absolutePath}")

                // dlopenEngine()：libopenal 必须在 DLOPEN 之后、JVM 启动之前加载
                // 音频：先把 SDL3 和 openal 解压到可控目录，然后跑一次完整探测
                val sdl3Path = ensureLibExtracted("libSDL3.so", 100_000)
                val oalPath = ensureOpenalExtracted()

                // 完整音频诊断：直接调 OpenAL 的 C API，把设备枚举/打开结果全写出来
                runCatching {
                    val report = nativeAudioProbe(oalPath, sdl3Path)
                    cursorLog("========== 音频诊断 ==========\n$report")
                    trace("audio probe done")
                }.onFailure { cursorLog("nativeAudioProbe FAILED: ${it.message}") }

                // 预加载 SDL3（opensl 后端用 RTLD_NOLOAD 从它找 slCreateEngine）
                runCatching {
                    val ok = fglBridge.dlopen(sdl3Path)
                    cursorLog("SDL3 preload: $sdl3Path result=$ok")
                }.onFailure { cursorLog("SDL3 preload FAILED: ${it.message}") }
                runCatching {
                    val ok = fglBridge.dlopen(oalPath)
                    cursorLog("openal dlopen: path=$oalPath exists=${File(oalPath).isFile} result=$ok")
                    trace("openal dlopen path=$oalPath ok=$ok")
                }.onFailure { cursorLog("openal dlopen EXCEPTION: ${it.message}") }

                // Rust 组装游戏参数（classpath/mainClass/game args/账号/内存/JVM 参数）
                // 渲染器库选择：1.13+（无 lwjgl3ify、JRE>=17）用 MobileGL，
                // 老版本用 gl4es —— gl4es 只有 GL2.1，跑不了 Forge 早期窗口的 GL3.2 着色器。
                // 用户要求：渲染器用我们自己的 FusionGL（top.fusiongl.plugin）。
                // 插件目录里同时有 libng_gl4es.so 和 libMobileGL.so，按版本选：
                //  - 1.7.10（含 lwjgl3ify 的 GTNH）→ gl4es（ZL2 金标准也是 gl4es）
                //  - 1.13+（1.20.1 等）→ MobileGL（gl4es 只有 GL2.1，跑不了 Forge
                //    早期窗口的 GL3.2 shader）
                // 两者都是 FusionGL 插件自家的 so，插针 FUSION_FG_MULT 恒开。
                val hasLwjgl3ify = File(inst.dir, "mods").listFiles()
                    ?.any { it.name.startsWith("lwjgl3ify") } == true

                val componentsDir = File(filesDir, "components")
                unzipComponents()
                val acct = runCatching {
                    org.json.JSONObject(FglNative.nativeGetCurrentAccount(gameRoot.absolutePath))
                }.getOrElse { org.json.JSONObject() }

                // lwjgl3ify（GTNH）需要 LWJGL 3.4.x（含 org.lwjgl.sdl），其余用 3.3.3
                // 加载器类型检测（统一入口，替代散落的 isCleanroom 判断）
                val loaderKind = LoaderDetector.detect(inst.dir)
                val isCleanroomInstance = loaderKind == LoaderKind.CLEANROOM
                // 通知 native 层按加载器类型配置 hook（C 层读 FGL_LOADER_KIND）
                runCatching { android.system.Os.setenv("FGL_LOADER_KIND", loaderKind.name, true) }
                trace("loaderKind=$loaderKind nativeFlag=${loaderKind.nativeFlag}")
                val needLwjgl34 = hasLwjgl3ify ||
                    // 1.7.10 走 RFB（jre21）时，RFB 内嵌 version.json 的库闭包是 LWJGL 3.4.1
                    (jreName.contains("21") && inst.dir.name.contains("1.7.10", true)) ||
                    // Cleanroom 0.6.x：mmc-pack.json 的 org.lwjgl3 组件是 3.4.1，
                    // lwjglxx 1.1.22 也按 3.4.x 构建。用 3.3.3 会在
                    // org/lwjgl/system/Library 初始化阶段直接死掉（无 Java 异常）。
                    isCleanroomInstance
                // 免重装开关：/sdcard/MC实例/cleanroom_lwjgl.txt 写 3.3.3 或 3.4.1
                // 可强制指定 Cleanroom 用的 LWJGL 版本（调试用，改文件即生效）
                val lwjglOverride = runCatching {
                    File("/sdcard/MC实例/cleanroom_lwjgl.txt").readText().trim()
                }.getOrDefault("")
                val lwjglVer = if (isCleanroomInstance) {
                    // Cleanroom 用 3.4.3（Tessera bionic native + 3.4.3 core jar +
                    // 已 patch 的 pojav merged-modules），修复 JDK25 FFM downcall bug。
                    // override 仅允许调试回退 3.3.3/3.4.1。
                    if (lwjglOverride == "3.3.3" || lwjglOverride == "3.4.1") lwjglOverride else "3.4.3"
                } else if (needLwjgl34) "3.4.1" else "3.3.3"
                runCatching { unzipLwjgl(lwjglVer) }
                trace("LWJGL 版本: $lwjglVer (lwjgl3ify=$needLwjgl34)")

                val actualJava = RuntimeInstaller.majorOf(jreName)
                trace("实际 JRE 主版本=$actualJava (json=$javaMajor)")

                // ===== 用 FCL 的 DefaultLauncher 组装参数 =====
                // 先算好 native 库搜索路径：既是 setLdLibraryPath 的值，也是 ${natives_directory} 的替换值
                val lwjglNatives = File(filesDir, "components/lwjgl/$lwjglVer/natives/arm64-v8a")
                    .takeIf { it.isDirectory }?.absolutePath
                    ?: File(filesDir, "components/lwjgl/3.3.3/natives/arm64-v8a").absolutePath
                val fglLibPath = listOf(
                    jre.jliDir.absolutePath, jre.serverDir.absolutePath, jre.libDir.absolutePath,
                    "/system/lib64", "/vendor/lib64", "/vendor/lib64/hw", "/system_ext/lib64",
                    nativeLibDir, componentsDir.absolutePath, lwjglNatives
                ).joinToString(":")

                // 渲染器：FCL 会把 ${gl_lib_name}/${egl_lib_name} 替换成这两个值。
                // 用绝对路径（与旧 LaunchArgsBridge 一致，已验证可加载）。
                val rendererSoPath = rendererPlugin?.glName?.takeIf { it.isNotBlank() }
                    ?: rendererSo?.absolutePath ?: "$nativeLibDir/$glLibName"
                val rendererEglPath = rendererPlugin?.eglName?.takeIf { it.isNotBlank() }
                    ?: rendererSoPath
                val rendererObj = com.mio.data.Renderer(
                    rendererPlugin?.displayName ?: rendererDir?.name ?: "FusionGL",
                    rendererPlugin?.nativeLibDir ?: rendererDir?.absolutePath ?: nativeLibDir,
                    rendererSoPath,
                    rendererEglPath
                )

                trace("isCleanroom=$isCleanroomInstance")
                FclLaunchBridge.setupPaths(
                    context = this,
                    gameRoot = gameRoot,
                    logDir = File(gameRoot, "log"),
                    lwjglDir = File(filesDir, "components/lwjgl"),
                    componentsDir = componentsDir,
                    // Cleanroom 自定义 classloader 下 MioLibPatcher 的
                    // ClassFileTransformer patch org/lwjgl/system/Library 会触发
                    // different classloader → Foundation System.exit(0)。禁用。
                    // 代价：Cleanroom 实例 OpenAL 可能静音，先确认能否进主页面。
                    enableMioLibPatcher = loaderKind.allowMioLibPatcher
                )

                // 内存：实例单独设置优先，否则用全局默认
                val perInstMb = runCatching {
                    FglNative.nativeGetInstanceMemory("/sdcard/MC实例|${inst.name}")
                        .trim().toIntOrNull() ?: 0
                }.getOrDefault(0)
                var memMb = if (perInstMb > 0) perInstMb else readSettings().optInt("memoryMb", 2048)
                if (perInstMb > 0) trace("内存: 实例覆盖 ${perInstMb}MB")
                else trace("内存: 全局默认 ${memMb}MB")
                // GTNH 2.9.0 是超大型整合包（300+ mod），ZL2 金标准用 4GB。
                // 2GB 会在加载中因堆压力导致渲染管线异常/白屏。
                if (inst.name.contains("GTNH", true)) memMb = maxOf(memMb, 4073)
                // Cleanroom / 大型整合包：按 mod 数量自动提高堆。
                // 实测 2GB 跑 255 mod 的 Cleanroom 会在 LWJGL 初始化阶段被系统
                // 静默杀掉（无 Java 异常，日志断在 MioLibPatcher 打补丁处）。
                runCatching {
                    val modCount = File(inst.dir, "mods")
                        .listFiles()?.count { it.name.endsWith(".jar") } ?: 0
                    // 用户显式设置了实例内存时不自动提升
                    if (perInstMb <= 0 && isCleanroomInstance) {
                        val need = when {
                            modCount >= 200 -> 5120
                            modCount >= 120 -> 4096
                            else -> 3072
                        }
                        memMb = maxOf(memMb, need)
                        // 不超过可用内存的 75%，避免被 Android 低内存杀手干掉
                        val availMb = runCatching {
                            File("/proc/meminfo").readLines()
                                .firstOrNull { it.startsWith("MemAvailable") }
                                ?.filter { it.isDigit() }?.toInt()?.div(1024) ?: 0
                        }.getOrDefault(0)
                        if (availMb > 2048) {
                            val cap = availMb * 75 / 100
                            if (memMb > cap) memMb = cap
                        }
                        trace("内存自动提升: mod=$modCount cleanroom=$isCleanroomInstance -> ${memMb}MB (可用 ${availMb}MB)")
                    }
                }
                // 1.7.10/1.12.1（jre8）不能用 6GB -Xms 预分配。
                // 实测 hs_err: heap=0x630000000(26GB)、Narrow klass base=0x800000000(32GB)，
                // 与低位 code cache 相距 >4GB → aarch64 adrp 溢出 → "Field too big for insn"
                // 崩在 JNI_CreateJavaVM。降到 2GB 让 heap 落在 4GB 内 zero-based，避开此 bug。
                // ZL2 用同样 libjvm 能启动，差异就是内存布局。
                if (jreName.contains("8")) memMb = minOf(memMb, 2048)
                // -Xms 不要等于 -Xmx：整块提交 4GB 后，oshi/relauncher 触发 fork()
                // 时内核要复制 4GB 页表，直接把整机内存顶穿，进程被 SIGKILL
                // （实测：进世界后无声消失，无信号/无 exit/shutdown 记录）。
                // 这里让初始堆只占 1/4，用多少涨多少，上限仍是玩家设的 -Xmx。
                // 内存策略按 loader 分类隔离，绝不波及其它实例：
                //  Cleanroom：官方 args.md 要求 -Xms 等于 -Xmx（一次性预留，避免扩堆峰值）
                //  其它实例：保持原策略 -Xms = Xmx/4（用多少涨多少，启动更快、峰值更低）
                val effMemMb: Int
                val minMemMb: Int
                // 统一回退到 0.9.109 的内存策略：Xms=Xmx/4，用多少涨多少
                effMemMb = memMb
                minMemMb = minOf(memMb, maxOf(512, memMb / 4))
                trace("内存: -Xms${minMemMb}m -Xmx${effMemMb}m")
                trace("before FclLaunchBridge.build")
                val fclPlan = FclLaunchBridge.build(
                    context = this,
                    gameRoot = gameRoot,
                    versionId = inst.dir.name,
                    jreName = jreName,
                    javaMajor = actualJava,
                    renderer = rendererObj,
                    width = surfWidth,
                    height = surfHeight,
                    minMemoryMb = minMemMb,
                    maxMemoryMb = effMemMb,
                    lwjglVer = lwjglVer,
                    accountName = acct.optString("username", "FusionGL"),
                    accountUuid = acct.optString("uuid", ""),
                    accessToken = acct.optString("accessToken", "0"),
                    extraJvmArgs = mutableListOf(),
                    libraryPath = fglLibPath
                )
                trace("after FclLaunchBridge.build argc=${fclPlan.args.size} main=${fclPlan.mainClass}")
                // plan.args[0] 是 java 可执行文件，其余是 JVM 参数 + mainClass + 游戏参数
                val fclArgs = fclPlan.args.copyOfRange(1, fclPlan.args.size)

                // 用 FglWrapper 替换 FCL 的 mio.Wrapper（必须 --release 8 编译，
                // 因为 Java 8 实例如 1.7.10 只认 class 52）。它负责反射调用真实主类，
                // 并按需（Cleanroom 实例）注册 shutdown hook 抓退出堆栈。
                // JavaVM 注册已由 C 层 resolve_jre_vm() 自动完成，不在这里做。
                val wrapperJar = File(componentsDir, "launcher/FglWrapper.jar")
                val rawArgs = fclArgs.toMutableList()
                if (wrapperJar.isFile) {
                    val cpIdx = rawArgs.indexOf("-cp")
                    if (cpIdx >= 0 && cpIdx + 1 < rawArgs.size) {
                        val extras = mutableListOf<String>()
                        extras.add(wrapperJar.absolutePath)
                        // FML/Forge 早期加载需要 com.sun.jna.*，但 GTNH 的 version.json
                        // 未声明 jna → FCL 的 classpath 不含它 → NoClassDefFoundError:
                        // com/sun/jna/LastErrorException。补上设备上已装的 jna.jar。
                        val jnaRoot = File(gameRoot, "libraries/net/java/dev/jna/jna")
                        val jnaJar = jnaRoot.listFiles()
                            ?.filter { it.isDirectory }
                            ?.flatMap { it.listFiles()?.toList() ?: emptyList() }
                            ?.filter { it.name.matches(Regex("jna-[0-9.]+\\.jar")) }
                            ?.maxByOrNull { it.name }
                        if (jnaJar != null) extras.add(jnaJar.absolutePath)
                        // 1.7.10/1.12.1 用 LWJGL2：需要 lwjglx 兼容层提供
                        // org.lwjgl.opengl.OpenGLException/Display/Keyboard 等类。
                        // ZL2 能跑 1.7.10 就是因为它把 lwjgl-lwjglx.jar 放进了 classpath。
                        // 只对 LWJGL2 游戏（jre8 且无 lwjgl3ify）加，不影响 1.20.x/GTNH。
                        // 复用启动时统一计算的 hasLwjgl3ify（3105 行），不再重复判断。
                        // 无 mods 文件夹时 listFiles() 返回 null → hasLwjgl3ify=false，
                        // 1.12.1/1.12.2/原版 1.7.10 这类 LWJGL2 实例照样能拿到兼容层。
                        val oldLwjglGame = jreName.contains("8") && !hasLwjgl3ify
                        if (oldLwjglGame) {
                            val lwjglx = File(filesDir, "components/lwjgl/$lwjglVer/lwjgl-lwjglx.jar")
                            if (lwjglx.isFile) {
                                extras.add(lwjglx.absolutePath)
                                trace("LWJGL2 兼容层已加入: ${lwjglx.name}")
                            }
                        }
                        rawArgs[cpIdx + 1] = extras.joinToString(":") + ":${rawArgs[cpIdx + 1]}"
                    }
                    // MioLibPatcher 必须作为 javaagent 注册在 cacio agent 之后、-cp 之前
                    // （ZL2 同样位置）。它 patch org/lwjgl/openal/ALC10 和
                    // org/lwjgl/system/Library —— 少了它，Android 上 OpenAL 设备打不开。
                    // Cleanroom/Foundation 自带 classloader 与反混淆 transformer 链，
                    // MioLibPatcher 的 ClassFileTransformer 会抢在它前面处理类，
                    // 导致 Mixin refmap 匹配失败（Scanned 0 targets）。
                    // 检测到 Cleanroom 实例时跳过 MioLibPatcher。
                    if (isCleanroomInstance) cursorLog("Cleanroom 实例：跳过 MioLibPatcher")
                    runCatching {
                        if (isCleanroomInstance) throw IllegalStateException("skip for cleanroom")
                        val patcher = File(filesDir, "components/MioLibPatcher.jar")
                        if (!patcher.isFile) {
                            // 从 assets 解压
                            assets.open("runtime/components/MioLibPatcher.jar").use { input ->
                                patcher.parentFile?.mkdirs()
                                patcher.outputStream().use { input.copyTo(it) }
                            }
                        }
                        if (patcher.isFile && patcher.length() > 1000) {
                            // ALC10 补丁必须显式开启：它把 alcGetCurrentContext
                            // 改成返回静态 alcContext。不开的话 native 返回 NULL，
                            // MC 就报 "Failed to open OpenAL device" 全程静音。
                            if (rawArgs.none { it.startsWith("-Dmiolibpatcher.alc10") }) {
                                // 必须放在 -cp 之前，否则会被当成游戏参数（MC 日志会报
                                // "Completely ignored arguments"）
                                val cpIdx2 = rawArgs.indexOf("-cp").let { if (it >= 0) it else rawArgs.indexOf("-classpath") }
                                if (cpIdx2 > 0) rawArgs.add(cpIdx2, "-Dmiolibpatcher.alc10=true")
                                else rawArgs.add(0, "-Dmiolibpatcher.alc10=true")
                            }
                            val agentArg = "-javaagent:${patcher.absolutePath}"
                            if (rawArgs.none { it.startsWith("-javaagent:") && it.contains("MioLibPatcher") }) {
                                // 插到 cacio agent 之后
                                val cacioIdx = rawArgs.indexOfFirst {
                                    it.startsWith("-javaagent:") && it.contains("cacio", true)
                                }
                                if (cacioIdx >= 0) {
                                    rawArgs.add(cacioIdx + 1, agentArg)
                                } else {
                                    rawArgs.add(0, agentArg)
                                }
                            }
                            cursorLog("MioLibPatcher javaagent added: ${patcher.absolutePath} (${patcher.length()}b)")
                        } else {
                            cursorLog("MioLibPatcher jar missing/small: ${patcher.absolutePath}")
                        }
                    }.onFailure { cursorLog("MioLibPatcher add FAILED: ${it.message}") }

                    val mioIdx = rawArgs.indexOf("mio.Wrapper")
                    if (mioIdx >= 0) {
                        rawArgs[mioIdx] = "com.fusiongl.shell.FglWrapper"
                        trace("包装器: mio.Wrapper -> com.fusiongl.shell.FglWrapper")
                    } else {
                        trace("警告: 参数里没有 mio.Wrapper，未替换包装器")
                    }
                } else {
                    trace("警告: 缺少 ${wrapperJar.absolutePath}")
                }
                var gameArgs = rawArgs.toTypedArray()

                // LWJGL 3.4.1 的 jar 与 natives 取自 FCL 同一份构建，
                // LWJGL 的 checkHash 才能对上（官方 3.4.1 jar + FCL native 会报
                // "Incompatible Java and native library versions"）。
                trace("lwjgl3ify=$needLwjgl34 lwjgl=$lwjglVer argc=${gameArgs.size}")

                // extractNativeLibs=false：jniLibs 里的 .so 没有解压到 nativeLibraryDir，
                // FCL 写的 -Dorg.lwjgl.openal.libname=<绝对路径> 会 dlopen 失败，
                // 改成裸 soname 让 linker 直接从 APK 里解析。
                val filteredArgs = mutableListOf<String>()
                var skipNext = false
                for (i in gameArgs.indices) {
                    val a = gameArgs[i]
                    // cacio8 组件不存在 → FCL 生成了裸的 "-Xbootclasspath/p"（无路径），
                    // JVM 当成非法选项直接 "Could not create the Java Virtual Machine"。
                    // 过滤掉所有裸的 -Xbootclasspath/*（合法的总是 "-Xbootclasspath/p:<path>" 一体）。
                    if (a == "-Xbootclasspath/p" || a == "-Xbootclasspath/a") continue
                    if (a.startsWith("-Dorg.lwjgl.openal.libname=")) {
                        // 与 ZL2 一致：传绝对路径。
                        // MioLibPatcher patch 了 org/lwjgl/system/Library（库加载器）和
                        // org/lwjgl/openal/ALC10，它按绝对路径定位 .so；传裸 soname 会导致
                        // alcOpenDevice 失败 → "Failed to open OpenAL device" → 全程无声。
                        filteredArgs.add("-Dorg.lwjgl.openal.libname=$oalPath")
                        cursorLog("openal libname=$oalPath exists=${File(oalPath).isFile}")
                    } else {
                        filteredArgs.add(a)
                    }
                }
                gameArgs = filteredArgs.toTypedArray()

                // FCL 的库路径：${natives_directory} 已用它替换，这里同步给 native linker
                runCatching { fglBridge.setLdLibraryPath(fclPlan.libraryPath) }
                // FCL 的 addCommonEnv（HOME/JAVA_HOME/FCL_NATIVEDIR/POJAV_NATIVEDIR/TMPDIR）
                fclPlan.env.forEach { (k, v) ->
                    if (!v.isNullOrEmpty()) runCatching { android.system.Os.setenv(k, v, true) }
                }
                jvmArgs.add(0, "-Djava.home=${jre.dir.absolutePath}")
                jvmArgs.add(1, "-Djava.io.tmpdir=${cacheDir.absolutePath}")
                jvmArgs.add(2, "-Duser.home=${gameRoot.absolutePath}")
                jvmArgs.add(3, "-Djna.boot.library.path=$nativeLibDir")
                jvmArgs.add(4, "-Dglfwstub.initEgl=false")
                jvmArgs.add(5, "-Dos.name=Linux")
                jvmArgs.add(6, "-Dfile.encoding=UTF-8")
                // 补丁版 JDK8 (8.0_504) 的 libjli 靠 os.arch 定位 libjava.so
                // （找 lib/<arch>/libjava.so）；不设会找 lib//libjava.so 失败。
                if (jreName.contains("8")) jvmArgs.add("-Dos.arch=aarch64")

                val hsErr = File(android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher/hs_err.txt")
                jvmArgs.add(7, "-XX:ErrorFile=${hsErr.absolutePath}")
                // 让 JRE 侧的 FglWrapper 能把 JRE 的 JavaVM 注册给 libpojavexec
                jvmArgs.add(7, "-Dfgl.pojavexec.path=$nativeLibDir/libpojavexec.so")
                jvmArgs.add(8, "-Dfgl.instance=$safeName")
                if (isCleanroomInstance) {
                    // JVM 调优已全部回退到 0.9.109 的可用配置。
                    // 0.9.130~0.9.139 加的 Aikar flags / UseCompactObjectHeaders /
                    // Xms=Xmx 在本机 Java25+骁龙8Gen3 上导致 SIGILL(信号4)，
                    // 系统 ExitReason 已证实。保持最小参数集，不再乱加"优化"。
                    jvmArgs.add(8, "-XX:-DontCompileHugeMethods")
                    // MioLibPatcher 的 Library patch 对 Foundation 的 classloader 是必需的：
                    // 0.9.62 有它时日志能跑到 Client thread；关掉后退回到 mod 加载阶段。
                    // 这里显式加 ALC10 参数（OpenAL 也要用），jar 通过 -javaagent 注入。
                    if (rawArgs.none { it.startsWith("-Dmiolibpatcher.alc10") }) {
                        jvmArgs.add(8, "-Dmiolibpatcher.alc10=true")
                    }
                    // 关键：LWJGL3 解压/加载 native 库到可写目录，
                    // 1.20.1 Forge 成功实例有这个参数，Cleanroom 缺它会加载 native 失败。
                    jvmArgs.add(8, "-Dorg.lwjgl.system.SharedLibraryExtractPath=${cacheDir.absolutePath}")
                    // LWJGL 原生加载调试：只开 DebugLoader（打印加载的 .so），
                    // 不开 DebugFunctions——它会对每个 GLFW 函数指针做 FFM stub
                    // 预生成校验，在 arm64 JDK25 上导致 nglfwCreateContext downcall
                    // 崩溃（exit(1)，无 hs_err）。FCL 官方也全部注释掉了这些参数。
                    jvmArgs.add(8, "-Dorg.lwjgl.util.DebugLoader=true")
                    // 退出瞬间 dump 所有线程堆栈到 shutdown-dump.txt，
                    // 用来定位是谁调了 exit(-1)（日志被 log4j 缓冲吞掉时唯一的线索）
                    jvmArgs.add(8, "-Dfgl.shutdownDump=true")
                    jvmArgs.add(8, "-Dorg.lwjgl.util.NoChecks=false")
                    // 关键：Android 10+ 禁止 exec 应用私有目录里的文件，而 JDK 默认用
                    // posix_spawn 模式，需要 exec $JRE/lib/jspawnhelper（在 files/ 下，
                    // 不可执行）→ 子进程 exec 失败 → _exit(-1)，整个 :game 进程消失。
                    // 改用 FORK 模式（直接 fork+exec 目标程序，不经过 jspawnhelper），
                    // oshi 的 uname/lshw 探测才能正常返回。
                    jvmArgs.add(8, "-Djdk.lang.Process.launchMechanism=FORK")
                    trace("Cleanroom: 已加 LWJGL 调试与代码缓存参数")
                }
                // 注意：不要加 -Dmixin.env.disableRefMap/remapRefMap。
                // 实测 Cleanroom 的 refmap 链是正常的，关掉反而让需要 refmap 的 mod
                // （如 Actinium）报 "No refMap loaded" 而崩溃。
                // Cleanroom 用自定义 classloader，跳过 LWJGL dlopen hook 的 RegisterNatives
                // （否则 "different classloader" → Foundation System.exit(0)）
                // 对齐 ZL2/FCL：不加 -XX:-UsePerfData / -XX:+PerfDisableSharedMem。
                // 实测这两个参数在 GTNH 下与 JVM 早期卡死相关（ZL2 金标准没有）。
                // OpenJDK 8 aarch64 在 Android 16 高 ASLR 下，compressed class space
                // jre8 必须只关 compressed CLASS pointers，保留 compressed oops。
                // 实测 hs_err: heap=0x740000000(zero-based oops OK)，但 Narrow klass
                // base=0x800000000(32GB)，与低位 code cache 相距 >4GB → adrp 溢出 →
                // "Field too big for insn" 崩在 JNI_CreateJavaVM。
                // 只关 class pointers 让 klass 用 64 位地址，避开此 bug；
                // oops 保持 zero-based（heap 本身没问题）。
                // jre8：不加任何 -XX/-Xint/-Xshare，只留 -Xms/-Xmx，对齐 ZL2 最简参数
                // 对齐 ZL2/FCL 金标准：不加 -Xshare:off / -XX:+UseSerialGC /
                // -XX:-UseDynamicNumberOfGCThreads。单线程 GC 在 GTNH 4GB 堆下
                // 会产生数分钟 GC 停顿，看门狗和 FML 主扫描线程一起被饿死。
                // JIT：bionic free() 的 tag 检查已用 bytehook 绕过，这里正常开 JIT。
                // 需要排查时可打开 interpOnly（纯解释执行，慢但稳定）。
                if (readSettings().optBoolean("interpOnly", false)) {
                    jvmArgs.add("-Xint")
                } else if (isCleanroomInstance) {
                    // ===== 关键：Cleanroom 必须禁用 C2 =====
                    // 系统 ExitReason 抓到 SIGILL(信号4)= C2 JIT 在 Java25 + 骁龙8Gen3
                    // 上生成了 CPU 不支持的指令。
                    //
                    // 根因（设备实测）：本机 HWCAP 只有
                    //   asimd crc32 atomics asimdhp asimdrdm asimddp asimdfhm
                    // **没有 sve / sve2**（Android 内核未启用 SVE，尽管 Cortex-X4 硬件支持）。
                    // 而 Java 25 的 C2 新增了 SVE 向量代码生成路径，
                    // 一旦走到就发出 SVE 指令 → SIGILL(信号4)，不可捕获、无 hs_err。
                    // Java 21 的 C2 没有这个问题（GTNH 用 Java 21 跑 120fps 正常）。
                    //
                    // 方案：保留完整 C2 提性能，但强制关掉 SVE 代码生成。
                    // 若仍 SIGILL，设置页开「c1only」降级为仅 C1（稳定但慢约 40%）。
                    // 精准适配（不是关 C2）：
                    //  1) UseSVE=0 —— JVM 自身在 libjvm 里提示的写法。
                    //     本机 HWCAP 无 sve，C2 若走 SVE 路径就会 SIGILL。
                    //  2) MaxVectorSize=16 —— 设备只有 NEON(128bit=16B)，
                    //     限制向量宽度，避免 C2 的 SuperWord 生成超宽向量指令。
                    // 标量优化全部保留，性能接近完整 C2。
                    // 键盘关键修复：lwjglxx 的 Keyboard.isKeyDown -> GLFW.glfwGetKey()，
                    // 后者读 `public static final ByteBuffer keyDownBuffer`。
                    // 该字段是 static final，JIT 会把对象引用当常量内联，
                    // 于是 native 用 SetStaticObjectField 换掉 buffer 之后，
                    // 已编译的 glfwGetKey 仍读旧对象 → 键盘状态永远是 0。
                    // 排除其编译与内联，让它走解释器逐次 getstatic 读最新字段。
                    // 注：曾想加 -XX:CompileCommand 双保险，但 Java 25 对方法模式
                    // 语法极严格（'/' 与 '::' 不允许混用，写错直接 JVM 拒绝启动），
                    // 为一个不确定的收益引入启动风险不值得。
                    // 真正的修复在字节码层：已把 jar 里 GLFW.keyDownBuffer /
                    // mouseDownBuffer 的 ACC_FINAL 去掉（0x19 -> 0x09），
                    // 非 final 的静态字段 JVM 不会常量折叠，每次 getstatic 都读最新引用，
                    // SetStaticObjectField 换掉的 buffer 立即生效。

                    // 默认保留完整 C2（0.9.148 已验证可进世界且帧率正常）。
                    // 之前几次「C2 崩溃」其实是 CompileCommand 语法错误 / 其它变量造成的，
                    // 不是 C2 本身的问题。C1 只作为用户可选的降级路径。
                    if (readSettings().optBoolean("c1only", false)) {
                        jvmArgs.add("-XX:TieredStopAtLevel=1")
                    } else {
                        // ===== 高精度监测 =====
                        // UnlockDiagnosticVMOptions 必须排在所有 diagnostic 级参数之前，
                        // 否则 JVM 报 "must be enabled via -XX:+UnlockDiagnosticVMOptions" 并拒启。
                        jvmArgs.add("-XX:+UnlockDiagnosticVMOptions")
                        // LogCompilation 已撤除：它在内存里缓冲全部编译事件，
                        // 实测 compilation.log 达 19.5MB，直接加重本就紧张的内存。
                        // 崩溃定位已完成（结论是内存不足），诊断收益归零，故移除。
                        jvmArgs.add("-XX:+PrintCompilation")

                        // ===== 根因修复：崩溃发生在 C1，不是 C2 =====
                        // 用 compilation.log 反查崩溃 pc 得到：
                        //   ASM ClassReader::readConst  [c1]  偏移 +0xd40
                        //   java.util.HashSet::contains [c1]  偏移 +0x40
                        // 两次分属完全不同的方法，且此前关掉 12 项 C2 优化毫无作用
                        // （崩溃点与 insn 一字未变）——证明问题在 C1 层。
                        // 因此跳过 C1，只用 C2：既绕开 C1 的缺陷，又拿到 C2 的最高优化。
                        jvmArgs.add("-XX:-TieredCompilation")

                        // ===== 防止 nmethod 被回收后仍被调用（踩空执行数据）=====
                        // ===== 审计结论：崩溃根因是内存不足，不是编译器优化 =====
                        // 崩溃前实测 rss 6.0~7.2GB、系统可用仅 664MB。
                        // 原设置 ReservedCodeCacheSize=512m 在内存见底时无法完整提交，
                        // JIT 写一半就执行 -> 执行到未初始化字节 -> SIGILL。
                        // 对策：把 code cache 压到 256m，恢复分段缓存，
                        // 允许 flush（内存紧张时能回收，避免继续吃内存）。
                        jvmArgs.add("-XX:ReservedCodeCacheSize=256m")
                        jvmArgs.add("-XX:+UseCodeCacheFlushing")

                        // 向量相关：本机内核未暴露 SVE，保持关闭，避免任何 SVE 指令
                        jvmArgs.add("-XX:UseSVE=0")
                        jvmArgs.add("-XX:MaxVectorSize=16")
                    }
                } else if (readSettings().optBoolean("c1only", false)) {
                    jvmArgs.add("-XX:TieredStopAtLevel=1")
                }

                val finalArgs = arrayOf("${jre.dir.absolutePath}/bin/java") + jvmArgs.toTypedArray() + gameArgs
                runCatching {
                    val dd = File(android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher")
                    dd.mkdirs()
                    File(dd, "jvm-argv-$safeName.txt").writeText(
                        "JRE=$jreName major=$actualJava argc=${finalArgs.size}\n" +
                        finalArgs.mapIndexed { i, a -> "[$i] $a" }.joinToString("\n")
                    )
                    // 每轮启动前把上一轮的 stderr 归档，避免失败原因被下一次覆盖
                    val stderr = File(dd, "jli-stderr.txt")
                    if (stderr.isFile && stderr.length() > 0) {
                        val ts = java.text.SimpleDateFormat("HHmmss", java.util.Locale.US)
                            .format(java.util.Date())
                        stderr.copyTo(File(dd, "jli-stderr-$ts.txt"), overwrite = true)
                        val olds = dd.listFiles { f -> f.name.matches(Regex("jli-stderr-\\d{6}\\.txt")) }
                            ?.sortedByDescending { it.name } ?: emptyList()
                        olds.drop(3).forEach { it.delete() }
                    }
                }
                // 对齐 FCL：启动前把 options.txt 的窗口尺寸改成与实际 surface 一致。
                // GTNH 的 options.txt 里是 2862x1300，而本机屏幕 2780x1264，
                // MC 按 overrideWidth/Height 建窗口 → 渲染 buffer 与 surface 错位 → 纯白屏。
                runCatching {
                    val opt = File(inst.dir, "options.txt")
                    if (opt.isFile) {
                        val lines = opt.readLines()
                        val out = lines.filter {
                            !it.startsWith("overrideWidth:") && !it.startsWith("overrideHeight:") &&
                                !it.startsWith("fullscreen:")
                        }.toMutableList()
                        out.add("overrideWidth:${surfWidth}")
                        out.add("overrideHeight:${surfHeight}")
                        out.add("fullscreen:false")
                        opt.writeText(out.joinToString("\n"))
                        trace("options.txt 窗口尺寸已对齐: ${surfWidth}x${surfHeight}")
                    }
                }.onFailure { trace("options.txt 写入失败: ${it.message}") }
                post("启动 JVM…")
                trace("before launchJVM")
                val code = com.oracle.dalvik.VMLauncher.launchJVM(finalArgs)
                trace("after launchJVM code=$code")
                post("游戏退出码: $code")
                // 检测 Java 版本不兼容（Cleanroom 0.6.13 Foundation 需要 Java 25）
                runCatching {
                    // 只检查当前实例的 stderr 文件，不能扫目录里所有 jli-stderr*.txt
                    // （之前误把 Nova 的旧 UnsupportedClassVersionError 日志读进来，
                    //  导致启动 1.7.10 时误报"需要 Java 25"）。
                    val curErr = File(File(android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher"),
                        "jli-stderr-$safeName.txt")
                    val t = if (curErr.isFile) runCatching { curErr.readText() }.getOrDefault("") else ""
                    val bad = t.contains("UnsupportedClassVersionError") ||
                        t.contains("class file has wrong version 69.0") ||
                        t.contains("has been compiled by a more recent version")
                    if (bad) {
                        val hint = "Java 版本不兼容\n\n" +
                            "这个整合包的类文件版本高于当前 Java $actualJava。\n" +
                            "实际 JRE: $jreName。\n\n" +
                            "请在实例设置里手动选择正确的 Java 版本。"
                        runOnUiThread {
                            val d = FglDialog.create(this@GameActivity)
                            d.title("无法启动游戏"); d.body(hint)
                            d.buttons("确定", { finish() }, "取消", null)
                            d.dialog.setCancelable(false)
                            d.show()
                        }
                        trace("Java 版本不兼容提示已弹（当前实例）")
                    }
                }
            } catch (e: Throwable) {
                val msg = "启动失败: ${e.message}\n${e.stackTraceToString().take(800)}"
                post(msg)
                runCatching {
                    File(File(android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher"), "launch-error.txt").writeText(msg)
                }
            }
        }, "FusionGL-JVM", 8 * 1024 * 1024).start()
    }

    private fun post(msg: String) = runOnUiThread { logView?.text = msg }

    private val RFB_ADD_OPENS = listOf(
        "java.base/java.io", "java.base/java.lang.invoke", "java.base/java.lang.ref",
        "java.base/java.lang.reflect", "java.base/java.lang", "java.base/java.net.spi",
        "java.base/java.net", "java.base/java.nio.channels", "java.base/java.nio.charset",
        "java.base/java.nio.file", "java.base/java.nio", "java.base/java.text",
        "java.base/java.time.chrono", "java.base/java.time.format", "java.base/java.time.temporal",
        "java.base/java.time.zone", "java.base/java.time", "java.base/java.util.concurrent.atomic",
        "java.base/java.util.concurrent.locks", "java.base/java.util.jar", "java.base/java.util.zip",
        "java.base/java.util", "java.base/jdk.internal.loader", "java.base/jdk.internal.misc",
        "java.base/jdk.internal.ref", "java.base/jdk.internal.reflect", "java.base/sun.nio.ch",
        "java.desktop/com.sun.imageio.plugins.png", "java.desktop/sun.awt.image",
        "java.desktop/sun.awt"
    )

    /**
     * GTNH 这类 1.7.10 + lwjgl3ify 实例在 Java 17+ 上必须走 RetroFuturaBootstrap。
     * JVM 参数必须插在主类（或包装类）之前，主类之后是程序参数。
     */
    private fun applyRfbIfNeeded(
        args: MutableList<String>,
        instanceDir: File,
        gameRoot: File,
        mainClass: String?
    ): Boolean {
        val hasLwjgl3ify = File(instanceDir, "mods").listFiles()
            ?.any { it.name.startsWith("lwjgl3ify") } == true
        if (!hasLwjgl3ify) return false
        val patches = findForgePatches(gameRoot) ?: run {
            trace("RFB: 有 lwjgl3ify 但缺 forgePatches.jar")
            return false
        }
        val wrapIdx = listOf("com.fusiongl.shell.FglWrapper", "mio.Wrapper")
            .map { args.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: -1
        val insertAt = if (wrapIdx >= 0) wrapIdx
        else args.indexOf(mainClass ?: "").takeIf { it >= 0 } ?: -1
        if (insertAt < 0) {
            trace("RFB: 参数里找不到主类/包装类 (mainClass=$mainClass)")
            return false
        }
        val inject = mutableListOf(
            "-Djava.system.class.loader=com.gtnewhorizons.retrofuturabootstrap.RfbSystemClassLoader",
            "--enable-native-access", "ALL-UNNAMED"
        )
        RFB_ADD_OPENS.forEach { inject.add("--add-opens"); inject.add("$it=ALL-UNNAMED") }
        args.addAll(insertAt, inject)
        // 插入后主类位置后移：有包装器时在包装器后一位，无包装器时就是插入点 + 注入数
        val targetIdx = if (wrapIdx >= 0) insertAt + inject.size + 1 else insertAt + inject.size
        if (targetIdx < args.size && args[targetIdx] == mainClass) {
            args[targetIdx] = "com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread"
        } else {
            trace("RFB: 目标类未替换 (idx=$targetIdx val=${args.getOrNull(targetIdx)})")
        }
        val cpIdx = args.indexOf("-cp")
        if (cpIdx >= 0 && cpIdx + 1 < args.size) {
            args[cpIdx + 1] = "${patches.absolutePath}:${args[cpIdx + 1]}"
        }
        trace("RFB: 已注入 patches=${patches.name} add-opens=${RFB_ADD_OPENS.size}")
        return true
    }

    private fun findForgePatches(gameRoot: File): File? {
        val base = File(gameRoot, "libraries/com/github/GTNewHorizons/lwjgl3ify")
        if (!base.isDirectory) return null
        return base.listFiles()?.sortedByDescending { it.name }
            ?.asSequence()
            ?.flatMap { v -> (v.listFiles() ?: emptyArray()).asSequence() }
            ?.firstOrNull { it.name.endsWith("-forgePatches.jar") }
    }

    /**
     * libjli.so 是 Pojav 补丁版：GetApplicationHome 的兜底路径硬编码为
     * /data/data/<pkg>/storage/jvm/bin/java。我们的 JRE 在 files/runtime/<name>，
     * 所以补一层 <dataDir>/storage/jvm -> JRE 根 的软链（只一层，不嵌套）。
     */
    private fun ensureStorageJvm(jreRoot: File): String {
        val link = File(applicationInfo.dataDir, "storage/jvm")
        return try {
            link.parentFile?.mkdirs()
            val isLink = java.nio.file.Files.isSymbolicLink(link.toPath())
            val cur = if (isLink) {
                runCatching { java.nio.file.Files.readSymbolicLink(link.toPath()).toString() }.getOrNull()
            } else null
            if (cur == jreRoot.absolutePath) return "已就位 -> $cur"
            if (isLink) java.nio.file.Files.delete(link.toPath())
            else if (link.exists()) link.deleteRecursively()
            android.system.Os.symlink(jreRoot.absolutePath, link.absolutePath)
            val cfg = File(link, "lib/jvm.cfg")
            "建立 ${link.absolutePath} -> ${jreRoot.absolutePath} | jvm.cfg 可读=${cfg.isFile}"
        } catch (e: Throwable) {
            "失败: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun trace(step: String) {
        runCatching {
            val d = android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS)
            File(d, "FusionGL-Launcher").mkdirs()
            File(d, "FusionGL-Launcher/boot-trace.txt").appendText("$step @${System.currentTimeMillis()}\n")
        }
    }

    private fun startGameLogcatCapture() {
        runCatching {
            val out = File(android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher/logcat-game.txt")
            Thread {
                runCatching {
                    val p = ProcessBuilder("logcat", "-v", "time", "-s", "MobileGL:V", "GLBridge:V",
                        "libc:F", "DEBUG:F", "AndroidRuntime:E", "art:E")
                        .redirectErrorStream(true).start()
                    // 单次打开文件持续写。原实现每行 appendText() 都要 open/close 一次，
                    // 会触发 MediaProvider 反复扫描/重命名，:game 进程因此崩溃（实测 pid 秒死）。
                    java.io.BufferedWriter(java.io.OutputStreamWriter(
                        java.io.FileOutputStream(out, false), "UTF-8")).use { w ->
                        p.inputStream.bufferedReader().forEachLine { line ->
                            runCatching { w.write(line); w.write("\n") }
                        }
                    }
                }
            }.apply { isDaemon = true }.start()
        }
    }

    private fun unzipComponents() {
        val dir = File(filesDir, "components").apply { mkdirs() }
        runCatching {
            copyAssetJar("components", dir)
            copyAssetJar("components/auth_libs", dir)
            val launcher = File(dir, "launcher").apply { mkdirs() }
            copyAssetJar("runtime/components", launcher)
            val cacio = File(dir, "caciocavallo17").apply { mkdirs() }
            copyAssetJar("components/caciocavallo17", cacio)
            // Java8 用 caciocavallo 1.10（net.java.openjdk.cacio 包名），与 java8 cacioArgs 匹配
            val cacio8 = File(dir, "caciocavallo").apply { mkdirs() }
            copyAssetJar("components/caciocavallo", cacio8)
        }
    }

    private fun copyAssetJar(assetDir: String, outRoot: File) {
        assets.list(assetDir)?.forEach { name ->
            if (!name.endsWith(".jar")) return@forEach
            val out = File(outRoot, name)
            // 总是覆盖：组件 jar 会被更新
            runCatching {
                assets.open("$assetDir/$name").use { input ->
                    out.outputStream().use { input.copyTo(it) }
                }
            }
        }
    }

    private fun unzipLwjgl(ver: String = "3.3.3"): File? {
        val dir = File(filesDir, "components/lwjgl/$ver")
        dir.mkdirs()
        runCatching { copyAssetDir("runtime/lwjgl-$ver", dir) }
        val assetJars = runCatching { assets.list("runtime/lwjgl-$ver")?.toSet() }.getOrNull() ?: emptySet()
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".jar") && f.name !in assetJars) {
                trace("unzipLwjgl: 删除多余 jar ${f.name}")
                f.delete()
            }
        }
        return dir.takeIf { it.listFiles()?.isNotEmpty() == true }
    }

    private fun copyAssetDir(assetDir: String, outDir: File) {
        outDir.mkdirs()
        val list = assets.list(assetDir) ?: return
        for (name in list) {
            val sub = "$assetDir/$name"
            val child = File(outDir, name)
            val subList = runCatching { assets.list(sub) }.getOrNull()
            if (subList != null && subList.isNotEmpty()) {
                copyAssetDir(sub, child)
            } else {
                if (!name.contains('.')) continue
                runCatching {
                    assets.open(sub).use { input ->
                        child.outputStream().use { input.copyTo(it) }
                    }
                }
            }
        }
    }
}
