package com.fusiongl.shell

import android.content.Context
import android.content.pm.PackageManager
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

/**
 * FusionGL 渲染器安装：从内置插件 APK 解出 native 库到私有目录。
 *
 * 插件元数据（resources.arsc 内 JSON）：
 *   rendererId=opengles3, rendererGLPath=libng_gl4es.so, rendererEGLPath=libng_gl4es.so
 *   env: LIBGL_ES=3, MOBILEGL_BACKEND_TYPE=DirectVulkan, ...
 */
object RendererInstaller {

    private const val ASSET_APK = "FusionGL-renderer.apk"
    const val RENDERER_ID = "opengles3"
    const val GL_LIBRARY = "libng_gl4es.so"
    const val EGL_LIBRARY = "libng_gl4es.so"
    private const val VERSION = "fusiongl-renderer-v1"
    private const val PLUGIN_PACKAGE = "top.fusiongl.plugin"
    /** 可用的渲染器插件包，按优先级排列 */
    val RENDERER_PACKAGES = listOf(
        // FusionGL 插件（正式版）：后端 DirectVulkan（ZL2 金标准验证过，GL 4.6），
        // 插针 FUSION_FG_MULT 由启动器恒设 2 倍。
        "top.fusiongl.plugin",
        "top.mobilegl.plugin.mgl2611",
        "top.mobilegl.plugin"
    )

    /** 渲染器 so 目录；未安装返回 null */
    /**
     * 渲染器 so 目录。
     * 优先使用系统里已安装的 FusionGL 渲染器插件（与主启动器完全一致），
     * 找不到才回退到内置解包的那一份。
     */
    /** 从已安装的渲染器插件里找 GL 入口库目录 */
    fun findPluginDir(context: Context, preferPackage: String?): File? {
        val pkgs = if (preferPackage.isNullOrEmpty()) RENDERER_PACKAGES
        else listOf(preferPackage) + RENDERER_PACKAGES.filter { it != preferPackage }
        for (pkg in pkgs) {
            // 插件可能被禁用（enabled=0），getApplicationInfo(pkg,0) 会抛异常。
            // 用 MATCH_DISABLED_APPS 让它仍返回 ApplicationInfo，从而拿到 nativeLibraryDir。
            val dir = runCatching {
                val ai = context.packageManager.getApplicationInfo(
                    pkg, PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
                )
                val libDir = ai.nativeLibraryDir
                if (!libDir.isNullOrEmpty()) File(libDir)
                else {
                    // 兜底：从 sourceDir(base.apk) 同级的 lib/<abi> 目录取
                    val apk = File(ai.sourceDir ?: "")
                    File(apk.parentFile, "lib/arm64-v8a")
                }
            }.getOrNull() ?: continue
            if (!dir.isDirectory) continue
            val hasGl = dir.listFiles()?.any {
                it.name.endsWith(".so") &&
                    (it.name.contains("gl4es") || it.name.contains("mobilegl", true))
            } == true
            if (hasGl) return dir
        }
        return null
    }

    fun findInstalled(context: Context): File? {
        val dir = File(context.filesDir, "renderer/$VERSION")
        val gl = File(dir, GL_LIBRARY)
        return if (gl.isFile) dir else null
    }

    /** 在目录里找 GL 入口库（不同插件名字不同） */
    /**
     * 选渲染器 GL 库。
     *
     * gl4es 只到 GL 2.1 / ES2，1.13+ 的 Forge 早期窗口（fmlearlydisplay）要
     * GL 3.2 core 的着色器，用 gl4es 必然 "An error occurred initializing shaders"。
     * 所以现代版本优先 MobileGL（GL 2.1~4.6），1.7.10 老路径继续用 gl4es。
     */
    fun glLibraryIn(dir: File, preferMobileGl: Boolean = false): String? {
        val files = dir.listFiles() ?: return null
        val mobile = files.firstOrNull { it.name.contains("mobilegl", true) && it.name.endsWith(".so") }?.name
        val gl4es = files.firstOrNull { it.name == GL_LIBRARY }?.name
            ?: files.firstOrNull { it.name.contains("gl4es") && it.name.endsWith(".so") }?.name
        return if (preferMobileGl) mobile ?: gl4es else gl4es ?: mobile
    }

    /** 渲染器环境变量（按插件 manifest 的 env + setRendererEnv） */
    fun environment(libDir: File, fgMult: String? = null, upscale: String? = null): Map<String, String> {
        // 与主启动器成功启动时的环境变量保持一致
        val glPath = File(libDir, EGL_LIBRARY).absolutePath
        return mapOf(
            "SDL_OPENGL_LIBRARY" to "opengles3",
            "POJAV_RENDERER" to "opengles3",
            "LIBGL_ES" to "3",
            "LIBGL_MIPMAP" to "3",
            "LIBGL_NOERROR" to "1",
            "LIBGL_NOINTOVLHACK" to "1",
            "LIBGL_NORMALIZE" to "1",
            "MOBILEGL_BACKEND_TYPE" to "DirectVulkan",
            "MOBILEGL_MAGMA_FRAMESINFLIGHT" to "3",
            // FusionGL 的帧插值（插针）必须开启，关闭状态有 bug 会直接崩
            "FUSION_FG_MULT" to (fgMult ?: "2倍"),
            "FUSION_UPSCALE_PCT" to (upscale ?: "100%"),
            "LIB_MESA_NAME" to glPath,
            "SDL_EGL_LIBRARY" to glPath,
            "POJAVEXEC_EGL" to glPath
        )
    }

    /** 需要 dlopen 的库（顺序：依赖先，渲染主库最后） */
    fun dlopenOrder(libDir: File): List<File> = listOf(
        "libc++_shared.so", "libc++_fusion.so", "libMobileGL.so", GL_LIBRARY
    ).map { File(libDir, it) }.filter { it.isFile }

    /** 解包 so（幂等）。返回 so 目录 */
    fun install(context: Context, onProgress: ((String) -> Unit)? = null): File? {
        findInstalled(context)?.let { return it }
        val dir = File(context.filesDir, "renderer/$VERSION")
        dir.mkdirs()

        // 先把 assets 里的 APK 复制到私有文件（ZipFile 需要真实文件路径）
        val apk = File(context.cacheDir, ASSET_APK)
        try {
            context.assets.open(ASSET_APK).use { input ->
                FileOutputStream(apk).use { output -> input.copyTo(output) }
            }
        } catch (e: Exception) {
            onProgress?.invoke("渲染器 APK 缺失: ${e.message}")
            return null
        }

        try {
            ZipFile(apk).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.name.endsWith(".so")) continue
                    val name = File(e.name).name
                    val out = File(dir, name)
                    zip.getInputStream(e).use { input ->
                        FileOutputStream(out).use { output -> input.copyTo(output) }
                    }
                    onProgress?.invoke("解出渲染器库: $name")
                }
            }
        } catch (e: Exception) {
            onProgress?.invoke("渲染器解包失败: ${e.message}")
            return null
        } finally {
            apk.delete()
        }

        return findInstalled(context)
    }
}
