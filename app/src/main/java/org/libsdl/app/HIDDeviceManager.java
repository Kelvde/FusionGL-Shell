package org.libsdl.app;

import android.content.Context;

/** 替身：SDL 的 HID 设备管理器（USB/蓝牙手柄）。启动链不需要 */
public class HIDDeviceManager {
    public static HIDDeviceManager acquire(Context context) { return new HIDDeviceManager(); }
    public void setFrozen(boolean frozen) {}
    public void close() {}
    public void shutdown() {}
}
