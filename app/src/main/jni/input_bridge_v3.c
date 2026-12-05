/*
 * V3 input bridge implementation.
 *
 * Status:
 * - Active development
 * - Works with some bugs:
 *  + Modded versions gives broken stuff..
 *
 * 
 * - Implements glfwSetCursorPos() to handle grab camera pos correctly.
 */

#include <assert.h>
#include <dlfcn.h>
#include <jni.h>
#include <stdlib.h>
#include <stdint.h>
#include <string.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <math.h>
#include <android/log.h>

#include "environ/environ.h"
#include "log.h"
#include "jvm_hooks/jvm_hooks.h"
#include "native_hooks/native_hooks.h"
#include "utils.h"



/* 加载器类型：CLEANROOM 用自定义 classloader，必须跳过手动 native hook/RegisterNatives */
static bool fgl_is_cleanroom_loader(void) {
    const char *k = getenv("FGL_LOADER_KIND");
    return k != NULL && strcmp(k, "CLEANROOM") == 0;
}

#define EVENT_TYPE_CHAR 1000
#define EVENT_TYPE_CHAR_MODS 1001
#define EVENT_TYPE_CURSOR_ENTER 1002
#define EVENT_TYPE_KEY 1005
#define EVENT_TYPE_MOUSE_BUTTON 1006
#define EVENT_TYPE_SCROLL 1007

static void registerFunctions(JNIEnv *env);

JNIEXPORT jboolean JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeNotifyLauncher(JNIEnv* env, __attribute__((unused)) jclass clazz, jint type, jintArray action) {
    TRY_ATTACH_ENV(dvm_env, pojav_environ->dalvikJavaVMPtr, "nativeNotifyLauncher failed!\n",);
    jboolean result = (*dvm_env)->CallStaticBooleanMethod(dvm_env, pojav_environ->bridgeClazz,
                                                          pojav_environ->method_notifyLauncher, type, convertIntArrayJVM(env, dvm_env, action));
    if ((*dvm_env)->ExceptionCheck(dvm_env)) {
        (*dvm_env)->ExceptionDescribe(dvm_env);
        (*dvm_env)->ExceptionClear(dvm_env);
        return JNI_FALSE;
    }
    return result;
}

jint JNI_OnLoad(JavaVM *vm, __attribute__((unused)) void *reserved) {
    if (pojav_environ->dalvikJavaVMPtr == NULL) {
        __android_log_print(ANDROID_LOG_INFO, "Native", "Saving DVM environ...");
        //Save dalvik global JavaVM pointer
        pojav_environ->dalvikJavaVMPtr = vm;
        (*vm)->GetEnv(vm, (void **) &pojav_environ->dalvikJNIEnvPtr_ANDROID, JNI_VERSION_1_4);
        pojav_environ->bridgeClazz = (*pojav_environ->dalvikJNIEnvPtr_ANDROID)->NewGlobalRef(
                pojav_environ->dalvikJNIEnvPtr_ANDROID,
                (*pojav_environ->dalvikJNIEnvPtr_ANDROID)->FindClass(
                        pojav_environ->dalvikJNIEnvPtr_ANDROID, "org/lwjgl/glfw/CallbackBridge"));
        pojav_environ->method_accessAndroidClipboard = (*pojav_environ->dalvikJNIEnvPtr_ANDROID)->GetStaticMethodID(
                pojav_environ->dalvikJNIEnvPtr_ANDROID, pojav_environ->bridgeClazz,
                "accessAndroidClipboard", "(ILjava/lang/String;)Ljava/lang/String;");
        pojav_environ->method_onGrabStateChanged = (*pojav_environ->dalvikJNIEnvPtr_ANDROID)->GetStaticMethodID(
                pojav_environ->dalvikJNIEnvPtr_ANDROID, pojav_environ->bridgeClazz,
                "onGrabStateChanged", "(Z)V");
        pojav_environ->method_onDirectInputEnable = (*pojav_environ->dalvikJNIEnvPtr_ANDROID)->GetStaticMethodID(
                pojav_environ->dalvikJNIEnvPtr_ANDROID, pojav_environ->bridgeClazz,
                "onDirectInputEnable", "()V");
        pojav_environ->method_notifyLauncher = (*pojav_environ->dalvikJNIEnvPtr_ANDROID)->GetStaticMethodID(
                pojav_environ->dalvikJNIEnvPtr_ANDROID, pojav_environ->bridgeClazz,
                "notifyLauncher", "(I[I)Z");
        pojav_environ->isUseStackQueueCall = JNI_FALSE;
    } else if (pojav_environ->dalvikJavaVMPtr != vm) {
        __android_log_print(ANDROID_LOG_INFO, "Native", "Saving JVM environ...");
        pojav_environ->runtimeJavaVMPtr = vm;
        (*vm)->GetEnv(vm, (void **) &pojav_environ->runtimeJNIEnvPtr_JRE, JNI_VERSION_1_4);
        JNIEnv *vmEnv = pojav_environ->runtimeJNIEnvPtr_JRE;
        // Cleanroom 用自定义 classloader，hookExec 的 RegisterNatives(forkAndExec)
        // 和 installLwjglDlopenHook 的 FindClass/RegisterNatives 都会触发
        // "different classloader" → Foundation System.exit(0)。这两个 hook 只给
        // lwjgl3ify/GTNH 用，Cleanroom 全部跳过。
        if (!fgl_is_cleanroom_loader()) {
            hookExec(vmEnv);
            installLwjglDlopenHook(vmEnv);
        } else {
            __android_log_print(ANDROID_LOG_INFO, "FGL", "JNI_OnLoad: SKIP hooks (cleanroom)");
        }
        installEMUIIteratorMititgation(vmEnv);
    }

    if (pojav_environ->dalvikJavaVMPtr == vm) {
        //perform in all DVM instances, not only during first ever set up
        JNIEnv *env;
        (*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_4);
        registerFunctions(env);
    }
    pojav_environ->isGrabbing = JNI_FALSE;

    return JNI_VERSION_1_4;
}

/**
 * JRE 侧显式注册：libpojavexec 已被 Dalvik 加载，JRE 再 loadLibrary 不会触发第二次
 * JNI_OnLoad，导致 runtimeJavaVMPtr 一直是 NULL（glfwInit → pojavInit 段错误）。
 * 由 FglWrapper 在 JRE 里调用本方法，把 JRE 的 JavaVM 补进来。
 */
JNIEXPORT void JNICALL
Java_com_fusiongl_shell_JreVm_nativeRegister(JNIEnv *env, __attribute__((unused)) jclass clazz) {
    JavaVM *vm = NULL;
    if ((*env)->GetJavaVM(env, &vm) != JNI_OK || vm == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FGL", "JreVm: GetJavaVM failed");
        return;
    }
    if (pojav_environ->runtimeJavaVMPtr == vm) return;
    __android_log_print(ANDROID_LOG_INFO, "FGL", "JreVm: saving JRE JavaVM %p", (void *) vm);
    pojav_environ->runtimeJavaVMPtr = vm;
    (*vm)->GetEnv(vm, (void **) &pojav_environ->runtimeJNIEnvPtr_JRE, JNI_VERSION_1_4);
    JNIEnv *vmEnv = pojav_environ->runtimeJNIEnvPtr_JRE;
    if (vmEnv != NULL) {
        hookExec(vmEnv);
        installLwjglDlopenHook(vmEnv);
        installEMUIIteratorMititgation(vmEnv);
    }
}

/**
 * 初始化 GLFW/JVM 侧通信所需的方法 ID 与按键缓冲。
 * 由 GLFW.java 静态块在类加载后调用——GLFW 的加载时机远晚于 pojavexec 被 dlopen，
 * 此时才能保证 FindClass 成功。
 */
/* 用于「写入后读回」自检：直接调用游戏侧的 GLFW.glfwGetKey，
 * 验证我们写的 keyDownBuffer 与它读的是不是同一块内存。 */
static jmethodID g_glfwGetKeyMethod = NULL;
/* lwjglxx 键盘注入（懒加载）。绝不在 fglInitGlfwBridge 阶段加载
 * org.lwjglx.input.Keyboard：其 <clinit> 会走 Sys.<clinit> -> GLFW.glfwInit，
 * 与正在进行的 GLFW 初始化形成循环依赖，直接把启动打崩（已实测踩过）。 */
static jobject   g_gameLoader  = NULL;
static jclass    g_kbClass     = NULL;
static jmethodID g_addKeyEvent = NULL;
static int       g_kbState     = 0;   /* 0=未尝试 1=可用 -1=不可用 */

/* GLFW 类在进程里可能有两份：
 *   a) APK dex 里的 stub（只有 keyDownBuffer/mouseDownBuffer 字段，没有 glfwGetKey）
 *   b) 游戏 classpath 里 lwjgl jar 的完整版（lwjglxx 的 Keyboard.isKeyDown 调它的 glfwGetKey）
 * native 原来绑到 a) 上，而游戏读 b) 的 keyDownBuffer，两边不是同一块内存，
 * 导致字母键（走 glfwGetKey 轮询）全部失效，只有 F3/F5 这类走 callback 的键能用。
 * 这里改为优先绑定「真正有 glfwGetKey 方法」的那一份。 */
