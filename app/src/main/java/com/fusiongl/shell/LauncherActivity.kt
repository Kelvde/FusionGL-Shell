package com.fusiongl.shell

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.google.android.material.button.MaterialButton

/**
 * FusionGL 主界面：完整还原之前设计的美西螈风格 UI。
 *
 * 普通模式：全屏渐变背景 + 左侧实例列表（账号入口在顶部）+ 右侧详情面板（大标题/作者/时长/简介 + 青绿启动键）。
 * 掌机模式：黄金分割双栏（左 61.8%：账号栏 + 横向版本轨道 + 整合包信息 + 快捷动作；右 38.2%：设置/文件夹 + 时长 + 快捷设置 + 启动键）。
 * 底部导航仅在普通模式显示；掌机模式通过屏内快捷动作切换页面。
 * 全部代码构建 UI（无 androidx），逻辑走 Rust（FglNative）。设置页采用自有分区。
 */
class LauncherActivity : Activity() {

    private val gameRoot = File("/sdcard/MC实例")
    private lateinit var rootLayout: LinearLayout
    /** 预览模式：隐藏全部 UI，只留壁纸；按返回键恢复 */
    private var previewMode = false
    /**
     * 滚动渐变：向下滑时让「顶部标题栏」逐渐变淡直至消失，
     * 停止滑动时恢复；底部内容从淡变显。
     */
    private class FadeScrollView(ctx: Activity) : ScrollView(ctx) {
        var onFade: ((Float) -> Unit)? = null   // 0=完全显示 1=完全隐藏
        private var lastY = 0
        private var stopRun: Runnable? = null
        private val handler = android.os.Handler(android.os.Looper.getMainLooper())

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            // 只用绝对滚动量驱动：滑得越深，标题越淡；回来就恢复
            val fade = (t / (dp(140))).coerceIn(0, 1).toFloat()
            onFade?.invoke(fade)
            lastY = t

            stopRun?.let { handler.removeCallbacks(it) }
            val r = Runnable {
                // 停止 180ms 后恢复显示
                animate().cancel()
                onFade?.invoke((lastY / dp(140).toFloat()).coerceIn(0f, 1f))
            }
            stopRun = r
            handler.postDelayed(r, 180L)
        }

