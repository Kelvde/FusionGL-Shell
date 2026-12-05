package org.lwjgl.glfw;

import java.nio.ByteBuffer;

/**
 * nativeInitializeGLFWNativeBridge 要求的 stub。
 *
 * FindClass("org/lwjgl/glfw/GLFW") 后 native 解析：
 *   glfwSetWindowAttrib (JII)V
 *   internalWindowSizeChanged (J)V
 *   internalChangeMonitorSize (II)V
 *   keyDownBuffer Ljava/nio/ByteBuffer;  (direct, >= 318 bytes)
 *   mouseDownBuffer Ljava/nio/ByteBuffer; (direct, >= 8 bytes)
 * 标准答案由 GLFW.<clinit> 调用 nativeInitializeGLFWNativeBridge() 完成桥初始化。
 */
public final class GLFW {
    private GLFW() {}

    public static final ByteBuffer keyDownBuffer = ByteBuffer.allocateDirect(317);
    public static final ByteBuffer mouseDownBuffer = ByteBuffer.allocateDirect(8);

    private static native void nativeInitializeGLFWNativeBridge();

    static {
        try {
            System.loadLibrary("pojavexec");
            nativeInitializeGLFWNativeBridge();
            System.err.println("[FGL-GLFW] bridge init OK, loader=" + GLFW.class.getClassLoader());
        } catch (Throwable t) {
            // 不打日志会导致 native 未绑定却静默继续，随后 Foundation exit(0)
            System.err.println("[FGL-GLFW] bridge init FAILED: " + t);
            t.printStackTrace();
        }
    }

    public static void glfwSetWindowAttrib(long window, int attrib, int value) {
        CallbackBridge.nativeSetWindowAttrib(attrib, value);
    }

    public static void internalWindowSizeChanged(long window) {
        if (CallbackBridge.windowWidth > 0) {
            CallbackBridge.nativeSendScreenSize(CallbackBridge.windowWidth, CallbackBridge.windowHeight);
        }
    }

    public static void internalChangeMonitorSize(int w, int h) {
        CallbackBridge.sendUpdateWindowSize(w, h);
    }
}
