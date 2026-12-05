package org.libsdl.app;

/** 替身：SDL 的手柄管理。启动链不需要 */
public class SDLControllerManager {
    public static boolean pollInputDevicesSafely(String reason) { return false; }
    public static void onNativePadDown(int deviceId, int keycode) {}
    public static void onNativePadUp(int deviceId, int keycode) {}
}
