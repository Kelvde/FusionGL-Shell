package com.fusiongl.shell.core.utils.device

import android.os.Build

/** 对齐 */
object Architecture {
    const val ARCH_ARM = "arm"
    const val ARCH_ARM64 = "arm64"
    const val ARCH_X86 = "x86"
    const val ARCH_X86_64 = "x86_64"

    @JvmStatic
    val is64BitsDevice: Boolean
        get() = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()

    @JvmStatic
    val isArm64Device: Boolean
        get() = Build.SUPPORTED_ABIS.any { it.contains("arm64") }

    @JvmStatic
    val isx86Device: Boolean
        get() = Build.SUPPORTED_ABIS.any { it.contains("x86") }

    @JvmStatic
    fun getDeviceArchitecture(): Int = when {
        Build.SUPPORTED_ABIS.any { it.contains("arm64") } -> 2
        Build.SUPPORTED_ABIS.any { it.contains("arm") } -> 1
        else -> 3
    }

    @JvmStatic
    fun archAsInt(arch: String): Int = when {
        arch.contains("x86") -> 3
        arch.contains("arm64") -> 2
        else -> 1
    }

    /** 本壳只支持 arm64-v8a */
    @JvmStatic
    val currentArch: String get() = "arm64"
}
