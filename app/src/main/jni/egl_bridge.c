#include "egl_bridge.h"
#include "jvm_hooks/jvm_hooks.h"
#include <jni.h>
#include <assert.h>
#include <dlfcn.h>
#include <limits.h>

#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <sys/stat.h>
#include <stdlib.h>
#include <sys/types.h>
#include <unistd.h>
#include <fcntl.h>

#include <EGL/egl.h>
#include "GL/osmesa.h"
#include "GL/gl.h"
#include "ctxbridges/osmesa_loader.h"
#include "ctxbridges/egl_loader.h"
#include "virgl/virgl.h"

#ifdef GLES_TEST
#include <GLES2/gl2.h>
#endif

#include <android/native_window.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <android/rect.h>

#include <string.h>
/* 加载器类型：CLEANROOM 用自定义 classloader，必须跳过手动 native hook/RegisterNatives */
static bool fgl_is_cleanroom_loader(void) {
    const char *k = getenv("FGL_LOADER_KIND");
    return k != NULL && k[0]=='C' && k[1]=='L' && k[2]=='E' && k[3]=='A' && k[4]=='N' && k[5]=='R' && k[6]=='O' && k[7]=='O' && k[8]=='M' && k[9]=='\0';
}

#include <inttypes.h>
#include "environ/environ.h"
#include <android/dlext.h>
#include "ctxbridges/bridge_tbl.h"
#include "ctxbridges/osm_bridge.h"
#include <androidnsbypass/nsbypass_t.h>
#include <androidnsbypass/nsbypass.h>
#include "global_state.h"
#include "log.h"
#include <stdatomic.h>

// 由 input_bridge_v3.c 提供，上报 monitor size 到 Java 侧 GLFW
extern void updateMonitorSize(int width, int height);

#define GLFW_CLIENT_API 0x22001
/* Consider GLFW_NO_API as Vulkan API */
#define GLFW_NO_API 0
#define GLFW_OPENGL_API 0x30001

// This means that the function is an external API and that it will be used
#define EXTERNAL_API __attribute__((used))
// This means that you are forced to have this function/variable for ABI compatibility
#define ABI_COMPAT __attribute__((unused))

// 磁盘诊断：直接 write(2) 绕过 JVM/缓冲，崩溃后文件仍在（排查 Cleanroom downcall 链）
#define FGL_DISK_TRACE(...) do { \
    char _buf[256]; \
    int _n = snprintf(_buf, sizeof _buf, __VA_ARGS__); \
    if (_n > 0) { \
        int _fd = open("/sdcard/Download/FusionGL-Launcher/ctx-trace.txt", O_WRONLY|O_CREAT|O_APPEND, 0644); \
        if (_fd >= 0) { (void)!write(_fd, _buf, (size_t)_n); close(_fd); } \
    } \
} while (0)

EGLConfig config;
struct PotatoBridge potatoBridge;

// MC 最近一次请求的交换间隔；-1 表示尚未请求
static int lastSwapInterval = -1;

#define RENDERER_GL4ES 1
#define RENDERER_VK_ZINK 2
#define RENDERER_VULKAN 4

static atomic_uint fps = 0;

EXTERNAL_API void pojavTerminate() {
    printf("EGLBridge: Terminating\n");

    switch (pojav_environ->config_renderer) {
        case RENDERER_GL4ES: {
            // detach 优先走 SFPEW 包装层：swap/makeCurrent 不经包装时立即模式批次可能未清空，
            // 先经包装层 drain；销毁与创建同源——SFPEW 接管建上下文后上下文可能由包装层持有，
            // 销毁须经包装层入口，包装库缺入口时回落系统 EGL（此时上下文均为底座所有）
            EGLBoolean (*terminate_make_current)(EGLDisplay, EGLSurface, EGLSurface, EGLContext) =
                    sfpew_eglMakeCurrent_p != NULL ? sfpew_eglMakeCurrent_p : eglMakeCurrent_p;
            EGLBoolean (*terminate_destroy_context)(EGLDisplay, EGLContext) =
                    sfpew_eglDestroyContext_p != NULL ? sfpew_eglDestroyContext_p : eglDestroyContext_p;
            terminate_make_current(potatoBridge.eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE,
                                   EGL_NO_CONTEXT);
            eglDestroySurface_p(potatoBridge.eglDisplay, potatoBridge.eglSurface);
            terminate_destroy_context(potatoBridge.eglDisplay, potatoBridge.eglContext);
            eglTerminate_p(potatoBridge.eglDisplay);
            eglReleaseThread_p();

            potatoBridge.eglContext = EGL_NO_CONTEXT;
            potatoBridge.eglDisplay = EGL_NO_DISPLAY;
            potatoBridge.eglSurface = EGL_NO_SURFACE;
        }
            break;

            //case RENDERER_VIRGL:
        case RENDERER_VK_ZINK: {
            // Nothing to do here
        }
            break;
    }
}

JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_CallbackBridge_setupBridgeWindow(JNIEnv *env, ABI_COMPAT jclass clazz,
                                                     jobject surface) {
    // 首个窗口由 pojavInit 应用交换间隔；此处处理窗口重建（旋转、分屏等）：
    // 生产者状态会随新窗口重置，若不重新应用，MC 不会再次发起交换间隔调用，帧率会退回锁定在屏幕刷新率
    bool windowRecreated = pojav_environ->pojavWindow != NULL;
    pojav_environ->pojavWindow = ANativeWindow_fromSurface(env, surface);
    if (windowRecreated && pojav_environ->config_renderer != RENDERER_VULKAN) {
        if (lastSwapInterval >= 0) setNativeWindowSwapInterval(pojav_environ->pojavWindow, lastSwapInterval);
        else if (!getenv("POJAV_VSYNC_IN_ZINK")) setNativeWindowSwapInterval(pojav_environ->pojavWindow, 0);
    }
    if (br_setup_window != NULL) br_setup_window();
}


JNIEXPORT void JNICALL
Java_net_kdt_pojavlaunch_utils_JREUtils_releaseBridgeWindow(ABI_COMPAT JNIEnv *env,
                                                            ABI_COMPAT jclass clazz) {
    ANativeWindow_release(pojav_environ->pojavWindow);
}

EXTERNAL_API void *pojavGetCurrentContext() {
    if (pojav_environ->config_renderer == RENDERER_VIRGL) {
        return virglGetCurrentContext();
    }
    // SDL 模式下渲染桥未初始化（br_* 为 NULL），返回 NULL 而非空指针调用
    if (br_get_current == NULL) {
        return NULL;
    }
    return br_get_current();
}

// 已加载的 Vulkan 句柄缓存（set_vulkan_ptr 与 loadCustomVulkan 共用，各 ABI 都需要）
static void* g_vulkan_ptr = NULL;

#ifdef CUSTOM_VKDRIVER_POSSIBLE

// 门控当前设备是否为所选驱动适配的 GPU 家族（DRIVER_GPU：adreno / mali / any，
// 未设置时按 adreno 处理以兼容旧环境）；经 GLES 上下文读取 GL_VENDOR/GL_RENDERER 判定
bool checkDriverGpuFamily(const char* vendor, const char* renderer) {
    if (!vendor || !renderer)
        return false;
    const char* family = getenv("DRIVER_GPU");
    if (family && strcmp(family, "mali") == 0)
        return strcmp(vendor, "ARM") == 0 && strstr(renderer, "Mali") != NULL;
    if (family && strcmp(family, "any") == 0)
        return true;
    return strcmp(vendor, "Qualcomm") == 0 && strstr(renderer, "Adreno") != NULL;
}

