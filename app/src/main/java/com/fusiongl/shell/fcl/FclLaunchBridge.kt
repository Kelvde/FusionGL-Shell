package com.fusiongl.shell.fcl

import android.content.Context
import com.mio.JavaManager
import com.mio.data.Renderer
import com.tungsten.fclauncher.FCLauncher
import com.tungsten.fclauncher.bridge.FCLBridge
import com.tungsten.fclauncher.utils.FCLPath
import com.tungsten.fclcore.auth.AuthInfo
import com.tungsten.fclcore.game.JavaVersion
import com.tungsten.fclcore.game.LaunchOptions
import com.tungsten.fclcore.game.Version
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * FCL 启动栈接入层。
 *
 * 把 GameActivity 已经准备好的路径 / JRE / 渲染器 / 账号喂给 FCL 的
 * DefaultLauncher，拿回完整 argv，交给既有的 native 链执行。
 *
 * 与旧 LaunchSpec/LaunchArgsBridge 的区别：参数组装完全由 FCL 的
 * DefaultLauncher.generateCommandLine() 完成（含 cacio、LWJGL、占位符、
 * lwjgl3ify 补丁），我们只负责准备环境。
 */
object FclLaunchBridge {

    data class Plan(
        val args: Array<String>,
        val libraryPath: String,
        val env: Map<String, String>,
        val versionId: String,
        val mainClass: String
    )

    /** 把 FCL 的全局路径常量指向我们的目录（幂等） */
    fun setupPaths(
        context: Context,
        gameRoot: File,
        logDir: File,
        lwjglDir: File,
        componentsDir: File,
        enableMioLibPatcher: Boolean = true
    ) {
        FCLPath.ROOT_DIR = gameRoot.absolutePath
        FCLPath.JAVA_PATH = File(context.filesDir, "runtime").absolutePath
        FCLPath.CACHE_DIR = context.cacheDir.absolutePath
        FCLPath.LOG_DIR = logDir.absolutePath
        FCLPath.RUNTIME_DIR = componentsDir.absolutePath
        FCLPath.LWJGL_DIR = lwjglDir.absolutePath
        FCLPath.CACIOCAVALLO_17_DIR = File(componentsDir, "caciocavallo17").absolutePath
        FCLPath.CACIOCAVALLO_8_DIR = File(componentsDir, "caciocavallo8").absolutePath
        FCLPath.LIB_PATCHER_PATH = File(componentsDir, "launcher/MioLibPatcher.jar").absolutePath
        // ZL2 金标准：GTNH 需要 MioLibPatcher agent。isEnabled() 要求 options 非空，
        // 这里传一个空串元素让 DefaultLauncher 生成 -javaagent:$LIB_PATCHER_PATH（无附加参数）。
        // Cleanroom/Foundation 自带反混淆 transformer 链，MioLibPatcher 抢在前面会破坏
        // Mixin refmap 匹配（Scanned 0 targets / NoClassDefFoundError）。
        com.mio.plugin.MioLibPatcherManager.configure(
            enableMioLibPatcher, listOf("-Dfgl.mio.enabled=true")
        )
        FCLPath.MIO_LAUNCH_WRAPPER = File(componentsDir, "launcher/MioLaunchWrapper.jar").absolutePath
        logDir.mkdirs()

        // auto 选择器交给 Kotlin 侧（RuntimeInstaller 已算好），这里只保证不会递归
        JavaManager.setResolver { v -> suggestJavaVersion(context, v) }
    }

    /** 根据版本 JSON 的 javaVersion.majorVersion 推荐一个 JavaVersion（仅 auto 时使用） */
    private fun suggestJavaVersion(context: Context, version: Version?): JavaVersion? {
        val major = version?.javaVersion?.majorVersion ?: 8
        val name = when {
            major >= 21 -> "jre21"
            major >= 17 -> "jre17"
            else -> "jre8"
        }
        if (!File(File(context.filesDir, "runtime"), name).isDirectory) return null
        return JavaVersion(false, if (major >= 17) "17" else "1.8", name)
    }

