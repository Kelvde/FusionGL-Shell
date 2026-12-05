// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/wp_jni.cpp
// Wallpaper Engine 场景渲染器 JNI 桥接。
// 上游：https://github.com/Almamu/linux-wallpaperengine (GPLv3)
//
// 生命周期：
//   wpCreate(cacheDir)  → 构造 ApplicationContext/WallpaperApplication，
//                          注册 Android 视频驱动，setup() 加载场景
//   wpRender(handle)    → 每帧 render()（由 GLSurfaceView onDrawFrame 驱动）
//   wpDestroy(handle)   → 清理
//
// 重要：上游 show() 是阻塞循环，Android 不能用；拆成 setup() + render() 单帧。
#include <jni.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <cstdlib>
#include <memory>
#include <string>
#include <fstream>
#include <filesystem>
#include <chrono>
#include <signal.h>
#include <unistd.h>
#include <csignal>
#include <unwind.h>
#include <dlfcn.h>
#include <cxxabi.h>
#include "WallpaperEngine/Logging/Log.h"

#include "WallpaperEngine/Application/ApplicationContext.h"
#include "WallpaperEngine/Application/WallpaperApplication.h"
#include "WallpaperEngine/Render/Drivers/VideoFactories.h"
#include "AndroidVideoDriver.h"
#include "AndroidStubs.h"

#define WPE_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "WPEngine", __VA_ARGS__)
#define WPE_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "WPEngine", __VA_ARGS__)

using namespace WallpaperEngine::Application;
using namespace WallpaperEngine::Render::Drivers;

// 崩溃捕获：SIGSEGV/SIGABRT 时用 _Unwind_Backtrace 写调用栈到文件（免 root 定位 native crash）。
struct BtState { void** cur; void** end; };
static _Unwind_Reason_Code btCb(struct _Unwind_Context* ctx, void* arg) {
    BtState* st = (BtState*)arg;
    uintptr_t pc = _Unwind_GetIP(ctx);
    if (pc && st->cur != st->end) { *st->cur++ = (void*)pc; }
    return _URC_NO_REASON;
}
static void crashHandler(int sig) {
    std::ofstream f("/sdcard/Download/FusionGL-Launcher/wpe-crash.log", std::ios::app);
    f << "=== signal " << sig << " ===" << std::endl;
    void* bt[64];
    BtState st = { bt, bt + 64 };
    _Unwind_Backtrace(btCb, &st);
    int n = (int)(st.cur - bt);
    for (int i = 0; i < n; i++) {
        Dl_info info;
        if (dladdr(bt[i], &info) && info.dli_sname) {
            int st2 = 0;
            char* demangled = abi::__cxa_demangle(info.dli_sname, nullptr, nullptr, &st2);
            f << "#" << i << " " << (demangled ? demangled : info.dli_sname)
              << " (+" << (char*)bt[i] - (char*)info.dli_saddr << ")" << std::endl;
            if (demangled) free(demangled);
        } else {
            f << "#" << i << " " << bt[i] << std::endl;
        }
    }
    f.flush();
    f.close();
    signal(sig, SIG_DFL);
    raise(sig);
}

