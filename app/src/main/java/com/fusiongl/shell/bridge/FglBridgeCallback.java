package com.fusiongl.shell.bridge;

/** FusionGL native 回调接口 */
public interface FglBridgeCallback {
    void onCursorModeChange(int mode);

    void onLog(String log);

    void onExit(int code);
}
