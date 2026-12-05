package com.fusiongl.shell.core.path

import android.content.Context
import java.io.File

/**
 * 对齐：集中管理所有路径。
 * 本壳用 Application 初始化时调用 [init]。
 */
object PathManager {
    lateinit var DIR_FILES_PRIVATE: File
    lateinit var DIR_FILES_EXTERNAL: File
    lateinit var DIR_CACHE: File
    lateinit var DIR_NATIVE_LIB: String
    var DIR_RUNTIME_MOD: File? = null
    lateinit var DIR_GAME: File
    lateinit var DIR_DATA_BASES: File
    lateinit var DIR_ACCOUNT_SKIN: File
    lateinit var DIR_ACCOUNT_CAPE: File
    lateinit var DIR_MULTIRT: File
    lateinit var DIR_JNA: File
    lateinit var DIR_COMPONENTS: File
    lateinit var DIR_LAUNCHER_LOGS: File
    lateinit var DIR_NATIVE_LOGS: File

    @Volatile
    private var initialized = false

    fun init(context: Context, gameRoot: File) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            DIR_FILES_PRIVATE = context.filesDir
            DIR_FILES_EXTERNAL = context.getExternalFilesDir(null) ?: context.filesDir
            DIR_CACHE = context.cacheDir
            DIR_NATIVE_LIB = context.applicationInfo.nativeLibraryDir ?: ""
            DIR_GAME = gameRoot
            DIR_DATA_BASES = File(context.filesDir, "databases").apply { mkdirs() }
            DIR_ACCOUNT_SKIN = File(gameRoot, "fusiongl_skins").apply { mkdirs() }
            DIR_ACCOUNT_CAPE = File(gameRoot, "fusiongl_capes").apply { mkdirs() }
            DIR_MULTIRT = File(context.filesDir, "runtime").apply { mkdirs() }
            DIR_JNA = File(context.filesDir, "jna").apply { mkdirs() }
            DIR_COMPONENTS = File(context.filesDir, "components").apply { mkdirs() }
            DIR_LAUNCHER_LOGS = File(context.filesDir, "logs").apply { mkdirs() }
            DIR_NATIVE_LOGS = File(context.filesDir, "native-logs").apply { mkdirs() }
            initialized = true
        }
    }
}