bool checkDriverGpu() {
    EGLDisplay eglDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (eglDisplay == EGL_NO_DISPLAY || eglInitialize(eglDisplay, NULL, NULL) != EGL_TRUE)
        return false;

    EGLint egl_attributes[] = {
        EGL_BLUE_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_RED_SIZE, 8,
        EGL_ALPHA_SIZE, 8, EGL_DEPTH_SIZE, 24, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_NONE
    };

    EGLint num_configs = 0;
    if (eglChooseConfig(eglDisplay, egl_attributes, NULL, 0, &num_configs) != EGL_TRUE || num_configs == 0) {
        eglTerminate(eglDisplay);
        return false;
    }

    EGLConfig eglConfig;
    eglChooseConfig(eglDisplay, egl_attributes, &eglConfig, 1, &num_configs);

    const EGLint egl_context_attributes[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
    EGLContext context = eglCreateContext(eglDisplay, eglConfig, EGL_NO_CONTEXT, egl_context_attributes);
    if (context == EGL_NO_CONTEXT) {
        eglTerminate(eglDisplay);
        return false;
    }

    if (eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, context) != EGL_TRUE) {
        eglDestroyContext(eglDisplay, context);
        eglTerminate(eglDisplay);
        return false;
    }

    const char* vendor = (const char*)glGetString(GL_VENDOR);
    const char* renderer = (const char*)glGetString(GL_RENDERER);

    bool gpuMatches = checkDriverGpuFamily(vendor, renderer);

    eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroyContext(eglDisplay, context);
    eglTerminate(eglDisplay);

    return gpuMatches;
}

static struct android_namespace_t* vulkanLoaderNs;

void* loadCustomVulkan() {
    if (g_vulkan_ptr) return g_vulkan_ptr;
    if (!checkDriverGpu())
        return NULL;

    const char* cache_dir = getenv("TMPDIR");
    vulkanLoaderNs = private_create_namespace(
            "vulkan-loader-NS",
            NULL,
            NULL,
            ANDROID_NAMESPACE_TYPE_SHARED_ISOLATED,
            NULL,
            NULL,
            __builtin_return_address(0)
            );
    // 先加载 hook，使其符号优先进入符号表从而拦截 android_dlopen_ext
    linker_ns_dlopen("liblinkerhook.so", RTLD_LOCAL | RTLD_NOW, vulkanLoaderNs);
    // 授予命名空间访问系统库的权限
    private_link_namespaces_all_libs(vulkanLoaderNs, get_escape_namespace());
#if defined(__aarch64__) || defined(__x86_64__)
#define VULKAN_LOADER_PATH "/system/lib64/libvulkan.so"
#elif defined(__arm__) || defined(__i386__)
#define VULKAN_LOADER_PATH "/system/lib/libvulkan.so"
#endif
    return linker_ns_dlopen_unique(
            VULKAN_LOADER_PATH,
            cache_dir,
            RTLD_LOCAL | RTLD_NOW,
            vulkanLoaderNs);
}

#endif

static void set_vulkan_ptr(void* ptr) {
    g_vulkan_ptr = ptr;
    char envval[64];
    sprintf(envval, "%"PRIxPTR, (uintptr_t)ptr);
    setenv("VULKAN_PTR", envval, 1);
}

void load_vulkan() {
    if(getenv("VULKAN_DRIVER_SYSTEM") == NULL && android_get_device_api_level() >= 28) {
#ifdef CUSTOM_VKDRIVER_POSSIBLE
        void* result = loadCustomVulkan();
        if(result != NULL) {
            const char* driverLib = getenv("DRIVER_LIB");
            FCL_LOG("DriverSupp: Loaded custom driver (%s), loader address: %p",
                    driverLib && *driverLib ? driverLib : "libvulkan_freedreno.so", result);
            set_vulkan_ptr(result);
            return;
        }
#endif
    }
    FCL_LOG("OSMDroid: loading vulkan regularly...");
    // 启动器检测到设备缺失 VK_EXT_vertex_attribute_divisor 且提供 KHR 扩展时
    // 注入 VKSHIM_ENABLE，此时经 vkshim 包装加载，由 shim 用 KHR 合成 EXT，
    // LWJGL 与 SDL 统一经 VULKAN_PTR 拿到包装后的加载器；其余设备直连系统加载器
    void* vulkan_ptr = NULL;
    if (getenv("VKSHIM_ENABLE") != NULL) {
        vulkan_ptr = dlopen("libvkshim.so", RTLD_LAZY | RTLD_LOCAL);
        if (vulkan_ptr == NULL) {
            FCL_LOG("vkshim unavailable (%s), fallback to system loader", dlerror());
        }
    }
    if (vulkan_ptr == NULL) {
        vulkan_ptr = dlopen("libvulkan.so", RTLD_LAZY | RTLD_LOCAL);
    }
    FCL_LOG("OSMDroid: loaded vulkan, ptr=%p", vulkan_ptr);
    set_vulkan_ptr(vulkan_ptr);
}

