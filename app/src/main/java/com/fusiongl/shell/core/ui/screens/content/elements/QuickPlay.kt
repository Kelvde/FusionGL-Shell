package com.fusiongl.shell.core.ui.screens.content.elements

/** 对齐 数据类 */
sealed class QuickPlay {
    data class Save(val saveName: String) : QuickPlay()
    data class Server(val serverAddress: String) : QuickPlay()
}
