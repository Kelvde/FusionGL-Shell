package com.fusiongl.shell

import android.content.Context
import java.io.File

/**
 * 内置组件安装器：把 APK assets 里的 JRE / LWJGL / Caciocavallo 解压到 filesDir。
 *
 * 背景：这些组件本来只在 GameActivity（游戏进程）启动时解压；但主进程的启动前检查
 * (preflight) 会在游戏启动之前检查它们，导致"没启动→没解压→检查失败→不让启动"的死锁。
 * 本类把解压能力提取出来，让主进程在修复阶段也能解压。
 */
object ComponentInstaller {

    /** 解压所有组件：Cacio + LWJGL(3.3.3/3.4.1) */
    fun installAll(ctx: Context, onProgress: ((String) -> Unit)? = null): Result<Unit> = runCatching {
        installCacio(ctx, onProgress)
        // 两个版本都解压，preflight 按 mods 里的 lwjgl3ify 决定用哪个
        installLwjgl(ctx, "3.3.3", onProgress)
        installLwjgl(ctx, "3.4.1", onProgress)
    }

    /** 解压 Caciocavallo（java8 + java17 AWT 实现） */
    fun installCacio(ctx: Context, onProgress: ((String) -> Unit)? = null) {
        val dir = File(ctx.filesDir, "components").apply { mkdirs() }
        copyAssetJars(ctx, "components", dir)
        onProgress?.invoke("已解压 components")
        val cacio17 = File(dir, "caciocavallo17").apply { mkdirs() }
        copyAssetJars(ctx, "components/caciocavallo17", cacio17)
        onProgress?.invoke("已解压 caciocavallo17")
        val cacio8 = File(dir, "caciocavallo").apply { mkdirs() }
        copyAssetJars(ctx, "components/caciocavallo", cacio8)
        onProgress?.invoke("已解压 caciocavallo (java8)")
    }

    /** 解压 LWJGL 指定版本到 components/lwjgl/<ver> */
    fun installLwjgl(ctx: Context, ver: String, onProgress: ((String) -> Unit)? = null): File? {
        val dir = File(ctx.filesDir, "components/lwjgl/$ver").apply { mkdirs() }
        val assetDir = "runtime/lwjgl-$ver"
        copyAssetDir(ctx, assetDir, dir)
        onProgress?.invoke("已解压 lwjgl $ver")
        return dir.takeIf { it.listFiles()?.isNotEmpty() == true }
    }

    private fun copyAssetJars(ctx: Context, assetDir: String, outRoot: File) {
        ctx.assets.list(assetDir)?.forEach { name ->
            if (!name.endsWith(".jar")) return@forEach
            val out = File(outRoot, name)
            if (out.exists() && out.length() > 0) return@forEach // 幂等：已解压跳过
            runCatching {
                ctx.assets.open("$assetDir/$name").use { input ->
                    out.outputStream().use { o -> input.copyTo(o) }
                }
            }
        }
    }

    private fun copyAssetDir(ctx: Context, assetDir: String, outDir: File) {
        outDir.mkdirs()
        val list = ctx.assets.list(assetDir) ?: return
        for (name in list) {
            val sub = "$assetDir/$name"
            val child = File(outDir, name)
            val subList = runCatching { ctx.assets.list(sub) }.getOrNull()
            if (!subList.isNullOrEmpty()) {
                copyAssetDir(ctx, sub, child)
            } else {
                if (!name.contains('.')) continue
                if (child.exists() && child.length() > 0) continue // 幂等：已解压跳过
                runCatching {
                    ctx.assets.open(sub).use { input ->
                        child.outputStream().use { out -> input.copyTo(out) }
                    }
                }
            }
        }
    }
}
