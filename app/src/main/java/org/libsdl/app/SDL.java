package org.libsdl.app;

import android.content.Context;

/** 最小 SDL 入口（替身）：只做 JNI 绑定与 Context 传递 */
public class SDL {

    public static void initialize() {
        SDLActivity.setMainThread();
    }

    public static void setupJNI() {
        SDLActivity.nativeSetupJNI();
    }

    public static void setContext(Context context) {
        SDLActivity.setContext(context);
    }

    public static Context getContext() {
        return SDLActivity.getContext();
    }

    public static void setActivityTitle(String title) {}

    public static void sendQuit() {
        SDLActivity.nativeSendQuit();
    }

    private SDL() {}
}