int pojavInitOpenGL() {
    // Only affects GL4ES as of now
    const char *forceVsync = getenv("FORCE_VSYNC");
    if (forceVsync != NULL && !strcmp(forceVsync, "true"))
        pojav_environ->force_vsync = true;

    // NOTE: Override for now.
    const char *renderer = getenv("POJAV_RENDERER");
    if (renderer == NULL) renderer = "opengles3";
    if (!strncmp("opengles", renderer, 8)) {
        pojav_environ->config_renderer = RENDERER_GL4ES;
        if (!strcmp(renderer, "opengles3_desktopgl_zink_kopper")) {
            load_vulkan();
            setenv("GALLIUM_DRIVER", "zink", 1);
            setenv("MESA_ANDROID_NO_KMS_SWRAST", "1", 1);
            setenv("MESA_LOADER_DRIVER_OVERRIDE", "zink", 1);
        }
        set_gl_bridge_tbl();
    }

    if (!strcmp(renderer, "gallium_virgl")) {
        pojav_environ->config_renderer = RENDERER_VIRGL;
        setenv("GALLIUM_DRIVER", "virpipe", 1);
        loadSymbolsVirGL();
        virglInit();
        return 0;
    }

    if (!strcmp(renderer, "vulkan_zink")) {
        pojav_environ->config_renderer = RENDERER_VK_ZINK;
        load_vulkan();
        setenv("GALLIUM_DRIVER", "zink", 1);
        set_osm_bridge_tbl();
    }

    if (!strcmp(renderer, "gallium_freedreno")) {
        pojav_environ->config_renderer = RENDERER_VK_ZINK;
        load_vulkan();
        setenv("GALLIUM_DRIVER", "freedreno", 1);
        setenv("MESA_LOADER_DRIVER_OVERRIDE", "kgsl", 1);
        set_osm_bridge_tbl();
    }

    if (!strcmp(renderer, "custom_gallium")) {
        pojav_environ->config_renderer = RENDERER_VK_ZINK;
        load_vulkan();
        set_osm_bridge_tbl();
    }

    if (br_init()) br_setup_window();

    return 0;
}

// 获取当前线程的 JNIEnv（未附着则先 Attach，不 Detach，保留渲染线程的附着状态）
static JNIEnv *get_attached_env(JavaVM *jvm) {
    JNIEnv *jvm_env = NULL;
    jint env_result = (*jvm)->GetEnv(jvm, (void **) &jvm_env, JNI_VERSION_1_4);
    if (env_result == JNI_EDETACHED) {
        env_result = (*jvm)->AttachCurrentThread(jvm, &jvm_env, NULL);
    }
    if (env_result != JNI_OK) {
        printf("get_attached_env failed: %i\n", env_result);
        return NULL;
    }
    return jvm_env;
}

/* 从已加载的 libjvm.so 里取 JRE 的 JavaVM。
 * libpojavexec 已被 Dalvik 加载，JRE 侧再 loadLibrary 不会触发第二次 JNI_OnLoad，
 * runtimeJavaVMPtr 因此一直是 NULL → glfwInit → pojavInit 段错误。 */
