package com.tungsten.fclauncher.utils;

/**
 * FusionGL 替身：设备架构判定。
 *
 * 上游 FCL 从 Build/CPU 信息推断；我们只支持 arm64-v8a 单 ABI，
 * 直接返回常量即可，接口保持一致。
 */
public final class Architecture {

    public static final int ARCH_ARM64 = 0;
    public static final int ARCH_ARM32 = 1;
    public static final int ARCH_X86_64 = 2;
    public static final int ARCH_X86 = 3;

    public static boolean is32BitsDevice() {
        return !android.os.Process.is64Bit();
    }

    public static int getDeviceArchitecture() {
        return android.os.Process.is64Bit() ? ARCH_ARM64 : ARCH_ARM32;
    }

    /** 对应 LWJGL natives 的子目录名 */
    public static String archAsStringAndroid(int arch) {
        switch (arch) {
            case ARCH_ARM32:
                return "armeabi-v7a";
            case ARCH_X86_64:
                return "x86_64";
            case ARCH_X86:
                return "x86";
            case ARCH_ARM64:
            default:
                return "arm64-v8a";
        }
    }

    private Architecture() {
    }
}
