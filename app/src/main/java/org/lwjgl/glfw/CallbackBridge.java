package org.lwjgl.glfw;

import androidx.annotation.Keep;
import dalvik.annotation.optimization.CriticalNative;

/**
 * libpojavexec.so JNI_OnLoad 依赖的桥接类。
 *
 * 6 个 GetStaticMethodID Java 回调（签名逐字对齐 input_bridge_v3.c）：
 *   accessAndroidClipboard (ILjava/lang/String;)Ljava/lang/String;
 *   onGrabStateChanged (Z)V
 *   onCursorShapeChanged (I)V
 *   onGraphicOutput ()V
 *   onDirectInputEnable ()V
 *   notifyLauncher (I[I)Z
 *
 * 9 个 RegisterNatives 目标（critical_fcns/noncritical_fcns，签名逐字一致）：
 *   nativeSetUseInputStackQueue (Z)V
 *   nativeSendChar (C)Z / nativeSendCharMods (CI)Z
 *   nativeSendKey (IIII)V / nativeSendCursorPos (FF)V / nativeSendMouseButton (III)V
 *   nativeResetInputState ()V / nativeSendScroll (DD)V / nativeSendScreenSize (II)V
 *
 * 另有 native 动态调用的 gamepad 缓冲区创建方法与 nativeNotifyLauncher。
 */
@Keep
public final class CallbackBridge {
    static {
        // 对齐 FCL：pojavexec 由 CallbackBridge 负责加载
        System.loadLibrary("pojavexec");
    }

    private CallbackBridge() {}

    // ===== 6 个 JNI_OnLoad GetStaticMethodID 回调 =====
    @Keep
    public static @androidx.annotation.Nullable String accessAndroidClipboard(int type, String copy) {
        // shell 无全局 Context，剪贴板读写由 ZLNativeInvoker 负责
        return null;
    }

    @Keep
    public static void onGrabStateChanged(boolean grabState) {
        // 游戏内抓取鼠标（准心显示）时 grabbing=true → 虚拟光标隐藏；
        // 菜单/GUI 释放鼠标时 grabbing=false → 显示光标。
        grabbing = grabState;
    }

    @Keep
    public static void onCursorShapeChanged(int shape) {
        // 指针形状变化：shell 侧无需切换 Compose 指针图标
    }

    @Keep
    public static void onGraphicOutput() {
        if (sGraphicOutputListener != null) sGraphicOutputListener.onGraphicOutput();
    }

    @Keep
    public static void onDirectInputEnable() {
        // Direct gamepad 输入：shell 无需启用额外处理器
    }

    /** SDL 通知类型（与 native_hooks/sdl_hook.c 的 NOTIF_TYPE_SDL 一致） */
    public static final int NOTIF_TYPE_SDL = 0;
    /** SDL_InitSubSystem 时要求启动器完成 SDL 的 Java 侧集成 */
    public static final int ACTION_INIT_LAUNCHER_INTEGRATION = 0;
    public static final int ACTION_SEND_TEXTBOX_RECT = 1;

    /**
     * native（sdl_hook.c 的 sdlInitSubSystemPrepare）在 SDL_InitSubSystem 时回调这里。
     * 必须在这里完成 SDL3 的 Java 侧初始化，否则 SDL_InitSubSystem 会返回
     * "Application didn't initialize properly, did you include SDL_main.h"。
     */
    @Keep
    public static boolean notifyLauncher(int type, int... action) {
        if (action == null || action.length == 0) {
            return false;
        }
        if (type != NOTIF_TYPE_SDL) {
            return false;
        }
        if (action[0] != ACTION_INIT_LAUNCHER_INTEGRATION) {
            return false;
        }
        if (!com.fusiongl.shell.sdl.SdlBridge.INSTANCE.markSdlInitialized()) {
            // 已经初始化过，直接返回 true
            return true;
        }
        try {
            android.util.Log.i("FGL", "SDL: loading SDL3 / SDL2");
            System.loadLibrary("SDL3");
            System.loadLibrary("SDL2");
            try {
                android.content.Context appCtx = com.fusiongl.shell.AppContext.ctx;
                if (appCtx != null) {
                    org.libsdl.app.SDL.initialize();
                    org.libsdl.app.SDL.setContext(appCtx);
                }
            } catch (Throwable ignored) {
            }
            android.util.Log.i("FGL", "SDL: setupJNI");
            com.fusiongl.shell.sdl.SdlBridge.INSTANCE.setupJNI();
            com.fusiongl.shell.sdl.SdlBridge.INSTANCE.setSdlEnabled(true);
            org.libsdl.app.SDLSurface surface = org.libsdl.app.SDLActivity.getSDLSurface();
            if (surface != null) {
                surface.surfaceChanged();
                if (windowWidth > 0 && windowHeight > 0) {
                    surface.nativeResize(windowWidth, windowHeight);
                }
            }
            android.util.Log.i("FGL", "SDL: launcher integration enabled");
            return true;
        } catch (Throwable e) {
            com.fusiongl.shell.sdl.SdlBridge.INSTANCE.setSdlEnabled(false);
            com.fusiongl.shell.sdl.SdlBridge.INSTANCE.clearSdlInitialized();
            android.util.Log.w("FGL", "SDL: launcher integration unavailable", e);
        }
        return false;
    }

