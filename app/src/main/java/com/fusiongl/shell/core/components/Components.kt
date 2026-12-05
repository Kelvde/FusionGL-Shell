package com.fusiongl.shell.core.components

import java.io.File

/** 对齐组件管理：启动器自带组件描述（本壳组件已由 assets 解包，这里只做存在性检查） */
enum class Components(val fileName: String) {
    MIO_LIB_PATCHER("MioLibPatcher.jar"),
    MIO_LAUNCH_WRAPPER("MioLaunchWrapper.jar"),
    CACIOCAVALLO17_AGENT("cacio-agent.jar"),
    AUTHLIB_INJECTOR("authlib-injector.jar");

    fun file(): File = when (this) {
        MIO_LIB_PATCHER, MIO_LAUNCH_WRAPPER ->
            File(File(com.fusiongl.shell.core.path.PathManager.DIR_COMPONENTS, "launcher"), fileName)
        CACIOCAVALLO17_AGENT ->
            File(File(com.fusiongl.shell.core.path.PathManager.DIR_COMPONENTS, "caciocavallo17"), fileName)
        AUTHLIB_INJECTOR ->
            File(File(com.fusiongl.shell.core.path.PathManager.DIR_COMPONENTS, "auth_libs"), fileName)
    }
}

interface InstallableItem {
    val name: String
    fun isInstalled(): Boolean
    fun install()
}

/** 对齐组件解包：本壳组件在 GameActivity 里解包，这里只保证存在 */
class UnpackComponentsTask(private val components: List<Components> = Components.entries) {
    fun run() {
        components.forEach { c ->
            val f = c.file()
            if (!f.isFile) {
                com.fusiongl.shell.core.utils.logging.Logger.warning(
                    "Components", "组件缺失: ${f.absolutePath}"
                )
            }
        }
    }
}