namespace {
// 外部日志文件（不用 adb 也能诊断）
std::ofstream g_wpeLog;
void wpeLog(const char* tag, const std::string& msg) {
    if (g_wpeLog.is_open()) {
        g_wpeLog << "[" << tag << "] " << msg << std::endl;
        g_wpeLog.flush();
    }
    __android_log_print(ANDROID_LOG_INFO, "WPEngine", "[%s] %s", tag, msg.c_str());
}

// JNI 层持有的完整应用状态
struct WpHandle {
    std::unique_ptr<ApplicationContext> context;
    std::unique_ptr<WallpaperApplication> app;
    ANativeWindow* window = nullptr;
    bool setupDone = false;
    uint64_t frameCount = 0;
    std::string cacheDir;
};

// 注册 Android 驱动到 VideoFactories（让 setupOutput 用我们的驱动）
void registerAndroidDriver(ANativeWindow* window) {
    setenv("XDG_SESSION_TYPE", "android", 1);
    auto& factories = VideoFactories::get();
    // 关键：NORMAL_WINDOW 模式按 DEFAULT_WINDOW_NAME("default") 查找驱动，
    // 不是按 XDG_SESSION_TYPE（只有 DESKTOP_BACKGROUND 才按后者）。
    // 之前注册成 "android" → 查不到 → "Cannot find a driver" → wpCreate 失败。
    factories.registerDriver(
        ApplicationContext::NORMAL_WINDOW, "default",
        [window](ApplicationContext& ctx, WallpaperApplication& app) -> std::unique_ptr<VideoDriver> {
            return std::make_unique<AndroidVideoDriver>(app, *WPEAndroid::createMouseInput(), window);
        }
    );
    factories.registerFullscreenDetector("android",
        [](ApplicationContext& ctx, VideoDriver& drv) {
            return std::unique_ptr<WallpaperEngine::Render::Drivers::Detectors::FullScreenDetector>(
                WPEAndroid::createFullScreenDetector(ctx));
        });
}
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_fusiongl_shell_WpNative_wpCreate(JNIEnv* env, jclass, jstring jCacheDir, jstring jAssetsDir, jobject jSurface) {
    try {
        // 打开外部日志（路径与启动器其它诊断日志一致）
        if (!g_wpeLog.is_open()) {
            g_wpeLog.open("/sdcard/Download/FusionGL-Launcher/wpe-engine.log", std::ios::out | std::ios::app);
            if (g_wpeLog.is_open()) {
                WallpaperEngine::Logging::Log::get().addOutput(&g_wpeLog);
                WallpaperEngine::Logging::Log::get().addError(&g_wpeLog);
            }
        }
        static bool handlersInstalled = false;
        if (!handlersInstalled) {
            signal(SIGSEGV, crashHandler);
            signal(SIGABRT, crashHandler);
            signal(SIGBUS, crashHandler);
            handlersInstalled = true;
        }
        wpeLog("CREATE", "开始 wpCreate");
        const char* chars = env->GetStringUTFChars(jCacheDir, nullptr);
        std::string cacheDir = chars ? chars : "";
        if (chars) env->ReleaseStringUTFChars(jCacheDir, chars);
        wpeLog("CREATE", "cacheDir=" + cacheDir);

        ANativeWindow* window = jSurface ? ANativeWindow_fromSurface(env, jSurface) : nullptr;
        registerAndroidDriver(window);

        // 位置参数 "background id" 指定壁纸目录；
        // --assets-dir 指向全局 assets（用户从正版 Wallpaper Engine 复制来的），
        // 放一次所有壁纸共用；不存在则回退到壁纸目录，避免 mount 失败崩。
        std::string assetsDir;
        if (jAssetsDir != nullptr) {
            const char* ac = env->GetStringUTFChars(jAssetsDir, nullptr);
            assetsDir = ac ? ac : "";
            if (ac) env->ReleaseStringUTFChars(jAssetsDir, ac);
        }
        if (assetsDir.empty() || !std::filesystem::exists(assetsDir) || !std::filesystem::is_directory(assetsDir)) {
            assetsDir = cacheDir;
            wpeLog("WARN", "全局 assets 不存在，回退壁纸目录: " + assetsDir);
        } else {
            wpeLog("CREATE", "使用全局 assets: " + assetsDir);
        }
        char arg0[] = "fusiongl-wallpaper";
        std::string assetsFlag = "--assets-dir";
        char* argv[] = { arg0, const_cast<char*>(assetsFlag.c_str()),
                         const_cast<char*>(assetsDir.c_str()),
                         const_cast<char*>(cacheDir.c_str()), nullptr };
        int argc = 4;

        auto* h = new WpHandle();
        h->window = window;
        h->cacheDir = cacheDir;
        auto tStart = std::chrono::steady_clock::now();
        wpeLog("CREATE", "构造 ApplicationContext, argc=" + std::to_string(argc));
        h->context = std::make_unique<ApplicationContext>(argc, argv);
        h->context->loadSettingsFromArgv();
        wpeLog("CREATE", "defaultBackground=" + h->context->settings.general.defaultBackground.string());
        auto tCtor = std::chrono::steady_clock::now();
        h->app = std::make_unique<WallpaperApplication>(*h->context);
        auto tLoaded = std::chrono::steady_clock::now();
        wpeLog("TIME", "构造Context=" + std::to_string(std::chrono::duration_cast<std::chrono::milliseconds>(tCtor-tStart).count()) + "ms"
              " 解析壁纸=" + std::to_string(std::chrono::duration_cast<std::chrono::milliseconds>(tLoaded-tCtor).count()) + "ms");
        wpeLog("CREATE", "调用 app->setup()");
        h->app->setup();
        h->setupDone = true;
        auto tSetup = std::chrono::steady_clock::now();
        wpeLog("TIME", "setup=" + std::to_string(std::chrono::duration_cast<std::chrono::milliseconds>(tSetup-tLoaded).count()) + "ms"
              " 总计=" + std::to_string(std::chrono::duration_cast<std::chrono::milliseconds>(tSetup-tStart).count()) + "ms");
        wpeLog("CREATE", "setup 完成，背景数=" + std::to_string(h->app->getBackgrounds().size()));
        return reinterpret_cast<jlong>(h);
    } catch (const std::exception& e) {
        wpeLog("ERROR", std::string("wpCreate 失败: ") + e.what());
        return 0;
    }
}

JNIEXPORT void JNICALL
Java_com_fusiongl_shell_WpNative_wpRender(JNIEnv*, jclass, jlong handle) {
    auto* h = reinterpret_cast<WpHandle*>(handle);
    if (!h || !h->setupDone || !h->app) return;
    try {
        h->app->render();
        ++h->frameCount;
        if (h->frameCount == 1 || h->frameCount % 120 == 0) {
            wpeLog("RENDER", "已渲染帧数=" + std::to_string(h->frameCount));
        }
    } catch (const std::exception& e) {
        wpeLog("ERROR", std::string("wpRender 失败: ") + e.what());
    }
}

/** 读 /proc/self/status 的 VmRSS（物理内存占用，KB），用于验证释放效果 */
static long readVmRssKb() {
    std::ifstream f("/proc/self/status");
    std::string line;
    while (std::getline(f, line)) {
        if (line.rfind("VmRSS:", 0) == 0) {
            return std::atol(line.c_str() + 6);
        }
    }
    return -1;
}

JNIEXPORT void JNICALL
Java_com_fusiongl_shell_WpNative_wpDestroy(JNIEnv*, jclass, jlong handle) {
    auto* h = reinterpret_cast<WpHandle*>(handle);
    if (!h) return;
    const long before = readVmRssKb();
    h->app.reset();
    h->context.reset();
    if (h->window) ANativeWindow_release(h->window);
    delete h;
    const long after = readVmRssKb();
    wpeLog("DESTROY", "wpDestroy OK 释放前RSS=" + std::to_string(before) + "KB 释放后RSS=" +
                        std::to_string(after) + "KB 减少=" + std::to_string(before - after) + "KB");
}

JNIEXPORT jstring JNICALL
Java_com_fusiongl_shell_WpNative_wpInfo(JNIEnv* env, jclass, jlong handle) {
    auto* h = reinterpret_cast<WpHandle*>(handle);
    if (!h || !h->app) return env->NewStringUTF("ERROR|未初始化");
    std::string info = "WPEngine Android | cacheDir=" + h->cacheDir +
                       " | setup=" + (h->setupDone ? "OK" : "FAIL") +
                       " | 背景数=" + std::to_string(h->app->getBackgrounds().size());
    return env->NewStringUTF(info.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_fusiongl_shell_WpNative_wpVersion(JNIEnv* env, jclass) {
    return env->NewStringUTF("WPEngine-Android-完整移植-1.0");
}

} // extern "C"
