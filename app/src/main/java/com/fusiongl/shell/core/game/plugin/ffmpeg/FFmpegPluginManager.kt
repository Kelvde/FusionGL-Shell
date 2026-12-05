package com.fusiongl.shell.core.game.plugin.ffmpeg

/** 对齐：本壳不打包 ffmpeg */
object FFmpegPluginManager {
    @JvmStatic
    val isAvailable: Boolean get() = false

    @JvmStatic
    val executablePath: String? get() = null

    @JvmStatic
    val libraryPath: String? get() = null
}
