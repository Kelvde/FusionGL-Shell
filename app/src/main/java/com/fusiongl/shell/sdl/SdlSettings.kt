package com.fusiongl.shell.sdl

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 替身：FCL 的 SdlSettings（完整版含 DataStore 持久化）。
 * 启动链只用到 sdlAutoShowIme 这一个开关。
 */
object SdlSettings {
    val sdlAutoShowIme = MutableStateFlow(true)
}
