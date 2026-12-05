// SDL JNI_OnLoad isolation for the embedded game JVM.
// Reference: https://github.com/AngelAuraMC/Amethyst-Android/commit/e4c79084d
// 基于 Amethyst-Android 方案重写：游戏 JVM 加载 libSDL3.so 时跳过 SDL 的 JNI_OnLoad 注册，
// 避免在游戏 VM 里注册 SDLActivity 系列 native 干扰双 VM 边界

#include <dlfcn.h>
#include <jni.h>
#include <bytehook.h>
#include <stdlib.h>
#include <string.h>

#include "environ/environ.h"
#include "log.h"
#include "native_hooks.h"

typedef void *(*dlsym_func_t)(void *handle, const char *symbol);
typedef jint (*jni_on_load_func_t)(JavaVM *vm, void *reserved);

static void *sdlHandle;
static jni_on_load_func_t originalSdlJniOnLoad;

static jint isolatedSdlJniOnLoad(JavaVM *vm, void *reserved) {
    if (originalSdlJniOnLoad != NULL && pojav_environ->dalvikJavaVMPtr == vm) {
        return originalSdlJniOnLoad(vm, reserved);
    }
    return JNI_VERSION_1_4;
}

static void *customDlsym(void *handle, const char *symbol) {
    void *result = BYTEHOOK_CALL_PREV(customDlsym, dlsym_func_t, handle, symbol);
    BYTEHOOK_POP_STACK();
    if (sdlHandle == NULL) {
        // 只用 RTLD_NOLOAD 取已加载的句柄，绝不主动 dlopen。
        // System.loadLibrary("SDL3") 内部会 dlsym(handle,"JNI_OnLoad")，此时若在
        // hook 里 dlopen 同一个库，同一线程会等自己持有的加载锁 → 死锁
        // （sdl-init.txt 卡在 step1 的真正原因）。
        sdlHandle = dlopen("libSDL3.so", RTLD_NOLOAD | RTLD_LOCAL);
    }
    if (sdlHandle != NULL && handle == sdlHandle && symbol != NULL && strcmp(symbol, "JNI_OnLoad") == 0) {
        originalSdlJniOnLoad = (jni_on_load_func_t) result;
        result = (void *) isolatedSdlJniOnLoad;
    }
    // LWJGL 等消费方经 dlsym 解析 SDL 函数指针后调用，hook_all 的 GOT 补丁拦不到；
    // 在解析出口统一换成 sdl_hook 的代理（launcher 集成/主窗口复用等）
    if (result != NULL && symbol != NULL) {
        void *proxy = sdlDlsymProxy(symbol, result);
        if (proxy != NULL) {
            FCL_LOG("SDL dlsym proxy for %s", symbol);
            result = proxy;
        }
    }
    return result;
}

void create_sdl_dlopen_hooks(bytehook_hook_all_t hookAll) {
    if (hookAll == NULL) return;
    hookAll(NULL, "dlsym", (void *) customDlsym, NULL, NULL);
}