package com.fusiongl.shell.sdl

/** 替身：FCL 里用于重置 SDL 全局状态的辅助函数 */
fun clearSdlBridgeState() {
    SdlBridge.reset()
}
