/**
 * 音频诊断探针：直接调 OpenAL 的 C API，把真实状态写出来。
 *
 * 目的：一次性拿到
 *   - libSDL3.so / libopenal.so 的 dlopen 结果
 *   - alcGetString 枚举到的设备
 *   - alcOpenDevice(NULL) 的真实返回值
 *   - alcGetError 的错误码
 *   - 支持的扩展
 * 这样不用反复试版本。
 */
#include <jni.h>
#include <dlfcn.h>
#include <string.h>
#include <stdio.h>
#include <android/log.h>

#define LOG_TAG "FGLAudio"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

typedef void ALCdevice;
typedef char ALCchar;
typedef char ALCboolean;
typedef int ALCint;
typedef int ALCenum;

/* OpenAL 常量 */
#define ALC_DEVICE_SPECIFIER 0x1005
#define ALC_EXTENSIONS       0x1006
#define ALC_MAJOR_VERSION    0x1000
#define ALC_MINOR_VERSION    0x1001
#define ALC_NO_ERROR         0

typedef ALCdevice* (*alcOpenDevice_t)(const ALCchar*);
typedef ALCboolean (*alcCloseDevice_t)(ALCdevice*);
typedef const ALCchar* (*alcGetString_t)(ALCdevice*, ALCenum);
typedef ALCenum (*alcGetError_t)(ALCdevice*);
typedef void (*alcGetIntegerv_t)(ALCdevice*, ALCenum, ALCint, ALCint*);

static void app(char* buf, size_t cap, const char* fmt, ...) {
    size_t used = strlen(buf);
    if (used >= cap - 1) return;
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf + used, cap - used, fmt, ap);
    va_end(ap);
}

JNIEXPORT jstring JNICALL
Java_com_fusiongl_shell_GameActivity_nativeAudioProbe(
        JNIEnv* env, jobject thiz, jstring oalPath, jstring sdlPath) {
    (void) thiz;
    char buf[16384];
    buf[0] = 0;

    const char* oal = (*env)->GetStringUTFChars(env, oalPath, NULL);
    const char* sdl = (*env)->GetStringUTFChars(env, sdlPath, NULL);

    app(buf, sizeof(buf), "=== 音频诊断 ===\n");

    /* 1) SDL3 */
    void* hSdl = dlopen(sdl, RTLD_NOW | RTLD_GLOBAL);
    if (hSdl) {
        app(buf, sizeof(buf), "SDL3 dlopen: OK (%s)\n", sdl);
    } else {
        const char* e = dlerror();
        app(buf, sizeof(buf), "SDL3 dlopen: FAILED (%s)\n", e ? e : "?");
    }

    /* 2) openal */
    dlerror();
    void* hOal = dlopen(oal, RTLD_NOW | RTLD_GLOBAL);
    if (!hOal) {
        const char* e = dlerror();
        app(buf, sizeof(buf), "openal dlopen: FAILED (%s)\n", e ? e : "?");
        (*env)->ReleaseStringUTFChars(env, oalPath, oal);
        (*env)->ReleaseStringUTFChars(env, sdlPath, sdl);
        return (*env)->NewStringUTF(env, buf);
    }
    app(buf, sizeof(buf), "openal dlopen: OK (%s)\n", oal);

    /* 3) 解析符号 */
    alcOpenDevice_t pOpen = (alcOpenDevice_t) dlsym(hOal, "alcOpenDevice");
    alcCloseDevice_t pClose = (alcCloseDevice_t) dlsym(hOal, "alcCloseDevice");
    alcGetString_t pGetString = (alcGetString_t) dlsym(hOal, "alcGetString");
    alcGetError_t pGetError = (alcGetError_t) dlsym(hOal, "alcGetError");
    alcGetIntegerv_t pGetIntegerv = (alcGetIntegerv_t) dlsym(hOal, "alcGetIntegerv");
    app(buf, sizeof(buf), "symbols: open=%p close=%p getString=%p getError=%p\n",
        (void*) pOpen, (void*) pClose, (void*) pGetString, (void*) pGetError);
    if (!pOpen) {
        app(buf, sizeof(buf), "alcOpenDevice 符号缺失，无法继续\n");
        (*env)->ReleaseStringUTFChars(env, oalPath, oal);
        (*env)->ReleaseStringUTFChars(env, sdlPath, sdl);
        return (*env)->NewStringUTF(env, buf);
    }

    /* 4) 版本 */
    if (pGetIntegerv) {
        ALCint maj = 0, min = 0;
        pGetIntegerv(NULL, ALC_MAJOR_VERSION, 1, &maj);
        pGetIntegerv(NULL, ALC_MINOR_VERSION, 1, &min);
        app(buf, sizeof(buf), "ALC version: %d.%d\n", maj, min);
    }

    /* 5) 设备列表 */
    if (pGetString) {
        const ALCchar* devs = pGetString(NULL, ALC_DEVICE_SPECIFIER);
        app(buf, sizeof(buf), "devices: %s\n", devs ? devs : "(null)");
        const ALCchar* ext = pGetString(NULL, ALC_EXTENSIONS);
        app(buf, sizeof(buf), "extensions: %s\n", ext ? ext : "(null)");
    }

    /* 6) 真正尝试打开默认设备 */
    dlerror();
    ALCdevice* dev = pOpen(NULL);
    if (dev) {
        app(buf, sizeof(buf), "alcOpenDevice(NULL): OK (%p)\n", (void*) dev);
        if (pGetString) {
            const ALCchar* used = pGetString(dev, ALC_DEVICE_SPECIFIER);
            app(buf, sizeof(buf), "opened device name: %s\n", used ? used : "(null)");
        }
        if (pClose) pClose(dev);
    } else {
        ALCenum err = pGetError ? pGetError(NULL) : -1;
        app(buf, sizeof(buf), "alcOpenDevice(NULL): NULL (error=0x%X)\n", err);
    }

    /* 7) 再试显式后端名 */
    const char* names[] = {"opensl", "oboe", "aaudio", "null"};
    for (int i = 0; i < 4; i++) {
        ALCdevice* d2 = pOpen(names[i]);
        if (d2) {
            app(buf, sizeof(buf), "alcOpenDevice(\"%s\"): OK\n", names[i]);
            if (pClose) pClose(d2);
        } else {
            ALCenum e2 = pGetError ? pGetError(NULL) : -1;
            app(buf, sizeof(buf), "alcOpenDevice(\"%s\"): NULL (err=0x%X)\n", names[i], e2);
        }
    }

    (*env)->ReleaseStringUTFChars(env, oalPath, oal);
    (*env)->ReleaseStringUTFChars(env, sdlPath, sdl);
    LOGE("%s", buf);
    return (*env)->NewStringUTF(env, buf);
}
