package com.fusiongl.shell;

import dalvik.annotation.optimization.CriticalNative;

/**
 * CriticalNative 能力检测桩（native 侧 input_bridge_v3.c 会 FindClass 本类）。
 * 存在则走 CriticalNative 快路径，不存在则 native 侧自动降级。
 */
public class CriticalNativeTest {

    @CriticalNative
    public static native void testCriticalNative(int arg0, int arg1);

    public static void invokeTest() {
        testCriticalNative(0, 0);
    }
}