static int glfwHasGetKey(JNIEnv *env, jclass cls) {
    if (cls == NULL) return 0;
    jmethodID m = (*env)->GetStaticMethodID(env, cls, "glfwGetKey", "(JI)I");
    if (m != NULL) return 1;
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    return 0;
}

/* 用某个类的 ClassLoader 去加载 org.lwjgl.glfw.GLFW，拿到游戏侧的完整版 */
static jclass loadGlfwViaClassLoaderOf(JNIEnv *env, jclass anchorCls) {
    if (anchorCls == NULL) return NULL;
    jclass classCls = (*env)->FindClass(env, "java/lang/Class");
    if (classCls == NULL) { (*env)->ExceptionClear(env); return NULL; }
    jmethodID getLoader = (*env)->GetMethodID(env, classCls, "getClassLoader",
                                              "()Ljava/lang/ClassLoader;");
    if (getLoader == NULL) { (*env)->ExceptionClear(env); return NULL; }
    jobject loader = (*env)->CallObjectMethod(env, anchorCls, getLoader);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return NULL; }
    if (loader == NULL) return NULL;

    jclass clCls = (*env)->FindClass(env, "java/lang/ClassLoader");
    if (clCls == NULL) { (*env)->ExceptionClear(env); return NULL; }
    jmethodID loadClass = (*env)->GetMethodID(env, clCls, "loadClass",
                                              "(Ljava/lang/String;)Ljava/lang/Class;");
    if (loadClass == NULL) { (*env)->ExceptionClear(env); return NULL; }
    jstring nm = (*env)->NewStringUTF(env, "org.lwjgl.glfw.GLFW");
    jobject clsObj = (*env)->CallObjectMethod(env, loader, loadClass, nm);
    (*env)->DeleteLocalRef(env, nm);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return NULL; }
    return (jclass) clsObj;
}

static jclass findGameGlfwClass(JNIEnv *env) {
    /* 1) 直接找：若当前 classloader 就是游戏侧，直接命中完整版 */
    jclass direct = (*env)->FindClass(env, "org/lwjgl/glfw/GLFW");
    if (glfwHasGetKey(env, direct)) {
        __android_log_print(ANDROID_LOG_INFO, "FGL",
                            "GLFW class: direct FindClass has glfwGetKey -> OK");
        return direct;
    }
    if (direct != NULL) (*env)->DeleteLocalRef(env, direct);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);

    /* 2) 通过游戏专属类的 classloader 反查（这些类只存在于游戏 classpath） */
    static const char *anchors[] = {
            "org/lwjglx/input/Keyboard",              /* lwjglxx（Cleanroom 用） */
            "net/minecraft/client/main/Main",         /* 原版/Forge */
            "top/outlands/foundation/boot/Foundation" /* Cleanroom 启动器 */
    };
    for (int i = 0; i < 3; i++) {
        jclass a = (*env)->FindClass(env, anchors[i]);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        if (a == NULL) continue;
        jclass g = loadGlfwViaClassLoaderOf(env, a);
        (*env)->DeleteLocalRef(env, a);
        if (glfwHasGetKey(env, g)) {
            __android_log_print(ANDROID_LOG_INFO, "FGL",
                                "GLFW class: via anchor %s -> has glfwGetKey OK", anchors[i]);
            return g;
        }
        if (g != NULL) (*env)->DeleteLocalRef(env, g);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }

    /* 3) 兜底：用 system classloader */
    jclass clsCls = (*env)->FindClass(env, "java/lang/ClassLoader");
    if (clsCls != NULL) {
        jmethodID getSys = (*env)->GetStaticMethodID(env, clsCls, "getSystemClassLoader",
                                                     "()Ljava/lang/ClassLoader;");
        if (getSys != NULL) {
            jobject sys = (*env)->CallStaticObjectMethod(env, clsCls, getSys);
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
            if (sys != NULL) {
                jclass clCls = (*env)->FindClass(env, "java/lang/ClassLoader");
                jmethodID loadClass = (*env)->GetMethodID(env, clCls, "loadClass",
                                                          "(Ljava/lang/String;)Ljava/lang/Class;");
                jstring nm = (*env)->NewStringUTF(env, "org.lwjgl.glfw.GLFW");
                jobject g2 = (*env)->CallObjectMethod(env, sys, loadClass, nm);
                (*env)->DeleteLocalRef(env, nm);
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                if (glfwHasGetKey(env, (jclass) g2)) return (jclass) g2;
            }
        }
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }
    __android_log_print(ANDROID_LOG_ERROR, "FGL",
                        "GLFW class: no class with glfwGetKey found (keyboard state may break)");
    return NULL;
}