    /** SdlBridge.reset() 调用：清空 SDL 通道缓存的窗口尺寸/按键状态 */
    @Keep
    public static void clearSdlBridgeState() {
        windowWidth = 0;
        windowHeight = 0;
        sMouseButtonState = 0;
    }

    /** LWJGL 3.4.1 sdl_hook 入口（native 侧直接调用此方法，签名对齐标准答案） */
    @Keep
    public static void nativeNotifyLauncher(int type, int... action) {
        notifyLauncher(type, action);
    }

    // ===== 9 个 RegisterNatives 目标（签名逐字一致）=====
    /** 把 Android Surface 交给 native（egl_bridge.c 的 setupBridgeWindow） */
    public static native void setupBridgeWindow(Object surface);

    @Keep @CriticalNative public static native void nativeSetUseInputStackQueue(boolean useInputStackQueue);
    @Keep public static native String nativeCharDiag();

    @Keep @CriticalNative private static native boolean nativeSendChar(char codepoint);
    @Keep @CriticalNative private static native boolean nativeSendCharMods(char codepoint, int mods);
    @Keep @CriticalNative private static native void nativeSendKey(int key, int scancode, int action, int mods);
    @Keep @CriticalNative private static native void nativeSendCursorPos(float x, float y);
    @Keep @CriticalNative private static native void nativeSendMouseButton(int button, int action, int mods);
    @Keep @CriticalNative private static native void nativeResetInputState();
    @Keep @CriticalNative private static native void nativeSendScroll(double xoffset, double yoffset);
    @Keep @CriticalNative public static native void nativeSendScreenSize(int width, int height);

    // 标准答案中额外的 native 方法（native 层通过符号名调用）
    @Keep public static native void nativeSetWindowAttrib(int attrib, int value);
    @Keep public static native void nativeSetGrabbing(boolean grab);
    @Keep public static native int getCurrentFps();
    private static native java.nio.ByteBuffer nativeCreateGamepadButtonBuffer();
    private static native java.nio.ByteBuffer nativeCreateGamepadAxisBuffer();

    static {
        // 与标准答案一致：缓冲区由本地方法分配，供 native 直接写入。
        // shell 场景 native 库可能尚未加载完成，失败时退化为直接缓冲区。
        java.nio.ByteBuffer buttons;
        java.nio.FloatBuffer axes;
        try {
            buttons = nativeCreateGamepadButtonBuffer();
            axes = nativeCreateGamepadAxisBuffer()
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        } catch (Throwable t) {
            buttons = java.nio.ByteBuffer.allocateDirect(32);
            axes = java.nio.ByteBuffer.allocateDirect(64)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        }
        sGamepadButtonBuffer = buttons;
        sGamepadAxisBuffer = axes;
    }

    // ===== GraphicOutputListener =====
    private static GraphicOutputListener sGraphicOutputListener;
    public static void setGraphicOutputListener(GraphicOutputListener listener) {
        sGraphicOutputListener = listener;
    }

    // ===== GLFW 常量（对齐标准答案）=====
    public static final int CLIPBOARD_COPY = 2000;
    public static final int CLIPBOARD_PASTE = 2001;
    public static final int CLIPBOARD_OPEN = 2002;