static JavaVM *resolve_jre_vm(void) {
    void *h = NULL;
    const char *jh = getenv("JAVA_HOME");
    if (jh != NULL) {
        char p[4096];
        snprintf(p, sizeof(p), "%s/lib/server/libjvm.so", jh);
        h = dlopen(p, RTLD_NOLOAD | RTLD_NOW);
        if (h == NULL) h = dlopen(p, RTLD_NOW | RTLD_GLOBAL);
    }
    if (h == NULL) h = dlopen("libjvm.so", RTLD_NOLOAD | RTLD_NOW);
    if (h == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FGL", "resolve_jre_vm: libjvm not found");
        return NULL;
    }
    jint (*getVms)(JavaVM **, jsize, jsize *) =
            (jint (*)(JavaVM **, jsize, jsize *)) dlsym(h, "JNI_GetCreatedJavaVMs");
    if (getVms == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FGL", "resolve_jre_vm: no JNI_GetCreatedJavaVMs");
        return NULL;
    }
    JavaVM *vm = NULL;
    jsize n = 0;
    if (getVms(&vm, 1, &n) != JNI_OK || n < 1 || vm == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FGL", "resolve_jre_vm: no created VM (n=%d)", (int) n);
        return NULL;
    }
    __android_log_print(ANDROID_LOG_INFO, "FGL", "resolve_jre_vm: got JRE VM %p", (void *) vm);
    return vm;
}