void fglInitGlfwBridge(void) {
    if (pojav_environ->runtimeJavaVMPtr == NULL) return;
    if (pojav_environ->method_internalChangeMonitorSize != NULL) return; /* 已初始化 */
    JNIEnv *vmEnv;
    (*pojav_environ->runtimeJavaVMPtr)->GetEnv(pojav_environ->runtimeJavaVMPtr, (void **) &vmEnv,
                                               JNI_VERSION_1_4);
    jclass glfwCls = findGameGlfwClass(vmEnv);
    if (glfwCls == NULL) {
        (*vmEnv)->ExceptionClear(vmEnv);
        __android_log_print(ANDROID_LOG_ERROR, "FGL", "fglInitGlfwBridge: GLFW class not found");
        return;
    }
    pojav_environ->vmGlfwClass = (*vmEnv)->NewGlobalRef(vmEnv, glfwCls);
    (*vmEnv)->DeleteLocalRef(vmEnv, glfwCls);
    pojav_environ->method_glftSetWindowAttrib = (*vmEnv)->GetStaticMethodID(
            vmEnv, pojav_environ->vmGlfwClass, "glfwSetWindowAttrib", "(JII)V");
    pojav_environ->method_internalWindowSizeChanged = (*vmEnv)->GetStaticMethodID(
            vmEnv, pojav_environ->vmGlfwClass, "internalWindowSizeChanged", "(J)V");
    pojav_environ->method_internalChangeMonitorSize = (*vmEnv)->GetStaticMethodID(
            vmEnv, pojav_environ->vmGlfwClass, "internalChangeMonitorSize", "(II)V");
    // 真实 lwjgl jar 的 GLFW 没有我们 stub 里的 keyDownBuffer/mouseDownBuffer 字段。
    // 找不到就跳过（NULL 检查），否则 GetStaticFieldID 失败会把异常留给后续 JNI 调用，
    // 触发 Foundation exit(0)。
    jfieldID field_keyDownBuffer = (*vmEnv)->GetStaticFieldID(
            vmEnv, pojav_environ->vmGlfwClass, "keyDownBuffer", "Ljava/nio/ByteBuffer;");
    if ((*vmEnv)->ExceptionCheck(vmEnv)) { (*vmEnv)->ExceptionClear(vmEnv); field_keyDownBuffer = NULL; }
    if (field_keyDownBuffer != NULL) {
        jobject keyDownBufferJ = (*vmEnv)->GetStaticObjectField(
                vmEnv, pojav_environ->vmGlfwClass, field_keyDownBuffer);
        if ((*vmEnv)->ExceptionCheck(vmEnv)) (*vmEnv)->ExceptionClear(vmEnv);
        jbyte *addr = NULL;
        if (keyDownBufferJ != NULL)
            addr = (*vmEnv)->GetDirectBufferAddress(vmEnv, keyDownBufferJ);
        /* 兜底：若字段还是 null（GLFW.<clinit> 尚未跑完）或不是 direct buffer，
         * 自己造一块 direct 内存写回静态字段。JNI 允许改 final 字段，
         * 这样 lwjglxx 的 glfwGetKey 读到的就是我们写的这块。 */
        if (addr == NULL) {
            void *own = calloc(1, 320);
            if (own != NULL) {
                jobject nb = (*vmEnv)->NewDirectByteBuffer(vmEnv, own, 320);
                if (nb != NULL) {
                    (*vmEnv)->SetStaticObjectField(vmEnv, pojav_environ->vmGlfwClass,
                                                   field_keyDownBuffer, nb);
                    if ((*vmEnv)->ExceptionCheck(vmEnv)) (*vmEnv)->ExceptionClear(vmEnv);
                    addr = (jbyte *) own;
                }
            }
        }
        pojav_environ->keyDownBuffer = addr;
        /* 保存游戏侧 classloader，供 fglEnsureKeyboard 懒加载 Keyboard 使用。
         * 只取引用、不加载任何游戏类，避免在 GLFW.<clinit> 期间触发
         * Keyboard.<clinit> 造成循环依赖。 */
        {
            jclass classCls = (*vmEnv)->FindClass(vmEnv, "java/lang/Class");
            if (classCls != NULL) {
                jmethodID getLoader = (*vmEnv)->GetMethodID(
                        vmEnv, classCls, "getClassLoader", "()Ljava/lang/ClassLoader;");
                if (getLoader != NULL) {
                    jobject ld = (*vmEnv)->CallObjectMethod(
                            vmEnv, pojav_environ->vmGlfwClass, getLoader);
                    if ((*vmEnv)->ExceptionCheck(vmEnv)) (*vmEnv)->ExceptionClear(vmEnv);
                    if (ld != NULL) g_gameLoader = (*vmEnv)->NewGlobalRef(vmEnv, ld);
                }
                (*vmEnv)->DeleteLocalRef(vmEnv, classCls);
            }
            if ((*vmEnv)->ExceptionCheck(vmEnv)) (*vmEnv)->ExceptionClear(vmEnv);
            __android_log_print(ANDROID_LOG_INFO, "FGL",
                                "game classloader saved: %p", (void *) g_gameLoader);
        }
        g_glfwGetKeyMethod = (*vmEnv)->GetStaticMethodID(
                vmEnv, pojav_environ->vmGlfwClass, "glfwGetKey", "(JI)I");
        if ((*vmEnv)->ExceptionCheck(vmEnv)) { (*vmEnv)->ExceptionClear(vmEnv); g_glfwGetKeyMethod = NULL; }
        __android_log_print(ANDROID_LOG_INFO, "FGL",
                            "keyDownBuffer: obj=%p addr=%p getKey=%p isDirect=%d",
                            (void *) keyDownBufferJ, (void *) addr,
                            (void *) g_glfwGetKeyMethod,
                            keyDownBufferJ != NULL && addr != NULL);
    } else {
        __android_log_print(ANDROID_LOG_ERROR, "FGL", "keyDownBuffer: field NOT FOUND");
    }

    jfieldID field_mouseDownBuffer = (*vmEnv)->GetStaticFieldID(
            vmEnv, pojav_environ->vmGlfwClass, "mouseDownBuffer", "Ljava/nio/ByteBuffer;");
    if ((*vmEnv)->ExceptionCheck(vmEnv)) { (*vmEnv)->ExceptionClear(vmEnv); field_mouseDownBuffer = NULL; }
    if (field_mouseDownBuffer != NULL) {
        jobject mouseDownBufferJ = (*vmEnv)->GetStaticObjectField(
                vmEnv, pojav_environ->vmGlfwClass, field_mouseDownBuffer);
        if ((*vmEnv)->ExceptionCheck(vmEnv)) (*vmEnv)->ExceptionClear(vmEnv);
        jbyte *maddr = NULL;
        if (mouseDownBufferJ != NULL)
            maddr = (*vmEnv)->GetDirectBufferAddress(vmEnv, mouseDownBufferJ);
        if (maddr == NULL) {
            void *own = calloc(1, 16);
            if (own != NULL) {
                jobject nb = (*vmEnv)->NewDirectByteBuffer(vmEnv, own, 16);
                if (nb != NULL) {
                    (*vmEnv)->SetStaticObjectField(vmEnv, pojav_environ->vmGlfwClass,
                                                   field_mouseDownBuffer, nb);
                    if ((*vmEnv)->ExceptionCheck(vmEnv)) (*vmEnv)->ExceptionClear(vmEnv);
                    maddr = (jbyte *) own;
                }
            }
        }
        pojav_environ->mouseDownBuffer = maddr;
        __android_log_print(ANDROID_LOG_INFO, "FGL",
                            "mouseDownBuffer: obj=%p addr=%p", (void *) mouseDownBufferJ, (void *) maddr);
    } else {
        __android_log_print(ANDROID_LOG_ERROR, "FGL", "mouseDownBuffer: field NOT FOUND");
    }
    if ((*vmEnv)->ExceptionCheck(vmEnv)) (*vmEnv)->ExceptionClear(vmEnv);

    /* LWJGL2/lwjglx：MC 1.7~1.12 的 Keyboard.isKeyDown 读 GLFWInputImplementation.key_down_buffer，
     * 与上面的 GLFW.keyDownBuffer 是两套数据；必须缓存 putKeyboardEvent 才能注入。 */
    /* lwjglxx（Cleanroom）：org.lwjglx.input.Keyboard.addKeyEvent(int,boolean) 静态方法。
     * 它直接收 LWJGL2 键码、不做 toLwjglKey 转换，也不经过 GLFW.keyDownBuffer，
     * 是绕过 buffer/JIT 问题的最可靠注入点。 */
#if 0 /* 0.9.161 起暂时禁用：这段 JNI 类查找在 fglInitGlfwBridge 早期执行，
       * 若 FindClass 用错 classloader 会留下未决异常，导致 Foundation exit(0)
       * ——表现为「启动即崩」。等确认安全时机后再启用。 */
    {
        jclass kbCls = (*vmEnv)->FindClass(vmEnv, "org/lwjglx/input/Keyboard");
        if (kbCls != NULL) {
            pojav_environ->clazzLwjglxKeyboard = (*vmEnv)->NewGlobalRef(vmEnv, kbCls);
            pojav_environ->method_addKeyEvent = (*vmEnv)->GetStaticMethodID(
                    vmEnv, kbCls, "addKeyEvent", "(IZ)V");
            (*vmEnv)->DeleteLocalRef(vmEnv, kbCls);
            if ((*vmEnv)->ExceptionCheck(vmEnv)) (*vmEnv)->ExceptionClear(vmEnv);
            __android_log_print(ANDROID_LOG_INFO, "FGL",
                                "lwjglxx Keyboard.addKeyEvent cached: cls=%p m=%p",
                                (void *) pojav_environ->clazzLwjglxKeyboard,
                                (void *) pojav_environ->method_addKeyEvent);
        } else {
            (*vmEnv)->ExceptionClear(vmEnv);
            __android_log_print(ANDROID_LOG_WARN, "FGL",
                                "org/lwjglx/input/Keyboard not found (not lwjglxx?)");
        }
    }

#endif /* lwjglxx 查找块 */
    jclass lxCls = (*vmEnv)->FindClass(vmEnv, "org/lwjgl/input/GLFWInputImplementation");
    if (lxCls != NULL) {
        pojav_environ->clazzLwjglxInput = (*vmEnv)->NewGlobalRef(vmEnv, lxCls);
        pojav_environ->field_lwjglxSingleton = (*vmEnv)->GetStaticFieldID(
                vmEnv, lxCls, "singleton", "Lorg/lwjgl/input/GLFWInputImplementation;");
        pojav_environ->method_putKeyboardEvent = (*vmEnv)->GetMethodID(
                vmEnv, lxCls, "putKeyboardEvent", "(IBIJZ)V");
        (*vmEnv)->DeleteLocalRef(vmEnv, lxCls);
        if ((*vmEnv)->ExceptionCheck(vmEnv)) { (*vmEnv)->ExceptionClear(vmEnv); }
        __android_log_print(ANDROID_LOG_INFO, "FGL", "lwjglx input bridge cached: put=%p",
                            (void*)pojav_environ->method_putKeyboardEvent);
    } else {
        (*vmEnv)->ExceptionClear(vmEnv);
        __android_log_print(ANDROID_LOG_INFO, "FGL", "no lwjglx (lwjgl3 game)");
    }

    __android_log_print(ANDROID_LOG_INFO, "FGL", "glfw bridge initialised");
}

/* 通过 lwjglx 注入键盘状态（供 MC 1.7~1.12 使用）。
 * key 是 LWJGL2/Linux keycode（不是 GLFW 键码）。 */
/* 懒加载 org.lwjglx.input.Keyboard.addKeyEvent(int,boolean)。
 * 由 fglPutKeyEvent 在「第一次按键」时调用 —— 那时游戏已运行、
 * GLFW 初始化早已完成，Keyboard.<clinit> 可以安全执行。 */
static void fglEnsureKeyboard(JNIEnv *env) {
    if (g_kbState != 0) return;
    g_kbState = -1;
    if (g_gameLoader == NULL) {
        __android_log_print(ANDROID_LOG_WARN, "FGL",
                            "lwjglxx Keyboard: no game classloader");
        return;
    }
    jclass clCls = (*env)->FindClass(env, "java/lang/ClassLoader");
    if (clCls == NULL) { (*env)->ExceptionClear(env); return; }
    jmethodID loadClass = (*env)->GetMethodID(
            env, clCls, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
    (*env)->DeleteLocalRef(env, clCls);
    if (loadClass == NULL) { (*env)->ExceptionClear(env); return; }

    jstring nm = (*env)->NewStringUTF(env, "org.lwjglx.input.Keyboard");
    jobject kb = (*env)->CallObjectMethod(env, g_gameLoader, loadClass, nm);
    (*env)->DeleteLocalRef(env, nm);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        __android_log_print(ANDROID_LOG_WARN, "FGL", "lwjglxx Keyboard: load failed");
        return;
    }
    if (kb == NULL) return;
    g_kbClass = (jclass) (*env)->NewGlobalRef(env, kb);
    g_addKeyEvent = (*env)->GetStaticMethodID(env, g_kbClass, "addKeyEvent", "(IZ)V");
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        g_addKeyEvent = NULL;
        __android_log_print(ANDROID_LOG_WARN, "FGL",
                            "lwjglxx Keyboard: addKeyEvent not found");
        return;
    }
    g_kbState = 1;
    __android_log_print(ANDROID_LOG_INFO, "FGL",
                        "lwjglxx Keyboard ready: cls=%p addKeyEvent=%p",
                        (void *) g_kbClass, (void *) g_addKeyEvent);
}

