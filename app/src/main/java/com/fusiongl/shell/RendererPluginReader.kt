package com.fusiongl.shell

import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import java.io.File

/**
 * 从渲染器插件 manifest 读取配置（完全对齐 ZL2 的 RendererPluginManager）。
 *
 * 插件通过 meta-data 声明：
 *   renderer  = "rendererId:glName:eglName"
 *   des       = 显示名
 *   pojavEnv  = "KEY=VALUE:KEY=VALUE:..."（冒号分隔）
 *   minMCVer / maxMCVer = 适用版本
 *
 * 关键点：LIB_MESA_NAME / MESA_LIBRARY 的值要拼成插件 nativeLibraryDir 下的绝对路径；
 * DLOPEN 是逗号分隔的需预加载库列表。渲染器是双内核入口，启动器不替它选后端。
 */
object RendererPluginReader {

    data class PluginRenderer(
        val packageName: String,
        val rendererId: String,
        val displayName: String,
        val glName: String?,  // 已解析为绝对路径
        val eglName: String?,
        val nativeLibDir: String,
        val env: Map<String, String>,
        val dlopen: List<String>
    )

    fun read(context: Context, packageName: String): PluginRenderer? {
        val pm = context.packageManager
        val info = runCatching {
            pm.getApplicationInfo(
                packageName,
                PackageManager.GET_META_DATA or
                    PackageManager.MATCH_DISABLED_COMPONENTS or
                    PackageManager.MATCH_UNINSTALLED_PACKAGES
            )
        }.onFailure { diag(context, "getApplicationInfo($packageName) FAILED: ${it.message}") }
            .getOrNull() ?: run {
            diag(context, "getApplicationInfo($packageName) = null")
            return null
        }
        val meta: Bundle = info.metaData ?: run {
            dumpAll(context, packageName, info.metaData, "metaData=NULL")
            return null
        }
        // 诊断：把插件声明的所有 meta-data 落到 boot-trace，便于确认 key 名
        dumpAll(context, packageName, meta, null)
        val rendererString = meta.getString("renderer") ?: return null
        val des = meta.getString("des") ?: packageName
        val pojavEnvString = meta.getString("pojavEnv") ?: return null
        val nativeLibDir = info.nativeLibraryDir ?: return null

        val parts = rendererString.split(":")
        var rendererId = parts.getOrElse(0) { "opengles3" }
        val glName = parts.getOrNull(1)
        val eglRaw = parts.getOrNull(2)

        val env = mutableMapOf<String, String>()
        val dlopen = mutableListOf<String>()
        pojavEnvString.split(":").forEach { envString ->
            val idx = envString.indexOf('=')
            if (idx > 0) {
                val key = envString.substring(0, idx)
                val value = envString.substring(idx + 1)
                when (key) {
                    "POJAV_RENDERER" -> rendererId = value
                    "DLOPEN" -> value.split(",").filter { it.isNotBlank() }.forEach { dlopen.add(it) }
                    "LIB_MESA_NAME", "MESA_LIBRARY" -> env[key] = "$nativeLibDir/$value"
                    else -> env[key] = value
                }
            }
        }

        // glName/eglName 统一解析成插件目录下的绝对路径。
        // manifest 的 renderer 字段格式是 "id:glName:eglName"，
        // 其中 gl/egl 名可能是 "libng_gl4es.so" 或 "/libng_gl4es.so"
        // （带前导斜杠仍是相对名，直接用会拼出 "/libng_gl4es.so" 这种坏路径）。
        fun resolveLib(name: String?): String? {
            if (name.isNullOrEmpty()) return null
            if (name.startsWith("/data/")) return name  // 已是绝对路径
            return "$nativeLibDir/" + name.removePrefix("/")
        }
        val eglName = resolveLib(eglRaw)

        val glPath = resolveLib(glName)
        return PluginRenderer(packageName, rendererId, des, glPath, eglName, nativeLibDir, env, dlopen)
    }

    /** 追加诊断到 files/plugin-meta.txt */
    private fun diag(context: Context, msg: String) {
        runCatching {
            File(context.filesDir, "plugin-meta.txt").appendText(msg + "\n")
        }
    }

    /** 把插件的全部 meta-data 写进 boot-trace（诊断用） */
    private fun dumpAll(context: Context, pkg: String, meta: Bundle?, note: String?) {
        runCatching {
            val f = File(context.filesDir, "plugin-meta.txt")
            val sb = StringBuilder()
            sb.append("pkg=").append(pkg).append('\n')
            if (note != null) sb.append(note).append('\n')
            if (meta != null) {
                for (k in meta.keySet()) {
                    sb.append(k).append(" = ").append(meta.get(k)).append('\n')
                }
            }
            f.writeText(sb.toString())
        }
    }

    /** 按优先级找到第一个可用插件 */
    fun find(context: Context, preferred: List<String>): PluginRenderer? {
        for (pkg in preferred) {
            val r = read(context, pkg)
            if (r != null) return r
        }
        return null
    }
}