EXTERNAL_API int pojavInit() {
    FGL_DISK_TRACE("pojavInit ENTER environ=%p tid=%d\n",
                   (void *) pojav_environ, (int) gettid());
    if (pojav_environ->runtimeJavaVMPtr == NULL) {
        JavaVM *vm = resolve_jre_vm();
        if (vm != NULL) {
            pojav_environ->runtimeJavaVMPtr = vm;
            (*vm)->GetEnv(vm, (void **) &pojav_environ->runtimeJNIEnvPtr_JRE, JNI_VERSION_1_4);
        }
    }
    if (pojav_environ->runtimeJavaVMPtr == NULL) {
        printf("pojavInit: runtimeJavaVMPtr still NULL, aborting\n");
        return 0;
    }
    // 关键：nativeRegister() 除了保存 VM，还会安装三个必需 hook：
    // hookExec (exec 拦截) / installLwjglDlopenHook / installEMUIIteratorMitigation。
    // JreVm.register 在 Cleanroom 自定义 classloader 下会 UnsatisfiedLinkError，
    // 所以这里在 C 层直接用已拿到的 JNIEnv 安装，效果相同且不经过 Java JNI 查找。
    {
        JNIEnv *hEnv = pojav_environ->runtimeJNIEnvPtr_JRE;
        if (hEnv == NULL) hEnv = get_attached_env(pojav_environ->runtimeJavaVMPtr);
        if (hEnv != NULL) {
            __android_log_print(ANDROID_LOG_INFO, "FGL", "pojavInit: installing JVM hooks with env=%p", (void*)hEnv);
            // hookExec 用 RegisterNatives 注册 ProcessImpl.forkAndExec，Cleanroom 的
            // 自定义 classloader 下会报 "different classloader" 警告并触发
            // Foundation 的 System.exit(0)（exit-trace: JVM_Exit → _exit(0)）。
            // 这两个 hook 只给 lwjgl3ify/GTNH 用，Cleanroom 全部跳过。
            if (!fgl_is_cleanroom_loader()) {
                hookExec(hEnv);
            } else {
                __android_log_print(ANDROID_LOG_INFO, "FGL", "pojavInit: SKIP hookExec (cleanroom)");
            }
            // installLwjglDlopenHook 用 FindClass("org/lwjgl/system/linux/DynamicLinkLoader")
            // 注册 native，只对 lwjgl3ify(GTNH) 必需。Cleanroom 用自定义 classloader，
            // 在这里 FindClass 会拿到不同 classloader 的类 → RegisterNatives 报
            // "Re-registering of platform native method ... from a different classloader"
            // → Foundation 直接 System.exit(0)。用 FGL_SKIP_LWJGL_DLOPEN_HOOK 跳过。
            if (!fgl_is_cleanroom_loader()) {
                installLwjglDlopenHook(hEnv);
            } else {
                __android_log_print(ANDROID_LOG_INFO, "FGL", "pojavInit: SKIP lwjgl dlopen hook (cleanroom)");
            }
            installEMUIIteratorMititgation(hEnv);
        } else {
            __android_log_print(ANDROID_LOG_ERROR, "FGL", "pojavInit: cannot get JNIEnv for hooks");
        }
    }
    /* JRE 侧没有调用 nativeInitializeGLFWNativeBridge，方法 ID 全是 NULL，
     * updateMonitorSize 会拿 NULL methodID 调 JNI 直接崩。这里主动补上。 */
    extern void fglInitGlfwBridge(void);
    extern void fglRegisterGlfwNatives(void);
    fglInitGlfwBridge();
    // Cleanroom(1.12.2) 用 lwjglxx/lwjgl3 标准 GLFW，native 由 System.loadLibrary
    // 自动绑定。我们手动 RegisterNatives 到错 classloader 会打断它的初始化
    // （日志显示 glfw bridge initialised 后同秒退出）。按实例隔离：仅 Cleanroom 跳过。
    // 1.20.1/GTNH 仍需手动注册，保持原样。
    if (!fgl_is_cleanroom_loader()) {
        fglRegisterGlfwNatives();
    } else {
        __android_log_print(ANDROID_LOG_INFO, "FGL", "pojavInit: SKIP fglRegisterGlfwNatives (cleanroom)");
    }
    pojav_environ->glfwThreadVmEnv = get_attached_env(pojav_environ->runtimeJavaVMPtr);
    if (pojav_environ->glfwThreadVmEnv == NULL) {
        printf("Failed to attach Java-side JNIEnv to GLFW thread\n");
        return 0;
    }
    // 防线：window 尚未 setupBridgeWindow 时 pojavWindow 可能为 NULL，
    // ANativeWindow_acquire(NULL) 会直接 SIGSEGV，且被 JVM handler 吞成静默退出。
    if (pojav_environ->pojavWindow == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, "FGL-EGL",
                            "pojavInit: pojavWindow is NULL! must call setupBridgeWindow first");
        return 0;
    }
    __android_log_print(ANDROID_LOG_INFO, "FGL-EGL",
                        "pojavInit: window=%p acquiring", (void*)pojav_environ->pojavWindow);
    ANativeWindow_acquire(pojav_environ->pojavWindow);
    pojav_environ->savedWidth = ANativeWindow_getWidth(pojav_environ->pojavWindow);
    pojav_environ->savedHeight = ANativeWindow_getHeight(pojav_environ->pojavWindow);
    ANativeWindow_setBuffersGeometry(pojav_environ->pojavWindow, pojav_environ->savedWidth,
                                     pojav_environ->savedHeight,
                                     AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM);
    updateMonitorSize(pojav_environ->savedWidth, pojav_environ->savedHeight);
    __android_log_print(ANDROID_LOG_INFO, "FGL-EGL", "pojavInitOpenGL begin, renderer=%d", (int)pojav_environ->config_renderer);
    pojavInitOpenGL();
    // 渲染器 .so（libng_gl4es.so）此刻已 dlopen 完成，
    // 重新挂 exit/_exit/abort 与信号处理器，覆盖这些后加载的库。
    {
        extern void fglReinstallHooks(void);
        fglReinstallHooks();
    }
    __android_log_print(ANDROID_LOG_INFO, "FGL-EGL", "pojavInitOpenGL done, calling setNativeWindowSwapInterval");
    // 垂直同步开关关闭时主动切入异步模式，解除帧率对屏幕刷新率的锁定；开启时交由 MC 的交换间隔调用决定
    // 诊断：临时跳过 swapInterval 设置，验证是否死在这里（UI 上关垂直同步会失效，
    // 但先确认能否进主页面）。用外部文件可恢复：/sdcard/MC实例/enable_swapinterval.txt
    {
        struct stat st;
        if (stat("/sdcard/MC实例/enable_swapinterval.txt", &st) == 0) {
            __android_log_print(ANDROID_LOG_INFO, "FGL-EGL", "calling setNativeWindowSwapInterval (enabled by file)");
            if (pojav_environ->config_renderer != RENDERER_VULKAN && !getenv("POJAV_VSYNC_IN_ZINK"))
                setNativeWindowSwapInterval(pojav_environ->pojavWindow, 0);
        } else {
            __android_log_print(ANDROID_LOG_INFO, "FGL-EGL", "SKIP setNativeWindowSwapInterval (diagnostic)");
        }
    }
    return 1;
}

