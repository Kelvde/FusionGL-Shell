package com.fusiongl.shell.core.path

import java.io.File

/** 对齐：启动器自带组件的路径 */
object LibPath {
    private val LAUNCHER_COMPONENTS: File
        get() = File(PathManager.DIR_COMPONENTS, "launcher").apply { mkdirs() }
    private val AUTH_LIBS_DIR: File
        get() = File(PathManager.DIR_COMPONENTS, "auth_libs").apply { mkdirs() }
    private val CACIOCAVALLO17: File
        get() = File(PathManager.DIR_COMPONENTS, "caciocavallo17").apply { mkdirs() }

    @JvmStatic val JNA: File get() = File(PathManager.DIR_JNA, "jna")
    @JvmStatic val MIO_LIB_PATCHER: File get() = File(LAUNCHER_COMPONENTS, "MioLibPatcher.jar")
    @JvmStatic val MIO_LAUNCH_WRAPPER: File get() = File(LAUNCHER_COMPONENTS, "MioLaunchWrapper.jar")
    @JvmStatic val FORGE_INSTALLER: File get() = File(LAUNCHER_COMPONENTS, "forge_installer.jar")
    @JvmStatic val AUTHLIB_INJECTOR: File get() = File(AUTH_LIBS_DIR, "authlib-injector.jar")
    @JvmStatic val NIDE_8_AUTH: File get() = File(AUTH_LIBS_DIR, "nide8auth.jar")
    @JvmStatic val CACIO_17_AGENT: File get() = File(CACIOCAVALLO17, "cacio-agent.jar")
    @JvmStatic val CACIO_17: File get() = CACIOCAVALLO17
}