static void fglPutKeyEvent(jint lwjgl2Key, jboolean down) {
    JNIEnv *vmEnv;
    jobject singleton;
    if (pojav_environ->runtimeJavaVMPtr == NULL) return;
    if (lwjgl2Key < 0 || lwjgl2Key > 255) return;

    /* ===== 主路径：lwjglxx Keyboard.addKeyEvent（懒加载）=====
     * 直接收 LWJGL2 键码、不做转换、不碰 keyDownBuffer，与 F3/F5 用的是
     * 同一个 Keyboard.queue，因此 WASD/E 走这里必然到达游戏。 */
    vmEnv = get_attached_env(pojav_environ->runtimeJavaVMPtr);
    if (vmEnv != NULL) {
        fglEnsureKeyboard(vmEnv);
        if (g_kbState == 1 && g_kbClass != NULL && g_addKeyEvent != NULL) {
            (*vmEnv)->CallStaticVoidMethod(vmEnv, g_kbClass, g_addKeyEvent,
                                           lwjgl2Key, down ? JNI_TRUE : JNI_FALSE);
            if ((*vmEnv)->ExceptionCheck(vmEnv)) (*vmEnv)->ExceptionClear(vmEnv);
            static int dbgK = 0;
            if (dbgK < 16) {
                dbgK++;
                __android_log_print(ANDROID_LOG_INFO, "FGL",
                                    "addKeyEvent(lwjgl2=%d, down=%d)", lwjgl2Key, down ? 1 : 0);
            }
            return;
        }
    }

    /* 优先：lwjglxx 的 org.lwjglx.input.Keyboard.addKeyEvent(int,boolean)（静态）。
     * 这条路径不碰 GLFW.keyDownBuffer，也不做 GLFW→LWJGL2 转换，
     * 直接把 LWJGL2 键码塞进 Keyboard.queue，MC 的 runTick 会读到并
     * KeyBinding.setKeyBindState(...)，WASD/E 才有反应。 */
#if 0 /* 同上：0.9.161 禁用 lwjglxx 注入，回到 0.9.152 行为 */
    if (pojav_environ->clazzLwjglxKeyboard != NULL &&
        pojav_environ->method_addKeyEvent != NULL) {
        vmEnv = get_attached_env(pojav_environ->runtimeJavaVMPtr);
        if (vmEnv != NULL) {
            (*vmEnv)->CallStaticVoidMethod(vmEnv, pojav_environ->clazzLwjglxKeyboard,
                                           pojav_environ->method_addKeyEvent,
                                           lwjgl2Key, down ? JNI_TRUE : JNI_FALSE);
            if ((*vmEnv)->ExceptionCheck(vmEnv)) (*vmEnv)->ExceptionClear(vmEnv);
            static int dbg = 0;
            if (dbg < 12) {
                dbg++;
                __android_log_print(ANDROID_LOG_INFO, "FGL",
                                    "addKeyEvent key=%d down=%d (lwjglxx)", lwjgl2Key, down ? 1 : 0);
            }
            return;
        }
    }

#endif /* lwjglxx 注入块 */
    /* 回退：真 LWJGL2 的 GLFWInputImplementation.putKeyboardEvent(...) */
    if (pojav_environ->method_putKeyboardEvent == NULL ||
        pojav_environ->field_lwjglxSingleton == NULL ||
        pojav_environ->clazzLwjglxInput == NULL) return;
    vmEnv = get_attached_env(pojav_environ->runtimeJavaVMPtr);
    if (vmEnv == NULL) return;
    singleton = (*vmEnv)->GetStaticObjectField(
            vmEnv, pojav_environ->clazzLwjglxInput, pojav_environ->field_lwjglxSingleton);
    if (singleton != NULL) {
        (*vmEnv)->CallVoidMethod(vmEnv, singleton, pojav_environ->method_putKeyboardEvent,
                                 lwjgl2Key, (jbyte) (down ? 1 : 0), (jint) 0,
                                 (jlong) 0, JNI_FALSE);
        if ((*vmEnv)->ExceptionCheck(vmEnv)) {
            (*vmEnv)->ExceptionClear(vmEnv);
        }
        (*vmEnv)->DeleteLocalRef(vmEnv, singleton);
    }
}

/* JNI: 虚拟按键 → lwjglx 键盘状态（MC 1.7~1.12 唯一有效路径） */
JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeSendLwjgl2Key(JNIEnv *env, jclass clazz,
                                                      jint lwjgl2Key, jboolean down) {
    (void) env; (void) clazz;
    fglPutKeyEvent(lwjgl2Key, down);
}

JNIEXPORT void JNICALL
JavaCritical_org_lwjgl_glfw_CallbackBridge_nativeSendLwjgl2Key(jint lwjgl2Key, jboolean down) {
    fglPutKeyEvent(lwjgl2Key, down);
}

JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_nativeInitializeGLFWNativeBridge(JNIEnv *env, jclass clazz) {
    // 用调用方传入的 clazz（Cleanroom/modlauncher classloader 里真正的 GLFW 类）
    // 重新绑定 native 方法。之前 fglRegisterGlfwNatives 用 FindClass 从 system
    // classloader 找类，绑定到错误的 classloader → GLFW.<clinit> 调 native 时
    // UnsatisfiedLinkError/already loaded in another classloader → Foundation exit(0)。
    // Cleanroom 走标准 LWJGL GLFW，跳过手动重绑（自动绑定已足够）。
    if (!fgl_is_cleanroom_loader()) {
        extern void fglRegisterGlfwNativesToClass(JNIEnv *env, jclass glfwClass);
        fglRegisterGlfwNativesToClass(env, clazz);
    }
    fglInitGlfwBridge();
}

#define ADD_CALLBACK_WWIN(NAME) \
JNIEXPORT jlong JNICALL Java_org_lwjgl_glfw_GLFW_nglfwSet##NAME##Callback(JNIEnv * env, jclass cls, jlong window, jlong callbackptr) { \
    void** oldCallback = (void**) &pojav_environ->GLFW_invoke_##NAME; \
    pojav_environ->GLFW_invoke_##NAME = (GLFW_invoke_##NAME##_func*) (uintptr_t) callbackptr; \
    return (jlong) (uintptr_t) *oldCallback; \
}

ADD_CALLBACK_WWIN(Char)

ADD_CALLBACK_WWIN(CharMods)

ADD_CALLBACK_WWIN(CursorEnter)

ADD_CALLBACK_WWIN(CursorPos)

ADD_CALLBACK_WWIN(FramebufferSize)

ADD_CALLBACK_WWIN(Key)

ADD_CALLBACK_WWIN(MouseButton)

ADD_CALLBACK_WWIN(Scroll)

ADD_CALLBACK_WWIN(WindowSize)

#undef ADD_CALLBACK_WWIN

void updateMonitorSize(int width, int height) {
    (*pojav_environ->glfwThreadVmEnv)->CallStaticVoidMethod(
            pojav_environ->glfwThreadVmEnv, pojav_environ->vmGlfwClass,
            pojav_environ->method_internalChangeMonitorSize, width, height);
}

void updateWindowSize(void *window) {
    (*pojav_environ->glfwThreadVmEnv)->CallStaticVoidMethod(
            pojav_environ->glfwThreadVmEnv, pojav_environ->vmGlfwClass,
            pojav_environ->method_internalWindowSizeChanged, (jlong) window);
}

void pojavPumpEvents(void *window) {
    if (pojav_environ->shouldUpdateMouse) {
        pojav_environ->GLFW_invoke_CursorPos(window, floor(pojav_environ->cursorX),
                                             floor(pojav_environ->cursorY));
    }
    if (pojav_environ->shouldUpdateMonitorSize) {
        updateWindowSize(window);
    }

    size_t index = pojav_environ->outEventIndex;
    size_t targetIndex = pojav_environ->outTargetIndex;

    while (targetIndex != index) {
        GLFWInputEvent event = pojav_environ->events[index];
        switch (event.type) {
            case EVENT_TYPE_CHAR:
                if (pojav_environ->GLFW_invoke_Char)
                    pojav_environ->GLFW_invoke_Char(window, event.i1);
                break;
            case EVENT_TYPE_CHAR_MODS:
                if (pojav_environ->GLFW_invoke_CharMods)
                    pojav_environ->GLFW_invoke_CharMods(window, event.i1, event.i2);
                break;
            case EVENT_TYPE_KEY:
                if (pojav_environ->GLFW_invoke_Key)
                    pojav_environ->GLFW_invoke_Key(window, event.i1, event.i2, event.i3, event.i4);
                break;
            case EVENT_TYPE_MOUSE_BUTTON:
                if (pojav_environ->GLFW_invoke_MouseButton)
                    pojav_environ->GLFW_invoke_MouseButton(window, event.i1, event.i2, event.i3);
                break;
            case EVENT_TYPE_CURSOR_ENTER:
                if (pojav_environ->GLFW_invoke_CursorEnter)
                    pojav_environ->GLFW_invoke_CursorEnter(window, event.i1);
                break;
            case EVENT_TYPE_SCROLL:
                if (pojav_environ->GLFW_invoke_Scroll)
                    pojav_environ->GLFW_invoke_Scroll(window, event.i1, event.i2);
                break;
        }

        index++;
        if (index >= EVENT_WINDOW_SIZE)
            index -= EVENT_WINDOW_SIZE;
    }
}