EXTERNAL_API void pojavSetWindowHint(int hint, int value) {
    FGL_DISK_TRACE("pojavSetWindowHint hint=0x%x value=0x%x\n", hint, value);
    if (hint != GLFW_CLIENT_API) return;
    switch (value) {
        case GLFW_NO_API:
            pojav_environ->config_renderer = RENDERER_VULKAN;
            /* Nothing to do: initialization is handled in Java-side */
            // pojavInitVulkan();
            break;
        case GLFW_OPENGL_API:
        case 0x00030002: {  /* GLFW_OPENGL_ES_API：Iris/Oculus 在 Android 上会请求 ES API */
            const char *renderer = getenv("POJAV_RENDERER");
            if (renderer == NULL) renderer = "opengles3";
            if (strncmp(renderer, "opengles", 8) == 0) {
                pojav_environ->config_renderer = RENDERER_GL4ES;
            } else if (!strcmp(renderer, "vulkan_zink")) {
                pojav_environ->config_renderer = RENDERER_VK_ZINK;
            }
            /* 初始化在 pojavCreateContext 里做 */
            break;
        }
        default:
            /* 绝对不能 abort：未知值只忽略，abort 会直接杀掉整个游戏进程 */
            __android_log_print(ANDROID_LOG_WARN, "FGL",
                                "pojavSetWindowHint: ignoring unsupported API 0x%x", value);
            break;
    }
}

EXTERNAL_API void pojavSwapBuffers() {
    atomic_fetch_add(&fps, 1);
    // SDL 模式（config_renderer 未匹配任何渲染桥）下这些调用必须为 no-op，
    // 否则 br_* 函数指针为 NULL 会空指针崩溃（fixPojavGLContext 路径）
    if (pojav_environ->config_renderer == RENDERER_VK_ZINK
     || pojav_environ->config_renderer == RENDERER_GL4ES) {
        br_swap_buffers();
    }
    if (pojav_environ->config_renderer == RENDERER_VIRGL) {
        virglSwapBuffers();
    }
}


EXTERNAL_API void pojavMakeCurrent(void *window) {
    FGL_DISK_TRACE("pojavMakeCurrent ENTER window=%p renderer=%d\n",
                   window, pojav_environ ? pojav_environ->config_renderer : -1);
    if (pojav_environ->config_renderer == RENDERER_VK_ZINK
     || pojav_environ->config_renderer == RENDERER_GL4ES) {
        br_make_current((basic_render_window_t *) window);
    }
    if (pojav_environ->config_renderer == RENDERER_VIRGL) {
        virglMakeCurrent(window);
    }
}

// 主渲染 bundle（pojavCreateContext 创建）。后台切回来时用它重新绑定 EGL 窗口。
static void *g_main_bundle = NULL;

EXTERNAL_API void *pojavCreateContext(void *contextSrc) {
    __android_log_print(ANDROID_LOG_INFO, "FGL-EGL", "pojavCreateContext called, src=%p", contextSrc);
    {
        // 不依赖 logcat/JVM 的直接 write() 追踪：验证 downcall 是否真正进入了本函数
        int fd = open("/sdcard/Download/FusionGL-Launcher/ctx-trace.txt", O_WRONLY | O_APPEND | O_CREAT, 0660);
        if (fd >= 0) {
            char buf[128];
            int n = snprintf(buf, sizeof buf, "pojavCreateContext ENTER src=%p environ=%p tid=%d\n",
                             contextSrc, (void *) pojav_environ, (int) gettid());
            write(fd, buf, n);
            close(fd);
        }
    }
    if (pojav_environ->config_renderer == RENDERER_VULKAN)
        return (void *) pojav_environ->pojavWindow;

    if (pojav_environ->config_renderer == RENDERER_VIRGL)
        return virglCreateContext(contextSrc);

    if (br_init_context == NULL)
        return NULL;

    void *bundle = br_init_context((basic_render_window_t *) contextSrc);
    g_main_bundle = bundle;
    return bundle;
}

