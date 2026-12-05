package com.fusiongl.shell.core.game.multirt

import com.fusiongl.shell.core.utils.device.Architecture
import java.io.File

/** 已安装的 JRE 描述：一个已安装的 JRE 描述 */
data class Runtime(
    val name: String,
    val home: File,
    val javaVersion: Int,
    val arch: String? = Architecture.currentArch
) {
    val isJDK8: Boolean get() = javaVersion <= 8
}
