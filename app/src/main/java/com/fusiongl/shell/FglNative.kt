package com.fusiongl.shell

/** Rust 核心层 JNI 桥接（libfgl_core.so）——全功能层入口 */
object FglNative {
    init { System.loadLibrary("fgl_core") }

    /**
     * 启动前文件预检（Rust 核心）。
     * 输入：instDir|instName|filesDir|jreName|javaMajor|gameRoot
     * 返回：JSON {ok,canLaunch,critical[],warn[],lines[]}；失败时 "ERROR|原因"
     */
    external fun nativePreflight(input: String): String

    /** 从后台切回前台后重绑 EGL 窗口（否则画面全黑） */
    /**
     * 重绑 EGL 窗口。注意：这个 native 方法实现在 libpojavexec.so（不是本文件的
     * fgl_core），由 GameActivity 在 surface 重建后调用，那里已 loadLibrary("pojavexec")。
     * 从 FglNative 调用会 UnsatisfiedLinkError（它只加载了 fgl_core）。
     */
    external fun nativeRebindSurface()
    external fun nativeRepairJar(input: String): String
    external fun nativeRepairJarLocal(input: String): String
    external fun nativeRepairCacio(filesDir: String): String
    external fun nativeRepairGameFiles(input: String): String

    /** 修复损坏的 jar（扫描 libraries，非PK开头按Maven重下）: gameRoot */
    external fun nativeRepairCorruptJars(input: String): String

    /** 补齐包内自带mod: zip路径|实例mods目录 */
    external fun nativeRestorePackMods(input: String): String

    /** Rust 扫描 /sdcard 实例，返回 "名称|路径|来源\n..." */
    external fun nativeScanInstances(): String

    /**
     * Rust 组装启动参数。
     * 输入：版本目录|游戏根|LWJGL目录(可空)|渲染器so(可空)|natives目录|optionsJSON(可空)
     * 返回：换行分隔的参数数组；首行 ERROR: 表示失败
     */
    external fun nativeBuildLaunchArgs(input: String): String

    /**
     * Rust 生成启动计划（ENV/DLOPEN/ARG 行文本）。
     * 输入: jre_root|lib_dir|server_dir|jli_dir|game_root|natives|renderer_dir|cache_dir|width|height
     */
    external fun nativePlanLaunch(input: String): String

    // ===== 下载/安装 =====
    external fun nativeSetDownloadSource(source: Int)
    external fun nativeDownloadSources(): String
    external fun nativeVersionManifest(): String
    external fun nativeInstallVanilla(input: String): String          // gameRoot|versionId
    external fun nativeResolveVersion(input: String): String          // gameRoot|versionId
    external fun nativeDownloadAssets(input: String): String          // gameRoot|assetId
    external fun nativeInstallFabricLike(input: String): String       // gameRoot|mc|loaderVer|fabric|quilt
    external fun nativeInstallForge(input: String): String            // gameRoot|mc|forgeVer
    external fun nativeInstallNeoForge(input: String): String         // gameRoot|mc|neoVer
    external fun nativeInstallOptiFine(input: String): String         // gameRoot|mc|edition|patch
    // 下载代理（绕过 NeoForge 等被墙源）
    external fun nativeSetProxy(input: String): String
    external fun nativeGetProxy(): String

    external fun nativeLoaderVersions(input: String): String          // kind|mc
    external fun nativeInstallModpack(input: String): String          // zip|gameRoot|packName|progressFile
    external fun nativeSearchModrinth(input: String): String          // query|type|limit
    external fun nativeSearchAdvanced(input: String): String          // query|type|version|loader|offset|limit
    external fun nativeModrinthProject(projectId: String): String
    // CurseForge（走 mcimirror 代理，官方 API 需 key）
    external fun nativeCurseForgeSearch(input: String): String
    external fun nativeCurseForgeProject(input: String): String
    external fun nativeCurseForgeVersions(input: String): String

    external fun nativeModrinthVersions(input: String): String        // projectId|loader|mc
    external fun nativeDownloadModrinthFile(input: String): String

    /** 夸克网盘免登录直链解析: action|arg1|arg2... */
    external fun nativeQuarkResolve(input: String): String

    /** 32线程并行下载: url|dest|threads */
    external fun nativeDownloadParallel(input: String): String