        private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    }

    private companion object {
        const val REQ_WP = 0x51
        const val REQ_DLGBG = 0x52
        const val REQ_IMPAGE = 0x53
    }

    private lateinit var content: FrameLayout
    private var wallpaperView: WpView? = null
    private var wpNativeView: WpNativeView? = null
    /** 是否正在跳转游戏：只有这种情况才在 onStop 里彻底释放壁纸显存 */
    private var launchingGame = false
    private var wallpaperVideo: WpVideoView? = null
    private var rootFrame: FrameLayout? = null
    private var wallpaperKind: String = ""   // "scene" / "video" / ""
    private var wpQuality: Int = 1           // 0=性能 1=普通 2=高质
    private val REQ_WP_ASSETS = 9101         // 选择 Wallpaper Engine 资源目录
    private var netTab = 0                   // 联机页标签：0=Terracotta 1=虚拟局域网
    // 下载页状态
    private var dlCat = 2                    // 0=游戏 1=整合包 2=模组 3=资源包 4=光影
    private var dlQuery = ""
    private var dlVersion = ""
    private var dlLoader = ""
    private var dlOffset = 0          // 主页列表分页偏移
    private var dlSearchOffset = 0    // G5 修复：搜索弹窗独立偏移，避免与列表互相干扰
    // ===== 仿 ZL2 的两级流程：版本列表 → 选版本 → 加载器选择 =====
    private var dlStage = "versions"        // versions | loaders
    private var dlPickedMc = ""             // 当前选中的 MC 版本
    private var dlLoaderExpand = ""         // 当前展开的加载器（空=都收起）
    private var dlMcFilter = "release"      // release|snapshot|april|old（版本分类标签）
    private val dlLoaderCache = HashMap<String, List<String>>()   // 加载器版本缓存：loader@mc
    private val dlLoaderStatus = HashMap<String, String>()        // 加载器状态：ok|need_proxy|need_api|error

    /** MC 版本条目（带类型和日期，供分类显示） */
    private data class McVer(val id: String, val type: String, val date: String)
    private var dlMcVerList: List<McVer> = emptyList()

    /** 版本分类：正式版 / 快照版 / 愚人节版 / 远古版 */
    private fun mcVerCategory(id: String, type: String): String = when {
        type == "old_beta" || type == "old_alpha" -> "old"
        type == "release" -> "release"
        // 愚人节版：Mojang 每年 4/1 发的特殊版本，命名不规则，用已知特征匹配
        id.contains("_Pre", true) || id.contains("rv-pre", true) ||
        id.endsWith("a_or_b", true) ||
        id in setOf("15w14a", "3D Shareware v1.34", "20w14infinite",
                    "22w13oneblockatatime", "23w13a_or_b", "24w14potato") -> "april"
        else -> "snapshot"
    }

    private fun mcVerBadge(cat: String): String = when (cat) {
        "release" -> "正式版"
        "snapshot" -> "快照版"
        "april" -> "愚人节版"
        "old" -> "远古版"
        else -> "其他"
    }

    /** 2026-09-15T19:23:02+00:00 → 2026年09月15日 */
    private fun fmtMcDate(raw: String): String {
        if (raw.length < 10) return raw
        val d = raw.take(10).split("-")
        return if (d.size == 3) "${d[0]}年${d[1]}月${d[2]}日" else raw.take(10)
    }
    private val dlPageSize = 20
    private var dlPlatform = "modrinth"      // modrinth | curseforge
    // 防连点：全局请求闸门（同一时刻只允许一个网络请求在飞）
    @Volatile private var dlBusy = false
    @Volatile private var lastClickAt = 0L

    // G3 修复：原来用单个 lastClickAt 全局变量，点 A 后 600ms 内点 B 会被吞掉。
    // 改成按「按钮标识」分别计时；不传 key 时退化为全局节流。
    private val clickTimes = HashMap<String, Long>()

    /** 统一防连点：同一 key 在 intervalMs 内只响应一次。
     *  用法：if (!allowClick("launch")) return */
    private fun allowClick(key: String = "__global__", intervalMs: Long = 600L): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val last = clickTimes[key] ?: 0L
        if (now - last < intervalMs) return false
        clickTimes[key] = now
        return true
    }
    private var dlMcVersions = mutableListOf<String>()   // 从版本清单缓存的 MC 版本列表
    private var currentFigure: PlayerFigureView? = null
    private var figureBox: FrameLayout? = null
    private var navRow: LinearLayout? = null
    private var uiMode = "normal" // normal | handheld
    private val tabs = listOf("主页", "下载", "账号", "联机", "设置", "下载中心")
    private var currentTab = 0
    private var instancePage: InstancePageView? = null   // 单 Activity 化的实例设置页（不新建 Activity）
    private var instancesCache: List<McInstance> = emptyList()
    private var selectedInstance: McInstance? = null

    // ============ 色板（还原 FGL 主题） ============
    private val C_BG0 = "#12404A"      // 渐变起点
    private val C_BG1 = "#0A1F2E"      // 渐变中段
    private val C_BG2 = "#050D16"      // 渐变终点 / 窗口底
    private val C_PANEL = "#0C1A26"    // 面板底
    private val C_TEXT = "#FFFFFF"
    private val C_TEXT_SUB = "#B8D4E2"
    private val C_TEXT_DIM = "#8AA6B8"
    private val C_TEAL = "#26C6A6"     // 主强调色（青绿）
    private val C_TEAL_LIGHT = "#8FE8D6"
    private val C_ON_TEAL = "#06241F"  // 青绿按钮上的文字
    private val C_BLUE = "#1565C0"
    private val C_SURFACE = "#1A3352"

    // 黄金间距（φ 系列还原）
    private val S1 = 5; private val S2 = 8; private val S3 = 13
    private val S4 = 21; private val S6 = 55

    /** 启动时恢复上次保存的下载代理 */
    private fun restoreDownloadProxy() {
        runCatching {
            val f = File(filesDir, "download_proxy.txt")
            if (f.isFile) {
                val v = f.readText().trim()
                if (v.isNotBlank()) FglNative.nativeSetProxy(v)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 沉浸式全屏：内容延伸到状态栏/导航栏/挖孔区，消除左侧黑边
        runCatching {
            val flags = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
            window.decorView.systemUiVisibility = flags
            window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            runCatching {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher")
                dir.mkdirs()
                File(dir, "shell-crash.txt").appendText(e.stackTraceToString() + "\n\n")
            }
            android.os.Process.killProcess(android.os.Process.myPid())
        }
        com.fusiongl.shell.AppContext.init(this)
        // 无条件取证：上次 :game 进程是怎么死的（信号/LMK/ANR/厂商管控）
        // 放在 onCreate 而不是 onResume，避免 Activity 重建导致 launchingGame 丢失
        Thread {
            runCatching { ExitReason.collect(this) }
                .onFailure { android.util.Log.w("FGL", "ExitReason: $it") }
        }.start()
        requestStorage()
        startLogcatCapture()
        loadSettings()
        buildUi()
        Thread { preload() }.start()
        // 首次运行释放内置默认控制布局（用户提供的 ZL2 布局）
        ensureDefaultLayout()
        // 外部分享导入：长按文件→分享→选本启动器→自动清理缓存并安装
        handleIncomingShare(intent)
    }

    /** 导入控制布局：把 .json 布局文件复制到 /sdcard/FGL/control/（ZL2/FCL 布局兼容） */
    private fun importControlLayout(uris: List<android.net.Uri>) {
        val ctrlDir = java.io.File("/sdcard/FGL/control").apply { mkdirs() }
        Thread {
            val saved = mutableListOf<String>()
            for (uri in uris) {
                val name = runCatching { queryDisplayName(uri) }.getOrNull()
                    ?: "layout_${System.currentTimeMillis()}.json"
                // 不是 .json 就补上扩展名（ZL2 导出/分享的文件名可能不带后缀）
                val finalName = if (name.endsWith(".json", true)) name
                    else name.substringBeforeLast('.').ifBlank { name } + ".json"
                val dst = java.io.File(ctrlDir, finalName)
                val ok = runCatching {
                    contentResolver.openInputStream(uri)?.use { ins ->
                        dst.outputStream().use { out -> ins.copyTo(out) }
                    }
                    dst.length() > 0
                }.getOrDefault(false)
                if (ok) saved.add(finalName) else saved.add("失败: $finalName")
            }
            runOnUiThread {
                toast("布局导入完成：${saved.filter { !it.startsWith("跳过") && !it.startsWith("失败") }.size} 个")
                // 布局系统未上线前的提示
                toast("已存入 /sdcard/FGL/control/")
            }
        }.start()
    }

    /** 处理从外部分享进来的整合包（ACTION_SEND / SEND_MULTIPLE） */
    private fun handleIncomingShare(incoming: Intent?) {
        val action = incoming?.action ?: return
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return
        val uris = mutableListOf<android.net.Uri>()
        if (action == Intent.ACTION_SEND) {
            incoming.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
        } else {
            incoming.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
        }
        if (uris.isEmpty()) { toast("没有收到文件"); return }

        // 区分：布局文件(.json) vs 整合包(zip/mrpack)
        val mime = incoming.type ?: ""
        val firstName = uris.firstOrNull()?.let { runCatching { queryDisplayName(it) }.getOrNull() } ?: ""
        val isLayout = mime.contains("json", true) || firstName.endsWith(".json", true)

        if (isLayout) {
            // 导入控制布局：复制到 /sdcard/FGL/control/
            importControlLayout(uris)
            return
        }

        // 清缓存：只清我们自己的临时安装缓存（不是 modpacks 目录、不是游戏缓存）
        val workDir = java.io.File(cacheDir, "modpack_install").apply {
            runCatching { deleteRecursively() }; mkdirs()
        }
        toast("正在导入 ${uris.size} 个整合包…")
        Thread {
            val imported = mutableListOf<String>()
            for (uri in uris) {
                val name = runCatching { queryDisplayName(uri) }.getOrNull()
                    ?: "import_${System.currentTimeMillis()}.zip"
                val dst = java.io.File(workDir, name)
                val ok = runCatching {
                    contentResolver.openInputStream(uri)?.use { ins ->
                        dst.outputStream().use { out -> ins.copyTo(out) }
                    }
                    dst.length() > 0
                }.getOrDefault(false)
                if (ok) imported.add(dst.absolutePath)
            }
            runOnUiThread {
                if (imported.isEmpty()) {
                    toast("导入失败，无法读取文件")
                } else {
                    val p = imported[0]
                    val pname = p.substringAfterLast('/').substringBeforeLast('.').ifEmpty { "modpack" }
                    askInstanceNameAndInstall(pname) { nm ->
                        installVersionAsync(p, "modpack", nm, java.io.File(p), true)
                    }
                }
            }
        }.start()
    }

    private fun queryDisplayName(uri: android.net.Uri): String? = runCatching {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull()

    private fun preload() {
        runCatching { FglNative.nativeSetDownloadSource(readSettings().optInt("downloadSource", 0)) }
        refreshInstances()
        // 预加载当前场景壁纸：后台解包落盘，进入壁纸页/GPU 上传时秒开
        WpPreloader.warmCurrent(this)
        maybeAutoLaunch()
    }

    private var autoLaunched = false

    /**
     * adb 免点按启动：am start -n com.fusiongl.shell/.LauncherActivity --es autoInstance "GTNH 2.9.0"
     * 无障碍通道不稳时靠它驱动整个测试循环。
     */
    private fun maybeAutoLaunch() {
        if (autoLaunched) return
        // 两种触发方式：adb 的 --es autoInstance，或 /sdcard 上的一个文件（无 adb 时也能触发）
        val flagFile = File(gameRoot, "fusiongl_autostart.txt")
        val fromIntent = intent?.getStringExtra("autoInstance")
        val fromFile = if (flagFile.isFile) runCatching { flagFile.readText().trim() }.getOrNull() else null
        val want = if (!fromIntent.isNullOrEmpty()) fromIntent else fromFile
        if (want.isNullOrEmpty()) return
        autoLaunched = true
        val inst = instancesCache.firstOrNull { it.name == want || it.dir.name == want }
        val logDir = File(Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher")
        logDir.mkdirs()
        if (inst == null) {
            File(logDir, "auto-launch.txt").writeText(
                "找不到实例: $want\n可选: " + instancesCache.joinToString { it.name } + "\n")
            return
        }
        File(logDir, "auto-launch.txt").writeText("自动启动: ${inst.name}\n")
        runCatching { flagFile.delete() }
        runOnUiThread { doLaunch(inst) }
    }

    private fun settingsFile() = File(gameRoot, "fusiongl_settings.json")

    // ===== 动态壁纸（Wallpaper Engine .mpkg）=====

    private fun wpPath(): String = runCatching {
        val p = readSettings().optString("wallpaperPath", "")
        if (p.isBlank()) return ""
        if (!File(p).isFile) {
            // 壁纸文件丢了（重装/清数据/手动删）：清掉无效设置，避免每次启动都尝试加载
            saveSettings(JSONObject().put("wallpaperPath", ""))
            return ""
        }
        p
    }.getOrDefault("")

    /** 把 GL 壁纸塞到界面最底层；壁纸不可用时静默跳过 */
    /**
     * 一次性构建层级：rootFrame 第 0 层 = 壁纸（最底），第 1 层 = 界面。
     * 这样壁纸永远在最底层，且不会事后 move View 导致 "already has a parent"。
     */
    /** C++ 引擎不可用时的回退：旧 Kotlin 简化渲染器（保证不黑屏） */
    private fun fallbackLegacyWp(frame: FrameLayout, mpkgPath: String) {
        try {
            val wv = WpView(this, mpkgPath)
            frame.addView(wv, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            wv.setQuality(wpQuality)
            wallpaperView = wv
            android.util.Log.i("WpNativeView", "回退到旧 Kotlin 渲染器")
        } catch (e: Throwable) {
            android.util.Log.e("WpNativeView", "回退渲染器也失败: ${e.message}")
        }
    }

    private fun mountWithWallpaper() {
        val frame = FrameLayout(this)
        rootFrame = frame
        var wallpaperMounted = false

        val p = wpPath()
        if (p.isNotBlank() && File(p).isFile) {
            runCatching {
                // 先问 Rust 壁纸类型：video 直接抽 mp4 用 VideoView 硬解；scene 才走 GL 合成
                val kind = runCatching { FglNative.nativeWpKind(p) }
                    .getOrDefault("scene").trim()
                wallpaperKind = kind
                wpQuality = readSettings().optInt("wpQuality", 1)
                if (kind == "video") {
                    val vv = WpVideoView(this, p)
                    frame.addView(vv, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    wallpaperVideo = vv
                    wallpaperMounted = true
                } else {
                    // 场景壁纸：优先用完整 C++ Wallpaper Engine 引擎（100% 还原 effect/shader）。
                    // 流程：Rust 原样解包 mpkg 到上游目录结构 → C++ 读该目录渲染。
                    // 失败时回退到旧 Kotlin 简化渲染器，保证不黑屏。
                    val rawDir = File(filesDir, "wallpaper_raw/" + p.hashCode().toUInt().toString(16))
                    val entryCount = runCatching {
                        FglNative.nativeWpExtractRaw("$p|${rawDir.absolutePath}")
                    }.getOrDefault("ERROR|解包失败")
                    val ok = entryCount != "0" && !entryCount.startsWith("ERROR")
                    if (ok && File(rawDir, "scene.json").isFile) {
                        try {
                            // 开源版不内置 WE 资源：先确认用户手机上有没有正版资源，
                            // 没有就提示去设置里指定，避免直接黑屏。
                            if (runCatching { WpAssets.resolve(this) }.getOrNull() == null) {
                                toast("未找到 Wallpaper Engine 资源，场景壁纸无法渲染\n请到 设置 → 动态壁纸 → WE 资源目录 指定")
                            }
                            val nv = WpNativeView(this, rawDir)
                            frame.addView(nv, FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT))
                            wpNativeView = nv
                            wallpaperMounted = true
                            runCatching { java.io.File("/sdcard/Download/FusionGL-Launcher/wpe-engine.log").appendText("[Kotlin] C++引擎启用 cacheDir=${rawDir.absolutePath} files=$entryCount scene=${File(rawDir,"scene.json").isFile}\n") }
                        } catch (e: Throwable) {
                            runCatching { java.io.File("/sdcard/Download/FusionGL-Launcher/wpe-engine.log").appendText("[Kotlin] C++引擎异常回退: ${e.message}\n") }
                            fallbackLegacyWp(frame, p)
                        }
                    } else {
                        runCatching { java.io.File("/sdcard/Download/FusionGL-Launcher/wpe-engine.log").appendText("[Kotlin] 不走C++ entryCount=$entryCount scene=${File(rawDir,"scene.json").isFile}，回退\n") }
                        fallbackLegacyWp(frame, p)
                    }
                }
            }.onFailure {
                toast("壁纸加载失败: ${it.message}")
                (rootLayout as android.view.View).background = bgGradient()
            }
        }
        // 只要壁纸层挂载成功，界面根就透明；否则回退渐变（避免纯色挡住壁纸）
        (rootLayout as android.view.View).background =
            if (wallpaperMounted) android.graphics.drawable.ColorDrawable(0x00000000)
            else bgGradient()

        frame.addView(rootLayout, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        restoreDownloadProxy()          // 恢复上次保存的下载代理
        if (intent.getBooleanExtra("goto_download", false)) {
            currentTab = 1
        }
    }

    private fun pickWallpaperMpkg() {
        FglFilePicker(this, FglFilePicker.Kind.WALLPAPER) { paths ->
            val p = paths.firstOrNull() ?: return@FglFilePicker
            toast("正在导入壁纸…")
            Thread {
                val path = importWallpaperPath(p)
                runOnUiThread {
                    if (path == null) toast("导入失败，请确认是有效的 .mpkg")
                    else {
                        saveWallpaperPath(path)
                        WpPreloader.preload(this@LauncherActivity, path) { runOnUiThread { recreate() } }
                        toast("壁纸已设置，正在预加载…")
                    }
                }
            }.start()
        }.show()
    }

    /** 把用户选的 mpkg 复制进私有目录，避免 URI 授权过期 */
    private fun importWallpaper(uri: android.net.Uri): String? = runCatching {
        // 存公共目录：应用重装/清数据时不会丢；按内容命名，换壁纸不会串缓存
        val dir = File("/sdcard/MC实例/wallpapers").apply { mkdirs() }
        val tmp = File(dir, "importing.mpkg")
        contentResolver.openInputStream(uri)?.use { ins ->
            tmp.outputStream().use { out -> ins.copyTo(out) }
        }
        val digest = java.security.MessageDigest.getInstance("MD5")
            .digest(tmp.readBytes())
        val name = digest.joinToString("") { "%02x".format(it) } + ".mpkg"
        val dst = File(dir, name)
        if (!tmp.renameTo(dst)) {
            tmp.copyTo(dst, overwrite = true); tmp.delete()
        }
        dst.absolutePath
    }.getOrNull()

    /** 从内部选择器导入壁纸（直接路径，不经 content://） */
    private fun importWallpaperPath(src: String): String? = runCatching {
        val f = java.io.File(src)
        if (!f.isFile) return null
        val dir = java.io.File("/sdcard/MC实例/wallpapers").apply { mkdirs() }
        val digest = java.security.MessageDigest.getInstance("MD5").digest(f.readBytes())
        val name = digest.joinToString("") { "%02x".format(it) } + ".mpkg"
        val dst = java.io.File(dir, name)
        if (src != dst.absolutePath) f.copyTo(dst, overwrite = true)
        dst.absolutePath
    }.getOrNull()

    private fun saveWallpaperPath(path: String) {
        runCatching {
            val f = File("/sdcard/MC实例/fusiongl_settings.json")
            val o = if (f.isFile) JSONObject(f.readText()) else JSONObject()
            o.put("wallpaperPath", path)
            f.parentFile?.mkdirs()
            f.writeText(o.toString())
        }
    }

    private fun showWallpaperDialog() {
        val cur = wpPath()
        val shell = FglDialog.create(this)
        shell.title("动态壁纸（mpkg）")
        shell.body(
            if (cur.isBlank() || !File(cur).isFile)
                "当前：未设置\n\n选一个 Wallpaper Engine 导出的 .mpkg 文件（电脑上传到手机即可，不需要转 MP4）。\n\n场景壁纸由 Rust 解码贴图后在 GPU 合成；视频壁纸直接硬解播放 mp4。"
            else
                "当前：${File(cur).name}"
        )
        shell.buttons(
            primary = "选择 .mpkg",
            onPrimary = { shell.dismiss(); pickWallpaperMpkg() },
            secondary = if (cur.isNotBlank()) "关闭壁纸" else "取消",
            onSecondary = {
                saveWallpaperPath("")
                shell.dismiss()
                recreate()
            },
        )
        shell.show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == FglVpnService.REQ_PREPARE_VPN) {
            if (resultCode == RESULT_OK) startService(Intent(this, FglVpnService::class.java))
            else toast("未授权 VPN，无法建立虚拟局域网")
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (requestCode == REQ_IMPAGE) {
            if (resultCode == RESULT_OK) instancePage?.onImportResult(data)
            return
        }
        if (requestCode == REQ_DLGBG) {
            val u = data?.data ?: return
            val p = FglDialog.importBackground(this, u)
            if (p == null) toast("图片导入失败") else {
                FglDialog.save(FglDialog.MODE_CUSTOM, p)
                toast("已设置为自定义背景")
            }
            return
        }
        if (requestCode == REQ_WP_ASSETS) {
            val u = data?.data ?: return
            toast("正在导入 Wallpaper Engine 资源…")
            Thread {
                val result = runCatching { WpAssets.importFromTreeUri(this, u) }.getOrNull()
                runOnUiThread {
                    if (result != null) {
                        toast("资源已就绪，可以渲染场景壁纸了")
                        recreate()
                    } else {
                        toast("导入失败：目录里没找到 shaders / materials / effects")
                    }
                }
            }.start()
            return
        }
        if (requestCode != REQ_WP) return
        val uri = data?.data ?: return
        toast("正在导入壁纸…")
        Thread {
            val path = importWallpaper(uri)
            runOnUiThread {
                if (path == null) {
                    toast("导入失败")
                } else {
                    saveWallpaperPath(path)
                    // 先预热解包，完成后再重建界面，避免进入时还在解包导致黑屏/需重进
                    WpPreloader.preload(this@LauncherActivity, path) {
                        runOnUiThread { recreate() }
                    }
                    toast("壁纸已设置，正在预加载…")
                }
            }
        }.start()
    }

    /** 进入预览模式：隐藏全部 UI，只保留壁纸画面 */
    private fun enterPreviewMode() {
        if (previewMode) return
        previewMode = true
        runCatching { rootLayout.visibility = android.view.View.GONE }
        toast("已进入预览模式，按返回键恢复界面")
    }

    /** 退出预览模式：恢复全部 UI */
    private fun exitPreviewMode() {
        if (!previewMode) return
        previewMode = false
        runCatching { rootLayout.visibility = android.view.View.VISIBLE }
        toast("已恢复界面")
    }

    /** 返回键：布局编辑器打开时优先交给它处理 */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (previewMode) {
            exitPreviewMode()
            return
        }
        val ed = controlEditorView
        if (ed != null) {
            if (ed.onBackPressed()) return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onPause() {
        super.onPause()
        wallpaperView?.pauseRendering()
        wallpaperVideo?.pausePlayback()
        instancePage?.onPagePause()
    }

    override fun onStop() {
        super.onStop()
        // 只暂停壁纸渲染，不拆视图树。
        // （0.9.119 曾把 GLSurfaceView 摘掉并清空引用，配合 onResume 的 buildUi()
        //   重建整个 UI，实测会导致进游戏后进程被系统杀掉，已回退。）
        if (launchingGame) {
            runCatching { wallpaperView?.pauseRendering() }
            runCatching { wallpaperVideo?.pausePlayback() }
            // 关键：进游戏前把壁纸引擎占用的显存/内存真正还给系统，
            // 否则启动器进程会在后台和游戏抢内存（曾导致 :game 进程被系统杀掉）。
            releaseWallpaperForGame()
        }
    }

    override fun onResume() {
        super.onResume()
        // 从游戏返回：立刻向系统取证上一次 :game 进程的死亡原因
        if (launchingGame) {
            launchingGame = false
            // 从游戏返回：重建壁纸引擎（进游戏时已释放，见 releaseWallpaperForGame）
            restoreWallpaperAfterGame()
            Thread {
                runCatching { ExitReason.collect(this) }
                    .onFailure { android.util.Log.w("FGL", "ExitReason: $it") }
            }.start()
        }
        wallpaperView?.resumeRendering()
        wallpaperVideo?.resumePlayback()
        instancePage?.onPageResume()
    }

    /**
     * 进入游戏前释放壁纸占用的资源。
     *
     * 为什么要等：wpDestroy 必须在 GL 线程执行，不等待的话 Activity 已经切到后台，
     * 释放动作可能还没跑完游戏就已经在申请内存，等于没释放。这里最多等 1.5 秒，
     * 正常情况下销毁只需几十毫秒。
     */
    private fun releaseWallpaperForGame() {
        runCatching { wpNativeView?.releaseEngineForGame(1500) }
            .onFailure { android.util.Log.w("FGL", "释放 C++ 引擎失败: $it") }
        runCatching { wallpaperView?.pauseRendering() }
        runCatching { wallpaperVideo?.pausePlayback() }
        // 清掉图片缓存（缩略图等），这部分是 Java 堆上的大头
        runCatching { ImageLoader.clear() }
        // 主动触发一次 GC，把刚才释放的对象真正还给系统
        runCatching { System.gc() }
        android.util.Log.i("FGL", "进游戏前已释放壁纸资源")
    }

    /** 从游戏返回后恢复壁纸引擎 */
    private fun restoreWallpaperAfterGame() {
        runCatching { wpNativeView?.restoreEngineAfterGame() }
            .onFailure { android.util.Log.w("FGL", "重建 C++ 引擎失败: $it") }
        runCatching { wallpaperView?.resumeRendering() }
        runCatching { wallpaperVideo?.resumePlayback() }
        android.util.Log.i("FGL", "已恢复壁纸引擎")
    }

    /**
     * 系统内存紧张时主动降级：
     * 进游戏后启动器处于后台，这里把能丢的都丢掉，尽量减少对游戏的挤压。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || launchingGame) {
            runCatching { ImageLoader.clear() }
        }
        if (launchingGame && level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            // 已在后台且内存吃紧：确保引擎确实处于释放状态
            runCatching { wpNativeView?.releaseEngineForGame(0) }
        }
    }

    private fun readSettings(): JSONObject {
        return runCatching { JSONObject(settingsFile().readText()) }.getOrElse { JSONObject() }
    }

    private fun loadSettings() {
        uiMode = readSettings().optString("uiMode", "normal")
    }

    private fun saveSettings(patch: JSONObject) {
        val cur = readSettings()
        patch.keys().forEach { k -> cur.put(k, patch.get(k)) }
        runCatching { settingsFile().writeText(cur.toString()) }
    }

    private fun bgGradient(): GradientDrawable {
        return GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor(C_BG0), Color.parseColor(C_BG1), Color.parseColor(C_BG2)))
    }

    private fun rounded(color: String, radiusDp: Int, alphaPct: Int = 255): GradientDrawable {
        val c = Color.parseColor(color)
        return GradientDrawable().apply {
            setColor(((alphaPct and 0xFF) shl 24) or (c and 0xFFFFFF))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    // ============ UI 构建 ============

    private fun buildUi() {
        currentTab = 0
        // 旧壁纸视图属于旧的 rootFrame，重建界面时清掉引用，让 mountWithWallpaper 重新建
        wallpaperView = null
        wallpaperVideo = null
        wallpaperKind = ""
        rootFrame = null
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bgGradient()
        }

        if (uiMode == "handheld") {
            // 掌机：无底部导航，整屏黄金分割布局，页面切换走屏内动作
            content = FrameLayout(this)
            rootLayout.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            mountWithWallpaper()
            showTab(0)
        } else {
            // 普通：顶栏 + 内容 + 底部导航
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(C_PANEL, 0, 200)
            }
            val avatar = ImageView(this).apply {
                setImageResource(R.drawable.img_avatar_fusiongl)
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            }
            top.addView(avatar)
            top.addView(TextView(this).apply {
                text = "  FusionGL"
                textSize = 17f
                setTextColor(Color.WHITE)
                setTypeface(null, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val modeBtn = TextView(this).apply {
                text = "切换掌机"
                textSize = 12f
                gravity = Gravity.CENTER
                background = rounded(C_TEAL, 16, 30)
                setTextColor(Color.parseColor(C_TEAL_LIGHT))
                setPadding(dp(14), dp(6), dp(14), dp(6))
            }
            modeBtn.setOnClickListener { switchMode() }
            top.addView(modeBtn)
            rootLayout.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            content = FrameLayout(this)
            rootLayout.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

            val nav = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = rounded(C_PANEL, 0, 220)
                setPadding(dp(8), dp(6), dp(8), dp(10))
            }
            navRow = nav
            rootLayout.addView(nav, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            buildNav()
            mountWithWallpaper()
            showTab(currentTab)
        }
    }

    private fun switchMode() {
        uiMode = if (uiMode == "handheld") "normal" else "handheld"
        saveSettings(JSONObject().put("uiMode", uiMode))
        buildUi()
    }

    private fun buildNav() {
        val nav = navRow ?: return
        nav.removeAllViews()
        tabs.forEachIndexed { i, name ->
            val b = TextView(this).apply {
                text = name
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(8))
                setTextColor(if (i == currentTab) Color.parseColor(C_TEAL) else Color.parseColor(C_TEXT_SUB))
                background = if (i == currentTab) rounded(C_TEAL, 12, 36) else null
            }
            b.setOnClickListener { if (i == 4) openSettings() else showTab(i); buildNav() }
            nav.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
    }

    /** 从其它页面进入设置界面：播放入场缩放动画 */
    private fun openSettings() {
        settingsEnterAnim = true
        showTab(4)
    }

    private fun showTab(i: Int) {
        // 离开下载中心时停止其刷新循环
        if (i != 5) dcRefreshR?.let { dcHandler.removeCallbacks(it) }
        // 只有从别的页面进设置才播放入场动画；分类切换用果冻滑动
        if (i != 4) settingsEnterAnim = false
        currentTab = i
        content.removeAllViews()
        when (i) {
            0 -> if (uiMode == "handheld") showHandheldHome() else showNormalHome()
            1 -> showDownloadPage()
            2 -> showAccountPage()
            3 -> showTerracottaPage()
            4 -> showSettingsPage()
            5 -> showDownloadCenterPage()
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("goto_download", false)) {
            currentTab = 1
            if (uiMode == "normal") buildNav()
            showTab(1)
        }
    }

    // ============ 下载中心（完整横向页面，复用启动器壁纸/背景）============
    private val dcHandler = android.os.Handler(android.os.Looper.getMainLooper())
    // 当前安装任务（供下载中心显示/点击重新弹窗）
    private var currentInstallName: String? = null
    private var currentInstallDlg: FglDialog.Shell? = null
    private var currentInstallPack: String = ""
    private var currentInstallProgFile: String = ""

    private var dcRefreshR: Runnable? = null
    private var dcTotalText: TextView? = null
    private var dcTotalBar: PillProgressBar? = null
    private var dcCountText: TextView? = null
    private var dcAllPause: TextView? = null
    private var dcSelectedCat: DownloadManager.Category? = null
    private var dcCatTitle: TextView? = null
    private var dcCatCount: TextView? = null
    private var dcCatSpeed: TextView? = null
    private var dcCatPause: TextView? = null

    private fun showDownloadCenterPage() {
        dcRefreshR?.let { dcHandler.removeCallbacks(it) }
        val dens = resources.displayMetrics.density
        fun dp(v: Int) = (v * dens).toInt()

        // ===== 主题色（与启动器一致；每层独立 drawable 便于后续单独调透明度/毛玻璃） =====
        val teal = Color.parseColor(C_TEAL)
        val tealLight = Color.parseColor(C_TEAL_LIGHT)
        val textMain = Color.parseColor(C_TEXT)
        val textSub = Color.parseColor(C_TEXT_SUB)
        val textDim = Color.parseColor(C_TEXT_DIM)
        fun panel(alpha: Int) = rounded(C_PANEL, 18, alpha)          // 面板层
        fun block(alpha: Int) = rounded("#1A3352", 14, alpha)        // 卡片层
        fun accent(alpha: Int) = rounded(C_TEAL, 12, alpha)          // 强调层

        fun fmtSpeed(bps: Long): String = when {
            bps >= 1024 * 1024 -> String.format("%.1f MB/s", bps / 1048576.0)
            bps >= 1024 -> String.format("%.0f KB/s", bps / 1024.0)
            else -> "$bps B/s"
        }
        fun fmtEta(sec: Long): String = when {
            sec <= 0 -> "—"
            sec < 60 -> "${sec}s"
            sec < 3600 -> "${sec / 60}m%02ds".format(sec % 60)
            else -> "${sec / 3600}h%02dm".format((sec % 3600) / 60)
        }

        // ===== 层级 1: root 主布局（横向） =====
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(22), dp(18), dp(22), dp(18))
        }

        // ===== 层级 2: 左栏（面板）=====
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panel(220)
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        left.addView(TextView(this).apply {
            text = "‹ 返回"; textSize = 14f; setTextColor(tealLight)
            setPadding(0, 0, 0, dp(8))
            setOnClickListener { backToHome() }
        })
        left.addView(TextView(this).apply {
            text = "下载中心"; textSize = 28f; setTextColor(textMain)
            typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(4), 0, dp(20))
        })
        // 概览卡
        val overview = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = accent(38); setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        dcTotalText = TextView(this).apply { textSize = 15f; setTextColor(tealLight); typeface = Typeface.DEFAULT_BOLD }
        overview.addView(dcTotalText)
        dcTotalBar = PillProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(22)).apply { topMargin = dp(12) }
        }
        overview.addView(dcTotalBar)
        dcCountText = TextView(this).apply { textSize = 12f; setTextColor(textSub); setPadding(0, dp(10), 0, 0) }
        overview.addView(dcCountText)
        left.addView(overview)
        // 全体暂停（左栏）
        dcAllPause = TextView(this).apply {
            textSize = 13.5f; setTextColor(teal); gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD; setPadding(dp(12), dp(12), dp(12), dp(12))
            background = accent(34)
            setOnClickListener {
                val list = DownloadManager.tasks.filter { !it.finished }
                val target = !list.all { it.paused }
                list.forEach { DownloadManager.setPausedPublic(it, target) }
            }
        }
        left.addView(dcAllPause, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        // 分类列表（白框区）—— 用 ScrollView 保证能滑到底
        val catScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val catList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(14), 0, dp(24))
        }
        catScroll.addView(catList)
        left.addView(catScroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12) })
        root.addView(left, LinearLayout.LayoutParams(0, -1, 0.30f).apply { marginEnd = dp(14) })

        // ===== 层级 3: 右栏（黄框工作区）=====
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panel(190)   // 工作区面板（与启动器同风格）
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        // 黄框顶部：左分类名 / 右任务总量+平均速度
        val rHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val rTitleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        dcCatTitle = TextView(this).apply { textSize = 24f; setTextColor(textMain); typeface = Typeface.DEFAULT_BOLD }
        rTitleBox.addView(dcCatTitle)
        rTitleBox.addView(TextView(this).apply { text = "分类下载队列"; textSize = 12f; setTextColor(textDim); setPadding(0, dp(2), 0, 0) })
        rHead.addView(rTitleBox)
        val rStatBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dcCatCount = TextView(this).apply { textSize = 18f; setTextColor(tealLight); gravity = Gravity.END }
        dcCatSpeed = TextView(this).apply { textSize = 13f; setTextColor(textSub); gravity = Gravity.END }
        rStatBox.addView(dcCatCount); rStatBox.addView(dcCatSpeed)
        rHead.addView(rStatBox)
        right.addView(rHead)

        // 层级 4: 黑框任务容器
        val black = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 12, 210)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val taskScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val taskList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(70))   // 底部留白，保证最后一项能滑到底
        }
        taskScroll.addView(taskList)
        black.addView(taskScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        // 黄框右下角：分类群体暂停（在黑框外层下方）
        dcCatPause = TextView(this).apply {
            textSize = 13f; setTextColor(teal); gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = accent(34)
            setOnClickListener {
                val list = DownloadManager.tasks.filter { !it.finished && it.category == dcSelectedCat }
                if (list.isEmpty()) return@setOnClickListener
                val target = !list.all { it.paused }
                list.forEach { DownloadManager.setPausedPublic(it, target) }
            }
        }
        right.addView(black, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12) })
        right.addView(dcCatPause, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; topMargin = dp(8) })
        root.addView(right, LinearLayout.LayoutParams(0, -1, 0.70f))
        content.addView(root, FrameLayout.LayoutParams(-1, -1))

        // ===== 刷新（重建列表，但保留 scroll 位置） =====
        dcRefreshR = object : Runnable {
            override fun run() {
                if (currentTab != 5) return
                val all = DownloadManager.tasks
                val active = all.filter { !it.finished }
                val done = active.sumOf { it.done }
                val total = active.sumOf { it.total }
                val speed = active.sumOf { it.speedBps }
                val pct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                dcTotalText?.text = "总进度  $pct%      ${fmtSpeed(speed)}"
                (dcTotalBar as? PillProgressBar)?.progress = pct
                (dcTotalBar as? PillProgressBar)?.label = "$pct%"
                dcCountText?.text = "进行中 ${active.size} 项  ·  已完成 ${all.count { it.finished }} 项"
                dcAllPause?.text = if (active.isNotEmpty() && active.all { it.paused }) "全部继续" else "全部暂停"

                // 当前分类
                val cat = dcSelectedCat
                val shown = if (cat == null) active else active.filter { it.category == cat }
                dcCatTitle?.text = cat?.label ?: "全部任务"
                val avg = if (shown.isNotEmpty()) shown.sumOf { it.speedBps } / shown.size else 0L
                dcCatCount?.text = "任务总量  ${shown.size}"
                dcCatSpeed?.text = "分类平均速度  ${fmtSpeed(avg)}"
                dcCatPause?.text = if (shown.isNotEmpty() && shown.all { it.paused }) "继续本类" else "暂停本类"
                dcCatPause?.visibility = if (cat == null) android.view.View.GONE else android.view.View.VISIBLE

                runCatching {
                    val scrollY = taskScroll.scrollY
                    // 分类列表
                    catList.removeAllViews()
                    for (c in DownloadManager.Category.values()) {
                        val g = active.filter { it.category == c }
                        if (g.isEmpty()) continue
                        val sel = c == cat
                        val row = LinearLayout(this@LauncherActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = rounded(if (sel) C_TEAL else "#1A3352", 12, if (sel) 70 else 150)
                            setPadding(dp(12), dp(11), dp(12), dp(11))
                            setOnClickListener { dcSelectedCat = if (sel) null else c }
                        }
                        row.addView(TextView(this@LauncherActivity).apply {
                            text = c.label; textSize = 14f; setTextColor(if (sel) tealLight else textMain)
                            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        })
                        row.addView(TextView(this@LauncherActivity).apply {
                            text = "${g.size}  ›"; textSize = 12f; setTextColor(if (sel) tealLight else textDim)
                        })
                        catList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
                    }
                    // 任务列表（按时间顺序：tasks 本身是按添加顺序）
                    taskList.removeAllViews()
                    for (t in shown) {
                        val card = LinearLayout(this@LauncherActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            background = block(190)
                            setPadding(dp(14), dp(10), dp(14), dp(10))
                        }
                        val row = LinearLayout(this@LauncherActivity).apply {
                            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        }
                        row.addView(TextView(this@LauncherActivity).apply {
                            text = t.name; textSize = 13f; setTextColor(textMain)
                            isSingleLine = true; maxLines = 1
                            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        })
                        row.addView(TextView(this@LauncherActivity).apply {
                            text = if (t.paused) ">" else "||"   // 纯ASCII：> 继续 / || 暂停
                            textSize = 16f; setTextColor(teal); gravity = Gravity.CENTER
                            background = accent(34)
                            setPadding(dp(12), dp(4), dp(12), dp(4))
                            setOnClickListener { DownloadManager.setPausedPublic(t, !t.paused) }
                        })
                        card.addView(row)
                        val tp = if (t.total > 0) (t.done * 100 / t.total).toInt().coerceIn(0,100) else 0
                        val bar = PillProgressBar(this@LauncherActivity).apply {
                            progress = tp
                            label = "$tp%   ${fmtSize(t.done)}/${fmtSize(t.total)}"
                            layoutParams = LinearLayout.LayoutParams(-1, dp(24)).apply { topMargin = dp(8) }
                        }
                        card.addView(bar)
                        val eta = if (t.paused || t.speedBps <= 0) "已暂停"
                            else fmtEta((t.total - t.done) / t.speedBps)
                        val bottom = LinearLayout(this@LauncherActivity).apply { orientation = LinearLayout.HORIZONTAL }
                        bottom.addView(TextView(this@LauncherActivity).apply {
                            text = eta; textSize = 12f
                            setTextColor(if (t.paused) textDim else tealLight)
                            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        })
                        bottom.addView(TextView(this@LauncherActivity).apply {
                            text = if (t.paused) "" else fmtSpeed(t.speedBps)
                            textSize = 12f; setTextColor(textSub); gravity = Gravity.END
                            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        })
                        card.addView(bottom, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
                        taskList.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
                    }
                    if (shown.isEmpty()) {
                        taskList.addView(TextView(this@LauncherActivity).apply {
                            text = "暂无进行中的任务"
                            textSize = 14f; setTextColor(textDim); gravity = Gravity.CENTER
                            setPadding(0, dp(100), 0, 0)
                        })
                    }
                    // 正在安装的任务（全局状态；紫色标识，点击重新弹出安装弹窗）
                    val installingName = currentInstallName
                    if (installingName != null && cat == null) {
                        taskList.addView(TextView(this@LauncherActivity).apply {
                            text = "── 正在安装 ──"; textSize = 13f
                            setTextColor(Color.parseColor("#C79CFF")); setPadding(dp(4), dp(16), 0, dp(8))
                        })
                        // 读安装进度
                        val instProg = runCatching {
                            File(currentInstallProgFile).readText().split("|")
                        }.getOrDefault(listOf("", "0", "0", ""))
                        val istage = instProg.getOrNull(0) ?: ""
                        val icur = instProg.getOrNull(1)?.toIntOrNull() ?: 0
                        val itotal = instProg.getOrNull(2)?.toIntOrNull() ?: 0
                        val imsg = instProg.getOrNull(3) ?: ""
                        val ipct = if (itotal > 0) (icur * 100 / itotal).coerceIn(0, 100) else 0
                        val icard = LinearLayout(this@LauncherActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            background = rounded("#6B3FA0", 14, 120)
                            setPadding(dp(14), dp(12), dp(14), dp(12))
                            setOnClickListener {
                            runCatching { currentInstallDlg?.dialog?.show() }
                        }
                        }
                        icard.addView(TextView(this@LauncherActivity).apply {
                            text = installingName; textSize = 13f
                            setTextColor(Color.parseColor("#E0CFFF")); typeface = Typeface.DEFAULT_BOLD
                        })
                        val ibar = PillProgressBar(this@LauncherActivity).apply {
                            progress = ipct; label = "$ipct%  $imsg"
                            layoutParams = LinearLayout.LayoutParams(-1, dp(22)).apply { topMargin = dp(8) }
                        }
                        icard.addView(ibar)
                        taskList.addView(icard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
                    }
                    // 暂停的安装任务（从 pending_install 读取，可继续/取消）
                    val pendingJson = runCatching {
                        FglNative.nativeListPendingInstalls(gameRoot.absolutePath)
                    }.getOrDefault("[]")
                    try {
                        val pending = org.json.JSONArray(pendingJson)
                        if (pending.length() > 0) {
                            taskList.addView(TextView(this@LauncherActivity).apply {
                                text = "── 暂停的安装 ──"; textSize = 13f; setTextColor(teal)
                                setPadding(dp(4), dp(16), 0, dp(8))
                            })
                            for (k in 0 until pending.length()) {
                                val p = pending.getJSONObject(k)
                                val pname = p.optString("pack_name", "整合包")
                                val ptag = p.optString("tag", "")
                                val pcard = LinearLayout(this@LauncherActivity).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = Gravity.CENTER_VERTICAL
                                    background = block(190)
                                    setPadding(dp(14), dp(12), dp(14), dp(12))
                                }
                                pcard.addView(TextView(this@LauncherActivity).apply {
                                    text = "$pname\n（已下载部分已保留）"
                                    textSize = 12.5f; setTextColor(textMain)
                                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                                })
                                pcard.addView(TextView(this@LauncherActivity).apply {
                                    text = "继续"; textSize = 12f; setTextColor(teal)
                                    background = accent(34)
                                    setPadding(dp(12), dp(6), dp(12), dp(6))
                                    setOnClickListener {
                                        runCatching {
                                            val pf = File(cacheDir, "modpack_install/progress.txt").absolutePath
                                            FglNative.nativeResumeInstall("${gameRoot.absolutePath}|$ptag|$pf")
                                        }
                                        toast("已恢复安装")
                                    }
                                })
                                // 长按卡片 → 是否删除（确认/取消），安全删除只清 pending_install
                                pcard.setOnLongClickListener {
                                    val delDlg = FglDialog.create(this@LauncherActivity)
                                    delDlg.title("删除暂停任务")
                                    delDlg.body("是否删除「${p.optString("pack_name", "整合包")}」的已下载文件？\n原整合包不会被删除。")
                                    delDlg.buttons("确认", {
                                        runCatching {
                                            FglNative.nativeCancelInstall("${gameRoot.absolutePath}|${p.optString("pack_name", "整合包")}")
                                        }
                                        toast("已删除")
                                    }, "取消", null)
                                    delDlg.show()
                                    true
                                }
                                pcard.addView(TextView(this@LauncherActivity).apply {
                                    text = "长按删除"; textSize = 10f; setTextColor(textDim)
                                    setPadding(dp(10), dp(6), 0, dp(6))
                                })
                                taskList.addView(pcard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
                            }
                        }
                    } catch (_: Exception) {}
                    taskScroll.scrollY = scrollY
                }
                dcHandler.postDelayed(this, 600)
            }
        }
        dcRefreshR?.let { dcHandler.postDelayed(it, 200) }
    }

    /**
     * 取消安装：弹"正在删除"进度胶囊 → 安全删除 pending_install（绝不碰原包）→ 弹"已删除"。
     */
    private fun showCancelInstallDialog(gameRoot: File, packName: String, installDlg: FglDialog.Shell) {
        val dens = resources.displayMetrics.density
        fun dp(v: Int) = (v * dens).toInt()
        val bar = PillProgressBar(this).apply {
            progress = 0
            label = "准备删除…"
            layoutParams = LinearLayout.LayoutParams(-1, dp(24))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            addView(TextView(this@LauncherActivity).apply {
                text = "正在删除已下载的文件"; textSize = 15f
                setTextColor(Color.parseColor(C_TEXT)); gravity = Gravity.CENTER
            })
            addView(bar, LinearLayout.LayoutParams(-1, dp(24)).apply { topMargin = dp(16) })
        }
        val progressDlg = FglDialog.create(this)
        progressDlg.title("取消安装")
        progressDlg.custom(box)
        progressDlg.dialog.setCancelable(false)
        progressDlg.dialog.setCanceledOnTouchOutside(false)
        progressDlg.show()

        Thread {
            // 调用 Rust 安全删除（只删 pending_install/<tag>，内部算 tag）
            val r = runCatching {
                FglNative.nativeCancelInstall("${gameRoot.absolutePath}|$packName")
            }.getOrDefault("ERROR|删除失败")
            runOnUiThread {
                progressDlg.dialog.dismiss()
                installDlg.dialog.dismiss()
                val ok = r.startsWith("OK")
                val n = r.removePrefix("OK|")
                val doneDlg = FglDialog.create(this)
                doneDlg.title(if (ok) "已删除" else "删除失败")
                doneDlg.body(if (ok) "已删除 $n 个已下载文件。\n原整合包未受影响。" else r)
                doneDlg.buttons("确定", { })
                doneDlg.show()
            }
        }.start()
    }

    private fun fmtSize(b: Long): String = when {
        b >= 1024L*1024*1024 -> String.format("%.1fGB", b/1073741824.0)
        b >= 1024*1024 -> String.format("%.0fMB", b/1048576.0)
        b >= 1024 -> String.format("%.0fKB", b/1024.0)
        else -> "${b}B"
    }

    /** 二级页返回主页（掌机模式用） */
    private fun backToHome() {
        currentTab = 0
        showTab(0)
    }

    // ============ 通用控件 ============

    private fun card(ctx: Activity, alphaPct: Int = 255): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 14, alphaPct)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
    }

    private fun label(ctx: Activity, text: String, color: String = C_TEXT, size: Float = 15f, bold: Boolean = false): TextView {
        return TextView(ctx).apply { this.text = text; textSize = size; setTextColor(Color.parseColor(color)); setTypeface(null, if (bold) Typeface.BOLD else Typeface.NORMAL) }
    }

    private fun fglButton(ctx: Activity, text: String, onClick: () -> Unit): Button {
        return Button(ctx).apply {
            this.text = text
            background = rounded(C_BLUE, 10)
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener { onClick() }
        }
    }

    private fun chip(text: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(Color.parseColor(C_TEAL_LIGHT))
            background = rounded(C_TEAL, 10, 50)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { onClick() }
        }
    }

    private fun scrollable(v: View, onFade: ((Float) -> Unit)? = null): ScrollView {
        if (onFade == null) return ScrollView(this).apply { addView(v); setFillViewport(true) }
        return FadeScrollView(this).apply {
            this.onFade = onFade
            addView(v); setFillViewport(true)
        }
    }

    /** 所有二级页面统一头部：普通返回（上一级）+ 总返回（直回主页）+ 标题 */
    private fun pageHeader(title: String): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(4))
        }
        // 普通返回：回到上一级（当前二级页直接回主页）
        bar.addView(TextView(this).apply {
            text = "‹ 返回"
            textSize = 15f
            setTextColor(Color.parseColor(C_TEAL))
            setPadding(dp(6), dp(10), dp(10), dp(10))
            setOnClickListener { backOneLevel() }
        })
        // 总返回：直接回启动器主页
        bar.addView(TextView(this).apply {
            text = "⌂ 主页"
            textSize = 15f
            setTextColor(Color.parseColor(C_TEAL))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { backToHome() }
        })
        bar.addView(label(this, title, bold = true, size = 17f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(8), 0, 0, 0) }
        })
        return bar
    }

    /** 普通返回：回上一级（这些二级页的上一级就是主页） */
    private fun backOneLevel() {
        if (currentTab == 0 && uiMode == "normal") {
            // 已在主页，什么都不做
            return
        }
        backToHome()
    }

    // ============ 实例数据 ============

    private fun refreshInstances() {
        val raw = runCatching { FglNative.nativeScanInstances() }.getOrElse { "" }
        instancesCache = raw.lines().filter { it.isNotBlank() }.mapNotNull { line ->
            val p = line.split("|", limit = 3)
            if (p.size == 3) McInstance(p[0], File(p[1]), null, p[2]) else null
        }
        if (selectedInstance != null && instancesCache.none { it.dir == selectedInstance?.dir }) {
            selectedInstance = instancesCache.firstOrNull()
        }
        runOnUiThread {
            if (currentTab == 0) showTab(0)
            else if (::content.isInitialized && content.childCount > 0) { /* 二级页不动 */ }
        }
    }

    // ============ 普通模式主页（美西螈风格） ============

    private fun showNormalHome() {
        val page = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), dp(12), dp(16), dp(16)) }
        if (selectedInstance == null) selectedInstance = instancesCache.firstOrNull()

        // ===== 左侧（42%）：账号入口 + 实例列表 =====
        val leftBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val leftScroll = ScrollView(this).apply { addView(leftBox); setFillViewport(true); isVerticalScrollBarEnabled = false }

        // 账号入口卡
        val accCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded("#FFFFFF", 12, 26)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        accCard.addView(ImageView(this).apply {
            setImageResource(R.drawable.img_avatar_fusiongl)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
        })
        accCard.addView(label(this, currentAccountName(), C_TEXT, 14f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(8), 0, 0, 0) })
        accCard.setOnClickListener { currentTab = 2; if (uiMode == "normal") buildNav(); showTab(2) }
        leftBox.addView(accCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        leftBox.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, dp(12)) })

        // 列表标题 + 管理
        val listHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        listHead.addView(label(this, "版本列表", C_TEXT, 15f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        listHead.addView(chip("下载") { currentTab = 1; if (uiMode == "normal") buildNav(); showTab(1) })
        leftBox.addView(listHead)
        leftBox.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, dp(10)) })

        if (instancesCache.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded("#FFFFFF", 14, 6)
                setPadding(dp(14), dp(14), dp(14), dp(14))
                gravity = Gravity.CENTER
            }
            empty.addView(label(this, "暂无实例", "#FFFFFF", 14f, bold = true))
            empty.addView(label(this, "去「下载」页安装一个版本\n或安装整合包", C_TEXT_SUB, 12f))
            empty.setOnClickListener { currentTab = 1; if (uiMode == "normal") buildNav(); showTab(1) }
            leftBox.addView(empty, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        instancesCache.forEach { inst ->
            leftBox.addView(instanceListItem(inst))
        }
        // 添加实例卡
        val addCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded("#FFFFFF", 14, 15)
            setPadding(dp(10), dp(16), dp(10), dp(16))
        }
        addCard.addView(label(this, "+  安装新实例", "#FFFFFF", 13f, bold = true))
        addCard.setOnClickListener { currentTab = 1; if (uiMode == "normal") buildNav(); showTab(1) }
        leftBox.addView(addCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)).apply { setMargins(0, dp(8), 0, 0) })

        page.addView(leftScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f))

        // ===== 右侧（58%）：详情面板 =====
        val detail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 20, 160)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        val inst = selectedInstance
        if (inst == null) {
            detail.addView(label(this, "选择一个实例", C_TEXT, 22f, bold = true))
            detail.addView(label(this, "左侧列表选择或安装新实例", C_TEXT_SUB, 13f))
        } else {
            detail.addView(label(this, inst.name, C_TEXT, 22f, bold = true))
            detail.addView(label(this, "作者 未知  ·  ${inst.source}  ·  游戏时长 —", C_TEAL, 13f))
            detail.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)) .also { (it as LinearLayout.LayoutParams).setMargins(0, dp(14), 0, dp(14)) }; background = rounded("#FFFFFF", 0, 30) })
            detail.addView(label(this, instanceSummary(inst), "#FFFFFF", 13f).apply { alpha = 0.78f })
            detail.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 0, 1f) })

            // 底部：版本设置 + 启动
            val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val settingsIcon = TextView(this).apply {
                text = "⚙"
                textSize = 18f
                gravity = Gravity.CENTER
                background = rounded("#FFFFFF", 10, 26)
                setTextColor(Color.parseColor(C_TEXT_SUB))
            }
            settingsIcon.layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            settingsIcon.setOnClickListener { showVersionSettingsDialog(inst) }
            bottom.addView(settingsIcon)
            bottom.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(12), 0) })

            val launchBtn = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = rounded(C_TEAL, 16)
            }
            launchBtn.addView(TextView(this).apply {
                text = "▶  开始游戏"
                textSize = 16f
                setTextColor(Color.parseColor(C_ON_TEAL))
                setTypeface(null, Typeface.BOLD)
            })
            launchBtn.layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
            launchBtn.setOnClickListener { confirmLaunch(inst) }
            bottom.addView(launchBtn, LinearLayout.LayoutParams(0, dp(56), 1f))
            detail.addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        }
        page.addView(detail, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(14), 0, 0, 0) })

        content.addView(page)
    }

    private fun instanceListItem(inst: McInstance): View {
        val selected = inst.dir == selectedInstance?.dir
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(if (selected) C_TEAL else "#FFFFFF", 14, if (selected) 18 else 4)
            setPadding(dp(10), dp(0), dp(10), dp(0))
        }
        item.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(76)).apply { setMargins(0, dp(8), 0, 0) }
        val iconBox = FrameLayout(this).apply { background = rounded("#FFFFFF", 10, 20) }
        val icon = TextView(this).apply { text = "📦"; textSize = 18f; gravity = Gravity.CENTER }
        iconBox.addView(icon, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        item.addView(iconBox, LinearLayout.LayoutParams(dp(52), dp(52)))
        val infoCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        infoCol.addView(label(this, inst.name, C_TEXT, 14f, bold = selected))
        infoCol.addView(label(this, "${inst.source}", C_TEXT_SUB, 11f))
        item.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(10), 0, 0, 0) })
        if (selected) {
            item.addView(View(this).apply {
                background = rounded(C_TEAL, 4)
                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8))
            })
        }
        item.setOnClickListener {
            selectedInstance = inst
            showTab(0)
        }
        return item
    }

    private fun instanceSummary(inst: McInstance): String {
        // 优先读整合包自带的描述文件（很多整合包发布者会写介绍）
        val desc = listOf("description.txt", "README.txt", "pack.txt")
            .map { File(inst.dir, it) }.firstOrNull { it.isFile }
        if (desc != null) {
            val text = runCatching { desc.readText().trim() }.getOrDefault("")
            if (text.isNotBlank()) return text.take(400)
        }
        val custom = runCatching {
            val f = File(inst.dir, "fusiongl_intro.txt")
            if (f.isFile) f.readText().trim() else ""
        }.getOrDefault("")
        if (custom.isNotBlank()) return custom.take(400)
        return runCatching {
            val merged = FglNative.nativeResolveVersion("${gameRoot.absolutePath}|${inst.dir.name}")
            if (!merged.startsWith("ERROR")) {
                val v = JSONObject(merged)
                val mc = v.optString("inheritsFrom", v.optString("id", ""))
                "实例目录: ${inst.dir.name}\nMC 版本: $mc\n来源: ${inst.source}\n渲染器: FusionGL（默认）\n\n长按实例项可进行更多操作。"
            } else "暂无简介"
        }.getOrElse { "暂无简介" }
    }

    /**
     * 单个整合包的内存设置：滑块 + 手输，单位 MB。
     * 存 to fusiongl_instance_prefs.json；填 0 / 点"用全局默认"即清除覆盖。
     */
    private fun showInstanceMemoryDialog(inst: McInstance) {
        val root = gameRoot.absolutePath
        val perInst = runCatching {
            FglNative.nativeGetInstanceMemory("$root|${inst.name}").trim().toIntOrNull() ?: 0
        }.getOrDefault(0)
        val globalMb = readSettings().optInt("memoryMb", 2048)
        val cur = if (perInst > 0) perInst else globalMb

        val shell = FglDialog.create(this)
        shell.title("内存 · ${inst.name}")
        shell.body(if (perInst > 0) "当前：本实例单独设置 ${perInst}MB" else "当前：跟随全局默认 ${globalMb}MB")
        if (inst.name.contains("GTNH", true)) {
            shell.body("GTNH 这类大型整合包建议 4096MB 以上")
        }

        val ctx = shell.content.context
        val STEP = 128
        val MIN = 512
        val MAX = 8192
        // U6 修复：先建输入框，再建自绘滑块（滑块回调里要用 input）
        val input = EditText(ctx).apply {
            setText(cur.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            textSize = 14f
            setTextColor(0xFFE7E1E5.toInt())
            setHintTextColor(0xFF8E8A96.toInt())
            hint = "MB（默认单位兆字节）"
        }
        val slider = FglSlider(ctx).apply {
            max = (MAX - MIN) / STEP
            progress = ((cur.coerceIn(MIN, MAX) - MIN) / STEP)
            onProgressChanged = { p ->
                val v = MIN + p * STEP
                if (input.text.toString() != v.toString()) {
                    input.setText(v.toString())
                    input.setSelection(input.text.length)
                }
            }
        }
        val unitRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        unitRow.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        unitRow.addView(label(this, "MB", C_TEXT_SUB, 13f).apply { setPadding(dp(8), 0, 0, 0) })

        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                val v = s?.toString()?.toIntOrNull() ?: return
                slider.progress = (((v.coerceIn(MIN, MAX)) - MIN) / STEP)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        shell.content.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        shell.content.addView(unitRow)

        shell.buttons(
            primary = "保存",
            onPrimary = {
                val mb = input.text.toString().toIntOrNull() ?: cur
                val r = runCatching { FglNative.nativeSetInstanceMemory("$root|${inst.name}|$mb") }
                    .getOrDefault("ERROR")
                shell.dismiss()
                toast(if (r.startsWith("ERROR")) "保存失败: $r" else "已设 ${inst.name} 内存 = ${mb}MB")
            },
            secondary = "跟随全局",
            onSecondary = {
                runCatching { FglNative.nativeSetInstanceMemory("$root|${inst.name}|0") }
                shell.dismiss()
                toast("已清除本实例覆盖，跟随全局 ${globalMb}MB")
            },
        )
        shell.show()
    }

    private fun showVersionSettingsDialog(inst: McInstance, category: Int = 0) {
        showInstancePage(inst, category)
    }

    /** 实例设置页：渲染在 content 里，壁纸层（rootFrame 第0层）保持不动，不二次渲染 */
    private fun showInstancePage(inst: McInstance, category: Int = 0) {
        instancePage = InstancePageView(this, inst.dir, inst.name, category,
            object : InstancePageView.Callbacks {
                override fun onBack() { backToHome() }
                override fun onHome() { backToHome() }
                override fun onToast(msg: String) { toast(msg) }
                override fun onPickFile() {
                    FglFilePicker(this@LauncherActivity, FglFilePicker.Kind.IMPORT) { paths ->
                        if (paths.isNotEmpty()) instancePage?.onImportPaths(paths)
                    }.show()
                }
                override fun onInstanceDeleted() {
                    // 注意：refreshInstances() 内部已经会 runOnUiThread { showTab(0) }
                    // 重建主页；再调 backToHome()（同样 showTab(0)）会导致
                    // 同一批 View 被重复挂载，抛
                    // IllegalStateException: The specified child already has a parent
                    // —— 这正是「删除实例后启动器崩溃」的原因（实例其实已删成功）。
                    instancePage = null
                    selectedInstance = null      // 清掉指向已删实例的引用
                    try {
                        // refreshInstances() 在 currentTab==0 时会自己 showTab(0)，
                        // 此时再 backToHome() 就是重复重建 -> 崩溃。
                        // 只有在别的 tab 时才需要显式回主页（保证只重建一次）。
                        val needHome = currentTab != 0
                        refreshInstances()
                        if (needHome) backToHome()
                    } catch (t: Throwable) {
                        android.util.Log.w("FGL", "删除后刷新失败: ${t.message}")
                        runCatching { backToHome() }   // 兜底
                    }
                }
            })
        content.removeAllViews()
        content.addView(instancePage, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    // ============ 掌机模式主页（黄金分割布局） ============

    private fun showHandheldHome() {
        val page = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(21), dp(8), dp(13), dp(13)) }
        if (selectedInstance == null) selectedInstance = instancesCache.firstOrNull()

        // ===== 左主区 61.8% =====
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // 账号栏
        val accBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded("#FFFFFF", 12, 22)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        accBar.addView(PlayerFigureView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            skinPath = currentSkinPath()
            visibleFigure = !readSettings().optBoolean("hidePlayerFigure", false)
            isClickable = true
            setOnLongClickListener { showFigureMenu(this); true }
        })
        accBar.addView(label(this, "  ${currentAccountName()}", C_TEXT, 13f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        accBar.addView(chip("版本管理") { currentTab = 0; showTab(0) })
        accBar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(4), 0) })
        accBar.addView(chip("账号") { currentTab = 2; showTab(2) })
        accBar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(4), 0) })
        accBar.addView(chip("普通模式") { switchMode() })
        left.addView(accBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        left.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, dp(13)) })

        // 横向版本轨道（VersionRail）
        val rail = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackground(null)
        }
        val railBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), dp(2), dp(4), dp(2)); gravity = Gravity.CENTER_VERTICAL }
        instancesCache.forEach { inst ->
            railBox.addView(versionTile(inst))
        }
        val addTile = TextView(this).apply {
            text = "+\n新实例"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(C_TEXT_SUB))
            background = rounded("#FFFFFF", 16, 12)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        addTile.layoutParams = LinearLayout.LayoutParams(dp(S6), dp(S6)).apply { setMargins(dp(6), 0, 0, 0) }
        addTile.setOnClickListener { currentTab = 1; showTab(1) }
        railBox.addView(addTile)
        rail.addView(railBox)
        left.addView(rail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(S6 + 12)))

        left.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, dp(13)) })

        // 整合包信息面板
        val infoPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 20, 150)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val sel = selectedInstance
        if (sel != null) {
            infoPanel.addView(label(this, sel.name, C_TEXT, 20f, bold = true))
            infoPanel.addView(label(this, "作者 未知  ·  ${sel.source}  ·  渲染器 FusionGL", C_TEAL, 12f))
            infoPanel.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, dp(6)) })
            infoPanel.addView(label(this, instanceSummary(sel), C_TEXT_SUB, 12f))
        } else {
            infoPanel.addView(label(this, "暂无实例", C_TEXT, 18f, bold = true))
            infoPanel.addView(label(this, "去下载页安装版本或整合包", C_TEXT_SUB, 12f))
        }
        left.addView(infoPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { setMargins(0, 0, 0, dp(8)) })

        // 底部快捷动作
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        listOf("版本", "联机", "下载", "设置").forEachIndexed { idx, name ->
            val t = chip(name) {
                if (idx == 3) {
                    openSettings()          // 设置：走缩放入场
                } else {
                    showTab(when (idx) { 0 -> 0; 1 -> 3; else -> 1 })
                }
            }
            actions.addView(t)
        }
        left.addView(actions)

        page.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.618f))

        // ===== 右侧 38.2%：SidePane =====
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right.setPadding(dp(8), 0, dp(0), 0)

        // 顶部行：版本设置 + 文件夹 | 时长
        val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun squareBtn(text: String, onClick: () -> Unit): View {
            return TextView(this).apply {
                this.text = text
                textSize = 14f
                gravity = Gravity.CENTER
                background = rounded(C_PANEL, 12, 170)
                setTextColor(Color.parseColor(C_TEAL))
                layoutParams = LinearLayout.LayoutParams(dp(S6), 0, 1f).apply { setMargins(0, 0, 0, dp(5)) }
                setOnClickListener { onClick() }
            }
        }
        btnCol.addView(squareBtn("⚙") { sel?.let { showVersionSettingsDialog(it) } ?: toast("先选择实例") })
        btnCol.addView(squareBtn("📁") { sel?.let { toast(it.dir.absolutePath) } ?: toast("先选择实例") })
        btnCol.layoutParams = LinearLayout.LayoutParams(dp(S6), ViewGroup.LayoutParams.MATCH_PARENT)
        topRow.addView(btnCol)

        val timeCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(C_PANEL, 12, 170)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        timeCard.addView(label(this, "游戏时长", C_TEAL, 12f, bold = true))
        timeCard.addView(label(this, "— h", C_TEXT, 16f, bold = true))
        topRow.addView(timeCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(8), 0, 0, 0) })
        right.addView(topRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(110)))

        // 中部：皮肤 + 快捷设置
        val midRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val skinBox = FrameLayout(this).apply {
            background = rounded("#FFFFFF", 12, 16)
            figureBox = this
        }
        val figure = PlayerFigureView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER)
            skinPath = currentSkinPath()
            visibleFigure = !readSettings().optBoolean("hidePlayerFigure", false)
            isClickable = true
            setOnLongClickListener { showFigureMenu(this); true }
            currentFigure = this
        }
        skinBox.addView(figure)
        val fbp = LinearLayout.LayoutParams(
            if (figure.visibleFigure) dp(S6) else 0,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        midRow.addView(skinBox, fbp)

        val quickCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0) }
        quickCol.addView(label(this, "快捷设置", C_TEAL, 12f, bold = true))
        val quickGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun quickBtn(parent: LinearLayout, text: String, onClick: () -> Unit) {
            parent.addView(TextView(this).apply {
                this.text = text
                textSize = 12f
                gravity = Gravity.CENTER
                background = rounded(C_PANEL, 10, 170)
                setTextColor(Color.parseColor(C_TEXT_SUB))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(4), dp(4), 0, 0) }
                setOnClickListener { onClick() }
            })
        }
        quickBtn(row1, "Java") { sel?.let { showVersionSettingsDialog(it, 1) } ?: toast("先选择实例") }
        quickBtn(row1, "渲染器") { toast("渲染器: FusionGL（固定）") }
        quickBtn(row2, "Mod") { sel?.let { showVersionSettingsDialog(it, 2) } ?: toast("先选择实例") }
        quickBtn(row2, "资源包") { sel?.let { showVersionSettingsDialog(it, 3) } ?: toast("先选择实例") }
        quickGrid.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        quickGrid.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        quickCol.addView(quickGrid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        midRow.addView(quickCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        right.addView(midRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.1f).apply { setMargins(0, dp(8), 0, dp(8)) })

        // 现实时间栏
        val timeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = rounded(C_PANEL, 12, 170)
        }
        timeBar.addView(label(this, java.text.SimpleDateFormat("HH:mm · MM月dd日", java.util.Locale.CHINA).format(java.util.Date()), C_TEXT_SUB, 12f))
        right.addView(timeBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(S6)))

        // 启动按钮
        val launch = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(C_TEAL, 20)
        }
        launch.addView(TextView(this).apply {
            text = "▶  开始游戏"
            textSize = 16f
            setTextColor(Color.parseColor(C_ON_TEAL))
            setTypeface(null, Typeface.BOLD)
        })
        launch.setOnClickListener {
            sel?.let { confirmLaunch(it) } ?: run { currentTab = 1; showTab(1) }
        }
        right.addView(launch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(S6)).apply { setMargins(0, dp(8), 0, 0) })

        page.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        content.addView(page)
    }

    private fun versionTile(inst: McInstance): View {
        val selected = inst.dir == selectedInstance?.dir
        val tile = TextView(this).apply {
            text = inst.name.take(6)
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(if (selected) C_TEAL else C_TEXT_SUB))
            alpha = if (selected) 1f else 0.55f
            background = rounded(C_SURFACE, 16, if (selected) 255 else 150)
        }
        tile.layoutParams = LinearLayout.LayoutParams(dp(S6), dp(S6)).apply { setMargins(dp(6), 0, 0, 0) }
        if (selected) {
            tile.background = GradientDrawable().apply {
                setColor(Color.parseColor(C_SURFACE))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(2), Color.parseColor(C_TEAL))
            }
        }
        tile.setOnClickListener {
            selectedInstance = inst
            showTab(0)
        }
        return tile
    }

    // ============ 下载页 ============

    // ============ 下载页（重构：自动列出资源 + 平台/版本/加载器筛选）============

    private val dlCats = listOf(0 to "游戏", 1 to "整合包", 2 to "模组", 3 to "资源包", 4 to "光影")

    private fun showDownloadPage() {
        // 方案E：左 72% 下载区 / 右 28% 紧凑筛选区
        val box = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), dp(8), dp(16), dp(12)) }

        // ===== 左栏：搜索 + 下载列表（72%）=====
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = when {
            dlCat == 0 && dlStage == "loaders" -> "选择加载器 · ${dlPickedMc}"
            dlCat == 0 -> "游戏版本"
            dlCat == 1 -> "整合包下载"
            dlCat == 2 -> "模组下载"
            dlCat == 3 -> "资源包下载"
            else -> "光影下载"
        }
        left.addView(pageHeader(title))

        // 搜索框（置顶）
        val search = EditText(this).apply {
            hint = "搜索名称…"
            setText(dlQuery)
            textSize = 14f
            setTextColor(Color.parseColor(C_TEXT)); setHintTextColor(Color.parseColor(C_TEXT_DIM))
            background = rounded(C_PANEL, 14, 230)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val dlSearchHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val dlSearchRun = Runnable { dlOffset = 0; rebuildDownload() }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                dlQuery = s?.toString() ?: ""
                dlSearchHandler.removeCallbacks(dlSearchRun)
                dlSearchHandler.postDelayed(dlSearchRun, 400L) // 防抖，打字不丢焦点
            }
        })
        left.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(10), 0, dp(8)) })

        // 列表容器（带果冻滚动的左栏）
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val leftScroll = dlFadeScrollView(listBox)
        left.addView(leftScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 分页（加载器选择页不需要分页）
        if (!(dlCat == 0 && dlStage == "loaders")) {
        val pageRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) }
        val canPrev = dlOffset >= dlPageSize
        pageRow.addView(dlActionBtn("‹ 上一页", enabled = canPrev) {
            if (dlOffset >= dlPageSize) { dlOffset -= dlPageSize; rebuildDownload() }
        })
        pageRow.addView(label(this, "  第 ${dlOffset / dlPageSize + 1} 页  ", C_TEXT_SUB, 12f))
        pageRow.addView(dlActionBtn("下一页 ›") { dlOffset += dlPageSize; rebuildDownload() })
        left.addView(pageRow)
        }

        box.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 2.57f).apply { marginEnd = dp(12) })

        // ===== 右栏：横滑分类 + 下拉筛选（28%）=====
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // 横滑分类
        val catScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(2), 0, dp(10)) }
        dlCats.forEach { (id, name) ->
            val sel = dlCat == id
            catRow.addView(TextView(this).apply {
                text = name; textSize = 12.5f; gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (sel) "#04121E" else C_TEXT_SUB))
                background = rounded(if (sel) C_TEAL else C_PANEL, 16, if (sel) 230 else 160)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                setOnClickListener { if (dlCat != id) { dlCat = id; dlOffset = 0; rebuildDownload() } }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, dp(8), 0) })
        }
        catScroll.addView(catRow)
        right.addView(catScroll)

        // 下载管理中心入口（与下载中心同风格：青绿强调圆角胶囊）
        right.addView(TextView(this).apply {
            text = "下载中心  ·  查看/管理任务"
            textSize = 13f
            setTextColor(Color.parseColor(C_TEAL_LIGHT))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = rounded(C_TEAL, 12, 55)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { showTab(5) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(8)) })

        // 下拉筛选：游戏版本 / 加载器 / 目标平台
        // 加载器选择页已经是"选定版本"的下一级，这些筛选无关，隐藏掉避免误操作
        if (!(dlCat == 0 && dlStage == "loaders")) {
            right.addView(dlDropdown("游戏版本", if (dlVersion.isBlank()) "全部版本" else dlVersion) { v -> showDlVersionPickerWithSearch(v) })
            right.addView(dlDropdown("加载器", if (dlLoader.isBlank()) "全部" else dlLoader) { v -> showDlLoaderPicker(v) })
            right.addView(dlDropdown("目标平台", if (dlPlatform == "modrinth") "Modrinth" else "CurseForge") { v -> showDlPlatformPicker(v) })
        } else {
            // 加载器页右栏：显示当前版本信息 + 返回
            right.addView(dlActionBtn("‹ 返回版本列表") { backToVersions() }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(4), 0, dp(8)) }
            })
            right.addView(label(this, "当前版本", C_TEXT_SUB, 11.5f).apply { setPadding(dp(2), dp(6), 0, dp(2)) })
            right.addView(label(this, dlPickedMc, C_TEXT, 14f, bold = true).apply { setPadding(dp(2), 0, 0, dp(8)) })
            right.addView(label(this, "选加载器后展开可挑具体版本；标⚠的需要代理或抓官网页面。",
                C_TEXT_DIM, 10.5f).apply { setPadding(dp(2), dp(4), 0, 0) })
        }

        // 整合包分类：本地选择 + 夸克网盘免登录直链下载（32线程）
        if (dlCat == 1) {
            right.addView(dlActionBtn("选择本地整合包 zip") { pickModpack() }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(12), 0, 0) }
            })
            right.addView(dlActionBtn("夸克网盘链接下载") { showQuarkInputDialog() }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(8), 0, 0) }
            })
        }

        // 右栏包进 ScrollView：分类多时（整合包的本地/夸克按钮）可以滑到底
        val rightScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(right)
        }
        box.addView(rightScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        content.addView(box)

        // 异步加载左栏内容
        when (dlCat) {
            // 仿 ZL2 两级流程：版本列表 → 选中版本 → 加载器选择
            0 -> if (dlStage == "loaders") loadLoadersForVersion(listBox)
                 else loadGameVersions(listBox)
            1 -> loadResources(listBox)
            else -> loadResources(listBox)
        }
    }

    /** 单个下拉筛选控件 */
    private fun dlDropdown(labelText: String, value: String, onClick: (View) -> Unit): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, 0) }
        wrap.addView(label(this, labelText, C_TEXT_SUB, 12f).apply { setPadding(dp(2), 0, 0, dp(4)) })
        wrap.addView(TextView(this).apply {
            text = "$value  ▾"; textSize = 13f
            setTextColor(Color.parseColor(C_TEXT))
            background = rounded(C_PANEL, 12, 220)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            setOnClickListener { onClick(this) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return wrap
    }

    /** 就地弹出选择列表（锚定在按钮下方，不是居中大弹窗） */
    // 全局只保留一个下载页下拉弹窗，连点不会堆叠
    private var dlActivePopup: android.widget.PopupWindow? = null

    private fun showDlPopup(anchor: View, items: List<String>, onPick: (Int) -> Unit) {
        // 防连点：先关掉上一个，避免连点堆叠多个 PopupWindow 卡死
        runCatching { dlActivePopup?.dismiss() }
        dlActivePopup = null
        var popupRef: android.widget.PopupWindow? = null
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(6), dp(6), dp(6)) }
        val scroll = ScrollView(this).apply { addView(listBox) }
        items.forEachIndexed { i, text ->
            listBox.addView(TextView(this).apply {
                this.text = text; textSize = 13f
                setTextColor(Color.parseColor(C_TEXT))
                setPadding(dp(14), dp(11), dp(14), dp(11))
                background = rounded(C_PANEL, 10, 240)
                setOnClickListener { popupRef?.dismiss(); onPick(i) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 0, 0, dp(4))
            })
        }
        val popup = android.widget.PopupWindow(
            scroll,
            anchor.width.coerceAtLeast(dp(180)),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        popup.elevation = dp(8).toFloat()
        popup.setBackgroundDrawable(rounded(C_PANEL, 16, 250))
        popup.isOutsideTouchable = true
        popupRef = popup
        dlActivePopup = popup            // 登记，下次打开前先关掉它
        popup.showAsDropDown(anchor, 0, dp(4))
    }

    /** 左栏专用滚动容器：滑到顶/底有果冻回弹，只作用于本容器 */
    private fun dlFadeScrollView(inner: LinearLayout): ScrollView {
        val sv = object : ScrollView(this) {
            override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) {
                super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
                if (clampedY && (scrollY <= 0 || scrollY >= (getChildAt(0)?.height ?: 0) - height)) {
                    // 只让本栏内容做纵向回弹（位移，不拉伸变形），不影响其它区域
                    inner.animate().cancel()
                    val dir = if (scrollY <= 0) 1f else -1f
                    inner.translationY = dir * dp(10)
                    inner.animate().translationY(0f).setDuration(340L)
                        .setInterpolator(android.view.animation.OvershootInterpolator(1.35f)).start()
                }
            }
        }
        sv.isFillViewport = false
        sv.overScrollMode = View.OVER_SCROLL_ALWAYS
        sv.addView(inner)
        return sv
    }

    // ============ 夸克网盘免登录直链下载（32线程）============

    /** 夸克链接输入对话框 */
    private fun showQuarkInputDialog() {
        val d = FglDialog.create(this)
        d.title("夸克网盘下载")
        d.body("粘贴分享链接或分享码，免登录、不占网盘空间，32 线程高速下载。")
        d.input("", "https://pan.quark.cn/s/xxxxxxxx 或分享码") { linkRaw ->
            val link = linkRaw.trim()
            if (link.isBlank()) { toast("请输入链接"); return@input }
            // 提取码单独再弹
            val d2 = FglDialog.create(this)
            d2.title("提取码")
            d2.body("如果有提取码请输入，没有直接点确定。")
            d2.input("", "提取码（可留空）") { code ->
                resolveQuarkShare(link, code.trim())
            }
            d2.show()
        }
        d.show()
    }

    /** 从分享链接提取 pwd_id；支持 pan.quark.cn/s/xxx 或纯分享码 */
    private fun parseQuarkPwdId(input: String): String? {
        val t = input.trim()
        val m = Regex("(?:pan\\.quark\\.cn/s/|quark\\.cn/)([a-zA-Z0-9]+)").find(t)
        if (m != null) return m.groupValues[1]
        return t.takeIf { it.matches(Regex("[a-zA-Z0-9]{8,32}")) }
    }

    /**
     * 解析夸克分享链接，弹出文件选择对话框。
     * @param input 分享链接或分享码
     * @param passcode 提取码（可空）
     */
    private fun resolveQuarkShare(input: String, passcode: String = "") {
        val pwdId = parseQuarkPwdId(input)
        if (pwdId == null) {
            toast("无法识别分享链接"); return
        }
        toast("正在解析分享链接…")
        Thread {
            // 1) stoken
            val stokenR = runCatching {
                FglNative.nativeQuarkResolve("stoken|$pwdId|$passcode")
            }.getOrDefault("ERROR|JNI失败")
            if (stokenR.startsWith("ERROR")) {
                runOnUiThread { toast("解析失败: ${stokenR.removePrefix("ERROR|")}") }; return@Thread
            }
            val stoken = stokenR
            // 2) 列根目录
            val listR = runCatching {
                FglNative.nativeQuarkResolve("list|$pwdId|$stoken|0")
            }.getOrDefault("ERROR|JNI失败")
            if (listR.startsWith("ERROR")) {
                runOnUiThread { toast("列目录失败: ${listR.removePrefix("ERROR|")}") }; return@Thread
            }
            runOnUiThread {
                try {
                    val arr = org.json.JSONArray(listR)
                    showQuarkFileList(arr, pwdId, stoken)
                } catch (e: Exception) {
                    toast("解析目录失败: ${e.message}")
                }
            }
        }.start()
    }

    /** 显示夸克文件列表（文件夹可进入，文件可下载） */
    private fun showQuarkFileList(
        arr: org.json.JSONArray,
        pwdId: String,
        stoken: String,
        pdirFid: String = "0",
    ) {
        val names = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val name = item.optString("name", "文件")
            val fid = item.optString("fid", "")
            val fidToken = item.optString("fid_token", "")
            val size = item.optLong("size", 0)
            val isDir = item.optBoolean("is_dir", false)
            names.add(if (isDir) "📁 $name" else "📄 $name (${size / 1024 / 1024}MB)")
            actions.add {
                if (isDir) {
                    // 进入子目录
                    Thread {
                        val r = runCatching {
                            FglNative.nativeQuarkResolve("list|$pwdId|$stoken|$fid")
                        }.getOrDefault("ERROR|JNI失败")
                        if (!r.startsWith("ERROR")) {
                            runOnUiThread {
                                try { showQuarkFileList(org.json.JSONArray(r), pwdId, stoken, fid) }
                                catch (e: Exception) { toast("目录解析失败: ${e.message}") }
                            }
                        } else runOnUiThread { toast("进入目录失败") }
                    }.start()
                } else {
                    downloadQuarkFile(pwdId, stoken, fid, fidToken, name)
                }
            }
        }
        if (names.isEmpty()) { toast("此目录为空"); return }
        val d = FglDialog.create(this)
        d.title("夸克文件 (${names.size})")
        d.listItems(names, onPick = { w -> actions.getOrNull(w)?.invoke() })
        d.show()
    }

    /** 拿直链 → 32线程下载 → 整合包自动安装 */
    private fun downloadQuarkFile(
        pwdId: String, stoken: String, fid: String, fidToken: String, name: String,
    ) {
        toast("正在获取直链…")
        Thread {
            val directR = runCatching {
                FglNative.nativeQuarkResolve("direct|$pwdId|$stoken|$fid|$fidToken")
            }.getOrDefault("ERROR|JNI失败")
            if (directR.startsWith("ERROR")) {
                runOnUiThread { toast("获取直链失败: ${directR.removePrefix("ERROR|")}") }; return@Thread
            }
            val directUrl = directR
            // 确定下载目录：整合包(zip/mrpack)下到 modpacks，其它下到 Download
            val destDir = if (name.endsWith(".zip", true) || name.endsWith(".mrpack", true)) {
                File("/sdcard/MC实例/modpacks").apply { mkdirs() }
            } else {
                File("/sdcard/Download").apply { mkdirs() }
            }
            val dest = File(destDir, name)
            val isPack = name.endsWith(".zip", true) || name.endsWith(".mrpack", true)
            val cat = when {
                isPack -> DownloadManager.Category.PACK
                name.contains("shader", true) -> DownloadManager.Category.SHADER
                name.contains("texture", true) || name.contains("resourcepack", true) -> DownloadManager.Category.TEXTURE
                else -> DownloadManager.Category.MOD
            }
            // 交给 DownloadManager：进度弹窗 + 速度 + 下载中心
            runOnUiThread {
                DownloadManager.start(this@LauncherActivity, directUrl, dest, name, cat, null)
            }
            // 下载完成后安装整合包：轮询完成标志
            // L3 修复：原代码 while(true) 无超时——下载失败/取消时 p[2] 永远不是 "1"，
            // 会每秒永久轮询，且 Activity 退出后线程仍在跑。
            // 现在：30 分钟硬超时 + 每次循环检查 Activity 存活。
            Thread {
                val deadline = System.currentTimeMillis() + 30L * 60 * 1000
                var finished = false
                while (System.currentTimeMillis() < deadline) {
                    if (isFinishing || isDestroyed) return@Thread
                    val p = runCatching {
                        FglNative.nativeDownloadProgress2(dest.absolutePath).split("|")
                    }.getOrDefault(listOf("0", "0", "0"))
                    if (p.size >= 3 && p[2] == "1") {
                        finished = true
                        if (isPack) {
                            runOnUiThread {
                                askInstanceNameAndInstall(name.substringBeforeLast('.')) { nm ->
                                    installVersionAsync(dest.absolutePath, "modpack", nm, dest, true)
                                }
                            }
                        }
                        return@Thread
                    }
                    Thread.sleep(1000)
                }
                if (!finished) runOnUiThread { toast("下载超时，请到下载中心重试") }
            }.start()
        }.start()
    }

    private fun rebuildDownload() {
        content.removeAllViews()
        showDownloadPage()
    }

    /** 资源下载（模组/资源包/光影）：搜索 + 平台/版本/加载器筛选 + 列表 + 分页 */
    private fun loadResources(listBox: LinearLayout) {
        // G2 修复：原来没有请求闸门，连点"下一页"会并发发多个网络请求
        if (dlBusy) return
        dlBusy = true
        val type = when (dlCat) { 1 -> "modpack"; 3 -> "resourcepack"; 4 -> "shader"; else -> "mod" }
        Thread {
            val raw = runCatching {
                if (dlPlatform == "curseforge") {
                    // CurseForge 走 mcimirror 代理：query|type|gameVersion|offset|limit
                    FglNative.nativeCurseForgeSearch(
                        "$dlQuery|$type|$dlVersion|$dlOffset|$dlPageSize")
                } else {
                    // Modrinth：query|type|gameVersion|loader|offset|limit
                    FglNative.nativeSearchAdvanced(
                        "$dlQuery|$type|$dlVersion|$dlLoader|$dlOffset|$dlPageSize")
                }
            }.getOrDefault("ERROR|网络失败")
            // 释放闸门后再渲染（异常路径也保证释放，避免永久锁死）
            runOnUiThread {
                dlBusy = false
                runCatching { renderDlResults(listBox, raw, type) }
            }
        }.start()
    }

    /** U8 修复：增加禁用态（第一页时"上一页"变灰且不可点），避免点了没反应像卡死 */
    private fun dlActionBtn(text: String, enabled: Boolean = true, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(if (enabled) C_TEAL else C_TEXT_DIM))
        background = rounded(C_PANEL, 10, if (enabled) 220 else 110)
        setPadding(dp(12), dp(9), dp(12), dp(9))
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.4f
        setOnClickListener { if (enabled) onClick() }
    }

    /** 资源卡片：封面 + 标题 + 作者 + 下载量 + 描述 + 分类 + 来源标签 */
    private fun buildDlCard(h: org.json.JSONObject, type: String): View {
        // 独立圆角卡片，自己控制更精致的 padding/圆角
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 20, 235)
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(2), dp(2), dp(2), dp(6)) }

        // 封面：异步加载网络图（用 ImageView + 简单线程）
        val icon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(60), dp(60))
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(C_PANEL, 8, 200)
        }
        // L2 修复：改用统一 ImageLoader（线程池 + LruCache + 采样解码 + View 复用校验）
        // 老代码是每个列表项 new Thread + decodeStream，流不关、无缓存、无尺寸限制。
        val iconUrl = h.optString("icon_url", "")
        if (iconUrl.isNotBlank()) ImageLoader.load(iconUrl, icon, dp(60))
        row.addView(icon)

        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(10), 0, dp(8), 0) } }
        info.addView(label(this, h.optString("title", "未命名"), C_TEXT, 14f, bold = true).apply { maxLines = 1 })
        val downloads = h.optLong("downloads", 0)
        val dlText = when { downloads >= 10000 -> "${downloads / 10000}万"; downloads >= 1000 -> "${downloads / 1000}k"; else -> "$downloads" }
        info.addView(label(this, "作者: ${h.optString("author", "未知")}  下载: $dlText", C_TEXT_SUB, 11f).apply { setPadding(dp(2), dp(3), 0, 0) })
        info.addView(label(this, h.optString("description", ""), C_TEXT_SUB, 11.5f).apply { maxLines = 2; setPadding(dp(2), dp(4), 0, 0) })
        val cats = (h.optJSONArray("categories") ?: org.json.JSONArray()).let { arr ->
            (0 until minOf(arr.length(), 4)).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        }
        info.addView(label(this, cats.joinToString("  "), C_TEAL, 10.5f).apply { setPadding(dp(2), dp(4), 0, 0) })
        row.addView(info)
        card.addView(row)

        val foot = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(2), dp(4), dp(2), 0) }
        foot.addView(label(this, "Modrinth", C_TEAL, 10f).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        val pid = h.optString("project_id", "")
        foot.addView(dlActionBtn("查看版本") { showModrinthVersionsFor(pid, type) })
        card.addView(foot)
        return card
    }

    private fun showModrinthVersionsFor(projectId: String, type: String) {
        // 防连点：同一时刻只允许一个版本查询在飞
        if (dlBusy) { toast("正在加载，请稍候…"); return }
        dlBusy = true
        toast("正在加载版本列表…")
        Thread {
            val loader = dlLoader            // ← 用用户选的真实加载器，不再写死 fabric
            val raw = runCatching {
                if (dlPlatform == "curseforge") {
                    FglNative.nativeCurseForgeVersions("$projectId||$loader")
                } else {
                    FglNative.nativeModrinthVersions("$projectId|$loader|")
                }
            }.getOrDefault("ERROR|网络失败")
            dlBusy = false
            runOnUiThread {
                if (raw.startsWith("ERROR")) { toast("获取版本失败: $raw"); return@runOnUiThread }
                val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return@runOnUiThread
                val names = (0 until minOf(arr.length(), 30)).map { arr.getJSONObject(it).optString("name") }
                val s = FglDialog.create(this); s.title("选择版本（${names.size}）")
                s.listItems(names, onPick = { i ->
                    val v = arr.getJSONObject(i)
                    val url = v.optJSONArray("files")?.getJSONObject(0)?.optString("url") ?: ""
                    if (url.isNotBlank()) downloadModrinthAsync(url, type)
                })
                s.show()
            }
        }.start()
    }

    private fun showDlVersionPicker(anchor: View) {
        // 优先用从版本清单缓存的真实版本，为空时异步拉取
        if (dlMcVersions.isEmpty()) {
            Thread {
                val raw = runCatching { FglNative.nativeVersionManifest() }.getOrDefault("[]")
                runOnUiThread {
                    runCatching {
                        val arr = org.json.JSONArray(raw)
                        for (i in 0 until arr.length()) {
                            val id = arr.getJSONObject(i).optString("id", "")
                            if (id.isNotBlank()) dlMcVersions.add(id)
                        }
                    }
                    showDlVersionPicker(anchor)
                }
            }.start()
            toast("正在加载版本列表…")
            return
        }
        val versions = listOf("") + dlMcVersions.take(150)
        val labels = versions.map { if (it.isBlank()) "全部版本" else it }
        showDlPopup(anchor, labels) { dlVersion = versions[it]; dlOffset = 0; rebuildDownload() }
    }

    /** 带搜索框的版本下拉：输入即过滤 MC 版本列表 */
    private fun showDlVersionPickerWithSearch(anchor: View) {
        // 防连点：先关掉已打开的下拉弹窗
        runCatching { dlActivePopup?.dismiss() }
        dlActivePopup = null
        if (dlMcVersions.isEmpty()) {
            Thread {
                val raw = runCatching { FglNative.nativeVersionManifest() }.getOrDefault("[]")
                runOnUiThread {
                    runCatching {
                        val arr = org.json.JSONArray(raw)
                        for (i in 0 until arr.length()) {
                            val id = arr.getJSONObject(i).optString("id", "")
                            if (id.isNotBlank()) dlMcVersions.add(id)
                        }
                    }
                    showDlVersionPickerWithSearch(anchor)
                }
            }.start()
            toast("正在加载版本列表…")
            return
        }
        val all = listOf("") + dlMcVersions          // 全部版本 + 真实版本（不过滤数量）
        val filtered = ArrayList(all)

        var popupRef: android.widget.PopupWindow? = null
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }

        val search = EditText(this).apply {
            hint = "搜索 MC 版本（如 1.20.1）"
            textSize = 13f
            setTextColor(Color.parseColor(C_TEXT)); setHintTextColor(Color.parseColor(C_TEXT_DIM))
            background = rounded(C_PANEL, 10, 250)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(6)) })

        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(listBox); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)) }
        root.addView(scroll)

        fun render(list: List<String>) {
            listBox.removeAllViews()
            if (list.isEmpty()) {
                listBox.addView(label(this, "没有匹配的版本", C_TEXT_DIM, 12f).apply { setPadding(dp(12), dp(12), 0, 0) })
                return
            }
            list.forEach { v ->
                val labelText = if (v.isBlank()) "全部版本" else v
                listBox.addView(TextView(this).apply {
                    text = labelText; textSize = 13f
                    setTextColor(Color.parseColor(if (v == dlVersion) C_TEAL else C_TEXT))
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    background = rounded(C_PANEL, 10, 240)
                    setOnClickListener { popupRef?.dismiss(); dlVersion = v; dlOffset = 0; rebuildDownload() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(4)) })
            }
        }
        render(filtered)

        var typing = false
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (typing) return
                typing = true
                filtered.clear()
                val q = s?.toString()?.trim().orEmpty()
                filtered.addAll(all.filter { it.isBlank() || it.contains(q, ignoreCase = true) })
                render(filtered)
                typing = false
            }
        })

        val popup = android.widget.PopupWindow(
            root,
            anchor.width.coerceAtLeast(dp(230)),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        popup.elevation = dp(8).toFloat()
        popup.setBackgroundDrawable(rounded(C_PANEL, 16, 255))
        popup.isOutsideTouchable = true
        popupRef = popup
        dlActivePopup = popup            // 登记，防连点堆叠
        popup.showAsDropDown(anchor, 0, dp(4))
        search.requestFocus()
    }

    private fun showDlLoaderPicker(anchor: View) {
        val loaders = listOf("", "forge", "fabric", "neoforge", "quilt")
        val labels = loaders.map { if (it.isBlank()) "全部加载器" else it.replaceFirstChar { c -> c.uppercase() } }
        showDlPopup(anchor, labels) { dlLoader = loaders[it]; dlOffset = 0; rebuildDownload() }
    }

    private fun showDlPlatformPicker(anchor: View) {
        showDlPopup(anchor, listOf("Modrinth", "CurseForge")) { i ->
            // CurseForge 走 mod.mcimirror.top 代理（官方 API 需 Key 会 403）
            dlPlatform = if (i == 0) "modrinth" else "curseforge"
            rebuildDownload()
        }
    }

    /** 游戏版本下载列表（带类型/日期/搜索），点进去选加载器 */
    private fun loadGameVersions(listBox: LinearLayout) {
        // 顶部：版本分类标签（正式版/快照版/愚人节版/远古版）——仿 ZL2 的流程
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(8))
        }
        val tabs = listOf(
            "release" to "正式版", "snapshot" to "快照版",
            "april" to "愚人节版", "old" to "远古版",
        )
        tabs.forEach { (key, name) ->
            val sel = dlMcFilter == key
            tabRow.addView(TextView(this).apply {
                text = name; textSize = 12f; gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (sel) "#04121E" else C_TEXT_SUB))
                background = rounded(if (sel) C_TEAL else C_PANEL, 14, if (sel) 235 else 150)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener {
                    if (dlMcFilter != key) { dlMcFilter = key; dlOffset = 0; rebuildDownload() }
                }
                (layoutParams as? LinearLayout.LayoutParams)?.marginEnd = dp(6)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
        listBox.addView(tabRow)

        // 数据：有缓存直接用，否则异步拉取
        if (dlMcVerList.isEmpty()) {
            listBox.addView(label(this, "正在加载版本列表…", C_TEXT_SUB, 12f).apply { setPadding(dp(4), dp(10), 0, 0) })
            Thread {
                val raw = runCatching { FglNative.nativeVersionManifest() }.getOrDefault("ERROR|网络失败")
                runOnUiThread {
                    if (raw.startsWith("ERROR")) {
                        listBox.addView(label(this, "加载失败: $raw", C_TEXT_DIM, 12f))
                        return@runOnUiThread
                    }
                    val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return@runOnUiThread
                    val list = ArrayList<McVer>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val id = o.optString("id", "")
                        if (id.isBlank()) continue
                        list.add(McVer(id, o.optString("type", "release"),
                                       o.optString("releaseTime", "")))
                    }
                    dlMcVerList = list
                    dlMcVersions.clear()
                    list.forEach { dlMcVersions.add(it.id) }
                    rebuildDownload()
                }
            }.start()
            return
        }

        // 过滤 + 搜索
        val filtered = dlMcVerList.filter { v ->
            mcVerCategory(v.id, v.type) == dlMcFilter &&
                (dlQuery.isBlank() || v.id.contains(dlQuery, ignoreCase = true))
        }
        if (filtered.isEmpty()) {
            listBox.addView(label(this, "该分类下没有版本", C_TEXT_DIM, 12f).apply { setPadding(dp(4), dp(10), 0, 0) })
            return
        }

        // 分页
        val page = filtered.drop(dlOffset).take(dlPageSize)
        page.forEach { v ->
            val cat = mcVerCategory(v.id, v.type)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rounded(C_PANEL, 12, 180)
                setOnClickListener { openLoadersFor(v.id) }
            }
            // 左侧：版本号 + 徽章
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            titleRow.addView(label(this, v.id, C_TEXT, 15f, bold = true))
            titleRow.addView(TextView(this).apply {
                text = mcVerBadge(cat); textSize = 10.5f; gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#04121E"))
                background = rounded(
                    when (cat) {
                        "release" -> "#35D0C0"
                        "snapshot" -> "#7FA8D8"
                        "april" -> "#E8A05A"
                        else -> "#9B8AC4"
                    }, 8, 235)
                setPadding(dp(7), dp(2), dp(7), dp(2))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            info.addView(titleRow)
            info.addView(label(this, fmtMcDate(v.date), C_TEXT_SUB, 11f).apply {
                setPadding(dp(1), dp(4), 0, 0)
            })
            row.addView(info)
            row.addView(TextView(this).apply {
                text = "›"; textSize = 20f; setTextColor(Color.parseColor(C_TEAL))
                setPadding(dp(10), 0, dp(4), 0)
            })
            listBox.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(0, 0, 0, dp(7)) })
        }
    }

    /** 进入加载器选择页（仿 ZL2：选中版本后进入下一级） */
    private fun openLoadersFor(mc: String) {
        dlPickedMc = mc
        dlStage = "loaders"
        dlLoaderExpand = ""
        dlOffset = 0
        rebuildDownload()
    }

    /** 返回版本列表 */
    private fun backToVersions() {
        dlStage = "versions"
        dlPickedMc = ""
        dlLoaderExpand = ""
        dlOffset = 0
        rebuildDownload()
    }

    /** 加载器选择页（仿 ZL2：显示每个加载器 + 是否可选 + 可展开选具体版本） */
    private fun loadLoadersForVersion(listBox: LinearLayout) {
        // 顶部：返回 + 当前版本
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        head.addView(TextView(this).apply {
            text = "‹ 返回"; textSize = 13f; setTextColor(Color.parseColor(C_TEAL))
            setPadding(dp(4), dp(6), dp(12), dp(6))
            setOnClickListener { backToVersions() }
        })
        head.addView(label(this, dlPickedMc, C_TEXT, 16f, bold = true))
        listBox.addView(head)

        // 加载器定义：key, 显示名, 是否需要额外 API/代理
        val loaders = listOf(
            Triple("vanilla", "原版", ""),
            Triple("optifine", "OptiFine", "抓官网页面"),
            Triple("forge", "Forge", ""),
            Triple("fabric", "Fabric", ""),
            Triple("neoforge", "NeoForge", "国内需代理"),
            Triple("quilt", "Quilt", ""),
        )

        loaders.forEach { (key, name, note) ->
            val expanded = dlLoaderExpand == key
            val cacheKey = "$key@${dlPickedMc}"
            val cached = dlLoaderCache[cacheKey]
            val status = dlLoaderStatus[cacheKey] ?: ""

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rounded(C_PANEL, 12, 180)
            }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(label(this, name, C_TEXT, 14.5f, bold = true))
            // 状态行：可选 / 需代理 / 加载中 / 错误
            val statusText = when {
                status.startsWith("NEED_PROXY") -> "⚠ 需代理（国内不可达）"
                status.startsWith("ERROR") -> "⚠ ${status.removePrefix("ERROR|").take(30)}"
                key == "vanilla" -> "直接安装"
                cached != null -> "可选 ${cached.size} 个版本"
                else -> if (note.isNotBlank()) note else "点击展开选择版本"
            }
            info.addView(label(this, statusText, 
                if (status.startsWith("NEED_PROXY") || status.startsWith("ERROR")) "#E8A05A" else C_TEXT_SUB,
                11f).apply { setPadding(dp(1), dp(3), 0, 0) })
            row.addView(info)

            if (key == "vanilla") {
                row.addView(dlActionBtn("安装") { installVersionAsync(dlPickedMc, "vanilla") })
            } else {
                row.addView(TextView(this).apply {
                    text = if (expanded) "▴" else "▾"; textSize = 16f
                    setTextColor(Color.parseColor(C_TEAL)); setPadding(dp(10), dp(4), dp(4), dp(4))
                })
            }
            card.addView(row)

            // 展开：版本列表
            if (expanded && key != "vanilla") {
                val versions = cached
                if (versions == null) {
                    card.addView(label(this, "正在获取版本…", C_TEXT_SUB, 11.5f).apply {
                        setPadding(dp(2), dp(10), 0, dp(4))
                    })
                } else if (versions.isEmpty()) {
                    card.addView(label(this, "没有可用版本", C_TEXT_DIM, 11.5f).apply {
                        setPadding(dp(2), dp(10), 0, dp(4))
                    })
                } else {
                    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
                    versions.take(12).forEach { ver ->
                        box.addView(TextView(this).apply {
                            text = "  $ver"
                            textSize = 12.5f
                            setTextColor(Color.parseColor(C_TEXT))
                            background = rounded("#1A2A44", 8, 200)
                            setPadding(dp(12), dp(9), dp(12), dp(9))
                            setOnClickListener { installLoader(key, ver) }
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(5)) })
                    }
                    card.addView(box)
                }
            }

            // 点击标题行：展开/收起 + 按需拉版本
            row.setOnClickListener {
                if (key == "vanilla") return@setOnClickListener
                if (dlLoaderExpand == key) { dlLoaderExpand = ""; rebuildDownload(); return@setOnClickListener }
                dlLoaderExpand = key
                rebuildDownload()
                if (dlLoaderCache[cacheKey] == null && !dlLoaderStatus[cacheKey].orEmpty().startsWith("NEED_PROXY")) {
                    fetchLoaderVersions(key, dlPickedMc, cacheKey)
                }
            }
            listBox.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(0, 0, 0, dp(8)) })
        }
    }

    /** 拉取加载器版本（带状态记录，失败时把原因显示在卡片上） */
    private fun fetchLoaderVersions(kind: String, mc: String, cacheKey: String) {
        dlLoaderStatus[cacheKey] = ""
        Thread {
            val raw = runCatching { FglNative.nativeLoaderVersions("$kind|$mc") }
                .getOrDefault("ERROR|JNI 调用失败")
            runOnUiThread {
                if (raw.startsWith("ERROR") || raw.startsWith("NEED_PROXY")) {
                    dlLoaderStatus[cacheKey] = raw
                } else {
                    val arr = runCatching { org.json.JSONArray(raw) }.getOrNull()
                    val list = ArrayList<String>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            when (val e = arr.opt(i)) {
                                is String -> list.add(e)
                                is org.json.JSONObject -> {
                                    // Fabric/Quilt: {"loader":{"version":"0.20.1"}}
                                    // Forge 旧格式: {"version":"47.2.0"}
                                    val v = e.optJSONObject("loader")?.optString("version")
                                        ?.takeIf { it.isNotBlank() }
                                        ?: e.optString("version").takeIf { it.isNotBlank() }
                                        ?: e.optString("name")
                                    if (v.isNotBlank()) list.add(v)
                                }
                                else -> {}
                            }
                        }
                    }
                    if (list.isEmpty()) dlLoaderStatus[cacheKey] = "ERROR|返回为空"
                    else dlLoaderCache[cacheKey] = list
                }
                rebuildDownload()
            }
        }.start()
    }

    /** 安装指定加载器版本（按加载器走对应的 native 方法） */
    private fun installLoader(kind: String, ver: String) {
        val mc = dlPickedMc
        val root = gameRoot.absolutePath
        if (!allowClick("install_$kind", 1200L)) return
        Thread {
            val r = runCatching {
                when (kind) {
                    // OptiFine 版本形如 1.20.1_HD_U_I6 → edition=HD_U, patch=I6
                    "optifine" -> {
                        val parts = ver.split("_")
                        val edition = parts.getOrNull(1) ?: "HD_U"
                        val patch = parts.drop(2).joinToString("_")
                        FglNative.nativeInstallOptiFine("$root|$mc|$edition|$patch")
                    }
                    "forge" -> FglNative.nativeInstallForge("$root|$mc|$ver")
                    "neoforge" -> FglNative.nativeInstallNeoForge("$root|$mc|$ver")
                    "fabric", "quilt" -> FglNative.nativeInstallFabricLike("$root|$mc|$ver|$kind")
                    else -> "ERROR|未知加载器 $kind"
                }
            }.getOrDefault("ERROR|JNI 调用失败")
            runOnUiThread {
                if (r.startsWith("ERROR")) toast("$kind 安装失败: ${r.removePrefix("ERROR|")}")
                else toast("已开始安装 $kind $ver")
            }
        }.start()
    }

    private fun renderDlResults(listBox: LinearLayout, raw: String, type: String) {
        listBox.removeAllViews()
        if (raw.startsWith("ERROR")) {
            listBox.addView(label(this, "加载失败：$raw", C_TEXT_DIM, 12f).apply { setPadding(dp(10), dp(12), 0, 0) })
            return
        }
        val o = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return
        val hits = o.optJSONArray("hits") ?: org.json.JSONArray()
        if (hits.length() == 0) {
            listBox.addView(label(this, "没有找到资源，试试换个关键词或筛选条件", C_TEXT_DIM, 12f).apply { setPadding(dp(10), dp(12), 0, 0) })
            return
        }
        for (i in 0 until hits.length()) {
            val h = hits.getJSONObject(i)
            listBox.addView(buildDlCard(h, type), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 0, 0, dp(10))
            })
        }
    }

    private fun showVanillaList() {
        val dlgView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        val status = label(this, "获取版本列表…", C_TEXT_SUB, 13f)
        dlgView.addView(status)
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dlgView.addView(ScrollView(this).apply { addView(listBox) })
        val dv = FglDialog.create(this); dv.title("原版版本"); dv.custom(dlgView)
        dv.buttons("关闭", {}, null, null); dv.show()
        Thread {
            val raw = runCatching { FglNative.nativeVersionManifest() }.getOrElse { "ERROR|JNI 失败" }
            runOnUiThread {
                if (raw.startsWith("ERROR")) { status.text = "失败: $raw"; return@runOnUiThread }
                try {
                    val arr = JSONArray(raw)
                    status.text = "共 ${arr.length()} 个版本（前 60 个）"
                    for (i in 0 until minOf(arr.length(), 60)) {
                        val v = arr.getJSONObject(i)
                        val id = v.optString("id"); val type = v.optString("type")
                        listBox.addView(fglButton(this, "$id  ·  $type") {
                            installVersionAsync(id, "vanilla")
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(4), 0, 0) })
                    }
                } catch (e: Exception) { status.text = "解析失败: ${e.message}" }
            }
        }.start()
    }

    private fun showLoaderDialog() {
        val kinds = arrayOf("Forge", "Fabric", "NeoForge", "OptiFine", "Quilt")
        val d1 = FglDialog.create(this); d1.title("选择加载器")
        d1.listItems(kinds.toList(), onPick = { which ->
            val d2 = FglDialog.create(this); d2.title("${kinds[which]} - 输入 MC 版本")
            d2.input("", "MC 版本，如 1.20.1") { mc ->
                if (mc.isNotBlank()) pickLoaderVersion(kinds[which].lowercase(), mc.trim())
            }
            d2.show()
        })
        d1.show()
    }

    private fun pickLoaderVersion(kind: String, mc: String) {
        Thread {
            val raw = runCatching {
                when (kind) {
                    "forge" -> FglNative.nativeLoaderVersions("forge|$mc")
                    "fabric" -> FglNative.nativeLoaderVersions("fabric|$mc")
                    "neoforge" -> FglNative.nativeLoaderVersions("neoforge|")
                    else -> "ERROR|该加载器请直接输入版本"
                }
            }.getOrElse { "ERROR|JNI" }
            runOnUiThread {
                if (raw.startsWith("ERROR")) { toast("获取版本失败: $raw"); return@runOnUiThread }
                try {
                    val candidates = mutableListOf<String>()
                    when (kind) {
                        "forge" -> JSONArray(raw).let { arr ->
                            for (i in 0 until arr.length()) candidates.add(arr.getJSONObject(i).optString("version"))
                        }
                        "fabric" -> JSONArray(raw).let { arr ->
                            for (i in 0 until arr.length()) candidates.add(arr.getJSONObject(i).getJSONObject("loader").optString("version"))
                        }
                        "neoforge" -> JSONObject(raw).getJSONArray("versions").let { arr ->
                            for (i in arr.length() - 1 downTo 0) candidates.add(arr.getString(i))
                        }
                    }
                    val recent = candidates.take(30).toTypedArray()
                    val dv = FglDialog.create(this); dv.title("选择 $kind 版本")
                    dv.listItems(recent.toList(), onPick = { w -> installVersionAsync(recent[w], kind, mc) })
                    dv.show()
                } catch (e: Exception) { toast("解析失败: ${e.message}") }
            }
        }.start()
    }

    private fun pickModpack() {
        FglFilePicker(this, FglFilePicker.Kind.MODPACK) { paths ->
            val p = paths.firstOrNull() ?: return@FglFilePicker
            val name = p.substringAfterLast('/').substringBeforeLast('.').ifEmpty { "modpack" }
            askInstanceNameAndInstall(name) { nm ->
                installVersionAsync(p, "modpack", nm, File(p), false)
            }
        }.show()
    }

    private fun showModrinthSearch(type: String) {
        val input = EditText(this).apply { hint = "搜索关键词" }
        val dr = FglDialog.create(this); dr.title("资源中心")
        dr.input("", "搜索关键词") { q -> if (q.isNotBlank()) searchModrinthAsync(q.trim(), type) }
        dr.show()
    }

    private fun searchModrinthAsync(q: String, type: String) {
        val dlgView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        val status = label(this, "搜索中…", C_TEXT_SUB, 13f)
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dlgView.addView(status); dlgView.addView(ScrollView(this).apply { addView(listBox) })
        val ds = FglDialog.create(this); ds.title("搜索: $q"); ds.custom(dlgView)
        ds.buttons("关闭", {}, null, null); ds.show()
        Thread {
            val raw = runCatching {
                if (dlPlatform == "curseforge") {
                    // CurseForge 搜索：query|projectType|gameVersion|offset|limit
                    // offset 必须用 dlOffset，否则翻页拿到的是同一批
                    FglNative.nativeCurseForgeSearch("$q|$type|$dlVersion|$dlOffset|$dlPageSize")
                } else {
                    // Modrinth 高级搜索：query|type|gameVersion|loader|offset|limit
                    // 之前用 nativeSearchModrinth 只传 limit，offset 恒为 0 → 翻页无效
                    FglNative.nativeSearchAdvanced(
                        "$q|$type|$dlVersion|$dlLoader|$dlOffset|$dlPageSize")
                }
            }.getOrElse { "ERROR|JNI" }
            runOnUiThread {
                if (raw.startsWith("ERROR")) { status.text = "失败: $raw"; return@runOnUiThread }
                try {
                    val hits = JSONObject(raw).getJSONArray("hits")
                    status.text = "${hits.length()} 个结果"
                    for (i in 0 until hits.length()) {
                        val h = hits.getJSONObject(i)
                        val pid = h.optString("project_id"); val title = h.optString("title")
                        listBox.addView(fglButton(this, title) { pickModrinthFile(pid, type) },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(4), 0, 0) })
                    }
                } catch (e: Exception) { status.text = "解析失败: ${e.message}" }
            }
        }.start()
    }

    private fun pickModrinthFile(projectId: String, type: String) {
        if (dlBusy) { toast("正在加载，请稍候…"); return }
        dlBusy = true
        val mc = guessMcVersion()
        Thread {
            val raw = runCatching {
                if (dlPlatform == "curseforge") {
                    FglNative.nativeCurseForgeVersions("$projectId|$mc|$dlLoader")
                } else {
                    FglNative.nativeModrinthVersions("$projectId|$dlLoader|$mc")
                }
            }.getOrElse { "ERROR|JNI" }
            dlBusy = false
            runOnUiThread {
                if (raw.startsWith("ERROR")) { toast("获取文件失败"); return@runOnUiThread }
                try {
                    val arr = JSONArray(raw)
                    val names = mutableListOf<String>(); val urls = mutableListOf<String>()
                    for (i in 0 until minOf(arr.length(), 20)) {
                        val v = arr.getJSONObject(i)
                        names.add(v.optString("name"))
                        // P1 修复：原为 getJSONArray("files").getJSONObject(0)，
                        // files 为空数组时会抛 JSONException 直接崩；改用 opt 系列安全取值。
                        urls.add(v.optJSONArray("files")?.optJSONObject(0)?.optString("url") ?: "")
                    }
                    val df = FglDialog.create(this); df.title("选择文件版本")
                    df.listItems(names, onPick = { w -> downloadModrinthAsync(urls[w], type) })
                    df.show()
                } catch (e: Exception) { toast("解析失败: ${e.message}") }
            }
        }.start()
    }

    private fun downloadModrinthAsync(url: String, type: String, packName: String = "") {
        val isPack = type == "modpack"
        // 整合包下到临时目录，下载完直接安装；其它资源下到对应游戏目录
        val dest = if (isPack) {
            // 下载到 MC实例/modpacks 持久保存，然后直接安装
            File("/sdcard/MC实例/modpacks").apply { mkdirs() }
        } else when (type) {
            "resourcepack" -> gameRoot.resolve("resourcepacks")
            "shader" -> gameRoot.resolve("shaderpacks")
            else -> gameRoot.resolve("mods")
        }
        // 查询断点：同名文件上次下到哪
        val fname = url.substringBeforeLast('?').substringAfterLast('/')
        val resumed = runCatching { FglNative.nativeDownloadProgress("${dest.absolutePath}|$fname").toLongOrNull() ?: 0L }.getOrDefault(0L)
        val resumeTip = if (resumed > 0) "，续传 ${resumed / 1024 / 1024}MB" else ""
        toast((if (isPack) "正在下载并安装整合包…" else "开始下载…") + resumeTip)
        Thread {
            val r = runCatching { FglNative.nativeDownloadModrinthFile("$url|${dest.absolutePath}") }.getOrElse { "ERROR|JNI" }
            if (r.startsWith("ERROR")) {
                runOnUiThread { toast("下载失败: $r") }
                return@Thread
            }
            if (isPack) {
                // 下载完直接安装（mrpack 本质是 zip，Rust 侧 install_modpack 支持）
                val zipPath = File(dest, r).absolutePath
                val name = packName.ifBlank { r.substringBeforeLast('.').ifBlank { "modpack" } }
                runOnUiThread {
                    askInstanceNameAndInstall(name) { nm ->
                        installVersionAsync(zipPath, "modpack", nm, File(zipPath), true)
                    }
                }
            } else {
                runOnUiThread { toast("已下载到 ${dest.absolutePath}") }
            }
        }.start()
    }

    private fun guessMcVersion(): String {
        instancesCache.firstOrNull()?.let { inst ->
            runCatching {
                val merged = FglNative.nativeResolveVersion("${gameRoot.absolutePath}|${inst.dir.name}")
                if (!merged.startsWith("ERROR")) {
                    val v = JSONObject(merged)
                    val id = v.optString("id", "")
                    val inherits = v.optString("inheritsFrom", "")
                    return Regex("(\\d+\\.\\d+(\\.\\d+)?)").find(inherits.ifEmpty { id })?.value ?: "1.20.1"
                }
            }
        }
        return "1.20.1"
    }

    /** 安装前让用户自定义实例名：同名整合包可装成多个不同实例 */
    private fun askInstanceNameAndInstall(defaultName: String, onOk: (String) -> Unit) {
        val d = FglDialog.create(this)
        d.title("实例名称")
        d.body("可自定义名称，同一个整合包可以安装成多个不同实例。")
        d.input(defaultName, "实例名称") { raw ->
            val nm = raw.trim().ifBlank { defaultName }
            if (nm.contains("/") || nm.contains("\\")) {
                toast("名称不能包含斜杠"); return@input
            }
            // 若同名实例已存在，追加序号避免覆盖
            var finalName = nm
            var idx = 2
            while (File(gameRoot, "versions/$finalName").exists()) {
                finalName = "$nm ($idx)"; idx++
            }
            onOk(finalName)
        }
        d.show()
    }

    private fun installVersionAsync(
        idOrPath: String, kind: String, mc: String = "",
        sourceFile: File? = null, defaultDelete: Boolean = false,
    ) {
        // ===== 防重入：连点安装会启动多个安装线程并发写同一目录 → 卡死 + 数据损坏 =====
        if (currentInstallName != null) {
            toast("已有安装任务在进行，请稍候…")
            return
        }
        // 多步安装页面：顶部步骤指示器，一次只显示当前步骤（自己的深色风格）
        val progFile = if (kind == "modpack") File(cacheDir, "modpack_install/progress.txt").apply {
            parentFile?.mkdirs(); runCatching { delete() }
        } else null
        val steps = listOf(
            "CLEAR_CACHE" to "清理缓存", "IMPORT" to "导入解包", "PARSE" to "解析整合包",
            "VANILLA" to "安装原版", "LOADER" to "安装加载器", "MODS" to "下载模组",
            "FINALIZE" to "迁移完成", "DONE" to "完成"
        )
        val stepOrder = steps.map { it.first }

        // 竖排步骤列表（ZL2 风格：每行一个步骤，✓完成 / 进度条当前 / ○等待）
        val stepRows = mutableListOf<Triple<TextView, TextView, PillProgressBar>>()
        val stepCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 18, 235); setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        steps.forEachIndexed { i, (_, name) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(9), 0, dp(9))
            }
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val icon = label(this, "○", C_TEXT_DIM, 16f).apply { setPadding(0, 0, dp(10), 0) }
            val title = label(this, name, C_TEXT_SUB, 14f)
            title.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val pct = label(this, "", C_TEAL, 12f, bold = true)
            head.addView(icon); head.addView(title); head.addView(pct)
            row.addView(head)
            val bar = PillProgressBar(this).apply {
                visibility = android.view.View.GONE
                layoutParams = LinearLayout.LayoutParams(-1, dp(16)).apply { topMargin = dp(8) }
            }
            row.addView(bar)
            stepCard.addView(row)
            stepRows.add(Triple(icon, if (i == 0) pct else title, bar))
        }
        // 顶部当前步骤详情
        val stepDetail = label(this, "准备安装…", C_TEXT_SUB, 12f).apply {
            setPadding(0, 0, 0, dp(10))
        }
        val pageBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(10)) }
        pageBox.addView(stepDetail)
        pageBox.addView(stepCard)
        val dlg = FglDialog.create(this); dlg.title("导入整合包"); dlg.custom(pageBox)
        // 记录到全局，供下载中心显示安装任务/点击重新弹窗
        currentInstallName = "安装整合包 · ${File(idOrPath).name}"
        currentInstallDlg = dlg
        currentInstallPack = mc
        currentInstallProgFile = progFile?.absolutePath ?: ""
        // 控制行：暂停/继续 + 取消 + ✕（后台）
        val ctrlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
            gravity = Gravity.CENTER
        }
        var paused = false
        val pauseBtn = TextView(this).apply {
            text = "暂停"; textSize = 13f; setTextColor(Color.parseColor(C_TEAL_LIGHT))
            background = rounded(C_TEAL, 12, 55)
            setPadding(dp(24), dp(10), dp(24), dp(10))
            setOnClickListener {
                paused = !paused
                text = if (paused) "继续" else "暂停"
                // 1=对话框内暂停(线程原地等待)，0=继续
                runCatching { FglNative.nativeInstallCtrl(if (paused) "1" else "0") }
            }
        }
        val cancelBtn = TextView(this).apply {
            text = "取消"; textSize = 13f; setTextColor(Color.parseColor("#FF8A93"))
            background = rounded("#7A2E38", 12, 90)
            setPadding(dp(24), dp(10), dp(24), dp(10))
            setOnClickListener {
                // 取消：中止安装线程（2），弹"正在删除"进度框，安全删除后弹"已删除"
                runCatching { FglNative.nativeInstallCtrl("2") }
                showCancelInstallDialog(gameRoot, mc, dlg)
            }
        }
        ctrlRow.addView(pauseBtn)
        ctrlRow.addView(cancelBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) })
        if (kind == "modpack") pageBox.addView(ctrlRow)

        // ✕：后台安装（不取消）；暂停状态保持，进度在下载中心看
        val closeBtn = TextView(this).apply {
            text = "✕"; textSize = 14f; setTextColor(Color.parseColor(C_TEXT_DIM))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(2), dp(10), dp(2))
            setOnClickListener {
                if (paused) {
                    // 后台暂停：线程退出并存盘，下载中心可续装
                    runCatching { FglNative.nativeInstallCtrl("4") }
                    currentInstallName = null
                    currentInstallDlg = null
                }
                dlg.dismiss()
            }
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        titleRow.addView(closeBtn)
        pageBox.addView(titleRow, 0)  // 放到最上面

        dlg.dialog.setCancelable(false)
        dlg.dialog.setCanceledOnTouchOutside(false)
        dlg.show()

        var lastIdx = -1
        var lastCur = 0
        var lastCurTime = System.currentTimeMillis()
        var installSpeed = 0L
        val progHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var progRun: Runnable? = null
        if (progFile != null) {
            progRun = object : Runnable {
                override fun run() {
                    val line = runCatching { progFile.readText() }.getOrDefault("")
                    val seg = line.split("|")
                    val rawStage = seg.getOrNull(0) ?: ""
                    val curStage = when {
                        rawStage == "CLEAR_CACHE" -> "CLEAR_CACHE"
                        rawStage == "IMPORT" || rawStage == "EXTRACT" -> "IMPORT"
                        rawStage == "PARSE" || rawStage == "DETECT" -> "PARSE"
                        rawStage == "VANILLA" || rawStage == "WORK" -> "VANILLA"
                        rawStage.startsWith("LOADER") -> "LOADER"
                        rawStage == "MODS" || rawStage == "DOWNLOAD" -> "MODS"
                        rawStage == "FINALIZE" || rawStage == "DONE" -> "FINALIZE"
                        else -> ""
                    }
                    val idx = stepOrder.indexOf(curStage)
                    val cur = seg.getOrNull(1)?.toIntOrNull() ?: 0
                    val total = seg.getOrNull(2)?.toIntOrNull() ?: 0
                    val msg = seg.getOrNull(3) ?: ""
                    // 安装速度：按 cur 增量 / 时间差（每 150ms 轮询）
                    val nowT = System.currentTimeMillis()
                    if (cur > lastCur && nowT - lastCurTime > 0) {
                        installSpeed = (cur - lastCur) * 1000L / (nowT - lastCurTime)
                        lastCur = cur
                        lastCurTime = nowT
                    } else if (cur < lastCur) { lastCur = cur; lastCurTime = nowT }
                    // 竖排步骤：完成✓ / 当前进度条 / 等待○
                    stepRows.forEachIndexed { i, row ->
                        val (icon, labelV, bar) = row
                        when {
                            idx == -1 -> {
                                icon.text = "○"; icon.setTextColor(Color.parseColor(C_TEXT_DIM))
                                labelV.setTextColor(Color.parseColor(C_TEXT_DIM))
                                bar.visibility = android.view.View.GONE
                            }
                            i < idx -> {
                                icon.text = "✓"; icon.setTextColor(Color.parseColor(C_TEAL))
                                labelV.setTextColor(Color.parseColor(C_TEXT_SUB))
                                bar.visibility = android.view.View.GONE
                            }
                            i == idx -> {
                                icon.text = "▶"; icon.setTextColor(Color.parseColor(C_TEAL))
                                labelV.setTextColor(Color.parseColor(C_TEXT))
                                if (total > 0) {
                                    bar.visibility = android.view.View.VISIBLE
                                    bar.progress = cur * 100 / total
                                    bar.label = "$cur/$total"
                                    stepRows[i].third.label = "$cur/$total"
                                } else bar.visibility = android.view.View.GONE
                            }
                            else -> {
                                icon.text = "○"; icon.setTextColor(Color.parseColor(C_TEXT_DIM))
                                labelV.setTextColor(Color.parseColor(C_TEXT_DIM))
                                bar.visibility = android.view.View.GONE
                            }
                        }
                    }
                    if (idx >= 0) {
                        val spd = if (installSpeed > 0) {
                            if (installSpeed >= 1024*1024) String.format("  ·  %.1f MB/s", installSpeed/1048576.0)
                            else String.format("  ·  %d KB/s", installSpeed/1024)
                        } else ""
                        stepDetail.text = msg + spd
                        lastIdx = idx
                    }
                    if (!line.startsWith("DONE") && !line.startsWith("ERROR")) {
                        progHandler.postDelayed(this, 150L)
                    }
                }
            }
            progHandler.post(progRun)
        }

        Thread {
            // ===== 安装前：校验整合包可完整读取 =====
            // 下载截断/文件损坏在这里就能发现，避免装到一半才失败。
            // 120MB 的包要读完全部条目做 CRC，耗时十几秒，因此必须回报进度，
            // 否则界面停在「准备安装…」看起来像卡死（这个坑踩过）。
            if (kind == "modpack") {
                val src = sourceFile ?: File(idOrPath)
                var lastUi = 0L
                val zipCheck = runCatching {
                    PackIntegrity.verifyZip(src) { done, total ->
                        val now = System.currentTimeMillis()
                        if (now - lastUi >= 200 || done == total) {
                            lastUi = now
                            progHandler.post { stepDetail.text = "校验整合包… $done/$total" }
                        }
                    }
                }
                if (zipCheck.isFailure) {
                    runOnUiThread {
                        progRun?.let { progHandler.removeCallbacks(it) }
                        progFile?.runCatching { delete() }
                        dlg.dismiss()
                        currentInstallName = null
                        currentInstallDlg = null
                        val df = FglDialog.create(this@LauncherActivity)
                        df.title("整合包已损坏")
                        df.body("无法完整读取 ${src.name} 的内容，通常是下载不完整或文件损坏。\n\n"
                                + "错误：${zipCheck.exceptionOrNull()?.message}\n\n请重新下载后再安装。")
                        df.buttons("知道了", { backToHome() }, null, null)
                        df.show()
                    }
                    return@Thread
                }
                android.util.Log.i("FGLPack", "zip 校验通过，条目数=${zipCheck.getOrNull()}")
                progHandler.post { stepDetail.text = "准备安装…" }
            }
            val r = when (kind) {
                "vanilla" -> FglNative.nativeInstallVanilla("${gameRoot.absolutePath}|$idOrPath")
                "forge" -> FglNative.nativeInstallForge("${gameRoot.absolutePath}|$mc|$idOrPath")
                "fabric" -> FglNative.nativeInstallFabricLike("${gameRoot.absolutePath}|$mc|$idOrPath|fabric")
                "quilt" -> FglNative.nativeInstallFabricLike("${gameRoot.absolutePath}|$mc|$idOrPath|quilt")
                "neoforge" -> FglNative.nativeInstallNeoForge("${gameRoot.absolutePath}|$mc|$idOrPath")
                "optifine" -> FglNative.nativeInstallOptiFine("${gameRoot.absolutePath}|$mc||")
                "modpack" -> FglNative.nativeInstallModpack("$idOrPath|${gameRoot.absolutePath}|$mc|${progFile?.absolutePath ?: ""}")
                else -> "ERROR|未知类型"
            }
            runOnUiThread {
                progRun?.let { progHandler.removeCallbacks(it) }
                progFile?.runCatching { delete() }
                dlg.dismiss()
                // 清除全局安装状态；暂停任务由 pending_install 状态文件接管
                currentInstallName = null
                currentInstallDlg = null
                if (r.startsWith("ERROR")) {
                    // 失败弹窗带"重试"：清临时缓存后重走安装
                    val df = FglDialog.create(this); df.title("安装失败"); df.body(r)
                    df.buttons("重试", {
                        // 不清 modpack_install（源文件在这里，清了就无法重试）；
                        // Rust 安装函数开头已自动清自己的临时目录和半成品实例。
                        installVersionAsync(idOrPath, kind, mc, sourceFile, defaultDelete)
                    }, "取消", null)
                    df.show()
                } else {
                    // ===== 安装完成后补齐缺失文件（不阻塞界面）=====
                    // 实测：native 安装器迁移 overrides 时不完整，
                    // Nova 包曾缺 2809 个文件（resources 2520 / config 272 /
                    // patchouli_books 13 / resourcepacks 2 / neofontrender 2），
                    // 表现为 FTB 任务书空白、帕奇利手册打不开、贴图语言缺失。
                    // 这里在安装成功后异步比对 zip 清单，只补缺失的，
                    // 已存在的文件（存档、options.txt、改过的配置）一律不动。
                    if (kind == "modpack" && sourceFile != null) {
                        toast("正在校验整合包完整性…")
                        Thread {
                            val instDir = File(gameRoot, "versions/${mc}-pack")
                            val rep = PackIntegrity.checkAndRepair(
                                sourceFile.absolutePath, instDir.absolutePath)
                            runOnUiThread {
                                if (rep == null) {
                                    android.util.Log.w("FGLPack", "完整性校验失败（跳过）")
                                } else {
                                    android.util.Log.i("FGLPack", "整合包完整性: $rep")
                                    if (rep.repaired > 0) {
                                        toast("已补齐 ${rep.repaired} 个缺失文件")
                                        refreshInstances()
                                    } else if (rep.ok) {
                                        toast("整合包校验通过")
                                    }
                                }
                            }
                        }.start()
                    }
                    selectedInstance = null
                    refreshInstances()
                    if (kind == "modpack" && sourceFile != null) {
                        // 整合包安装完成弹窗：勾选删除源文件（默认按来源不同）
                        showModpackDoneDialog(mc, sourceFile, defaultDelete)
                    } else {
                        toast("安装成功")
                        backToHome()
                    }
                }
            }
        }.start()
    }

    /** 整合包安装完成弹窗。删除范围严格限定为传入的源文件。 */
    private fun showModpackDoneDialog(name: String, sourceFile: File, defaultDelete: Boolean) {
        val s = FglDialog.create(this)
        s.title("已完成安装")
        s.body("整合包「$name」已安装完成，可以在版本列表里启动。")
        // 安全红线：删除对象只能是源文件，且必须在允许目录内
        val safeToDelete = runCatching { sourceFile.isFile && sourceFile.absolutePath.startsWith("/sdcard/MC实例/") }.getOrDefault(false)
        if (safeToDelete) {
            val del = s.checkbox("不保留已下载的整合包源文件", defaultDelete)
            s.buttons("完成", {
                if (del.get()) {
                    runCatching {
                        if (sourceFile.isFile && sourceFile.absolutePath.startsWith("/sdcard/MC实例/")) {
                            sourceFile.delete()
                            toast("已删除源文件")
                        }
                    }
                }
                backToHome()
            }, null, null)
        } else {
            s.buttons("完成", { backToHome() }, null, null)
        }
        s.show()
    }

    // ============ 账号页 ============

    private fun showAccountPage() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        box.addView(pageHeader("账号"))

        // ---- 当前账号 ----
        val curCard = accountCard("当前账号")
        box.addView(curCard, sectionLp())
        renderCurrentAccount(curCard)

        // ---- 账号列表 ----
        val listCard = accountCard("全部账号")
        box.addView(listCard, sectionLp())
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listCard.addView(list)
        renderAccountList(list)

        // ---- 添加账号 ----
        val addCard = accountCard("添加账号")
        box.addView(addCard, sectionLp())
        addCard.addView(actionRow(
            "微软账号（正版）",
            "设备码登录，不需要密码",
            "＋",
        ) { startMicrosoftLogin() })
        addCard.addView(divider())
        addCard.addView(actionRow(
            "离线账号",
            "自定义玩家名，可装皮肤",
            "＋",
        ) { addOfflineDialog() })
        addCard.addView(divider())
        addCard.addView(actionRow(
            "外置账号（authlib-injector）",
            "第三方皮肤站登录",
            "＋",
        ) { addAuthlibDialog() })

        // ---- 其它 ----
        val miscCard = accountCard("其它")
        box.addView(miscCard, sectionLp())
        miscCard.addView(actionRow(
            "设置当前账号皮肤",
            "为当前账号选择皮肤文件",
            "›",
        ) { pickSkinDialog() })
        miscCard.addView(divider())
        miscCard.addView(actionRow(
            "自定义 client id",
            "已内置默认值，通常无需修改",
            "›",
        ) { MicrosoftLogin.askClientId(this) { showAccountPage() } })

        content.addView(scrollable(box))
    }

    /** 统一的卡片外壳（标题 + 内容区） */
    private fun accountCard(title: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 16, 235)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(TextView(this@LauncherActivity).apply {
                text = title
                textSize = 12f
                setTextColor(Color.parseColor(C_TEXT_DIM))
                letterSpacing = 0.06f
                setPadding(0, 0, 0, dp(8))
            })
        }
    }

    private fun sectionLp() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(0, 0, 0, dp(12)) }

    private fun divider() = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        setBackgroundColor(Color.parseColor("#1AFFFFFF"))
    }

    /** 一行操作项：左侧标题+副标题，右侧箭头/加号 */
    private fun actionRow(title: String, subtitle: String, mark: String, onClick: () -> Unit): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener { onClick() }
            val col = LinearLayout(this@LauncherActivity).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this@LauncherActivity).apply {
                text = title
                textSize = 15f
                setTextColor(Color.parseColor(C_TEXT))
            })
            col.addView(TextView(this@LauncherActivity).apply {
                text = subtitle
                textSize = 11.5f
                setTextColor(Color.parseColor(C_TEXT_DIM))
                setPadding(0, dp(2), 0, 0)
            })
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@LauncherActivity).apply {
                text = mark
                textSize = 18f
                setTextColor(Color.parseColor(C_TEAL))
                setPadding(dp(10), 0, dp(4), 0)
            })
        }
    }

    /** 圆形头像：取玩家名首字母，配色按名字散列，保证同一账号颜色固定 */
    private fun avatarView(name: String, sizeDp: Int = 44): View {
        val palette = intArrayOf(
            0xFF26C6A6.toInt(), 0xFF4FC3F7.toInt(), 0xFF7E57C2.toInt(),
            0xFFFF8A65.toInt(), 0xFFEC407A.toInt(), 0xFF66BB6A.toInt()
        )
        val color = palette[(name.hashCode() and 0x7FFFFFFF) % palette.size]
        return TextView(this).apply {
            text = name.take(1).uppercase().ifBlank { "?" }
            textSize = sizeDp / 2.2f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(color)
                shape = GradientDrawable.OVAL
            }
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }
    }

    /** 渲染「当前账号」卡片 */
    private fun renderCurrentAccount(card: LinearLayout) {
        // 清掉除标题外的旧内容
        while (card.childCount > 1) card.removeViewAt(1)
        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        card.addView(holder)
        Thread {
            val raw = runCatching { FglNative.nativeGetCurrentAccount(gameRoot.absolutePath) }.getOrNull()
            val obj = runCatching {
                if (raw.isNullOrBlank() || raw == "null") null else JSONObject(raw)
            }.getOrNull()
            runOnUiThread {
                if (obj == null) {
                    holder.addView(TextView(this).apply {
                        text = "尚未选择账号"
                        textSize = 14f
                        setTextColor(Color.parseColor(C_TEXT_DIM))
                    })
                    return@runOnUiThread
                }
                val name = obj.optString("username", "?")
                val type = obj.optString("type", "offline")
                holder.addView(avatarView(name))
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, 0, 0)
                }
                col.addView(TextView(this).apply {
                    text = name
                    textSize = 17f
                    setTextColor(Color.parseColor(C_TEXT))
                    setTypeface(null, Typeface.BOLD)
                })
                col.addView(TextView(this).apply {
                    text = when (type) {
                        "msa" -> "微软正版账号"
                        "authlib" -> "外置账号"
                        else -> "离线账号"
                    }
                    textSize = 12f
                    setTextColor(Color.parseColor(C_TEAL))
                    setPadding(0, dp(2), 0, 0)
                })
                holder.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
        }.start()
    }

    /** 渲染「全部账号」列表：每行头像 + 名称 + 类型 + 使用/删除 */
    private fun renderAccountList(list: LinearLayout) {
        Thread {
            val raw = runCatching { FglNative.nativeListAccounts(gameRoot.absolutePath) }.getOrElse { "[]" }
            runOnUiThread {
                list.removeAllViews()
                val arr = runCatching { JSONArray(raw) }.getOrNull()
                if (arr == null || arr.length() == 0) {
                    list.addView(TextView(this).apply {
                        text = "暂无账号"
                        textSize = 13f
                        setTextColor(Color.parseColor(C_TEXT_DIM))
                        setPadding(0, dp(6), 0, dp(6))
                    })
                    return@runOnUiThread
                }
                for (i in 0 until arr.length()) {
                    val a = arr.getJSONObject(i)
                    if (i > 0) list.addView(divider())
                    list.addView(accountRow(a))
                }
            }
        }.start()
    }

    private fun accountRow(a: JSONObject): View {
        val name = a.optString("username")
        val type = a.optString("type", "offline")
        val isCurrent = a.optBoolean("current", false)

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))

            addView(avatarView(name, 36))
            val col = LinearLayout(this@LauncherActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, dp(6), 0)
            }
            col.addView(TextView(this@LauncherActivity).apply {
                text = if (isCurrent) "$name  ·  当前" else name
                textSize = 15f
                setTextColor(Color.parseColor(if (isCurrent) C_TEAL else C_TEXT))
                setTypeface(null, if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
            })
            col.addView(TextView(this@LauncherActivity).apply {
                text = when (type) {
                    "msa" -> "微软正版"
                    "authlib" -> "外置" + if (a.has("server")) " · ${a.optString("server")}" else ""
                    else -> "离线"
                }
                textSize = 11f
                setTextColor(Color.parseColor(C_TEXT_DIM))
                setPadding(0, dp(2), 0, 0)
            })
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            if (!isCurrent) {
                addView(smallPill("使用", C_TEAL) {
                    FglNative.nativeSetCurrentAccount("${gameRoot.absolutePath}|$name")
                    showTab(2)
                })
            }
            addView(smallPill("删除", "#E05B5B") {
                confirmRemoveAccount(name)
            })
        }
    }

    private fun smallPill(text: String, color: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(Color.parseColor(color))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1AFFFFFF"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor(color) and 0x66FFFFFF)
            }
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        }
    }

    private fun confirmRemoveAccount(name: String) {
        val d = FglDialog.create(this)
        d.title("删除账号")
        d.body("确定要删除「$name」吗？")
        d.buttons(
            primary = "删除",
            onPrimary = {
                runCatching { FglNative.nativeRemoveAccount("${gameRoot.absolutePath}|$name") }
                toast("已删除")
                showTab(2)
            },
            secondary = "取消",
        )
        d.show()
    }

    /** 正版（微软）登录：设备码流程，成功后自动刷新账号页 */
    private fun startMicrosoftLogin() {
        MicrosoftLogin.login(
            this,
            onProgress = { msg ->
                runOnUiThread { toast(msg) }
            },
            onDone = { ok, msg ->
                // Activity 已销毁/正在关闭时不要再弹窗：轮询线程可能在后台跑完，
                // 那时旧的 Activity 已经不在了（曾因此「退出重进也弹报错」）。
                if (isFinishing || isDestroyed) return@login
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (ok) {
                        toast("正版账号已添加: $msg")
                        showTab(2)
                    } else {
                        val df = FglDialog.create(this)
                        df.title("正版登录失败")
                        df.body(msg)
                        df.body("详细过程已写入：\n/sdcard/Download/FusionGL-Launcher/msauth.log")
                        df.buttons(primary = "知道了", onPrimary = {}, secondary = null)
                        df.show()
                    }
                }
            }
        )
    }

    private fun addOfflineDialog() {
        val input = EditText(this).apply { hint = "玩家名（1-16 字符）" }
        val d = FglDialog.create(this); d.title("离线账号"); d.custom(input)
        d.buttons("添加", {
            val r = runCatching { FglNative.nativeAddOfflineAccount("${gameRoot.absolutePath}|${input.text}") }.getOrElse { "ERROR|JNI" }
            toast(if (r.startsWith("ERROR")) r else "已添加"); showTab(2)
        }, "取消", null); d.show()
    }

    private fun addAuthlibDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        val server = EditText(this).apply { hint = "验证服务器 URL（如 https://littleskin.cn/api/yggdrasil）" }
        val user = EditText(this).apply { hint = "用户名" }
        val token = EditText(this).apply { hint = "accessToken" }
        val uuid = EditText(this).apply { hint = "UUID" }
        box.addView(server); box.addView(user); box.addView(token); box.addView(uuid)
        val d = FglDialog.create(this); d.title("外置账号"); d.custom(box)
        d.buttons("添加", {
            val r = runCatching {
                FglNative.nativeAddAuthlibAccount("${gameRoot.absolutePath}|${server.text}|${user.text}|${token.text}|${uuid.text}")
            }.getOrElse { "ERROR|JNI" }
            toast(if (r.startsWith("ERROR")) r else "已添加"); showTab(2)
        }, "取消", null); d.show()
    }

    /** 当前账号：皮肤路径；离线账号没有 */
    private fun currentSkinPath(): String? = runCatching {
        val raw = FglNative.nativeGetCurrentAccount(gameRoot.absolutePath)
        if (raw.isNullOrBlank() || raw == "null") return null
        val o = JSONObject(raw)
        val name = o.optString("username", "")
        // 1) 账号自己的 skin 字段（msa / authlib）
        val skin = o.optString("skin", "").takeIf { it.isNotBlank() && File(it).isFile }
        if (skin != null) return skin
        // 2) 本地皮肤目录（换皮肤后放这里）
        val local = File(gameRoot, "fusiongl_skins/$name.png")
        if (local.isFile) return local.absolutePath
        // 3) 离线账号用内置 Steve（返回 null，由 PlayerFigureView 画默认脸）
        null
    }.getOrNull()

    /**
     * Wallpaper Engine 资源目录设置。
     *
     * 开源版不分发 WE 官方资源，靠用户自己拥有的正版资源。
     * 这里提供：自动扫描结果、手动选目录、重新扫描、清除。
     */
    private fun showWpAssetsDialog() {
        val d = FglDialog.create(this)
        d.title("Wallpaper Engine 资源")
        val cur = runCatching { WpAssets.resolve(this) }.getOrNull()
        if (cur != null) {
            d.body("当前使用：\n${cur.absolutePath}")
            val n = runCatching { cur.listFiles()?.size ?: 0 }.getOrDefault(0)
            d.body("包含 $n 个条目（shaders / materials / effects 等）")
        } else {
            d.body("未找到 Wallpaper Engine 资源目录。")
            d.body(
                "场景壁纸需要 Wallpaper Engine 官方的着色器与材质。\n" +
                    "本项目不附带这些资源，请从你自己购买的正版 Wallpaper Engine 中获取：\n" +
                    "电脑安装目录 → resources → assets\n" +
                    "把 assets 里的内容复制到手机（如 /sdcard/WallpaperEngine/assets），\n" +
                    "或点下面的「选择目录」直接指定。"
            )
        }

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun mkBtn(text: String, onTap: () -> Unit) {
            box.addView(TextView(this).apply {
                this.text = text
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(C_TEXT))
                background = rounded("#1A2A40", 12, 200)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener { onTap() }
            }, LinearLayout.LayoutParams(MATCH_PARENT_LP, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, dp(6), 0, 0)
            })
        }
        mkBtn("选择目录") {
            d.dialog.dismiss()
            pickWpAssetsDir()
        }
        mkBtn("重新自动扫描") {
            d.dialog.dismiss()
            val found = runCatching { WpAssets.scanCandidates() }.getOrNull()
            if (found == null) {
                toast("没扫到，请手动选择目录")
            } else {
                val ok = runCatching { WpAssets.importFrom(this, found) }.getOrNull()
                toast(if (ok != null) "已导入：${found.absolutePath}" else "导入失败")
            }
            showTabIfSettings()
        }
        if (cur != null) {
            mkBtn("清除已导入资源") {
                d.dialog.dismiss()
                runCatching { WpAssets.clear(this) }
                toast("已清除")
                showTabIfSettings()
            }
        }
        d.custom(box)
        d.buttons("知道了", {}, null, null)
        d.show()
    }

    private val MATCH_PARENT_LP = ViewGroup.LayoutParams.MATCH_PARENT

    /** 用系统目录选择器挑 WE assets 目录 */
    private fun pickWpAssetsDir() {
        runCatching {
            val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_WP_ASSETS)
        }.onFailure { toast("打不开选择器: ${it.message}") }
    }

    private fun showTabIfSettings() {
        runCatching { showTab(4) }
    }

    /** 切换壁纸质量档位：持久化 + 立即应用到渲染器 + 刷新界面 */
    private fun setWpQuality(q: Int) {
        wpQuality = q.coerceIn(0, 2)
        saveSettings(JSONObject().put("wpQuality", wpQuality))
        wallpaperView?.setQuality(wpQuality)
        val names = listOf("性能", "普通", "高质")
        toast("壁纸画质: ${names[wpQuality]}")
        // 只刷新设置页选中态：清掉缓存重建该页，不动壁纸
        if (currentTab == 4) showTab(4)
    }

    /** 长按小人：离线只有隐藏；有皮肤还能换皮肤 */
    private fun showFigureMenu(figure: PlayerFigureView) {
        val key = "hidePlayerFigure"
        val hidden = readSettings().optBoolean(key, false)
        val skin = currentSkinPath()
        val shell = FglDialog.create(this)
        shell.title("角色显示")
        shell.body("当前账号：" + currentAccountName())
        if (skin != null) {
            shell.body("已设置皮肤，长按可以隐藏或换皮肤。")
        } else {
            shell.body("离线账号：使用默认 Steve 形象。")
        }
        val ctx = shell.content.context
        shell.content.addView(com.google.android.material.button.MaterialButton(ctx, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = if (hidden) "显示小人" else "隐藏小人"
            isAllCaps = false
            setOnClickListener {
                val nowShown = hidden  // hidden=true 表示当前隐藏，点了要显示
                saveSettings(JSONObject().put(key, !nowShown))
                figure.visibleFigure = nowShown
                // 隐藏时把占位宽度收成 0，右边快捷设置自动向左补齐
                figureBox?.let { box ->
                    (box.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                        lp.width = if (nowShown) dp(68) else 0
                        box.layoutParams = lp
                    }
                    box.visibility = if (nowShown) View.VISIBLE else View.GONE
                }
                shell.dismiss()
                toast(if (nowShown) "已显示" else "已隐藏")
            }
        })
        if (skin != null) {
            shell.content.addView(com.google.android.material.button.MaterialButton(ctx, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "更换皮肤"
                isAllCaps = false
                setOnClickListener { shell.dismiss(); pickSkinDialog(); rebuildFigure(figure) }
            })
        }
        shell.buttons("关闭", { shell.dismiss() }, secondary = null)
        shell.show()
    }

    private fun rebuildFigure(figure: PlayerFigureView) {
        figure.skinPath = currentSkinPath()
        figure.visibleFigure = !readSettings().optBoolean("hidePlayerFigure", false)
    }

    private fun pickSkinDialog() {
        val input = EditText(this).apply { hint = "皮肤 PNG 路径（/sdcard/Download/skin.png）" }
        val d = FglDialog.create(this); d.title("本地皮肤"); d.custom(input)
        d.buttons("应用", {
            val name = currentAccountName()
            val r = runCatching { FglNative.nativeSetLocalSkin("${gameRoot.absolutePath}|$name|${input.text}") }.getOrElse { "ERROR|JNI" }
            toast(if (r.startsWith("ERROR")) r else "皮肤已应用: $r")
        }, "取消", null); d.show()
    }

    // ============ 联机页（Terracotta）============

    /** 只重画联机页内容 */
    private fun refreshInstancesNetTab() {
        content.removeAllViews()
        showTerracottaPage()
    }

    // ZL2/HMCL 官方 Terracotta 节点（terracotta.glavo.site/nodes），硬编码避免联网拉取失败
    // 直接用官方节点发现服务返回的真实 EasyTier 服务器地址（国内可达）
    // 来源：https://etnode.zkitefly.eu.org/node1 → tcp://183.66.27.22:39409
    private val terracottaDefaultNodes = listOf(
        "tcp://183.66.27.22:39409",
        "https://etnode.zkitefly.eu.org/node1"
    )
    private var terracottaCustomNode = ""
    /** 获取本机局域网 IP（优先 192.168/10.x，跳过回环/虚拟网卡） */
    private fun getLocalIp(): String = runCatching {
        val addrs = java.net.NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { runCatching { it.inetAddresses.toList() }.getOrDefault(emptyList()) }
            .filterIsInstance<java.net.Inet4Address>()
            .filter { !it.isLoopbackAddress }
        val preferred = addrs.firstOrNull { a ->
            val b = a.address[0].toInt() and 0xFF
            b == 192 || b == 10 || b == 172
        }
        (preferred ?: addrs.firstOrNull())?.hostAddress ?: ""
    }.getOrDefault("")

    /** 联机页用的深色小按钮（不用丑陋的大蓝按钮） */
    private fun actionBtn(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(C_TEAL))
        background = rounded(C_PANEL, 10, 220)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setOnClickListener { onClick() }
    }

    /** 联机页直接查看 Terracotta 日志 */
    private fun showTerracottaLog() {
        // logcat 相关 tag
        val logcat = runCatching<String> {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "threadtime",
                "-s", "FGLTerracotta:I", "Terracotta:I", "terracotta:I", "EasyTier:I"))
            val out = p.inputStream.bufferedReader().readText()
            p.destroy()
            out.takeLast(5000)
        }.getOrDefault("")
        // Terracotta 原生日志（真正的原因在这里）
        val nativeLog = runCatching<String> {
            File(filesDir, "terracotta/terracotta.log").readText().takeLast(9000)
        }.getOrDefault("（无原生日志）")
        val text = "===== Terracotta 原生日志 =====\n$nativeLog\n\n===== logcat =====\n$logcat"
        val s = FglDialog.create(this); s.title("Terracotta 日志")
        val tv = TextView(this).apply {
            this.text = text
            textSize = 10f
            setTextColor(Color.parseColor(C_TEXT_SUB))
            setTextIsSelectable(true)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val sc = ScrollView(this).apply { addView(tv) }
        s.customHeight(sc, dp(420))
        s.buttons("关闭", {}, null, null)
        s.show()
    }

    private var terracottaRoomCode: String = ""
    private var terracottaStatus: String = "未连接"

    private fun showTerracottaPage() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(16)) }
        box.addView(pageHeader("联机（Terracotta）"))

        val enabled = readSettings().optBoolean("terracottaEnabled", false)

        // ===== 启用开关 =====
        val swCard = card(this)
        val swRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        swRow.addView(label(this, "Terracotta 联机", C_TEXT, 15f, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val sw = android.widget.Switch(this).apply {
            isChecked = enabled
            setOnCheckedChangeListener { _, on ->
                saveSettings(JSONObject().put("terracottaEnabled", on))
                if (on) FglTerracotta.initialize(this@LauncherActivity)
                toast(if (on) "已启用（游戏内联机需启动游戏后使用）" else "已关闭")
            }
        }
        swRow.addView(sw)
        swCard.addView(swRow)
        swCard.addView(label(this, "虚拟局域网 · 与 ZL2 / HMCL 房间码互通", C_TEXT_SUB, 11.5f).apply {
            setPadding(dp(2), dp(8), dp(2), 0)
        })
        box.addView(swCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(8), 0, dp(12)) })

        // ===== 教程 =====
        val guide = card(this)
        guide.addView(label(this, "使用教程", bold = true))
        guide.addView(label(this,
            "1. 打开上面的开关（首次会授权一次系统 VPN 连接）\n" +
            "2. 启动一个 Minecraft 实例，进入世界\n" +
            "3. 在游戏内菜单打开联机 / 多人游戏\n" +
            "4. 房主创建房间，把房间码发给好友\n" +
            "5. 好友输入房间码加入，即可在同一虚拟局域网内游戏\n\n" +
            // 审计修复：这段文案已过时——GameActivity 里已实现完整联机菜单
            // （控制中心 → 联机菜单 → 创建房间/加入房间/离开联机），
            // 原来写"尚未接入"会误导用户以为功能不存在。
            "说明：Terracotta 是游戏运行时功能，需要在游戏内使用。" +
            "进入游戏后打开控制中心 → 「联机菜单」，即可创建房间 / 加入房间 / 离开联机。" +
            "房间码与 ZL2 / HMCL 通用。", C_TEXT_SUB, 12f).apply {
            setPadding(dp(2), dp(10), dp(2), 0)
            setLineSpacing(dp(6).toFloat(), 1f)
        })
        box.addView(guide, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(12)) })

        // ===== 本地局域网联机（同一 WiFi 下直接连 IP）=====
        val lanCard = card(this)
        lanCard.addView(label(this, "本地局域网联机（快速）", bold = true))
        val ip = getLocalIp()
        val lanInfo = if (ip.isNotBlank())
            "你的局域网 IP：$ip\n同一 WiFi 下，房主进世界后开启「对局域网开放」，好友在多人游戏里直接输入这个 IP 即可加入。"
        else "未获取到局域网 IP。请连接 WiFi 后重试。"
        lanCard.addView(label(this, lanInfo, C_TEXT_SUB, 11.5f).apply {
            setPadding(dp(2), dp(8), dp(2), dp(8)); setLineSpacing(dp(4).toFloat(), 1f)
        })
        val lanBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lanBtnRow.addView(actionBtn("复制 IP") {
            runCatching {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("ip", ip))
            }
            toast("已复制 $ip")
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0, 0, dp(6), 0) })
        lanBtnRow.addView(actionBtn("刷新 IP") { refreshInstancesNetTab() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(6), 0, 0, 0) })
        lanCard.addView(lanBtnRow)
        box.addView(lanCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(12)) })

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(8)) }
        btnRow.addView(actionBtn("查看日志") { showTerracottaLog() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(btnRow)

        content.addView(scrollable(box))
    }

    // ============ 设置页 ============

    // 当前设置分类（0 通用 1 渲染 2 性能 3 外观 4 诊断 5 关于）
    private var settingsCat = 0
    private var settingsEnterAnim = false

    private fun showSettingsPage() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }

        // 头部：标题在左，分类图标在右上角（30dp 极简线条）
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            pageHeader("设置"),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val iconRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        CatIconView.CATS.forEachIndexed { i, (kind, _) ->
            val iv = CatIconView(this, kind).apply { active = (i == settingsCat) }
            // 图标本身 30dp，外面套更大的可点区域，避免"点在圆外没反应"
            val hit = FrameLayout(this).apply {
                isClickable = true
                isFocusable = true
                setPadding(dp(9), dp(9), dp(9), dp(9))
                addView(iv, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                setOnClickListener {
                    if (settingsCat != i) {
                        settingsCat = i
                        settingsEnterAnim = false
                        showTab(4)
                    }
                }
            }
            iconRow.addView(hit, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) })
        }
        head.addView(iconRow)
        box.addView(head)
        box.addView(label(this, CatIconView.CATS[settingsCat].second, C_TEXT_SUB, 13f))

        // 黄金分割双栏，左右各自独立滚动
        val cols = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val leftScroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val rightScroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        leftScroll.addView(left, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rightScroll.addView(right, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        cols.addView(leftScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.618f).apply { marginEnd = dp(12) })
        cols.addView(rightScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        box.addView(cols, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 用分类名匹配，避免以后往 CATS 中间插图标时整排错位
        when (CatIconView.CATS.getOrNull(settingsCat)?.second) {
            "布局" -> settingsLayout(left, right)
            "关于" -> settingsAbout(left, right)
            "诊断" -> settingsDiag(left, right)
            else -> when (settingsCat) {
                0 -> settingsGeneral(left, right)
                1 -> settingsRender(left, right)
                2 -> settingsPerf(left, right)
                3 -> settingsAppearance(left, right)
                4 -> settingsDiag(left, right)
                else -> settingsAbout(left, right)
            }
        }

        content.addView(box, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // 只有「从主页面进入设置界面」才做缩放入场；
        // 设置内切换分类不做任何动画（横向滑动已移除，之前很割裂）。
        if (settingsEnterAnim) {
            box.alpha = 0f
            box.scaleX = 0.72f
            box.scaleY = 0.72f
            box.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(500L)
                .setInterpolator(android.view.animation.PathInterpolator(0.05f, 0.7f, 0.1f, 1f))
                .start()
        }
    }

    private fun addCard(box: LinearLayout, c: View, topGap: Int = 0, bottomGap: Int = 0) {
        box.addView(c, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(topGap), 0, dp(bottomGap)) })
    }

    /** 行间分隔线（很低的存在感，只用来看清分组） */
    private fun addDivider(parent: LinearLayout) {
        parent.addView(View(this).apply {
            setBackgroundColor(Color.argb(26, 255, 255, 255))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
            setMargins(dp(2), dp(2), dp(2), dp(2))
        })
    }

    /**
     * 设置行：左标题、右当前值 + 箭头。
     * 比通栏大按钮轻很多，长文本也不会撑成一条大白条。
     */
    private fun settingRow(
        parent: LinearLayout,
        title: String,
        value: String? = null,
        valueColor: String = C_TEAL_LIGHT,
        onClick: (() -> Unit)? = null,
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(14), dp(2), dp(14))
        }
        row.addView(label(this, title, C_TEXT, 14.5f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!value.isNullOrEmpty()) {
            row.addView(label(this, value, valueColor, 13.5f).apply {
                gravity = Gravity.END
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(10), 0, 0, 0)
            })
        }
        if (onClick != null) {
            row.addView(label(this, "›", C_TEXT_DIM, 17f).apply { setPadding(dp(7), 0, 0, 0) })
            row.isClickable = true
            row.setOnClickListener { onClick() }
        }
        parent.addView(row)
    }

    /** 小号描边按钮（用于"保存""重置"这类动作，不再通栏） */
    private fun smallButton(text: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(Color.parseColor(C_TEAL_LIGHT))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#3A6A8A"))
                setColor(Color.argb(20, 79, 195, 247))
            }
            setPadding(dp(16), dp(8), dp(16), dp(8))
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun actionRow(parent: LinearLayout, btn: View) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(6), 0, dp(4))
        }
        row.addView(btn)
        parent.addView(row)
    }

    // ---------- 通用 ----------
    private fun settingsGeneral(left: LinearLayout, right: LinearLayout) {
        val uiCard = card(this)
        uiCard.addView(label(this, "界面模式", bold = true))
        settingRow(uiCard, "布局", if (uiMode == "handheld") "掌机" else "普通") { switchMode() }
        addDivider(uiCard)
        uiCard.addView(label(this, "掌机：黄金分割双栏 + 版本轨道\n普通：全屏背景 + 实例列表 + 详情面板", C_TEXT_SUB, 11.5f).apply {
            setPadding(dp(2), dp(6), 0, dp(2))
        })
        addCard(left, uiCard, 12, 12)

        val s = readSettings()
        // 审计修复：原来这里硬编码 arrayOf("BMCLAPI（国内）","Mojang 官方",...)
        // 但 Rust 的 SOURCES 顺序是 [(0)Mojang官方,(1)Mojang备用,(2)BMCLAPI,(3)BMCLAPI旧域名]
        // → 索引完全错位：用户选"BMCLAPI"实际用的是"Mojang官方"。
        // 现在改成从 Rust 动态读取，两边永远一致。
        val srcList = runCatching {
            val raw = FglNative.nativeDownloadSources()
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                o.optInt("id", it) to o.optString("name", "源 ${it}")
            }
        }.getOrDefault(listOf(0 to "Mojang 官方", 1 to "Mojang 备用"))
        val curSrcId = s.optInt("downloadSource", 0)
        val curSrcName = srcList.firstOrNull { it.first == curSrcId }?.second ?: "源 $curSrcId"

        val srcCard = card(this)
        srcCard.addView(label(this, "下载源", bold = true))
        settingRow(srcCard, "镜像", curSrcName) {
            val dlg = FglDialog.create(this); dlg.title("下载源")
            dlg.listItems(srcList.map { it.second }, onPick = { idx ->
                val (id, name) = srcList[idx]
                saveSettings(JSONObject().put("downloadSource", id))
                runCatching { FglNative.nativeSetDownloadSource(id) }
                toast("已切换下载源：$name")
                showTab(4)
            })
            dlg.show()
        }
        addCard(right, srcCard, 12, 12)
    }

    // ---------- 渲染 ----------
    private fun settingsRender(left: LinearLayout, right: LinearLayout) {
        val rc = RendererConfig.read(readSettings())
        val rcCard = card(this)
        rcCard.addView(label(this, "渲染器配置", bold = true))

        var first = true
        fun cycleRow(title: String, key: String, values: List<String>) {
            if (!first) addDivider(rcCard)
            first = false
            settingRow(rcCard, title, rc.optString(key, values[0])) {
                val cur = RendererConfig.read(readSettings()).optString(key, values[0])
                val idx = values.indexOf(cur)
                val next = values[(idx + 1) % values.size]
                val asInt = next.toIntOrNull()
                if (asInt != null) saveSettings(JSONObject().put(key, asInt))
                else saveSettings(JSONObject().put(key, next))
                rc.put(key, next)
                toast("$title = $next（下次启动生效）")
                showTab(4)
            }
        }
        cycleRow("渲染后端", "backend", RendererConfig.BACKENDS)
        cycleRow("超分比例", "upscalePct", RendererConfig.UPSCALE_PCTS)
        cycleRow("帧生成", "fgMult", RendererConfig.FG_MULTS)
        cycleRow("在途帧数", "framesInFlight", listOf("1", "2", "3", "4", "6", "8"))
        addCard(left, rcCard, 12, 12)

        val swCard = card(this)
        swCard.addView(label(this, "开关", bold = true))
        var firstSw = true
        fun toggleRow(title: String, key: String) {
            if (!firstSw) addDivider(swCard)
            firstSw = false
            val on = rc.optBoolean(key, false)
            settingRow(swCard, title, if (on) "开" else "关", if (on) C_TEAL_LIGHT else C_TEXT_DIM) {
                val cur = RendererConfig.read(readSettings()).optBoolean(key, false)
                saveSettings(JSONObject().put(key, !cur))
                rc.put(key, !cur)
                showTab(4)
            }
        }
        toggleRow("R11G11B10F 回退", "r11g11b10fFallback")
        toggleRow("宽松上下文", "relaxedSemantics")
        toggleRow("避免 mipmap 最小过滤", "avoidSamplerMipmapMinFilter")
        toggleRow("使用 ANGLE", "useAngle")
        toggleRow("显式刷新视为一致", "coherentAsFlush")
        addDivider(swCard)
        actionRow(swCard, smallButton("重置为默认") {
            saveSettings(RendererConfig.defaults())
            toast("已重置（下次启动生效）")
            showTab(4)
        })
        addCard(right, swCard, 12, 12)

        val tip = card(this)
        tip.addView(label(this, "提示", bold = true))
        tip.addView(label(this, "改动立即写入 fusiongl_settings.json\njava8 的后端会被强制回 DirectGLES\n首次进新实例会先跑文件预检", C_TEXT_SUB, 11.5f))
        addCard(right, tip, 0, 12)
    }

    // ---------- 性能 ----------
    private fun settingsPerf(left: LinearLayout, right: LinearLayout) {
        val s = readSettings()
        val globalMb = s.optInt("memoryMb", 2048)

        val memCard = card(this)
        memCard.addView(label(this, "全局默认 · 内存", bold = true))
        memCard.addView(label(this, "没有单独设置的整合包都用这个值", C_TEXT_SUB, 11.5f))

        val STEP = 128; val MIN = 512; val MAX = 8192
        // U6 修复：先输入框后滑块
        val input = EditText(this).apply {
            setText(globalMb.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            textSize = 14f
            hint = "MB"
        }
        val slider = FglSlider(this).apply {
            max = (MAX - MIN) / STEP
            progress = (globalMb.coerceIn(MIN, MAX) - MIN) / STEP
            onProgressChanged = { p ->
                val v = MIN + p * STEP
                if (input.text.toString() != v.toString()) {
                    input.setText(v.toString()); input.setSelection(input.text.length)
                }
            }
        }
        val unitRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        unitRow.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        unitRow.addView(label(this, "MB", C_TEXT_SUB, 13f).apply { setPadding(dp(8), 0, 0, 0) })

        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) {
                val v = e?.toString()?.toIntOrNull() ?: return
                slider.progress = (v.coerceIn(MIN, MAX) - MIN) / STEP
            }
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
        })
        memCard.addView(slider)
        memCard.addView(unitRow)
        actionRow(memCard, smallButton("保存全局默认") {
            val mb = input.text.toString().toIntOrNull() ?: globalMb
            saveSettings(JSONObject().put("memoryMb", mb))
            toast("全局默认内存 = ${mb}MB")
        })

        // JIT 模式：Java25 的 C2 在部分 ARM 设备上会 SIGILL，
        // 这里给用户一个不依赖任何人的自救开关（改完直接生效，不用重装）
        val jitMode = when {
            readSettings().optBoolean("interpOnly", false) -> "纯解释（最慢最稳）"
            readSettings().optBoolean("c1only", false) -> "仅 C1（稳定）"
            else -> "C2 加速（默认）"
        }
        settingRow(memCard, "JIT 模式", jitMode) {
            val modes = listOf("C2 加速（默认）", "仅 C1（稳定）", "纯解释（最慢最稳）")
            val d = FglDialog.create(this)
            d.title("JIT 模式")
            d.body("进游戏后崩在「信号 4 SIGILL」就换成「仅 C1」；\n还不行就用「纯解释」。\n默认 C2 已禁用 SVE，性能最好。")
            d.listItems(modes, onPick = { idx ->
                saveSettings(
                    JSONObject()
                        .put("c1only", idx == 1)
                        .put("interpOnly", idx == 2)
                )
                toast("JIT 已设为：${modes[idx]}")
                d.dismiss()
                showTab(4)
            })
            d.show()
        }

        // 全局默认 Java（实例没手选时生效；Cleanroom 仍强制 Java 25）
        val jvNames = mapOf(
            "auto" to "自动判定",
            "jre8v16" to "Java 8",
            "jre17v2" to "Java 17",
            "jre21v2" to "Java 21",
            "jre25v2" to "Java 25",
        )
        val jvCur = s.optString("defaultJavaRuntime", "auto").ifBlank { "auto" }
        settingRow(memCard, "全局默认 Java", jvNames[jvCur] ?: jvCur) {
            val keys = jvNames.keys.toList()
            val labels = jvNames.values.toList()
            val d = FglDialog.create(this)
            d.title("全局默认 Java")
            d.body("只对普通实例生效；Cleanroom / lwjgl3ify 等特殊分类仍用各自锁定的 Java")
            d.listItems(labels, onPick = { idx ->
                saveSettings(JSONObject().put("defaultJavaRuntime", keys[idx]))
                toast("全局默认 Java = ${labels[idx]}")
                d.dismiss()
                showTab(4)
            })
            d.show()
        }
        addCard(left, memCard, 12, 12)

        // 内存清理：手动触发一次深清理（启动前也会自动做轻量清理）
        val cleanCard = card(this)
        cleanCard.addView(label(this, "清理内存", bold = true))
        val cleanInfo = label(this, "可用 ${MemoryCleaner.availableRamMb()}MB / 共 ${MemoryCleaner.totalRamMb()}MB", C_TEXT_SUB, 11.5f)
        cleanCard.addView(cleanInfo)
        settingRow(cleanCard, "启动前自动清后台",
            if (readSettings().optBoolean("autoCleanBeforeLaunch", false)) "开" else "关") {
            val cur = readSettings().optBoolean("autoCleanBeforeLaunch", false)
            saveSettings(JSONObject().put("autoCleanBeforeLaunch", !cur))
            toast(if (!cur) "启动前会自动清理后台" else "已关闭启动前自动清理")
            showTab(4)
        }
        actionRow(cleanCard, smallButton("清理系统内存") {
            cleanInfo.text = "清理中…"
            Thread {
                val r = runCatching { MemoryCleaner.cleanSystemMemory(this) { } }.getOrNull()
                val disk = runCatching { MemoryCleaner.cleanDisk(this, deep = true) { } }.getOrDefault(0L)
                runOnUiThread {
                    cleanInfo.text = "可用 ${MemoryCleaner.availableRamMb()}MB / 共 ${MemoryCleaner.totalRamMb()}MB"
                    toast(
                        if (r != null)
                            "已清理 · 可用 ${r.availBeforeMb}→${r.availAfterMb}MB · 回收 ${r.killedCount} 个后台应用 · 磁盘 ${disk / 1024 / 1024}MB"
                        else "清理失败"
                    )
                }
            }.start()
        })
        cleanCard.addView(label(this, "回收其它应用的后台进程来释放系统内存（前台应用不受影响），并清掉旧日志/崩溃报告。不碰存档和 mods。", C_TEXT_SUB, 11f))
        addCard(left, cleanCard, 12, 12)

        val jvmCard = card(this)
        jvmCard.addView(label(this, "自定义 JVM 参数", bold = true))
        jvmCard.addView(label(this, "每行一个（全局生效）", C_TEXT_SUB, 11.5f))
        val jvmInput = EditText(this).apply {
            hint = "-Xmn256M"
            minLines = 3
            textSize = 13f
            setText(s.optJSONArray("vmArgs")?.let { arr -> (0 until arr.length()).joinToString("\n") { arr.optString(it) } } ?: "")
        }
        jvmCard.addView(jvmInput)
        actionRow(jvmCard, smallButton("保存 JVM 参数") {
            val arr = JSONArray()
            jvmInput.text.lines().filter { it.isNotBlank() }.forEach { arr.put(it.trim()) }
            saveSettings(JSONObject().put("vmArgs", arr))
            toast("已保存")
        })
        addCard(right, jvmCard, 12, 12)

        val tipCard = card(this)
        tipCard.addView(label(this, "每包独立设置", bold = true))
        tipCard.addView(label(this, "实例页 → 齿轮 → 内存设置\n滑块或手输，单位 MB；填 0 或点「跟随全局」即回到上面这个默认值。", C_TEXT_SUB, 11.5f))
        addCard(right, tipCard, 0, 12)
    }

    // ---------- 外观 ----------
    private fun settingsAppearance(left: LinearLayout, right: LinearLayout) {
        val wpCur = runCatching { File(wpPath()).name }.getOrDefault("")
        val wpCard = card(this)
        wpCard.addView(label(this, "动态壁纸", bold = true))
        settingRow(wpCard, "当前", if (wpCur.isBlank()) "未设置" else wpCur,
            if (wpCur.isBlank()) C_TEXT_DIM else C_TEAL_LIGHT) { showWallpaperDialog() }
        addDivider(wpCard)
        wpCard.addView(label(this, "电脑导出的 .mpkg 直接丢进手机即可，不用转 MP4。场景壁纸由 Rust 解码贴图后在 GPU 合成。", C_TEXT_SUB, 11.5f).apply {
            setPadding(dp(2), dp(8), 0, 0)
        })
        // 三档画质控制（仅场景壁纸）—— 放在左栏的动态壁纸卡片里
        if (wallpaperKind == "scene") {
            addDivider(wpCard)
            wpCard.addView(label(this, "运行档位", C_TEAL, 11.5f, bold = true).apply {
                setPadding(dp(2), dp(8), 0, dp(4))
            })
            val qRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val names = listOf("性能", "普通", "高质")
            val sel = wpQuality.coerceIn(0, 2)
            names.forEachIndexed { idx, nm ->
                qRow.addView(TextView(this).apply {
                    text = nm
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    background = rounded(if (idx == sel) C_TEAL else "#1A2A40", 12,
                        if (idx == sel) 220 else 150)
                    setTextColor(Color.parseColor(if (idx == sel) "#04121E" else C_TEXT_SUB))
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    setOnClickListener { setWpQuality(idx) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(if (idx == 0) 0 else dp(6), 0, 0, 0)
                })
            }
            wpCard.addView(qRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, dp(2), 0, dp(4))
            })
        }
        // Wallpaper Engine 资源目录：开源版不内置资源，靠他自己手机里的正版
        addDivider(wpCard)
        val assetsDir = runCatching { WpAssets.resolve(this) }.getOrNull()
        settingRow(
            wpCard, "WE 资源目录",
            when {
                assetsDir != null -> "已就绪（${assetsDir.listFiles()?.size ?: 0} 项）"
                else -> "未找到，点击选择"
            },
            if (assetsDir != null) C_TEAL_LIGHT else "#E0A030"
        ) { showWpAssetsDialog() }

        addCard(left, wpCard, 12, 12)

        // 清理白名单：放在壁纸下面（同属"全局外观/行为"区）
        val wlCard = card(this)
        wlCard.addView(label(this, "清理白名单", bold = true))
        val wlSet = MemoryCleaner.readWhitelist()
        wlCard.addView(label(this,
            if (wlSet.isEmpty()) "未设置：清内存时会回收所有后台应用"
            else "已保护 ${wlSet.size} 个应用，清内存时不会被回收",
            C_TEXT_SUB, 11.5f))
        actionRow(wlCard, smallButton("选择应用") { showCleanWhitelistDialog() })
        wlCard.addView(label(this, "只回收第三方应用的后台进程；系统应用和前台应用本来就不会被动。", C_TEXT_SUB, 11f))
        addCard(left, wlCard, 12, 12)

        val dlgCard = card(this)
        dlgCard.addView(label(this, "弹窗背景", bold = true))
        settingRow(dlgCard, "样式", FglDialog.MODE_NAMES[FglDialog.mode()] ?: "纯色") { showDialogBgDialog() }
        addCard(right, dlgCard, 12, 12)

        // 预览模式：隐藏全部 UI 只留壁纸，按返回键恢复
        val previewCard = card(this)
        previewCard.addView(label(this, "预览模式", bold = true))
        settingRow(previewCard, "全屏预览壁纸", "隐藏全部 UI") { enterPreviewMode() }
        previewCard.addView(label(this, "点一下只剩壁纸，方便看 effect 和动画；按返回键界面恢复。", C_TEXT_SUB, 11f))
        addCard(right, previewCard, 12, 12)
    }

    /**
     * 清理白名单多选：列出所有第三方应用，勾选 = 保护（清内存时跳过）。
     * 系统应用不列出来——它们本来就不在清理范围。
     */
    private fun showCleanWhitelistDialog() {
        val dens = resources.displayMetrics.density
        fun dp(v: Int) = (v * dens).toInt()
        val pm = packageManager
        @Suppress("DEPRECATION")
        val apps = runCatching {
            pm.getInstalledApplications(android.content.pm.PackageManager.GET_META_DATA)
                .filter { ai ->
                    ai.packageName != packageName &&
                        (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0
                }
                .map { ai -> ai.packageName to runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName) }
                .sortedBy { it.second.lowercase() }
        }.getOrDefault(emptyList())

        val white = MemoryCleaner.readWhitelist().toMutableSet()
        val checks = LinkedHashMap<String, android.widget.CheckBox>()

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (apps.isEmpty()) {
            list.addView(label(this, "没有可选的第三方应用", C_TEXT_SUB, 12f))
        }
        apps.forEach { (pkg, name) ->
            val cb = android.widget.CheckBox(this).apply {
                text = name
                textSize = 12.5f
                setTextColor(Color.parseColor(C_TEXT))
                isChecked = pkg in white
                setPadding(0, dp(4), 0, dp(4))
                setOnCheckedChangeListener { _, on ->
                    if (on) white.add(pkg) else white.remove(pkg)
                }
            }
            checks[pkg] = cb
            list.addView(cb)
        }

        val scroll = android.widget.ScrollView(this).apply {
            addView(list)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(340))
        }

        val shell = FglDialog.create(this)
        shell.title("清理白名单")
        shell.body("勾选的应用不会被「清内存」回收")
        shell.custom(scroll)
        shell.buttons("保存", {
            MemoryCleaner.writeWhitelist(white)
            toast(if (white.isEmpty()) "白名单已清空" else "已保护 ${white.size} 个应用")
            showTab(4)
        }, "取消", null)
        shell.show()
    }

    // ---------- 诊断 ----------
    private fun settingsDiag(left: LinearLayout, right: LinearLayout) {
        val exitCard = card(this)
        exitCard.addView(label(this, "上次游戏退出原因", bold = true))
        val exitInfo = label(this, ExitReason.lastGameExitSummary(this), C_TEXT_SUB, 11.5f)
        exitCard.addView(exitInfo)
        actionRow(exitCard, smallButton("刷新并导出") {
            Thread {
                val txt = runCatching { ExitReason.collect(this) }.getOrDefault("失败")
                runOnUiThread {
                    exitInfo.text = ExitReason.lastGameExitSummary(this)
                    toast("已导出 exit-reason.txt")
                }
            }.start()
        })
        addCard(right, exitCard, 12, 12)

        val logCard = card(this)
        logCard.addView(label(this, "日志", bold = true))
        settingRow(logCard, "实时日志", "查看") { showLogViewer() }
        addDivider(logCard)
        settingRow(logCard, "诊断 logcat", "导出") {
            val f = dumpLogcat("diag-logcat.txt")
            toast("已导出: ${f?.absolutePath ?: "失败"}")
        }
        addCard(left, logCard, 12, 12)

        val pfCard = card(this)
        pfCard.addView(label(this, "启动前预检", bold = true))
        pfCard.addView(label(this, "每次启动检查版本 JSON/JAR、运行时、LWJGL、rt.jar、lwjglx，缺文件先拦下来。", C_TEXT_SUB, 11.5f))
        addDivider(pfCard)
        settingRow(pfCard, "上次预检清单", "查看") {
            val d = File("/sdcard/Download/FusionGL-Launcher")
            val last = d.listFiles { f -> f.name.startsWith("preflight-") }?.maxByOrNull { it.lastModified() }
            toast(if (last == null) "还没有预检记录" else "清单: ${last.name}")
        }
        addCard(right, pfCard, 12, 12)
    }

    // ---------- 关于 ----------
    // ===== 开源致谢数据（关于页用）=====
    private data class Credit(val group: String, val name: String, val license: String, val url: String)

    private val CREDITS = listOf(
        Credit("启动栈", "PojavLauncher", "GPLv3", "https://github.com/PojavLauncherTeam/PojavLauncher"),
        Credit("启动栈", "Fold Craft Launcher (FCL)", "GPLv3", "https://github.com/FCL-Team/FoldCraftLauncher"),
        Credit("启动栈", "Hello Minecraft! Launcher (HMCL)", "GPLv3", "https://github.com/HMCL-dev/HMCL"),
        Credit("启动栈", "Zalith Launcher 2（行为对齐参考）", "GPLv3", "https://github.com/ZalithLauncher/ZalithLauncher2"),
        Credit("启动栈", "Amethyst-Android（SDL 集成参考）", "GPLv3", "https://github.com/AngelAuraMC/Amethyst-Android"),
        Credit("启动栈", "SDL", "zlib", "https://github.com/libsdl-org/SDL"),
        Credit("Java 运行时", "OpenJDK 8u（8u512-b09）", "GPLv2+CE", "https://github.com/openjdk/jdk8u"),
        Credit("Java 运行时", "HomuHomu833 / jdk-custom", "GPLv2", "https://github.com/HomuHomu833/jdk-custom"),
        Credit("Java 运行时", "Caciocavallo（Android AWT）", "GPLv2", "https://github.com/openjdk/caciocavallo"),
        Credit("Java 运行时", "authlib-injector", "AGPLv3", "https://github.com/yushijinhun/authlib-injector"),
        Credit("图形", "LWJGL 3", "BSD-3", "https://github.com/LWJGL/lwjgl3"),
        Credit("图形", "LWJGLX（LWJGL2→3 兼容）", "BSD-3", "https://github.com/LWJGLX/LWJGLX"),
        Credit("图形", "lwjgl3ify", "LGPL-2.1", "https://github.com/GTNewHorizons/lwjgl3ify"),
        Credit("图形", "MobileGL", "LGPL-2.1", "https://github.com/MobileGL-Dev/MobileGL"),
        Credit("图形", "gl4es（NG-GL4ES 上游）", "MIT", "https://github.com/ptitSeb/gl4es"),
        Credit("动态壁纸", "linux-wallpaperengine", "GPLv3", "https://github.com/Almamu/linux-wallpaperengine"),
        Credit("动态壁纸", "mpkg-convert", "MIT", "https://github.com/piaomiaozhishang/mpkg-convert"),
        Credit("动态壁纸", "RePKG", "MIT", "https://github.com/notscuffed/repkg"),
        Credit("动态壁纸", "mpkg_unpack_rs", "MIT", "https://github.com/attcai-cn/mpkg_unpack_rs"),
        Credit("Rust 核心", "jni-rs", "MIT/Apache-2.0", "https://github.com/jni-rs/jni-rs"),
        Credit("Rust 核心", "serde / serde_json", "MIT/Apache-2.0", "https://github.com/serde-rs/serde"),
        Credit("Rust 核心", "ureq", "MIT/Apache-2.0", "https://github.com/algesten/ureq"),
        Credit("Rust 核心", "rustls", "Apache-2.0/ISC", "https://github.com/rustls/rustls"),
        Credit("其他", "ByteHook", "MIT", "https://github.com/bytedance/bytehook"),
        Credit("其他", "Terracotta（联机）", "AGPLv3", "https://github.com/burningtnt/Terracotta"),
        Credit("其他", "Material Components", "Apache-2.0", "https://github.com/material-components/material-components-android"),
        Credit("其他", "Gson", "Apache-2.0", "https://github.com/google/gson"),
        Credit("其他", "lz4-java", "Apache-2.0", "https://github.com/lz4/lz4-java"),
        Credit("其他", "NanoHTTPD", "BSD-3", "https://github.com/NanoHttpd/nanohttpd"),
        Credit("其他", "jsoup", "MIT", "https://github.com/jhy/jsoup"),
        Credit("其他", "BMCLAPI（下载镜像）", "服务", "https://bmclapi2.bangbang93.com"),
        // ===== 下载源与加载器（0.9.210 补充）=====
        Credit("下载源", "Mojang（版本清单/资源/库文件）", "服务", "https://piston-meta.mojang.com"),
        Credit("下载源", "NeoForge 官方镜像（ForgeCDN）", "服务", "https://neoforged.forgecdn.net"),
        Credit("下载源", "NeoForge", "LGPL-2.1", "https://github.com/neoforged/NeoForge"),
        Credit("下载源", "Minecraft Forge", "LGPL-2.1", "https://github.com/MinecraftForge/MinecraftForge"),
        Credit("下载源", "Fabric MC", "Apache-2.0", "https://github.com/FabricMC/fabric"),
        Credit("下载源", "QuiltMC", "Apache-2.0", "https://github.com/QuiltMC/quiltmc"),
        Credit("下载源", "CleanroomMC", "LGPL-2.1", "https://github.com/CleanroomMC/Cleanroom"),
        Credit("下载源", "OptiFine（无公开 API，抓官网页面）", "免费专有", "https://optifine.net"),
        Credit("下载源", "Modrinth API", "服务", "https://api.modrinth.com"),
        Credit("下载源", "CurseForge API（经 mcimirror 代理）", "服务", "https://www.curseforge.com"),
        Credit("下载源", "MCIM / mcimirror（CF+Modrinth 国内代理）", "MIT", "https://github.com/mcmod-info-mirror"),
        Credit("下载源", "Adoptium（JRE 分发）", "GPLv2+CE", "https://api.adoptium.net"),
        Credit("构建", "腾讯云 Maven / Gradle 镜像", "服务", "https://mirrors.cloud.tencent.com"),
    )

    private var creditSel = 0
    private var creditGrowAnim = false

    /**
     * 关于页：左侧致谢名单（主），右侧选中项的许可证与链接（从）。
     */
    /** 首次运行把 assets 里的默认布局释放到 /sdcard/FGL/control/default.json */
    private fun ensureDefaultLayout() {
        runCatching {
            val dir = EditableLayout.DIR.apply { mkdirs() }
            val target = File(dir, "default.json")
            if (target.isFile && target.length() > 100) return
            assets.open("default_layout.json").use { ins ->
                target.outputStream().use { out -> ins.copyTo(out) }
            }
        }
    }

    // ================= 布局编辑器入口（阶段 F） =================

    private var controlEditorView: ControlEditorView? = null

    /** 布局管理页：列表 / 新建 / 导入 / 编辑 */
    private fun settingsLayout(left: LinearLayout, right: LinearLayout) {
        val files = EditableLayout.listLayouts()

        // 左：布局列表
        val listCard = card(this)
        listCard.addView(label(this, "控制布局（${files.size}）", bold = true))
        if (files.isEmpty()) {
            listCard.addView(label(this, "还没有布局。点右边「新建布局」创建，或「导入布局」从文件导入。", C_TEXT_SUB, 11.5f).apply {
                setPadding(0, dp(8), 0, 0)
            })
        }
        files.forEach { f ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(11), dp(6), dp(11))
            }
            row.addView(label(this, f.nameWithoutExtension, C_TEXT, 13f).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(label(this, "编辑", C_TEAL, 12f).apply {
                setPadding(dp(10), dp(4), dp(10), dp(4))
            })
            row.addView(label(this, "分享", C_TEXT_SUB, 12f).apply {
                setPadding(dp(10), dp(4), dp(10), dp(4))
            })
            row.setOnClickListener { openControlEditor(f) }
            row.setOnLongClickListener {
                // U4 修复：系统白底 → FglDialog
                val lm = FglDialog.create(this)
                lm.title(f.nameWithoutExtension)
                lm.listItems(listOf("编辑", "分享", "删除"), onPick = { w ->
                        when (w) {
                            0 -> openControlEditor(f)
                            1 -> shareLayout(f)
                            2 -> {
                                f.delete()
                                toast("已删除")
                                showTab(4)
                            }
                        }
                    })
                lm.show()
                true
            }
            listCard.addView(row)
            listCard.addView(dividerView())
        }
        addCard(left, listCard, 10, 12)

        // 右：操作
        val actCard = card(this)
        actCard.addView(label(this, "操作", bold = true))
        actionRow(actCard, chip("新建布局") { openControlEditor(null) })
        actionRow(actCard, chip("导入布局") { pickLayoutFile() })
        actionRow(actCard, chip("说明") {
            val id = FglDialog.create(this)
            id.title("控制布局说明")
            id.body(
                    "布局文件放在 /sdcard/FGL/control/ 下。\n\n" +
                        "支持两种格式：\n" +
                        "· ZL2 布局（layers / normalButtons）\n" +
                        "· FCL 布局（viewGroups / buttonList），导入时自动转换\n\n" +
                        "编辑方式：拖动控件移动位置，长按或点「设置」编辑属性（坐标/尺寸/按键/样式）。"
                )
            id.buttons("知道了", {}, null, null)
            id.show()
        })
        addCard(right, actCard, 10, 12)

        val tip = card(this)
        tip.addView(label(this, "在游戏内编辑", bold = true))
        tip.addView(label(this,
            "进入游戏后点悬浮球 → 控制中心 → 「编辑控制布局」，可以直接在游戏画面上调整。",
            C_TEXT_SUB, 11.5f
        ))
        addCard(right, tip, 0, 12)
    }

    private fun dividerView(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { setMargins(0, dp(2), 0, dp(2)) }
        setBackgroundColor(Color.argb(22, 255, 255, 255))
    }

    /** 打开布局编辑器（file=null 表示新建） */
    private fun openControlEditor(file: File?) {
        if (controlEditorView != null) return
        val layout = try {
            if (file != null) EditableLayout.load(file) else EditableLayout()
        } catch (e: Exception) {
            toast("打开失败: ${e.message}")
            return
        }
        lateinit var editor: ControlEditorView
        editor = ControlEditorView(this, layout) { saved ->
            (editor.parent as? ViewGroup)?.removeView(editor)
            controlEditorView = null
            if (saved) {
                toast("布局已保存")
                showTab(4)
            }
        }
        controlEditorView = editor
        val host = rootFrame ?: findViewById<FrameLayout>(android.R.id.content)
        host.addView(editor, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** 选择要导入的布局文件 */
    private fun pickLayoutFile() {
        FglFilePicker(this, FglFilePicker.Kind.LAYOUT) { paths ->
            val p = paths.firstOrNull() ?: return@FglFilePicker
            val src = File(p)
            if (!src.isFile) { toast("读不到文件: $p"); return@FglFilePicker }
            // 先校验是不是布局（避免把随便一个 json 塞进去）
            val ok = runCatching { EditableLayout.load(src) }.isSuccess
            if (!ok) {
                toast("不是有效的控制布局（需 ZL2 或 FCL 格式）")
                return@FglFilePicker
            }
            EditableLayout.DIR.mkdirs()
            val dst = File(EditableLayout.DIR, src.name)
            val copied = runCatching { src.copyTo(dst, overwrite = true) }.isSuccess && dst.length() > 0
            if (!copied) { toast("复制失败（检查存储权限）"); return@FglFilePicker }
            toast("已导入: ${dst.name}")
            // 强制回到「布局」分类再刷新
            settingsCat = CatIconView.CATS.indexOfFirst { it.second == "布局" }.coerceAtLeast(9)
            showTab(4)
        }.show()
    }

    /** 分享布局文件 */
    private fun shareLayout(f: File) {
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this, "$packageName.fileprovider", f)
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(i, "分享布局"))
        }.onFailure { toast("分享失败: ${it.message}") }
    }

    private fun settingsAbout(left: LinearLayout, right: LinearLayout) {
        // ===== 下载代理配置 =====
        // NeoForge 的 maven 在国内是 DNS 污染 + IP 阻断，实测十几个镜像都不可用。
        // 这里让用户填代理，只有需要时走代理（不影响其它源的直连速度）。
        val netCard = card(this)
        netCard.addView(label(this, "下载代理（可选）", bold = true))
        val proxyNow = runCatching { FglNative.nativeGetProxy() }.getOrDefault("")
        netCard.addView(label(this,
            if (proxyNow.isBlank()) "未设置 · 直连（手机开全局 VPN 时不需要填）"
            else "当前：$proxyNow",
            if (proxyNow.isBlank()) C_TEXT_SUB else C_TEAL, 11.5f).apply { setPadding(dp(2), dp(4), 0, dp(6)) })
        netCard.addView(label(this,
            "用于 NeoForge 等国内被墙的源。填法：127.0.0.1:7890（手机本地梯子）或 192.168.x.x:7890（电脑梯子共享）。留空=不用代理。",
            C_TEXT_DIM, 10.5f))
        netCard.addView(dlActionBtn("设置代理") {
            val d = FglDialog.create(this)
            d.title("下载代理")
            d.input(proxyNow, "host:port，留空=不用代理") { v ->
                val r = runCatching { FglNative.nativeSetProxy(v.trim()) }.getOrDefault("ERR")
                // 持久化，重启后仍生效
                SafeIO.writeTextSafe(File(filesDir, "download_proxy.txt"), v.trim())
                toast(if (v.isBlank()) "已关闭代理" else "代理已设为 $v")
                if (settingsCat >= 0) showSettingsPage()
            }
            d.show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(8), 0, 0) }
        })
        addCard(right, netCard, 12, 12)

        val ver = card(this)
        ver.addView(label(this, "关于", bold = true))
        // 版本号改为动态读取（原来写死 "v7.0"，导致升级后界面版本号永远不变）
        val vName = runCatching { BuildConfig.VERSION_NAME }.getOrDefault("?")
        val vCode = runCatching { BuildConfig.VERSION_CODE }.getOrDefault(0)
        ver.addView(label(this, "FusionGL Shell v$vName ($vCode) · Rust 核心 + FGL UI\n渲染器 FusionGL",
            C_TEXT_DIM, 11.5f))
        addCard(right, ver, 12, 12)

        // 左：名单
        val listCard = card(this)
        listCard.addView(label(this, "开源致谢（${CREDITS.size} 项）", bold = true))
        var lastGroup = ""
        CREDITS.forEachIndexed { idx, c ->
            if (c.group != lastGroup) {
                lastGroup = c.group
                listCard.addView(label(this, c.group, C_TEXT_SUB, 11f).apply {
                    setPadding(dp(2), dp(10), 0, dp(2))
                })
            }
            val isSel = idx == creditSel
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(10), dp(6), dp(10))
                if (isSel) background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(Color.argb(40, 79, 195, 247))
                }
                isClickable = true
                setOnClickListener {
                    if (creditSel != idx) {
                        creditSel = idx
                        creditGrowAnim = true
                        showTab(4)
                    }
                }
            }
            row.addView(label(this, c.name, if (isSel) C_TEAL_LIGHT else C_TEXT, 13f),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(label(this, c.license, C_TEXT_DIM, 10.5f))
            listCard.addView(row)
            addDivider(listCard)
        }
        addCard(left, listCard, 12, 12)

        // 右：选中项详情
        val sel = CREDITS.getOrNull(creditSel) ?: CREDITS[0]
        val detail = card(this)
        detail.addView(label(this, sel.name, bold = true))
        detail.addView(label(this, sel.group + " · " + sel.license, C_TEXT_SUB, 11.5f))
        addDivider(detail)
        detail.addView(label(this, sel.url, C_TEAL_LIGHT, 11.5f).apply {
            setPadding(dp(2), dp(8), dp(2), dp(8))
            setTextIsSelectable(true)
        })
        actionRow(detail, smallButton("打开链接") {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(sel.url)))
            }.onFailure { toast("没有可用的浏览器") }
        })
        actionRow(detail, smallButton("复制链接") {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("url", sel.url))
            toast("链接已复制")
        })
        addCard(right, detail, 12, 12)

        // 选中条目后：详情从黄金分割线处向右展开（pivot 在左边缘）
        if (creditGrowAnim) {
            creditGrowAnim = false
            detail.pivotX = 0f
            detail.pivotY = 0f
            detail.scaleX = 0.02f
            detail.alpha = 0f
            detail.animate()
                .scaleX(1f)
                .alpha(1f)
                .setDuration(560L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
                .start()
        }
    }

    private fun showCreditsDialog() {
        data class Item(val name: String, val license: String, val url: String)
        data class Group(val title: String, val items: List<Item>)

        val groups = listOf(
            Group("启动栈", listOf(
                Item("PojavLauncher", "GPLv3", "https://github.com/PojavLauncherTeam/PojavLauncher"),
                Item("Fold Craft Launcher (FCL)", "GPLv3", "https://github.com/FCL-Team/FoldCraftLauncher"),
                Item("Hello Minecraft! Launcher (HMCL)", "GPLv3", "https://github.com/HMCL-dev/HMCL"),
                Item("Zalith Launcher 2（行为对齐参考，未复制代码）", "GPLv3", "https://github.com/ZalithLauncher/ZalithLauncher2"),
                Item("Amethyst-Android（SDL 集成参考）", "GPLv3", "https://github.com/AngelAuraMC/Amethyst-Android"),
                Item("SDL (Simple DirectMedia Layer)", "zlib", "https://github.com/libsdl-org/SDL"),
            )),
            Group("Java 运行时", listOf(
                Item("OpenJDK 8u (8u512-b09)", "GPLv2+CE", "https://github.com/openjdk/jdk8u"),
                Item("HomuHomu833/jdk-custom（Android aarch64 补丁集）", "GPLv2", "https://github.com/HomuHomu833/jdk-custom"),
                Item("Caciocavallo（Android AWT 替代）", "GPLv2", "https://github.com/openjdk/caciocavallo"),
                Item("authlib-injector（外置登录）", "AGPLv3", "https://github.com/yushijinhun/authlib-injector"),
            )),
            Group("图形", listOf(
                Item("LWJGL 3", "BSD-3", "https://github.com/LWJGL/lwjgl3"),
                Item("LWJGLX（LWJGL2 → 3 兼容层）", "BSD-3", "https://github.com/LWJGLX/LWJGLX"),
                Item("lwjgl3ify（GTNH 现代 LWJGL）", "LGPL-2.1", "https://github.com/GTNewHorizons/lwjgl3ify"),
                Item("MobileGL", "LGPL-2.1", "https://github.com/MobileGL-Dev/MobileGL"),
                Item("gl4es（NG-GL4ES 上游）", "MIT", "https://github.com/ptitSeb/gl4es"),
            )),
            Group("动态壁纸（.mpkg）", listOf(
                Item("linux-wallpaperengine（tex 格式与场景结构参考）", "GPLv3", "https://github.com/Almamu/linux-wallpaperengine"),
                Item("mpkg-convert（ETC2_EAC 格式判定参考）", "MIT", "https://github.com/piaomiaozhishang/mpkg-convert"),
                Item("RePKG（.tex 格式枚举参考）", "MIT", "https://github.com/notscuffed/repkg"),
                Item("mpkg_unpack_rs（mpkg 容器结构参考）", "MIT", "https://github.com/attcai-cn/mpkg_unpack_rs"),
            )),
            Group("Rust 核心", listOf(
                Item("jni-rs", "MIT/Apache-2.0", "https://github.com/jni-rs/jni-rs"),
                Item("serde / serde_json", "MIT/Apache-2.0", "https://github.com/serde-rs/serde"),
                Item("ureq", "MIT/Apache-2.0", "https://github.com/algesten/ureq"),
                Item("rustls", "Apache-2.0/ISC", "https://github.com/rustls/rustls"),
            )),
            Group("其他", listOf(
                Item("ByteHook", "MIT", "https://github.com/bytedance/bytehook"),
                Item("Terracotta（联机）", "AGPLv3", "https://github.com/burningtnt/Terracotta"),
                Item("Material Components for Android", "Apache-2.0", "https://github.com/material-components/material-components-android"),
                Item("BMCLAPI（下载镜像）", "服务", "https://bmclapi2.bangbang93.com"),
            )),
        )

        val shell = FglDialog.create(this)
        shell.title("开源致谢")
        shell.body("本项目站在这些开源工作的肩膀上。点击任意条目可打开项目主页。")

        val scroll = android.widget.ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val ctx = shell.content.context
        val density = resources.displayMetrics.density

        for (g in groups) {
            list.addView(TextView(ctx).apply {
                text = g.title
                textSize = 12.5f
                setTextColor(Color.parseColor(C_TEAL))
                setPadding(0, (12 * density).toInt(), 0, (4 * density).toInt())
            })
            for (item in g.items) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, (7 * density).toInt(), 0, (7 * density).toInt())
                    isClickable = true
                    setOnClickListener {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(item.url)))
                        }.onFailure { toast("没有可用的浏览器") }
                    }
                }
                row.addView(TextView(ctx).apply {
                    text = item.name
                    textSize = 13.5f
                    setTextColor(Color.parseColor(C_TEXT))
                })
                row.addView(TextView(ctx).apply {
                    text = "${item.license} · ${item.url}"
                    textSize = 10.5f
                    setTextColor(Color.parseColor("#7FA0B8"))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                list.addView(row)
            }
        }
        scroll.addView(list)
        shell.content.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, (320 * density).toInt()
        ))
        shell.buttons(primary = "关闭", onPrimary = { shell.dismiss() }, secondary = null)
        shell.show()
    }

    /** 弹窗背景样式选择（纯色 / 毛玻璃 / 自定义图片） */
    private fun showDialogBgDialog() {
        val modes = FglDialog.MODES
        val shell = FglDialog.create(this)
        shell.title("弹窗背景")
        shell.body("当前：" + (FglDialog.MODE_NAMES[FglDialog.mode()] ?: "纯色"))
        val ctx = shell.content.context
        modes.forEach { m ->
            shell.content.addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = FglDialog.MODE_NAMES[m]
                textSize = 14f
                isAllCaps = false
                setOnClickListener {
                    if (m == FglDialog.MODE_CUSTOM) {
                        pickDialogBgImage()
                    } else {
                        FglDialog.save(m)
                        toast("已切换到 ${FglDialog.MODE_NAMES[m]}")
                    }
                    shell.dismiss()
                }
            })
        }
        shell.buttons(primary = "关闭", onPrimary = { shell.dismiss() }, secondary = null)
        shell.show()
    }

    private fun pickDialogBgImage() {
        FglFilePicker(this, FglFilePicker.Kind.BACKGROUND) { paths ->
            val p = paths.firstOrNull() ?: return@FglFilePicker
            val saved = FglDialog.importBackgroundPath(this, p)
            if (saved == null) toast("图片导入失败") else {
                FglDialog.save(FglDialog.MODE_CUSTOM, saved)
                toast("已设置为自定义背景")
            }
        }.show()
    }

    // ============ 日志查看器 ============

    private fun showLogViewer() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        val logText = TextView(this).apply {
            textSize = 10f
            setTextColor(Color.parseColor(C_TEXT_SUB))
            typeface = Typeface.MONOSPACE
        }
        box.addView(ScrollView(this).apply {
            addView(logText)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        })
        var running = true
        Thread {
            val logFile = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher/game-log/latestlog.txt")
            var lastLen = 0L
            while (running) {
                try {
                    if (logFile.isFile && logFile.length() > lastLen) {
                        val text = logFile.readText()
                        lastLen = logFile.length()
                        runOnUiThread { logText.text = text.takeLast(8000) }
                    }
                    Thread.sleep(500)
                } catch (_: Exception) { break }
            }
        }.start()
        val d = FglDialog.create(this); d.title("游戏日志（实时）"); d.customHeight(box, dp(420))
        d.buttons("关闭", { running = false }, null, null)
        d.dialog.setOnDismissListener { running = false }
        d.show()
    }

    // ============ 启动 ============

    /**
     * 点"开始游戏"→ 立刻弹检查弹窗（胶囊进度条）→ 后台检查+修复 →
     * 没问题自动进游戏；有问题修复完弹"修复完成"确认再进。
     */
    private fun confirmLaunch(inst: McInstance) {
        // 防连点：连点"开始游戏"会弹多个检查窗并重复启动
        if (!allowClick("launch_${inst.name}", 1500L)) return
        val dens = resources.displayMetrics.density
        fun dp(v: Int) = (v * dens).toInt()

        // ===== 检查弹窗（ZL2 风格：步骤 + 胶囊进度条）=====
        val steps = listOf("检查模组", "检查游戏库", "检查资源", "启动游戏")
        val stepBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        val stepViews = mutableListOf<Pair<TextView, PillProgressBar>>()
        steps.forEachIndexed { i, name ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val icon = TextView(this).apply {
                text = "○"; textSize = 15f; setTextColor(Color.parseColor(C_TEXT_DIM)); setPadding(0, 0, dp(10), 0)
            }
            val title = TextView(this).apply {
                text = name; textSize = 14f; setTextColor(Color.parseColor(C_TEXT_SUB))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            head.addView(icon); head.addView(title)
            row.addView(head)
            val bar = PillProgressBar(this).apply {
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(-1, dp(16)).apply { topMargin = dp(8) }
            }
            row.addView(bar)
            stepBox.addView(row)
            stepViews.add(icon to bar)
        }
        val checkDlg = FglDialog.create(this)
        checkDlg.title("启动游戏")
        checkDlg.custom(stepBox)
        checkDlg.dialog.setCancelable(false)
        checkDlg.dialog.setCanceledOnTouchOutside(false)
        checkDlg.show()

        val h = android.os.Handler(android.os.Looper.getMainLooper())
        fun setStep(idx: Int, pct: Int, msg: String = "") {
            h.post {
                stepViews.forEachIndexed { i, (icon, bar) ->
                    when {
                        i < idx -> { icon.text = "✓"; icon.setTextColor(Color.parseColor(C_TEAL)); bar.visibility = View.GONE }
                        i == idx -> {
                            icon.text = "▶"; icon.setTextColor(Color.parseColor(C_TEAL))
                            bar.visibility = View.VISIBLE; bar.progress = pct; bar.label = if (msg.isBlank()) "$pct%" else msg
                        }
                        else -> { icon.text = "○"; bar.visibility = View.GONE }
                    }
                }
            }
        }

        Thread {
            var hadProblem = false
            var detail = ""
            runCatching {
                setStep(0, 30, "检查组件…")
                runCatching { ComponentInstaller.installCacio(this@LauncherActivity) }
                runCatching { ComponentInstaller.installLwjgl(this@LauncherActivity, "3.3.3") }
                runCatching { ComponentInstaller.installLwjgl(this@LauncherActivity, "3.4.1") }
                // JRE 必须在预检之前装好：否则 Cleanroom 的 jre25v2 从未被安装，
                // 预检会误报"运行时未安装"。用统一入口保证与启动/预检判定一致。
                val jreForCheck = RuntimeInstaller.pickForLaunch(this@LauncherActivity, inst.dir)
                val jreReady = RuntimeInstaller.install(this@LauncherActivity, jreForCheck) { msg ->
                    h.post { stepViews.firstOrNull()?.first?.text = msg }
                }
                if (jreReady == null) {
                    setStep(0, 50, "JRE $jreForCheck 解压失败")
                } else {
                    RuntimeInstaller.installJreNativeLibs(this@LauncherActivity, jreReady.dir)
                }
                runCatching { FglNative.nativeRepairJarLocal("${gameRoot.absolutePath}|${inst.name}") }
                setStep(0, 100)

                setStep(1, 30, "启动前审计…")
                // 统一审计：按加载器类型隔离，只有 Cleanroom 跑兼容性修正
                val kind = LoaderDetector.detect(inst.dir)
                val audit = runCatching { LaunchAudit.audit(gameRoot, inst.dir, kind) }
                    .getOrDefault(AuditResult())
                if (audit.changed) {
                    hadProblem = true
                    detail = audit.messages.joinToString("\n")
                }

                setStep(2, 60, "检查资源…")
                val report = runCatching { LaunchPreflight.check(this@LauncherActivity, inst.dir, inst.name) }
                    .getOrDefault(LaunchPreflight.Report())
                setStep(2, 100)
                if (!report.ok) {
                    hadProblem = true
                    detail = (detail + "\n").trim() + report.critical.joinToString("\n")
                }

                setStep(3, 100, "准备完成")
            }.onFailure { e ->
                hadProblem = true
                detail = "检查异常: ${e.message}"
            }

            h.post {
                checkDlg.dialog.dismiss()
                if (hadProblem) {
                    // 检查发现问题 → 弹确认再进游戏
                    val d = FglDialog.create(this@LauncherActivity)
                    d.title("启动前检查")
                    d.body("发现以下问题：" + (if (detail.isNotBlank()) "\n$detail" else "") + "\n\n点击下方进入游戏。")
                    d.buttons("进入游戏", { doLaunch(inst) }, "取消", null)
                    d.dialog.setCancelable(false)
                    d.show()
                } else {
                    // 没问题 → 自动进入游戏
                    doLaunch(inst)
                }
            }
        }.start()
    }

    private fun showLaunchDialog(inst: McInstance, report: LaunchPreflight.Report) {
        // 不再在 UI 线程做全盘 jar 扫描（之前每次启动 walkTopDown 几百个 jar，
        // 是"点启动半天才弹窗"的主因）。损坏 jar 由后台 LaunchAudit/Rust 修复。
        val detail = buildString {
            append(LaunchPreflight.summary(report))
            append("\n\n账号: ").append(currentAccountName())
            append("\n渲染器: FusionGL")
            if (!report.ok) append("\n\n详细清单: Download/FusionGL-Launcher/preflight-${inst.name}.txt")
        }
        val d = FglDialog.create(this)
        d.title(if (report.ok) "启动 ${inst.name}" else "启动前检查")
        d.body(detail)
        if (report.canLaunch) {
            d.buttons(if (report.ok) "启动" else "仍要启动", { doLaunch(inst) }, "取消", null)
        } else {
            // 缺必需文件：自动补齐（Rust 下载缺的文件）
            d.buttons("自动修复", { d.dismiss(); autoRepairFiles(inst) }, "取消", null)
        }
        d.show()
    }

    /** 自动补齐缺失的游戏文件：版本JAR + Cacio + LWJGL + JRE（后台执行，进度显示） */
    private fun autoRepairFiles(inst: McInstance) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10)) }
        val status = label(this, "正在检查并补齐缺失文件…", C_TEXT_SUB, 13f)
        box.addView(status)
        val d = FglDialog.create(this); d.title("修复游戏文件"); d.custom(box)
        d.buttons("后台进行", { d.dismiss() }, null, null)
        d.show()
        Thread {
            val results = mutableListOf<String>()
            // 1) 版本 JAR（从继承链复制原版 jar）
            runCatching { FglNative.nativeRepairJar("${gameRoot.absolutePath}|${inst.name}") }
                .getOrDefault("ERROR|异常").let { results.add("版本JAR: $it") }
            // 2) 解压 APK 内置的 Cacio + LWJGL（这些资源本来只在游戏进程解压，
            //    导致启动前检查时缺失 → 死锁；这里在主进程提前解压）
            ComponentInstaller.installAll(this@LauncherActivity) { msg ->
                runOnUiThread { status.text = msg }
            }.onSuccess { results.add("内置组件: 已解压 Cacio + LWJGL 3.3.3/3.4.1") }
             .onFailure { results.add("内置组件失败: ${it.message}") }
            // 3) JRE：从 APK 内置 tar 解压（用统一入口，Cleanroom 锁 jre25v2）
            val jreName = RuntimeInstaller.pickForLaunch(this@LauncherActivity, inst.dir)
            val jre = RuntimeInstaller.install(this@LauncherActivity, jreName) { msg ->
                runOnUiThread { status.text = msg }
            }
            results.add("JRE: ${if (jre != null) "$jreName 已就绪" else "缺失（请重装 APK）"}")
            // 4) 补齐游戏资源（assets + libraries，按 sha1 校验缺/坏才下）
            runOnUiThread { status.text = "正在补齐游戏资源（assets + libraries）…" }
            val res2 = runCatching { FglNative.nativeRepairGameFiles("${gameRoot.absolutePath}|${inst.name}") }
                .getOrDefault("ERROR|异常")
            results.add("游戏资源: $res2")
            runOnUiThread {
                status.text = results.joinToString("\n")
                toast("修复完成，请重新进入启动检查")
            }
        }.start()
    }

    private fun currentAccountName(): String {
        val acc = runCatching { FglNative.nativeGetCurrentAccount(gameRoot.absolutePath) }.getOrNull()
        return if (acc != null && acc != "null") JSONObject(acc).optString("username") else "FusionGL"
    }

    private fun doLaunch(inst: McInstance) {
        val intent = Intent(this, GameActivity::class.java)
        // 只传基础字段（String），不传 Serializable 对象、也不让 GameActivity 重扫。
        // 1) McInstance 含 File 字段，跨进程 Serializable 传输会触发
        //    "BadParcelableException: Parcel data not fully consumed"；
        // 2) 重扫 /sdcard 在 onCreate(UI 线程) 要数秒 → ANR → Activity 被销毁。
        // 直接传路径+元数据，GameActivity 侧零 IO 重建对象。
        intent.putExtra("instDir", inst.dir.absolutePath)
        intent.putExtra("instName", inst.name)
        intent.putExtra("instVersion", inst.versionName)
        intent.putExtra("instSource", inst.source)
        launchingGame = true
        startActivity(intent)
    }

    // ============ 工具 ============

    private fun toast(msg: String) = FglToast.show(this, msg)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun requestStorage() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            if (!android.os.Environment.isExternalStorageManager()) {
                runCatching {
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        android.net.Uri.parse("package:$packageName")))
                }
            }
        }
    }

    private fun startLogcatCapture() {
        Thread {
            runCatching {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher")
                dir.mkdirs()
                val f = File(dir, "live-logcat.txt")
                f.writeText("")
                val p = Runtime.getRuntime().exec(arrayOf("logcat", "-v", "threadtime"))
                p.inputStream.use { input ->
                    java.io.FileWriter(f, true).use { w ->
                        val buf = ByteArray(8192)
                        var n: Int
                        while (input.read(buf).also { n = it } > 0) {
                            w.write(String(buf, 0, n, Charsets.UTF_8)); w.flush()
                        }
                    }
                }
            }
        }.start()
    }

    private fun dumpLogcat(name: String): File? {
        return runCatching {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FusionGL-Launcher")
            dir.mkdirs()
            val f = File(dir, name)
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "threadtime"))
            p.inputStream.use { input -> java.io.FileWriter(f).use { w ->
                val buf = ByteArray(8192); var n: Int; var count = 0
                while (input.read(buf).also { n = it } > 0 && count < 200000) { w.write(String(buf, 0, n, Charsets.UTF_8)); count += n }
            } }
            p.destroy()
            f
        }.getOrNull()
    }
}