    public static volatile int windowWidth, windowHeight;
    public static volatile int physicalWidth, physicalHeight;
    public static float mouseX, mouseY, deltaX, deltaY;
    public static volatile boolean holdingAlt, holdingCapslock, holdingCtrl, holdingNumlock, holdingShift;
    public static final java.nio.ByteBuffer sGamepadButtonBuffer;
    public static final java.nio.FloatBuffer sGamepadAxisBuffer;
    public static boolean sGamepadDirectInput = false;

    private static int sMouseButtonState = 0;

    public static volatile int holdingMods = 0;

    public static int getCurrentMods() {
        int m = 0;
        if (holdingAlt) m |= 1;    // GLFW_MOD_ALT
        if (holdingCapslock) m |= 2;
        if (holdingCtrl) m |= 4;   // GLFW_MOD_CONTROL
        if (holdingNumlock) m |= 8;
        if (holdingShift) m |= 1;  // GLFW_MOD_SHIFT
        return m != 0 ? m : holdingMods;
    }

    // ===== 事件发送封装（保持 shell 原有 API 不变）=====
    public static native void nativeSendLwjgl2Key(int keycode, boolean isDown);
    public static void sendLwjgl2Key(int keycode, boolean isDown) {
        try { nativeSendLwjgl2Key(keycode, isDown); } catch (Throwable ignored) {}
    }
    public static void sendChar(char ch) {
        // MC 1.13+ 注册的是 CharMods 回调（GLFW_invoke_Char 为 NULL），
        // 必须走 CharMods 通道；老版本只有 Char 回调，先试 Char 再回退 CharMods。
        try {
            if (!nativeSendChar(ch)) nativeSendCharMods(ch, 0);
        } catch (Throwable ignored) {
            try { nativeSendCharMods(ch, 0); } catch (Throwable ignored2) {}
        }
    }

    // ===== 按键状态直接写入游戏侧 GLFW.keyDownBuffer =====
    // 原理：lwjglxx 的 Keyboard.isKeyDown(k) ->
    //          GLFW.glfwGetKey(win, toGlfwKey(k)) -> keyDownBuffer.get(k-31)
    // 所以只要让「游戏实际加载的那份 GLFW」的 buffer 有值，移动/背包就能生效。
    // 之前 native 用 FindClass 拿到的是另一份 GLFW（不同 classloader），
    // 写进去的是它自己的 buffer，游戏读不到。
    // 这里用**当前游戏线程的 context classloader** 取类，并在 Java 侧用
    // ByteBuffer.put(int,byte) 写入（direct/heap 都适用），带读回校验。
    private static Object sGlfwBufObj = null;
    private static java.lang.reflect.Method sBufPut = null;
    private static boolean sKeyBufTried = false;
    private static int sKeyBufDbg = 0;