    /** 查询并行下载进度: dest绝对路径 → "已下载|总数|完成" */
    external fun nativeDownloadProgress2(input: String): String

    /** 暂停/继续下载: dest绝对路径|0(继续)/1(暂停) */
    external fun nativeDownloadPause(input: String): String

    /** 安装控制: 0=继续 1=暂停 2=取消 */
    external fun nativeInstallCtrl(input: String): String

    /** 列出暂停的安装任务: gameRoot → JSON数组 */
    external fun nativeListPendingInstalls(input: String): String

    /** 恢复暂停的安装: gameRoot|tag|progressFile */
    external fun nativeResumeInstall(input: String): String

    /** 安全取消安装: gameRoot|pack_name（只删pending_install，不碰原包） */
    external fun nativeCancelInstall(input: String): String
    external fun nativeDownloadProgress(input: String): String    // url|destDir

    // ===== 虚拟局域网（EasyTier P2P）=====

    // ===== 账号 =====
    external fun nativeAddOfflineAccount(input: String): String       // gameRoot|name
    external fun nativeListAccounts(input: String): String            // gameRoot
    external fun nativeRemoveAccount(input: String): String           // gameRoot|name
    external fun nativeSetCurrentAccount(input: String): String       // gameRoot|name
    external fun nativeGetCurrentAccount(input: String): String       // gameRoot
    external fun nativeSetLocalSkin(input: String): String            // gameRoot|name|pngPath
    external fun nativeAddAuthlibAccount(input: String): String
    external fun nativeAddMsaAccount(input: String): String
    // ===== 每实例配置 =====
    external fun nativeGetInstanceMemory(input: String): String       // gameRoot|instName → "4096"/"0"
    external fun nativeSetInstanceMemory(input: String): String       // gameRoot|instName|mb

    // ===== Wallpaper Engine .mpkg 动态壁纸 =====
    external fun nativeInstanceStats(instDir: String): String      // → JSON 实例统计
    external fun nativeInstanceStatsCached(input: String): String  // instDir|force|maxAgeSec → JSON
    // ===== 实例文件管理（Rust）=====
    external fun nativeFmList(input: String): String      // instDir|relDir → JSON
    external fun nativeFmListExt(input: String): String   // instDir|relDir|query|filter|sort → JSON
    external fun nativeFmToggle(input: String): String    // instDir|relPath → JSON
    external fun nativeFmDelete(input: String): String    // instDir|relPath → JSON
    external fun nativeFmRename(input: String): String    // instDir|relPath|newName → JSON
    external fun nativeFmMkdir(input: String): String     // instDir|relDir|name → JSON
    external fun nativeFmImport(input: String): String    // instDir|relDir|srcPath → JSON
    external fun nativeFmListGlobal(input: String): String // path|query|sort → JSON（整机只读）
    external fun nativeFmSearchGlobal(input: String): String // root|query|sort|max → JSON（整机递归搜索）
    external fun nativeWpKind(mpkgPath: String): String           // → "video" / "scene"
    external fun nativeWpVideo(input: String): String                // mpkgPath|outDir → JSON
    external fun nativeWpOpen(mpkgPath: String): String               // → manifest JSON
    external fun nativeWpExtractRaw(input: String): String    // 原样解包到上游目录结构（C++引擎用）
    external fun nativeWpExtract(input: String): String              // mpkgPath|outDir → manifest JSON
    external fun nativeMsStart(clientId: String): String             // → JSON 设备码
    external fun nativeMsComplete(input: String): String              // clientId|deviceCode|interval|expiresIn|gameRoot          // gameRoot|username|uuid|accessToken|refreshToken

    // ===== 配置 =====
    external fun nativeLoadSettings(input: String): String            // gameRoot
    external fun nativeUpdateSettings(input: String): String          // gameRoot|patchJson

    // ===== 联机 =====
    external fun nativeTerracottaLoad(input: String): String          // gameRoot
    external fun nativeTerracottaHost(input: String): String          // gameRoot|nodeId|roomName
    external fun nativeTerracottaJoin(input: String): String          // gameRoot|nodeId|roomCode
    external fun nativeTerracottaLeave(input: String): String         // gameRoot
}
