package com.fusiongl.shell.bridge;

/**
 * FusionGL native 桥接（自有包名）。
 *
 * 符号名与 libpojavexec.so 中导出的
 * Java_com_fusiongl_shell_bridge_FglBridge_* 严格一致，
 * 该 .so 由本工程 src/main/jni 自行编译产出。
 */
public final class FglBridge {

    static {
        // 对齐 FCL：fcl + pojavexec_awt（pojavexec 由 CallbackBridge 加载）
        System.loadLibrary("fcl");
        System.loadLibrary("pojavexec_awt");
    }

    private FglBridgeCallback callback;

    public void setCallback(FglBridgeCallback callback) {
        this.callback = callback;
    }

    // ===== 静态 native（utils.c / native_hooks / awt_bridge.c）=====

    public static native void nativeClipboardReceived(String data, String mimeTypeSub);

    public static native void initializeHooks();

    public static native long getJavaVMPointer();

    public static native String jObjectToString(Object object);

    // ===== 实例 native（fcl_loader.c / utils.c / awt_bridge.c）=====

    public native int[] renderAWTScreenFrame();

    public native void nativeSendData(int type, int i1, int i2, int i3, int i4);

    public native void nativeMoveWindow(int x, int y);

    public native int redirectStdio(String path);

    public native int chdir(String path);

    public native void setenv(String key, String value);

    public native long dlopen(String path);

    public native void setLdLibraryPath(String path);

    public native void setupExitTrap(FglBridge bridge);

    /** 主动结束 JVM（退出游戏时调用，彻底释放内存） */
    public native void forceExit();

    // ===== awt_bridge.c 的 JNI_OnLoad 要求这 3 个静态方法（缺失会让 ART abort）=====

    /** 打开链接（游戏内点击 URL） */
    public static void openLink(String link) {
        try {
            android.content.Context ctx = com.fusiongl.shell.AppContext.ctx;
            if (ctx == null) return;
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(link));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    /** 请求把系统剪贴板内容同步给游戏 */
    public static void querySystemClipboard() {
        try {
            android.content.Context ctx = com.fusiongl.shell.AppContext.ctx;
            if (ctx == null) return;
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm == null || cm.getPrimaryClip() == null) return;
            CharSequence text = cm.getPrimaryClip().getItemAt(0).coerceToText(ctx);
            systemClipboardDataReceived(text == null ? "" : text.toString(), "text/plain");
        } catch (Throwable ignored) {
        }
    }

    /** 把游戏内复制的文本写入系统剪贴板 */
    public static void putClipboardData(String data, String mimeType) {
        try {
            android.content.Context ctx = com.fusiongl.shell.AppContext.ctx;
            if (ctx == null) return;
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(
                    android.content.ClipData.newPlainText("FusionGL", data));
        } catch (Throwable ignored) {
        }
    }

    /** native 回调：系统剪贴板内容已取到，转交游戏 JVM */
    public static void systemClipboardDataReceived(String data, String mimeType) {
        try {
            nativeClipboardReceived(data, mimeType);
        } catch (Throwable ignored) {
        }
    }

    // ===== 供 native 回调 =====

    public void onExit(int code) {
        if (callback != null) {
            callback.onLog("\nOpenJDK exited with code : " + code + "\n");
            callback.onExit(code);
        }
    }

    public void setCursorMode(int mode) {
        if (callback != null) {
            callback.onCursorModeChange(mode);
        }
    }
}