    private static void writeKeyState(int glfwKey, boolean down) {
        try {
            if (!sKeyBufTried) {
                sKeyBufTried = true;
                // 关键：不能用 UI 线程的 contextClassLoader —— 那是 APK 侧的，
                // 会加载到只有 keyDownBuffer、没有 glfwGetKey 的 stub 类，
                // 写进去游戏永远读不到（实测 back=1 但游戏无反应）。
                // 按优先级尝试，并用「是否存在 glfwGetKey(long,int)」强制校验，
                // 只有真正的 LWJGL GLFW 类才算命中。
                java.util.LinkedHashSet<ClassLoader> cands = new java.util.LinkedHashSet<>();
                cands.add(CallbackBridge.class.getClassLoader());
                cands.add(Thread.currentThread().getContextClassLoader());
                cands.add(ClassLoader.getSystemClassLoader());

                Class<?> glfw = null;
                String how = "none";
                for (ClassLoader cl : cands) {
                    if (cl == null) continue;
                    try {
                        Class<?> c = Class.forName("org.lwjgl.glfw.GLFW", false, cl);
                        c.getMethod("glfwGetKey", long.class, int.class);   // stub 没有此方法
                        glfw = c;
                        how = "loader=" + cl.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(cl));
                        break;
                    } catch (Throwable ignore) { }
                }
                if (glfw == null) {
                    try {
                        Class<?> c = Class.forName("org.lwjgl.glfw.GLFW");
                        c.getMethod("glfwGetKey", long.class, int.class);
                        glfw = c;
                        how = "callerLoader";
                    } catch (Throwable t) {
                        android.util.Log.w("FGLInput", "GLFW(real) not found: " + t);
                        return;
                    }
                }
                java.lang.reflect.Field f = glfw.getField("keyDownBuffer");
                sGlfwBufObj = f.get(null);
                sBufPut = java.nio.ByteBuffer.class.getMethod("put", int.class, byte.class);
                boolean isDir = (sGlfwBufObj instanceof java.nio.ByteBuffer)
                        && ((java.nio.ByteBuffer) sGlfwBufObj).isDirect();
                android.util.Log.i("FGLInput", "GLFW real class OK: " + how
                        + " buf=" + sGlfwBufObj + " direct=" + isDir);
            }
            if (sGlfwBufObj != null && sBufPut != null && glfwKey >= 31 && glfwKey <= 348) {
                int idx = glfwKey - 31;
                sBufPut.invoke(sGlfwBufObj, idx, (byte) (down ? 1 : 0));
                byte back = ((java.nio.ByteBuffer) sGlfwBufObj).get(idx);
                if (sKeyBufDbg < 12) {
                    sKeyBufDbg++;
                    android.util.Log.i("FGLInput", "writeKey key=" + glfwKey + " idx=" + idx
                            + " val=" + (down ? 1 : 0) + " back=" + back);
                }
            }
        } catch (Throwable t) {
            if (sKeyBufDbg < 12) {
                sKeyBufDbg++;
                android.util.Log.w("FGLInput", "writeKey fail: " + t);
            }
        }
    }

    // ===== Cleanroom (lwjglxx) 键盘补发 =====
    // FCL 原版做法：LWJGLXX 的 Display.keyCallback 会把字母键的 keydown
    // 暂存，必须等一个 charMods 事件才真正投给游戏。虚拟按键只发 keydown
    // 没有 char，导致 WASD/E 卡在暂存区、永远不生效；而 F3/F5 等功能键
    // 不依赖字符所以正常——这与实测现象完全吻合。
    // 修复：Cleanroom 下，字母/数字/标点 keydown 且 keychar 为空时，
    // 由键位反查 Unicode 字符补发 CharMods + Char。
    private static volatile boolean sCleanroom = detectCleanroom();
    private static int sCharDbg = 0;

    /** 当前实例是否为 Cleanroom(lwjglxx) 运行时 */
    public static boolean isCleanroom() {
        return sCleanroom;
    }

    /** 由 native 在 GLFW 初始化阶段调用（native 用 getenv 读同一进程的 environ，
     *  比 System.getenv 可靠：Java 的 ProcessEnvironment 会在类初始化时快照
     *  environ，Os.setenv 之后再读就永远是旧值）。 */
    public static void setCleanroom(boolean v) {
        sCleanroom = v;
        logInit("cleanroom set by native -> " + v, v);
    }

    private static boolean detectCleanroom() {
        String src = "none";
        try {
            String v = System.getenv("FGL_LOADER_KIND");
            if (v != null) {
                src = "env=" + v;
                if ("CLEANROOM".equals(v)) { logInit("cleanroom via " + src, true); return true; }
            }
        } catch (Throwable ignored) { }
        try {
            String v = System.getProperty("fgl.loader.kind");
            if (v != null) {
                src = "prop=" + v;
                if ("CLEANROOM".equals(v)) { logInit("cleanroom via " + src, true); return true; }
            }
        } catch (Throwable ignored) { }
        logInit("cleanroom detect: " + src + " -> false", false);
        return false;
    }

    private static void logInit(String msg, boolean ok) {
        try { android.util.Log.i("FGLInput", msg); } catch (Throwable ignored) { }
    }

    /* ===== GLFW 键码 -> 字符（纯查表，零 Android API 依赖）=====
     * 之前用 KeyCharacterMap.load(VIRTUAL_KEYBOARD) 做静态初始化，
     * 它需要 Android framework 的 InputManager 服务；CallbackBridge 却在
     * JVM 里加载，静态初始化失败会让整个类不可用（0.9.183 启动即崩）。
     * 这里改为纯字符映射，不调用任何 Android API，绝对安全。 */
    private static char glfwToChar(int code, int mods) {
        final boolean shift = (mods & 1) != 0;
        if (code >= 65 && code <= 90) {                    // A-Z
            char c = (char) ('a' + (code - 65));
            return shift ? Character.toUpperCase(c) : c;
        }
        if (code >= 48 && code <= 57) {                    // 0-9
            if (!shift) return (char) code;
            final String shifted = ")!@#$%^&*(";
            return shifted.charAt(code - 48);
        }
        switch (code) {
            case 32: return ' ';
            case 45: return shift ? '_' : '-';
            case 61: return shift ? '+' : '=';
            case 91: return shift ? '{' : '[';
            case 93: return shift ? '}' : ']';
            case 92: return shift ? '|' : '\\';
            case 59: return shift ? ':' : ';';
            case 39: return shift ? '"' : '\'';
            case 96: return shift ? '~' : '`';
            case 44: return shift ? '<' : ',';
            case 46: return shift ? '>' : '.';
            case 47: return shift ? '?' : '/';
            default: return '\u0000';
        }
    }

    /** 该键是否需要补字符（字母/数字/可打印标点） */
    private static boolean needsChar(int code) {
        return (code >= 65 && code <= 90) || (code >= 48 && code <= 57)
                || code == 32 || (code >= 44 && code <= 47) || code == 59 || code == 61
                || code == 91 || code == 92 || code == 93 || code == 96 || code == 39 || code == 45;
    }

    public static void sendKeycode(int keycode, char keychar, int scancode, int modifiers, boolean isDown) {
        writeKeyState(keycode, isDown);

        // 补字符：虚拟按键传入的 keychar 恒为 0，Cleanroom 的 lwjglxx 需要字符
        // 与 keydown 合并才会把事件投给游戏。
        char toSend = keychar;
        if (toSend == '\u0000' && isDown && needsChar(keycode)) {
            toSend = glfwToChar(keycode, modifiers);
        }
        final boolean hasChar = toSend != '\u0000' && !Character.isISOControl(toSend);

        if (sCharDbg < 30) {
            sCharDbg++;
            try {
                android.util.Log.i("FGLInput", "sendKeycode key=" + keycode
                        + " char=" + (int) toSend
                        + " down=" + isDown
                        + " cleanroom=" + sCleanroom
                        + " sc=" + scancode + " mods=" + modifiers);
            } catch (Throwable ignored) { }
        }

        // ===== 顺序无条件与 FCL 一致：keydown 先，char 后 =====
        // FCL 的 sendKeycode 第一行就是 nativeSendKey(...)，随后才
        // nativeSendCharMods / nativeSendChar。这个顺序是必须的：
        // Cleanroom 的 lwjglxx(org.lwjglx) 在 Display.keyCallback 里会把字母/
        // 数字/标点的 keydown「暂存」，等 charMods 到达才合并投递。
        // 若 char 先发、keydown 后到，keydown 会一直滞留在暂存区，
        // 直到下一次某个字符事件把它一起带出去 —— 症状正是
        // 「按过 C 之后，再推摇杆前进，触发的却是 C」。
        nativeSendKey(keycode, scancode, isDown ? 1 : 0, modifiers);
        if (isDown && hasChar) {
            nativeSendCharMods(toSend, modifiers);
            nativeSendChar(toSend);
        }
    }

    public static void sendKeyPress(int keyCode, int scancode, int modifiers, boolean status) {
        sendKeycode(keyCode, '\u0000', scancode, modifiers, status);
    }

    public static void sendKeyPress(int keyCode) {
        sendKeycode(keyCode, '\u0000', 0, getCurrentMods(), true);
        sendKeycode(keyCode, '\u0000', 0, getCurrentMods(), false);
    }

    public static void sendMouseKeycode(int button, int modifiers, boolean isDown) {
        nativeSendMouseButton(button, isDown ? 1 : 0, modifiers);
    }

    public static void sendMouseButton(int button, boolean status) {
        sendMouseKeycode(button, getCurrentMods(), status);
    }

    public static void sendCursorPos(float x, float y) {
        mouseX = x; mouseY = y;
        nativeSendCursorPos(x, y);
    }

    public static void sendScroll(double x, double y) {
        nativeSendScroll(x, y);
    }

    public static void sendScreenSize(int w, int h) {
        windowWidth = w; windowHeight = h;
        nativeSendScreenSize(w, h);
    }

    public static void sendUpdateWindowSize(int w, int h) {
        windowWidth = w; windowHeight = h;
        nativeSendScreenSize(w, h);
    }

    public static void resetInputState() {
        nativeResetInputState();
        deltaX = 0f; deltaY = 0f; sMouseButtonState = 0;
    }

    public static boolean isGrabbing() {
        return grabbing;
    }
    private static volatile boolean grabbing = false;
}
