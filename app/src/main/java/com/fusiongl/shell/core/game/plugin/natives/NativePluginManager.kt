package com.fusiongl.shell.core.game.plugin.natives

import java.io.File

/** 对齐：本壳没有 native 插件，返回空 */
object NativePluginManager {
    @JvmStatic
    fun getPaths(): List<String> = emptyList()

    @JvmStatic
    fun getJVMEnv(): List<String> = emptyList()

    @JvmStatic
    fun getLibPath(): File? = null
}
