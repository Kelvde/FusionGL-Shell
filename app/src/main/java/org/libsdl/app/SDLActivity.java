package org.libsdl.app;

import android.content.Context;
import android.view.Surface;

/**
 * 最小 SDL3 Java 胶水（替身）。
 *
 * 上游是 SDL 官方 SDLActivity（约 1100 行，依赖 appcompat/material）。
 * 我们的启动器不需要 SDL 的 Activity 生命周期，只需要让 libSDL3.so 的
 * Android 后端拿到 Context 并完成 JNI 绑定，所以这里只保留 native 声明与
 * 少量静态回调，签名与 libSDL3.so 里的 RegisterNatives 表逐字一致。
 */
public class SDLActivity {

    private static Context mContext;
    private static Thread mMainThread;

    public static void setContext(Context c) { mContext = c; }
    public static Context getContext() { return mContext; }
    public static Thread getMainThread() { return mMainThread; }
    public static void setMainThread() { mMainThread = Thread.currentThread(); }

    private static SDLSurface mSDLSurface;

    /** SDL 的 Surface 包装 */
    public static SDLSurface getSDLSurface() { return mSDLSurface; }

    /** 首次注册 Surface：只记录，真正的 EGL 绑定由 native 侧 pojavInit 完成 */
    public static void externalInitialize(SDLSurface surface, android.view.ViewGroup layout,
                                          Surface nativeSurface) {
        mSDLSurface = surface;
        if (surface != null) surface.setNativeSurfaceInternal(nativeSurface);
    }

    public static boolean isSurfaceReady() { return true; }
    public static Surface getNativeSurface() { return null; }

    public static void manualBackPressed() {}

    // ===== libSDL3.so 实现 =====
    public static native String nativeGetVersion();
    public static native void nativeSetupJNI();
    public static native void nativeInitMainThread();
    public static native void nativeCleanupMainThread();
    public static native int nativeRunMain(String library, String function, Object arguments);
    public static native void nativeLowMemory();
    public static native void nativeSendQuit();
    public static native void nativeQuit();
    public static native void nativePause();
    public static native void nativeResume();
    public static native void nativeFocusChanged(boolean hasFocus);
    public static native void onNativeDropFile(String filename);
    public static native void nativeSetScreenResolution(int surfaceWidth, int surfaceHeight,
                                                       int deviceWidth, int deviceHeight,
                                                       float density, float rate);
    public static native void onNativeResize();
    public static native void onNativeKeyDown(int keycode);
    public static native void onNativeKeyUp(int keycode);
    public static native boolean onNativeSoftReturnKey();
    public static native void onNativeKeyboardFocusLost();
    public static native void onNativeMouse(int button, int action, float x, float y, boolean relative);
    public static native void onNativeTouch(int touchDevId, int pointerFingerId, int action,
                                            float x, float y, float p);
    public static native void onNativePen(int penId, int device_type, int button, int action,
                                          float x, float y, float p);
    public static native void onNativeAccel(float x, float y, float z);
    public static native void onNativeClipboardChanged();
    public static native void onNativeSurfaceCreated();
    public static native void onNativeSurfaceChanged();
    public static native void onNativeSurfaceDestroyed();
    public static native void onNativeScreenKeyboardShown();
    public static native void onNativeScreenKeyboardHidden();
    public static native String nativeGetHint(String name);
    public static native boolean nativeGetHintBoolean(String name, boolean defaultValue);
}