/** Prepare the library for sending out callbacks to all windows */
void pojavStartPumping() {
    size_t counter = atomic_load_explicit(&pojav_environ->eventCounter, memory_order_acquire);
    size_t index = pojav_environ->outEventIndex;

    unsigned targetIndex = index + counter;
    if (targetIndex >= EVENT_WINDOW_SIZE)
        targetIndex -= EVENT_WINDOW_SIZE;

    // Only accessed by one unique thread, no need for atomic store
    pojav_environ->inEventCount = counter;
    pojav_environ->outTargetIndex = targetIndex;

    //PumpEvents is called for every window, so this logic should be there in order to correctly distribute events to all windows.
    if ((pojav_environ->cLastX != pojav_environ->cursorX ||
         pojav_environ->cLastY != pojav_environ->cursorY) && pojav_environ->GLFW_invoke_CursorPos) {
        pojav_environ->cLastX = pojav_environ->cursorX;
        pojav_environ->cLastY = pojav_environ->cursorY;
        pojav_environ->shouldUpdateMouse = true;
    }
    if (pojav_environ->shouldUpdateMonitorSize) {
        // Perform a monitor size update here to avoid doing it on every single window
        updateMonitorSize(pojav_environ->savedWidth, pojav_environ->savedHeight);
        // Mark the monitor size as consumed (since GLFW was made aware of it)
        pojav_environ->monitorSizeConsumed = true;
    }
}

/** Prepare the library for the next round of new events */
void pojavStopPumping() {
    pojav_environ->outEventIndex = pojav_environ->outTargetIndex;

    // New events may have arrived while pumping, so remove only the difference before the start and end of execution
    atomic_fetch_sub_explicit(&pojav_environ->eventCounter, pojav_environ->inEventCount,
                              memory_order_acquire);
    // Make sure the next frame won't send mouse or monitor updates if it's unnecessary
    pojav_environ->shouldUpdateMouse = false;
    // Only reset the update flag if the monitor size was consumed by pojavStartPumping. This
    // will delay the update to next frame if it had occured between pojavStartPumping and pojavStopPumping,
    // but it's better than not having it apply at all
    if (pojav_environ->shouldUpdateMonitorSize && pojav_environ->monitorSizeConsumed) {
        pojav_environ->shouldUpdateMonitorSize = false;
        pojav_environ->monitorSizeConsumed = false;
    }
}

JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_nglfwGetCursorPos(JNIEnv *env, __attribute__((unused)) jclass clazz,
                                           __attribute__((unused)) jlong window, jobject xpos,
                                           jobject ypos) {
    *(double *) (*env)->GetDirectBufferAddress(env, xpos) = pojav_environ->cursorX;
    *(double *) (*env)->GetDirectBufferAddress(env, ypos) = pojav_environ->cursorY;
}

JNIEXPORT void JNICALL
JavaCritical_org_lwjgl_glfw_GLFW_nglfwGetCursorPosA(__attribute__((unused)) jlong window,
                                                    jint lengthx, jdouble *xpos, jint lengthy,
                                                    jdouble *ypos) {
    *xpos = pojav_environ->cursorX;
    *ypos = pojav_environ->cursorY;
}

JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_nglfwGetCursorPosA(JNIEnv *env, __attribute__((unused)) jclass clazz,
                                            __attribute__((unused)) jlong window,
                                            jdoubleArray xpos, jdoubleArray ypos) {
    (*env)->SetDoubleArrayRegion(env, xpos, 0, 1, &pojav_environ->cursorX);
    (*env)->SetDoubleArrayRegion(env, ypos, 0, 1, &pojav_environ->cursorY);
}

JNIEXPORT void JNICALL
JavaCritical_org_lwjgl_glfw_GLFW_glfwSetCursorPos(__attribute__((unused)) jlong window,
                                                  jdouble xpos,
                                                  jdouble ypos) {
    pojav_environ->cLastX = pojav_environ->cursorX = xpos;
    pojav_environ->cLastY = pojav_environ->cursorY = ypos;
}

JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_glfwSetCursorPos(__attribute__((unused)) JNIEnv *env,
                                          __attribute__((unused)) jclass clazz,
                                          __attribute__((unused)) jlong window, jdouble xpos,
                                          jdouble ypos) {
    JavaCritical_org_lwjgl_glfw_GLFW_glfwSetCursorPos(window, xpos, ypos);
}


void sendData(int type, int i1, int i2, int i3, int i4) {
    GLFWInputEvent *event = &pojav_environ->events[pojav_environ->inEventIndex];
    event->type = type;
    event->i1 = i1;
    event->i2 = i2;
    event->i3 = i3;
    event->i4 = i4;

    if (++pojav_environ->inEventIndex >= EVENT_WINDOW_SIZE)
        pojav_environ->inEventIndex -= EVENT_WINDOW_SIZE;

    atomic_fetch_add_explicit(&pojav_environ->eventCounter, 1, memory_order_acquire);
}

void critical_set_stackqueue(jboolean use_input_stack_queue) {
    pojav_environ->isUseStackQueueCall = (int) use_input_stack_queue;
}

void noncritical_set_stackqueue(__attribute__((unused)) JNIEnv *env,
                                __attribute__((unused)) jclass clazz,
                                jboolean use_input_stack_queue) {
    critical_set_stackqueue(use_input_stack_queue);
}

JNIEXPORT jstring JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeClipboard(JNIEnv *env,
                                                                             __attribute__((unused)) jclass clazz,
                                                                             jint action,
                                                                             jbyteArray copySrc) {
#ifdef DEBUG
    FCL_INTERNAL_LOG("Debug: Clipboard access is going on\n", pojav_environ->isUseStackQueueCall);
#endif

    JNIEnv *dalvikEnv = NULL;
    jboolean detachedBefore = (*pojav_environ->dalvikJavaVMPtr)->GetEnv(pojav_environ->dalvikJavaVMPtr, (void **) &dalvikEnv, JNI_VERSION_1_4) == JNI_EDETACHED;
    if (detachedBefore) {
        (*pojav_environ->dalvikJavaVMPtr)->AttachCurrentThread(pojav_environ->dalvikJavaVMPtr, &dalvikEnv, NULL);
    }
    assert(dalvikEnv != NULL);
    assert(pojav_environ->bridgeClazz != NULL);

    char *copySrcC;
    jstring copyDst = NULL;
    if (copySrc) {
        copySrcC = (char *) ((*env)->GetByteArrayElements(env, copySrc, NULL));
        copyDst = (*dalvikEnv)->NewStringUTF(dalvikEnv, copySrcC);
    }

    jstring pasteDst = convertStringJVM(dalvikEnv, env,
                                        (jstring) (*dalvikEnv)->CallStaticObjectMethod(dalvikEnv,
                                                                                       pojav_environ->bridgeClazz,
                                                                                       pojav_environ->method_accessAndroidClipboard,
                                                                                       action,
                                                                                       copyDst));

    if (copySrc) {
        (*dalvikEnv)->DeleteLocalRef(dalvikEnv, copyDst);
        (*env)->ReleaseByteArrayElements(env, copySrc, (jbyte *) copySrcC, 0);
    }
    if (detachedBefore) {
        (*pojav_environ->dalvikJavaVMPtr)->DetachCurrentThread(pojav_environ->dalvikJavaVMPtr);
    }
    return pasteDst;
}

JNIEXPORT jboolean JNICALL
JavaCritical_org_lwjgl_glfw_CallbackBridge_nativeSetInputReady(jboolean inputReady) {
#ifdef DEBUG
    FCL_INTERNAL_LOG("Debug: Changing input state, isReady=%d, pojav_environ->isUseStackQueueCall=%d\n", inputReady, pojav_environ->isUseStackQueueCall);
#endif
    __android_log_print(ANDROID_LOG_INFO, "NativeInput", "Input ready: %i", inputReady);
    pojav_environ->isInputReady = inputReady;
    return pojav_environ->isUseStackQueueCall;
}

JNIEXPORT jboolean JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeSetInputReady(__attribute__((unused)) JNIEnv *env,
                                                       __attribute__((unused)) jclass clazz,
                                                       jboolean inputReady) {
    return JavaCritical_org_lwjgl_glfw_CallbackBridge_nativeSetInputReady(inputReady);
}

JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeSetGrabbing(__attribute__((unused)) JNIEnv *env,
                                                     __attribute__((unused)) jclass clazz,
                                                     jboolean grabbing) {
    JavaVM *jvm = pojav_environ->dalvikJavaVMPtr;
    JNIEnv *dalvikEnv = NULL;
    jboolean attached = JNI_FALSE;
    jint env_result = (*jvm)->GetEnv(jvm, (void **) &dalvikEnv, JNI_VERSION_1_4);
    if (env_result == JNI_EDETACHED) {
        env_result = (*jvm)->AttachCurrentThread(jvm, &dalvikEnv, NULL);
        attached = JNI_TRUE;
    }
    if (env_result != JNI_OK) {
        return;
    }
    (*dalvikEnv)->CallStaticVoidMethod(dalvikEnv, pojav_environ->bridgeClazz,
                                       pojav_environ->method_onGrabStateChanged, grabbing);
    if (attached) {
        (*jvm)->DetachCurrentThread(jvm);
    }
    pojav_environ->isGrabbing = grabbing;
    printf("cursor visibility: %s\n", grabbing == 0 ? "true" : "false");
}