void *maybe_load_vulkan() {
    // We use the env var because
    // 1. it's easier to do that
    // 2. it won't break if something will try to load vulkan and osmesa simultaneously
    const char *vp = getenv("VULKAN_PTR");
    if (vp == NULL) {
        load_vulkan();
        vp = getenv("VULKAN_PTR");
    }
    // strtoul(NULL) 会 SIGSEGV，且被 JVM handler 吞成静默退出（无日志无崩溃报告）
    if (vp == NULL || vp[0] == '\0') {
        __android_log_print(ANDROID_LOG_ERROR, "FGL-EGL",
                            "maybe_load_vulkan: VULKAN_PTR still NULL after load_vulkan");
        return NULL;
    }
    return (void *) strtoul(vp, NULL, 0x10);
}

EXTERNAL_API JNIEXPORT jlong JNICALL
Java_org_lwjgl_vulkan_VK_getVulkanDriverHandle(ABI_COMPAT JNIEnv *env, ABI_COMPAT jclass thiz) {
    printf("EGLBridge: LWJGL-side Vulkan loader requested the Vulkan handle\n");
    return (jlong) maybe_load_vulkan();
}

EXTERNAL_API void pojavSwapInterval(int interval) {
    lastSwapInterval = interval;

    if (pojav_environ->config_renderer == RENDERER_VK_ZINK
     || pojav_environ->config_renderer == RENDERER_GL4ES) {
        br_swap_interval(interval);
    }
    if (pojav_environ->config_renderer == RENDERER_VIRGL) {
        virglSwapInterval(interval);
    }
}

JNIEXPORT jint JNICALL
Java_org_lwjgl_glfw_CallbackBridge_getFps(JNIEnv *env, jclass clazz) {
    return atomic_exchange(&fps, 0);
}

// SDL 路径下由 eglSwapBuffers 代理调用来计帧（sdl_hook.c）
EXTERNAL_API void calculateFPS(void) {
    atomic_fetch_add(&fps, 1);
}

EXTERNAL_API JNIEXPORT void JNICALL
Java_org_lwjgl_vulkan_VK_updateFps(ABI_COMPAT JNIEnv *env, ABI_COMPAT jclass thiz) {
    atomic_fetch_add(&fps, 1);
}

/**
 * 从后台切回前台后重绑 EGL 窗口。
 *
 * onSurfaceTextureAvailable 已经把新的 ANativeWindow 交给 setupBridgeWindow，
 * 但 EGL 的 window surface 还指向已销毁的旧 Surface，画面因此全黑。
 * 这里重新 acquire 新窗口并走一遍 br_make_current —— gl_make_current 检测到
 * bundle 的 nativeSurface 变了就会调 gl_swap_surface 重建 EGLSurface 并 eglMakeCurrent。
 */
EXTERNAL_API JNIEXPORT void JNICALL
Java_com_fusiongl_shell_FglNative_nativeRebindSurface(JNIEnv *env, jclass cls) {
    if (pojav_environ == NULL) return;
    if (pojav_environ->pojavWindow == NULL) {
        __android_log_print(ANDROID_LOG_WARN, "FGL-EGL", "rebind: pojavWindow NULL");
        return;
    }
    ANativeWindow_acquire(pojav_environ->pojavWindow);
    int32_t w = ANativeWindow_getWidth(pojav_environ->pojavWindow);
    int32_t h = ANativeWindow_getHeight(pojav_environ->pojavWindow);
    __android_log_print(ANDROID_LOG_INFO, "FGL-EGL",
                        "rebind: window=%p %dx%d bundle=%p",
                        (void *) pojav_environ->pojavWindow, w, h, g_main_bundle);
    if (w > 0 && h > 0) {
        pojav_environ->savedWidth = w;
        pojav_environ->savedHeight = h;
        ANativeWindow_setBuffersGeometry(pojav_environ->pojavWindow, w, h,
                                         AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM);
        updateMonitorSize(w, h);
    }
    if (g_main_bundle != NULL && br_make_current != NULL) {
        br_make_current((basic_render_window_t *) g_main_bundle);
        __android_log_print(ANDROID_LOG_INFO, "FGL-EGL", "rebind: br_make_current done");
    }
}
