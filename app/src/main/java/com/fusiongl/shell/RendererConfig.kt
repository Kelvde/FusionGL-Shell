package com.fusiongl.shell

import org.json.JSONObject

/**
 * 渲染器配置（对齐 ZL2 的"渲染器配置"面板）。
 *
 * 这些值最终以环境变量形式传给 FusionGL 渲染器（libMobileGL.so / libng_gl4es.so）：
 *   FUSION_FG_MULT          帧生成/插针倍数（关/2倍/3倍/4倍）
 *   FUSION_UPSCALE_PCT      超分强度（渲染比例 100/87.5/75/62.5/50%）
 *   MOBILEGL_BACKEND_TYPE   渲染后端（DirectVulkan / DirectGLES / ...）
 *   MOBILEGL_MAGMA_FRAMESINFLIGHT          在途帧数
 *   MOBILEGL_MAGMA_R11G11B10F_FALLBACK     Magma R11G11B10F 回退
 *   MOBILEGL_RELAXED_SEMANTICS              宽松语义
 *   MOBILEGL_ESPRYT_AVOID_SAMPLER_MIPMAP_MIN_FILTER  避免采样器 mipmap 缩小过滤
 *   MOBILEGL_ESPRYT_USE_ANGLE              使用 ANGLE GLES 库
 *   MOBILEGL_COHERENT_AS_FLUSH             显式刷新持久映射视为一致
 */
object RendererConfig {

    // FusionGL 渲染器有两个后端：DirectVulkan（现代 1.17+）+ DirectGLES（java8 固定管线）
    const val BACKEND_DIRECT_VULKAN = "DirectVulkan"
    const val BACKEND_DIRECT_GLES = "DirectGLES"

    val BACKENDS = listOf(BACKEND_DIRECT_VULKAN, BACKEND_DIRECT_GLES)

    /** 插针：2/3/4 倍。注意"关"会触发渲染器 bug 直接崩，故不提供 */
    val FG_MULTS = listOf("2倍", "3倍", "4倍")

    /** 超分：渲染比例 */
    val UPSCALE_PCTS = listOf("100%", "87.5%", "75%", "62.5%", "50%")

    fun defaults(): JSONObject = JSONObject().apply {
        put("backend", BACKEND_DIRECT_VULKAN)
        put("fgMult", "2倍")
        // ZL2 金标准：87.5%。渲染器的插针+超分是配套工作的，
        // 100% 会让缩放管线输出异常（实测 GTNH 白屏）。
        put("upscalePct", "87.5%")
        put("framesInFlight", 3)
        put("r11g11b10fFallback", false)
        put("relaxedSemantics", false)
        put("avoidSamplerMipmapMinFilter", false)
        put("useAngle", false)
        put("coherentAsFlush", false)
    }

    fun read(settings: JSONObject): JSONObject {
        val d = defaults()
        for (k in d.keys()) {
            when (val v = d.get(k)) {
                is Boolean -> if (settings.has(k)) d.put(k, settings.optBoolean(k, v))
                is Int -> if (settings.has(k)) d.put(k, settings.optInt(k, v))
                else -> if (settings.has(k)) d.put(k, settings.optString(k, v.toString()))
            }
        }
        return d
    }

    /**
     * 把配置写进环境变量。返回实际生效的键值对（便于日志/诊断）。
     * 插针关闭时必须不设 FUSION_FG_MULT —— 渲染器在关闭状态下有 bug 会直接崩，
     * 所以"关"映射为"1倍"（等于不插针但保持变量存在）。
     */
    fun applyEnv(cfg: JSONObject, setenv: (String, String) -> Unit): Map<String, String> {
        val applied = LinkedHashMap<String, String>()
        fun put(k: String, v: String) {
            applied[k] = v
            setenv(k, v)
        }
        put("MOBILEGL_BACKEND_TYPE", cfg.optString("backend", BACKEND_DIRECT_VULKAN))
        // 插针：关 → 1倍（渲染器要求该变量常在，关掉会崩）
        val fg = cfg.optString("fgMult", "2倍")
        put("FUSION_FG_MULT", if (fg == "关") "1倍" else fg)
        put("FUSION_UPSCALE_PCT", cfg.optString("upscalePct", "100%"))
        put("MOBILEGL_MAGMA_FRAMESINFLIGHT", cfg.optInt("framesInFlight", 3).toString())
        put("MOBILEGL_MAGMA_R11G11B10F_FALLBACK", bool(cfg.optBoolean("r11g11b10fFallback", false)))
        put("MOBILEGL_RELAXED_SEMANTICS", bool(cfg.optBoolean("relaxedSemantics", false)))
        put("MOBILEGL_ESPRYT_AVOID_SAMPLER_MIPMAP_MIN_FILTER",
            bool(cfg.optBoolean("avoidSamplerMipmapMinFilter", false)))
        put("MOBILEGL_ESPRYT_USE_ANGLE", bool(cfg.optBoolean("useAngle", false)))
        put("MOBILEGL_COHERENT_AS_FLUSH", bool(cfg.optBoolean("coherentAsFlush", false)))
        return applied
    }

    private fun bool(b: Boolean) = if (b) "1" else "0"
}