JNIEXPORT jlong JNICALL
Java_org_lwjgl_glfw_GLFW_internalGetGamepadDataPointer(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz) {
    return (jlong)(intptr_t)&pojav_environ->gamepadState;
}

JNIEXPORT jboolean JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeEnableGamepadDirectInput(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz) {
    TRY_ATTACH_ENV(dvm_env, pojav_environ->dalvikJavaVMPtr, "nativeEnableGamepadDirectInput failed!\n", return JNI_FALSE;);
    (*dvm_env)->CallStaticVoidMethod(dvm_env, pojav_environ->bridgeClazz, pojav_environ->method_onDirectInputEnable);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_fusiongl_shell_SdlBridge_initializeControllerSubsystems(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz) {
    typedef int (*SDL_Init_Func)(unsigned int flags);
    void* handle = dlopen("libSDL3.so", RTLD_NOW);
    if (handle == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FCL", "initializeControllerSubsystems: libSDL3.so dlopen failed");
        return;
    }
    SDL_Init_Func SDL_Init = (SDL_Init_Func) dlsym(handle, "SDL_Init");
    if (SDL_Init == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FCL", "initializeControllerSubsystems: SDL_Init not found");
        return;
    }
    // SDL3: SDL_INIT_GAMEPAD=0x2000 | SDL_INIT_JOYSTICK=0x200 | SDL_INIT_EVENTS=0x4000
    SDL_Init(0x2000u | 0x200u | 0x4000u);
    __android_log_print(ANDROID_LOG_INFO, "FCL", "initializeControllerSubsystems: SDL controller subsystems initialized");
}

// --- SDL 文本输入通道（启动器代管，供启动器侧显式唤起输入法） ---

typedef struct SDL_Window SDL_Window;
typedef uint32_t SDL_PropertiesID;
typedef void (*SDL_MainThreadCallback)(void *userdata);
typedef bool (*sdlStartTextInput_t)(SDL_Window *, SDL_PropertiesID);
typedef bool (*sdlStopTextInput_t)(SDL_Window *);
typedef bool (*sdlRunOnMainThread_t)(SDL_MainThreadCallback, void *, bool);

static void sdlTextInputMainThreadCallback(void *userdata) {
    void *handle = dlopen("libSDL3.so", RTLD_NOW);
    if (handle == NULL) return;
    SDL_Window *window = sdlHookGetPrimaryWindow();
    if (window == NULL) return;
    if (userdata != NULL) {
        sdlStartTextInput_t start = (sdlStartTextInput_t) dlsym(handle, "SDL_StartTextInput");
        if (start != NULL) start(window, 0);
        else __android_log_print(ANDROID_LOG_ERROR, "FCL", "sdlTextInputMainThreadCallback: SDL_StartTextInput not found");
    } else {
        sdlStopTextInput_t stop = (sdlStopTextInput_t) dlsym(handle, "SDL_StopTextInput");
        if (stop != NULL) stop(window);
        else __android_log_print(ANDROID_LOG_ERROR, "FCL", "sdlTextInputMainThreadCallback: SDL_StopTextInput not found");
    }
}

JNIEXPORT jboolean JNICALL
Java_com_fusiongl_shell_SdlBridge_isSdlRenderActive(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz) {
    // SDL 渲染路径以首个 SDL 窗口创建为标志；仅手柄子系统初始化 SDL（MC 26.2 挂 Controlify）时无窗口
    return sdlHookGetPrimaryWindow() != NULL ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_fusiongl_shell_SdlBridge_setNativeTextInputActive(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jboolean active) {
    if (sdlHookGetPrimaryWindow() == NULL) {
        __android_log_print(ANDROID_LOG_WARN, "FCL", "setNativeTextInputActive: no SDL window (SDL render path inactive)");
        return JNI_FALSE;
    }
    void *handle = dlopen("libSDL3.so", RTLD_NOW);
    if (handle == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FCL", "setNativeTextInputActive: libSDL3.so dlopen failed");
        return JNI_FALSE;
    }
    sdlRunOnMainThread_t runOnMain = (sdlRunOnMainThread_t) dlsym(handle, "SDL_RunOnMainThread");
    if (runOnMain == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FCL", "setNativeTextInputActive: SDL_RunOnMainThread not found");
        return JNI_FALSE;
    }
    // SDL3 文本输入 API 要求主线程，经 SDL_RunOnMainThread 投递；不等待完成，激活结果由
    // SDL 回调 showTextInput 异步镜像回 Java 层
    bool result = runOnMain(sdlTextInputMainThreadCallback, (void *) (intptr_t) (active ? 1 : 0), JNI_FALSE);
    if (!result) {
        __android_log_print(ANDROID_LOG_ERROR, "FCL", "setNativeTextInputActive: SDL_RunOnMainThread dispatch failed");
    }
    return result ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_fusiongl_shell_SdlBridge_isNativeTextInputActive(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz) {
    SDL_Window *window = sdlHookGetPrimaryWindow();
    if (window == NULL) return JNI_FALSE;
    void *handle = dlopen("libSDL3.so", RTLD_NOW);
    if (handle == NULL) return JNI_FALSE;
    // Java 侧的激活镜像依赖 showTextInput JNI 回调，该回调受 SDL_ENABLE_SCREEN_KEYBOARD hint
    // 支配（MC 运行中会把它设回 0）而可能永不到达；此处直接查 native 真实状态
    typedef bool (*sdlIsTextInputActive_t)(SDL_Window *);
    sdlIsTextInputActive_t isActive = (sdlIsTextInputActive_t) dlsym(handle, "SDL_TextInputActive");
    if (isActive == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FCL", "isNativeTextInputActive: SDL_TextInputActive not found");
        return JNI_FALSE;
    }
    return isActive(window) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jobject JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeCreateGamepadButtonBuffer(JNIEnv* env, __attribute__((unused)) jclass clazz) {
    return (*env)->NewDirectByteBuffer(env, pojav_environ->gamepadState.buttons, sizeof(pojav_environ->gamepadState.buttons));
}

JNIEXPORT jobject JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeCreateGamepadAxisBuffer(JNIEnv* env, __attribute__((unused)) jclass clazz) {
    return (*env)->NewDirectByteBuffer(env, pojav_environ->gamepadState.axes, sizeof(pojav_environ->gamepadState.axes));
}

/* 诊断：报告 char 回调与输入队列状态 */
JNIEXPORT jstring JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeCharDiag(JNIEnv *env, jclass clazz) {
    (void)clazz;
    char buf[256];
    snprintf(buf, sizeof(buf),
             "charCb=%p charModsCb=%p keyCb=%p inputReady=%d stackQueue=%d counter=%zu win=%p",
             (void*)pojav_environ->GLFW_invoke_Char,
             (void*)pojav_environ->GLFW_invoke_CharMods,
             (void*)pojav_environ->GLFW_invoke_Key,
             pojav_environ->isInputReady ? 1 : 0,
             pojav_environ->isUseStackQueueCall ? 1 : 0,
             atomic_load_explicit(&pojav_environ->eventCounter, memory_order_acquire),
             (void*)pojav_environ->showingWindow);
    return (*env)->NewStringUTF(env, buf);
}

JNIEXPORT jstring JNICALL
JavaCritical_org_lwjgl_glfw_CallbackBridge_nativeCharDiag() {
    return NULL; /* noncritical 版本会被调用 */
}

jboolean critical_send_char(jchar codepoint) {
    if (pojav_environ->GLFW_invoke_Char && pojav_environ->isInputReady) {
        if (pojav_environ->isUseStackQueueCall) {
            sendData(EVENT_TYPE_CHAR, codepoint, 0, 0, 0);
        } else {
            pojav_environ->GLFW_invoke_Char((void *) pojav_environ->showingWindow,
                                            (unsigned int) codepoint);
        }
        return JNI_TRUE;
    }
    return JNI_FALSE;
}

jboolean
noncritical_send_char(__attribute__((unused)) JNIEnv *env, __attribute__((unused)) jclass clazz,
                      jchar codepoint) {
    return critical_send_char(codepoint);
}

jboolean critical_send_char_mods(jchar codepoint, jint mods) {
    if (pojav_environ->GLFW_invoke_CharMods && pojav_environ->isInputReady) {
        if (pojav_environ->isUseStackQueueCall) {
            sendData(EVENT_TYPE_CHAR_MODS, (int) codepoint, mods, 0, 0);
        } else {
            pojav_environ->GLFW_invoke_CharMods((void *) pojav_environ->showingWindow, codepoint,
                                                mods);
        }
        return JNI_TRUE;
    }
    return JNI_FALSE;
}

jboolean noncritical_send_char_mods(__attribute__((unused)) JNIEnv *env,
                                    __attribute__((unused)) jclass clazz, jchar codepoint,
                                    jint mods) {
    return critical_send_char_mods(codepoint, mods);
}

/*
JNIEXPORT void JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeSendCursorEnter(JNIEnv* env, jclass clazz, jint entered) {
    if (pojav_environ->GLFW_invoke_CursorEnter && pojav_environ->isInputReady) {
        pojav_environ->GLFW_invoke_CursorEnter(pojav_environ->showingWindow, entered);
    }
}
*/

void critical_send_cursor_pos(jfloat x, jfloat y) {
#ifdef DEBUG
    FCL_INTERNAL_LOG("Sending cursor position \n");
#endif
    if (pojav_environ->GLFW_invoke_CursorPos && pojav_environ->isInputReady) {
#ifdef DEBUG
        FCL_INTERNAL_LOG("pojav_environ->GLFW_invoke_CursorPos && pojav_environ->isInputReady \n");
#endif
        if (!pojav_environ->isCursorEntered) {
            if (pojav_environ->GLFW_invoke_CursorEnter) {
                pojav_environ->isCursorEntered = true;
                if (pojav_environ->isUseStackQueueCall) {
                    sendData(EVENT_TYPE_CURSOR_ENTER, 1, 0, 0, 0);
                } else {
                    pojav_environ->GLFW_invoke_CursorEnter((void *) pojav_environ->showingWindow,
                                                           1);
                }
            }
        }

        if (!pojav_environ->isUseStackQueueCall) {
            pojav_environ->GLFW_invoke_CursorPos((void *) pojav_environ->showingWindow,
                                                 (double) (x), (double) (y));
        } else {
            pojav_environ->cursorX = x;
            pojav_environ->cursorY = y;
        }
    }
}

void noncritical_send_cursor_pos(__attribute__((unused)) JNIEnv *env,
                                 __attribute__((unused)) jclass clazz, jfloat x, jfloat y) {
    critical_send_cursor_pos(x, y);
}

#define max(a, b) \
   ({ __typeof__ (a) _a = (a); \
       __typeof__ (b) _b = (b); \
     _a > _b ? _a : _b; })

void critical_send_key(jint key, jint scancode, jint action, jint mods) {
    if (key >= 31 && key <= 348 && pojav_environ->keyDownBuffer != NULL) {
        pojav_environ->keyDownBuffer[key - 31] = (jbyte) action;
        static int dbg = 0;
        if (dbg < 12) {
            dbg++;
            __android_log_print(ANDROID_LOG_INFO, "FGL",
                                "sendKey key=%d idx=%d val=%d buf=%p cb=%p ready=%d",
                                (int) key, (int) (key - 31), (int) action,
                                (void *) pojav_environ->keyDownBuffer,
                                (void *) pojav_environ->GLFW_invoke_Key,
                                (int) pojav_environ->isInputReady);
        }
    } else {
        static int dbg2 = 0;
        if (dbg2 < 8) {
            dbg2++;
            __android_log_print(ANDROID_LOG_WARN, "FGL",
                                "sendKey DROPPED key=%d buf=%p ready=%d",
                                (int) key, (void *) pojav_environ->keyDownBuffer,
                                (int) pojav_environ->isInputReady);
        }
    }
    if (pojav_environ->GLFW_invoke_Key && pojav_environ->isInputReady) {
        if (pojav_environ->isUseStackQueueCall) {
            sendData(EVENT_TYPE_KEY, key, scancode, action, mods);
        } else {
            pojav_environ->GLFW_invoke_Key((void *) pojav_environ->showingWindow, key, scancode,
                                           action, mods);
        }
    }
}

void noncritical_send_key(__attribute__((unused)) JNIEnv *env, __attribute__((unused)) jclass clazz,
                          jint key, jint scancode, jint action, jint mods) {
    critical_send_key(key, scancode, action, mods);
}

void critical_send_mouse_button(jint button, jint action, jint mods) {
    if (button >= 0 && button < 8 && pojav_environ->mouseDownBuffer != NULL) {
        pojav_environ->mouseDownBuffer[button] = (jbyte) action;
    }
    if (pojav_environ->GLFW_invoke_MouseButton && pojav_environ->isInputReady) {
        if (pojav_environ->isUseStackQueueCall) {
            sendData(EVENT_TYPE_MOUSE_BUTTON, button, action, mods, 0);
        } else {
            pojav_environ->GLFW_invoke_MouseButton((void *) pojav_environ->showingWindow, button,
                                                   action, mods);
        }
    }
}

void noncritical_send_mouse_button(__attribute__((unused)) JNIEnv *env,
                                   __attribute__((unused)) jclass clazz, jint button, jint action,
                                   jint mods) {
    critical_send_mouse_button(button, action, mods);
}

void critical_reset_input_state(void) {
    if (pojav_environ->keyDownBuffer != NULL) {
        memset(pojav_environ->keyDownBuffer, 0, 318);
    }
    if (pojav_environ->mouseDownBuffer != NULL) {
        memset(pojav_environ->mouseDownBuffer, 0, 8);
    }
}

void noncritical_reset_input_state(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz) {
    critical_reset_input_state();
}

void critical_send_screen_size(jint width, jint height) {
    pojav_environ->savedWidth = width;
    pojav_environ->savedHeight = height;
    // Even if there was call to pojavStartPumping that consumed the size, this call
    // might happen right after it (or right before pojavStopPumping)
    // So unmark the size as "consumed"
    pojav_environ->monitorSizeConsumed = false;
    pojav_environ->shouldUpdateMonitorSize = true;
    // Don't use the direct updates for screen dimensions.
    // This is done to ensure that we have predictable conditions to correctly call
    // updateMonitorSize() and updateWindowSize() while on the render thread with an attached
    // JNIEnv.
}

void noncritical_send_screen_size(__attribute__((unused)) JNIEnv *env,
                                  __attribute__((unused)) jclass clazz, jint width, jint height) {
    critical_send_screen_size(width, height);
}

void critical_send_scroll(jdouble xoffset, jdouble yoffset) {
    if (pojav_environ->GLFW_invoke_Scroll && pojav_environ->isInputReady) {
        if (pojav_environ->isUseStackQueueCall) {
            sendData(EVENT_TYPE_SCROLL, (int) xoffset, (int) yoffset, 0, 0);
        } else {
            pojav_environ->GLFW_invoke_Scroll((void *) pojav_environ->showingWindow,
                                              (double) xoffset, (double) yoffset);
        }
    }
}

void
noncritical_send_scroll(__attribute__((unused)) JNIEnv *env, __attribute__((unused)) jclass clazz,
                        jdouble xoffset, jdouble yoffset) {
    critical_send_scroll(xoffset, yoffset);
}


JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_nglfwSetShowingWindow(__attribute__((unused)) JNIEnv *env,
                                               __attribute__((unused)) jclass clazz, jlong window) {
    pojav_environ->showingWindow = (long) window;
}

JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeSetWindowAttrib(__attribute__((unused)) JNIEnv *env,
                                                         __attribute__((unused)) jclass clazz,
                                                         jint attrib, jint value) {
    // Check for stack queue no longer necessary here as the JVM crash's origin is resolved
    if (!pojav_environ->showingWindow) {
        // If the window is not shown, there is nothing to do yet.
        return;
    }

    // We cannot use pojav_environ->runtimeJNIEnvPtr_JRE here because that environment is attached
    // on the thread that loaded pojavexec (which is the thread that first references the GLFW class)
    // But this method is only called from the Android UI thread

    // Technically the better solution would be to have a permanently attached env pointer stored
    // in environ for the Android UI thread but this is the only place that uses it
    // (very rarely, only in lifecycle callbacks) so i dont care

    JavaVM *jvm = pojav_environ->runtimeJavaVMPtr;
    JNIEnv *jvm_env = NULL;
    jboolean attached = JNI_FALSE;
    jint env_result = (*jvm)->GetEnv(jvm, (void **) &jvm_env, JNI_VERSION_1_4);
    if (env_result == JNI_EDETACHED) {
        env_result = (*jvm)->AttachCurrentThread(jvm, &jvm_env, NULL);
        attached = JNI_TRUE;
    }
    if (env_result != JNI_OK) {
        printf("input_bridge nativeSetWindowAttrib() JNI call failed: %i\n", env_result);
        return;
    }
    (*jvm_env)->CallStaticVoidMethod(
            jvm_env, pojav_environ->vmGlfwClass,
            pojav_environ->method_glftSetWindowAttrib,
            (jlong) pojav_environ->showingWindow, attrib, value
    );
    if (attached) {
        (*jvm)->DetachCurrentThread(jvm);
    }
    // Attaching every time is annoying, so stick the attachment to the Android GUI thread around
}

const static JNINativeMethod critical_fcns[] = {
        {"nativeSetUseInputStackQueue", "(Z)V",    critical_set_stackqueue},
        {"nativeSendChar",              "(C)Z",    critical_send_char},
        {"nativeSendCharMods",          "(CI)Z",   critical_send_char_mods},
        {"nativeSendKey",               "(IIII)V", critical_send_key},
        {"nativeSendCursorPos",         "(FF)V",   critical_send_cursor_pos},
        {"nativeSendMouseButton",       "(III)V",  critical_send_mouse_button},
        {"nativeResetInputState",       "()V",     critical_reset_input_state},
        {"nativeSendScroll",            "(DD)V",   critical_send_scroll},
        {"nativeSendScreenSize",        "(II)V",   critical_send_screen_size},
        {"nativeSendLwjgl2Key",         "(IZ)V",   JavaCritical_org_lwjgl_glfw_CallbackBridge_nativeSendLwjgl2Key}
};

const static JNINativeMethod noncritical_fcns[] = {
        {"nativeSetUseInputStackQueue", "(Z)V",    noncritical_set_stackqueue},
        {"nativeSendChar",              "(C)Z",    noncritical_send_char},
        {"nativeCharDiag",              "()Ljava/lang/String;", Java_org_lwjgl_glfw_CallbackBridge_nativeCharDiag},
        {"nativeSendCharMods",          "(CI)Z",   noncritical_send_char_mods},
        {"nativeSendKey",               "(IIII)V", noncritical_send_key},
        {"nativeSendCursorPos",         "(FF)V",   noncritical_send_cursor_pos},
        {"nativeSendMouseButton",       "(III)V",  noncritical_send_mouse_button},
        {"nativeResetInputState",       "()V",     noncritical_reset_input_state},
        {"nativeSendScroll",            "(DD)V",   noncritical_send_scroll},
        {"nativeSendScreenSize",        "(II)V",   noncritical_send_screen_size},
        {"nativeSendLwjgl2Key",         "(IZ)V",   Java_org_lwjgl_glfw_CallbackBridge_nativeSendLwjgl2Key}
};


static bool criticalNativeAvailable;

void dvm_testCriticalNative(void *arg0, void *arg1, void *arg2, void *arg3) {
    if (arg0 != 0 && arg2 == 0 && arg3 == 0) {
        criticalNativeAvailable = false;
    } else if (arg0 == 0 && arg1 == 0) {
        criticalNativeAvailable = true;
    } else {
        criticalNativeAvailable = false; // just to be safe
    }
}

static bool tryCriticalNative(JNIEnv *env) {
    static const JNINativeMethod testJNIMethod[] = {
            {"testCriticalNative", "(II)V", dvm_testCriticalNative}
    };
    jclass criticalNativeTest = (*env)->FindClass(env,
                                                  "com/fusiongl/shell/CriticalNativeTest");
    if (criticalNativeTest == NULL) {
        (*env)->ExceptionClear(env);
        return false;
    }
    jmethodID criticalNativeTestMethod = (*env)->GetStaticMethodID(env, criticalNativeTest,
                                                                   "invokeTest", "()V");
    (*env)->RegisterNatives(env, criticalNativeTest, testJNIMethod, 1);
    (*env)->CallStaticVoidMethod(env, criticalNativeTest, criticalNativeTestMethod);
    (*env)->UnregisterNatives(env, criticalNativeTest);
    return criticalNativeAvailable;
}

static void registerFunctions(JNIEnv *env) {
    bool use_critical_cc = tryCriticalNative(env);
    jclass bridge_class = (*env)->FindClass(env, "org/lwjgl/glfw/CallbackBridge");
    if (use_critical_cc) {
        __android_log_print(ANDROID_LOG_INFO, "pojavexec",
                            "CriticalNative is available. Enjoy the 4.6x times faster input!");
    } else {
        __android_log_print(ANDROID_LOG_INFO, "pojavexec",
                            "CriticalNative is not available. Upgrade, maybe?");
    }
    (*env)->RegisterNatives(env,
                            bridge_class,
                            use_critical_cc ? critical_fcns : noncritical_fcns,
                            sizeof(critical_fcns) / sizeof(critical_fcns[0]));
}

/* 显式 RegisterNatives：JRE 侧的 GLFW 类由 modlauncher 的类加载器定义，
 * System.loadLibrary 的绑定不一定生效（实测 nglfwSetShowingWindow 报
 * UnsatisfiedLinkError）。这里直接把 12 个 native 方法注册到已缓存的 GLFW 类上。 */
/* gl_bridge.c 里实现 */
extern void JNICALL Java_org_lwjgl_opengl_PojavRendererInit_nativeInitGl4esInternals(
        JNIEnv *env, jclass clazz, jobject functionProvider);

void fglRegisterGlfwNativesToClass(JNIEnv *env, jclass glfwClass) {
    if (env == NULL || glfwClass == NULL) return;
    static const JNINativeMethod table[] = {
    {"nativeInitializeGLFWNativeBridge", "()V", (void *) Java_org_lwjgl_glfw_GLFW_nativeInitializeGLFWNativeBridge},
    {"nglfwSetCharCallback", "(JJ)J", (void *) Java_org_lwjgl_glfw_GLFW_nglfwSetCharCallback},
    {"nglfwSetCharModsCallback", "(JJ)J", (void *) Java_org_lwjgl_glfw_GLFW_nglfwSetCharModsCallback},
    {"nglfwSetCursorEnterCallback", "(JJ)J", (void *) Java_org_lwjgl_glfw_GLFW_nglfwSetCursorEnterCallback},
    {"nglfwSetCursorPosCallback", "(JJ)J", (void *) Java_org_lwjgl_glfw_GLFW_nglfwSetCursorPosCallback},
    {"nglfwSetKeyCallback", "(JJ)J", (void *) Java_org_lwjgl_glfw_GLFW_nglfwSetKeyCallback},
    {"nglfwSetMouseButtonCallback", "(JJ)J", (void *) Java_org_lwjgl_glfw_GLFW_nglfwSetMouseButtonCallback},
    {"nglfwSetScrollCallback", "(JJ)J", (void *) Java_org_lwjgl_glfw_GLFW_nglfwSetScrollCallback},
    {"nglfwSetShowingWindow", "(J)V", (void *) Java_org_lwjgl_glfw_GLFW_nglfwSetShowingWindow},
    {"nglfwGetCursorPos", "(JLjava/nio/DoubleBuffer;Ljava/nio/DoubleBuffer;)V", (void *) Java_org_lwjgl_glfw_GLFW_nglfwGetCursorPos},
    {"nglfwGetCursorPosA", "(J[D[D)V", (void *) Java_org_lwjgl_glfw_GLFW_nglfwGetCursorPosA},
    {"glfwSetCursorPos", "(JDD)V", (void *) Java_org_lwjgl_glfw_GLFW_glfwSetCursorPos},
    };
    jint rc = (*env)->RegisterNatives(env, glfwClass, table,
                                      (jint) (sizeof(table) / sizeof(table[0])));
    __android_log_print(ANDROID_LOG_INFO, "FGL", "RegisterNatives GLFW rc=%d", (int) rc);

    __android_log_print(ANDROID_LOG_INFO, "FGL", "RegisterNatives GLFW to caller class rc=%d", (int)rc);
}

void fglRegisterGlfwNatives(void) {
    JNIEnv *env = pojav_environ->runtimeJNIEnvPtr_JRE;
    if (env == NULL || pojav_environ->vmGlfwClass == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FGL", "registerGlfwNatives: no env/class");
        return;
    }
    fglRegisterGlfwNativesToClass(env, pojav_environ->vmGlfwClass);
    /* PojavRendererInit 由 modlauncher 类加载器定义，同样需要显式绑定 */
    jclass pri = (*env)->FindClass(env, "org/lwjgl/opengl/PojavRendererInit");
    if (pri != NULL) {
        static const JNINativeMethod priTable[] = {
                {"nativeInitGl4esInternals", "(Lorg/lwjgl/system/FunctionProvider;)V",
                 (void *) Java_org_lwjgl_opengl_PojavRendererInit_nativeInitGl4esInternals},
        };
        jint rc2 = (*env)->RegisterNatives(env, pri, priTable, 1);
        __android_log_print(ANDROID_LOG_INFO, "FGL", "RegisterNatives PojavRendererInit rc=%d", (int) rc2);
        (*env)->DeleteLocalRef(env, pri);
    } else {
        (*env)->ExceptionClear(env);
        __android_log_print(ANDROID_LOG_ERROR, "FGL", "PojavRendererInit class not found");
    }

    /* JRE 侧的 CallbackBridge 同样需要显式绑定（glfwPollEvents 会调 nativeSetInputReady） */
    jclass cb = (*env)->FindClass(env, "org/lwjgl/glfw/CallbackBridge");
    if (cb != NULL) {
        static const JNINativeMethod cbTable[] = {
                {"nativeSetInputReady", "(Z)Z",
                 (void *) Java_org_lwjgl_glfw_CallbackBridge_nativeSetInputReady},
                {"nativeClipboard", "(I[B)Ljava/lang/String;",
                 (void *) Java_org_lwjgl_glfw_CallbackBridge_nativeClipboard},
                {"nativeSetGrabbing", "(Z)V",
                 (void *) Java_org_lwjgl_glfw_CallbackBridge_nativeSetGrabbing},
        };
        jint rc3 = (*env)->RegisterNatives(env, cb, cbTable,
                                           (jint) (sizeof(cbTable) / sizeof(cbTable[0])));
        __android_log_print(ANDROID_LOG_INFO, "FGL", "RegisterNatives CallbackBridge rc=%d", (int) rc3);
        (*env)->DeleteLocalRef(env, cb);
    } else {
        (*env)->ExceptionClear(env);
        __android_log_print(ANDROID_LOG_ERROR, "FGL", "CallbackBridge class not found");
    }
}