    /**
     * 用 FCL 的 DefaultLauncher 生成启动计划。
     *
     * @param jreName  JRE 目录名（filesDir/runtime 下），例如 jre17
     * @param javaMajor 真实主版本（jre17 -> 17），决定 cacio 走 java8 还是 17 分支
     */
    fun build(
        context: Context,
        gameRoot: File,
        versionId: String,
        jreName: String,
        javaMajor: Int,
        renderer: Renderer,
        width: Int,
        height: Int,
        minMemoryMb: Int,
        maxMemoryMb: Int,
        lwjglVer: String,
        accountName: String,
        accountUuid: String,
        accessToken: String,
        extraJvmArgs: MutableList<String>,
        libraryPath: String
    ): Plan {
        val repo = FglGameRepository(gameRoot)

        // 1) 读版本 + 展开继承
        val resolved: Version = repo.getResolvedVersion(versionId)
        val ref = AtomicReference(resolved)


        // 3) 照搬 FCL generateOptionsTxt：禁用 splash + fmlearlywindow。
        // FCL 只对 MC 26.3+ 关 earlyWindowControl；但我们的渲染器（FusionGL 插件）
        // 在 fmlearlywindow 的 EGL surface 切换时卡死（1.20.1 实测卡在
        // "Switching to new native surface"，CPU 0% 等待）。所以对所有版本强制关闭，
        // 让渲染直接走 MobileGL Vulkan（GregTech 的 fml.toml 就是 earlyWindowControl=false）。
        val runDir0 = repo.getRunDirectory(versionId)
        val configFolder0 = File(runDir0, "config")
        configFolder0.mkdirs()
        // 关闭 splash：先恢复稳定（黑屏/闪退排查期间不再叠加动画变量）。
        runCatching { File(configFolder0, "splash.properties").writeText("enabled=false") }
        val fmlToml0 = File(configFolder0, "fml.toml")
        if (fmlToml0.isFile) {
            val keep = fmlToml0.readLines().filter { !it.trim().startsWith("earlyWindowControl") }
            runCatching { fmlToml0.writeText("earlyWindowControl = false\n" + keep.joinToString("\n")) }
        } else {
            runCatching { fmlToml0.writeText("earlyWindowControl = false\n") }
        }

        // 3) 照搬 FCL LauncherHelper.launch0：LibFilter 过滤/替换不兼容库。
        // 旧版 asm 4.x 解析不了 Java 17 class、旧 jna 在 Android 崩溃、oshi 6.2 异常——
        // FCL 全部替换成兼容版本。我们之前没调这一步，这就是照搬漏掉的关键。
        val version = com.tungsten.fclcore.util.LibFilter.filter(ref.get(), false)
        ref.set(version)

        // 4) 从 libraries 提取 jnaVersion / lwjglVersion（FCL prepareLaunch 的逻辑）
        var jnaVersion: String? = null
        var lwjglVersion: String? = null
        var lwjglMax: com.tungsten.fclcore.util.versioning.VersionNumber? = null
        for (lib in version.libraries) {
            val name = lib.name
            if (name.startsWith("net.java.dev.jna:jna:")) {
                jnaVersion = lib.version
            } else if (name.startsWith("org.lwjgl.lwjgl:lwjgl:") || name.startsWith("org.lwjgl:lwjgl:")) {
                val cur = com.tungsten.fclcore.util.versioning.VersionNumber.asVersion(lib.version)
                if (lwjglMax == null || cur > lwjglMax) { lwjglMax = cur; lwjglVersion = lib.version }
            }
        }
        if (!jnaVersion.isNullOrEmpty()) {
        }

        // 3) 账号
        val uuid = runCatching { UUID.fromString(accountUuid) }
            .getOrElse { UUID.nameUUIDFromBytes("OfflinePlayer:$accountName".toByteArray()) }
        val auth = AuthInfo(accountName, uuid, accessToken, "{}")

        // 4) 启动选项
        val javaVersion = JavaVersion(false, if (javaMajor >= 17) javaMajor.toString() else "1.8", jreName)
        val options = LaunchOptions.Builder()
            .setGameDir(repo.getRunDirectory(versionId))
            .setJava(javaVersion)
            .setVersionName(versionId)
            .setVersionType("release")
            .setProfileName(accountName)
            .setJavaArguments(extraJvmArgs)
            .setMinMemory(minMemoryMb)
            .setMaxMemory(maxMemoryMb)
            .setWidth(width)
            .setHeight(height)
            .setRenderer(renderer)
            .setDebugLog(false)
            .create()

        // 5) LD_LIBRARY_PATH 由 GameActivity 算好（含 JRE lib/jli/server、系统库、natives）

        // 6) 组装
        val launcher = FglDefaultLauncher(context, repo, version, auth, options)
        launcher.setLwjglVersion(lwjglVer)
        val bridge: FCLBridge = launcher.launch()
        // FCL 原版在 thread 里异步跑 setEnv/setupJavaRuntime/setupGraphic/chdir。
        // 必须等它跑完，GameActivity 才能安全调 launchJVM（否则 env 还没设好）。

        // 7) 完整 env —— 对齐 FCL FCLauncher.setEnv()/addModLoaderEnv()/addCommonEnv()。
        // 这是之前一直漏掉的启动层：ZL2 日志里这些变量全都有，我们一个都没设。
        val fullEnv = HashMap(bridge.env)
        val ai = context.applicationInfo
        fullEnv["JAVA_HOME"] = File(context.filesDir, "runtime/$jreName").absolutePath
        fullEnv["FCL_NATIVEDIR"] = ai.nativeLibraryDir ?: ""
        fullEnv["POJAV_NATIVEDIR"] = ai.nativeLibraryDir ?: ""
        fullEnv["TMPDIR"] = context.cacheDir.absolutePath
        fullEnv["PATH"] = File(context.filesDir, "runtime/$jreName/bin").absolutePath + ":" +
            (System.getenv("PATH") ?: "/system/bin:/system/xbin:/vendor/bin")
        fullEnv["FORCE_VSYNC"] = "false"
        fullEnv["ALSOFT_DRIVERS"] = "opensl"
        fullEnv["MOD_ANDROID_RUNTIME"] = context.getDir("runtime_mod", 0).absolutePath
        // mod loader 标识：FML 依此决定加载路径（ZL2 日志 INST_FORGE=1）
        val libNames = version.libraries.joinToString(" ") { it.name.lowercase() }
        if (libNames.contains("net.minecraftforge") || libNames.contains("minecraftforge")) fullEnv["INST_FORGE"] = "1"
        if (libNames.contains("neoforge")) fullEnv["INST_NEOFORGE"] = "1"
        if (libNames.contains("fabric-loader")) fullEnv["INST_FABRIC"] = "1"
        if (libNames.contains("quilt-loader")) fullEnv["INST_QUILT"] = "1"
        if (libNames.contains("optifine") || libNames.contains("opti_fine")) fullEnv["INST_OPTIFINE"] = "1"
        if (libNames.contains("liteloader")) fullEnv["INST_LITELOADER"] = "1"
        // lwjgl3ify 实例的 XDG 数据目录（ZL2 日志有 XDG_DATA_HOME）
        if (File(repo.getRunDirectory(versionId), "mods").listFiles()
                ?.any { it.name.startsWith("lwjgl3ify") } == true) {
            val xdg = File(repo.getRunDirectory(versionId), ".local/share")
            xdg.mkdirs()
            fullEnv["XDG_DATA_HOME"] = xdg.absolutePath
        }
        // ART VM 引用（供游戏 JVM 侧 native attach 回安卓）
        fullEnv["DALVIK_JAVAVM"] = runCatching { com.fusiongl.shell.bridge.FglBridge.getJavaVMPointer().toString() }.getOrDefault("0")
        fullEnv["DALVIK_APPLICATION"] = runCatching {
            com.fusiongl.shell.bridge.FglBridge.jObjectToString(context.applicationContext) ?: "0"
        }.getOrDefault("0")

        return Plan(
            args = bridge.args,
            libraryPath = bridge.libraryPath,
            env = fullEnv,
            versionId = versionId,
            mainClass = version.mainClass ?: ""
        )
    }
}
