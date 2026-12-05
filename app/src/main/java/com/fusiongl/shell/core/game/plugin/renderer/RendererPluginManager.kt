package com.fusiongl.shell.core.game.plugin.renderer

/**
 * 对齐：本壳渲染器固定为 FusionGL（内置），
 * 不走插件机制，因此这里只保留启动链需要的字段。
 */
object RendererPluginManager {
    @JvmStatic
    val selectedRendererPlugin: RendererPlugin? get() = null

    class RendererPlugin(val path: String)
}
