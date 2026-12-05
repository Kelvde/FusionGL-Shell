package com.fusiongl.shell;

/**
 * 把 JRE 的 JavaVM 注册给 libpojavexec。
 * 注意：libpojavexec.so 已由 LWJGL 通过 java.library.path 加载（其 JNI_OnLoad 已跑过），
 * 这里绝不能再 System.load —— 那会让 Cleanroom 自定义 classloader 重复加载同一 so，
 * 触发 UnsatisfiedLinkError: already loaded in another classloader。
 * 只做 nativeRegister，把当前 JRE 的 JavaVM 指针补进 pojav_environ。
 */
public final class JreVm {
    public static void register() {
        nativeRegister();
    }
    private static native void nativeRegister();
    private JreVm() {}
}
