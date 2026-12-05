// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/AndroidVideoDriver.cpp — EGL + ANativeWindow 渲染驱动。
//
// 架构要点（这是与桌面 GLFW 驱动最本质的差异）：
//   1. 复用 GLSurfaceView 已经 current 的 EGL 上下文，不创建新上下文/新 surface。
//      否则会和 GLSurfaceView 的 surface 抢 buffer，导致渲染目标错误（黑屏）。
//   2. 真正的渲染在 dispatchEventQueue() 里完成（与上游 GLFW 驱动一致），
//      因为 WallpaperApplication::render() 通过它触发每帧绘制。
//   3. swapOutput() 是 no-op：GLSurfaceView 在 onDrawFrame 返回后自动 eglSwapBuffers，
//      这里再 swap 会双重交换导致黑屏/闪烁。
#include "AndroidVideoDriver.h"
#include "WallpaperEngine/Application/WallpaperApplication.h"
#include <EGL/egl.h>
#include <android/log.h>
#include <android/native_window.h>
#include <chrono>
#include <fstream>

#define WPE_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "WPEngine", __VA_ARGS__)
static void wpeFileLog(const char* tag, const std::string& msg) {
    static std::ofstream f;
    if (!f.is_open()) f.open("/sdcard/Download/FusionGL-Launcher/wpe-engine.log", std::ios::app);
    if (f.is_open()) { f << "[" << tag << "] " << msg << "\n"; f.flush(); }
}
using namespace WallpaperEngine::Render::Drivers;

AndroidOutputViewport::AndroidOutputViewport(glm::ivec4 vp, std::string name,
        EGLDisplay dpy, EGLSurface surface, EGLContext ctx)
    : Output::OutputViewport(vp, std::move(name), true),
      m_dpy(dpy), m_surface(surface), m_ctx(ctx) {}

void AndroidOutputViewport::makeCurrent() {
    // GLSurfaceView 的上下文在 onDrawFrame 里已是 current；这里幂等重设，保证不丢。
    if (m_dpy != EGL_NO_DISPLAY && m_surface != EGL_NO_SURFACE && m_ctx != EGL_NO_CONTEXT)
        eglMakeCurrent(m_dpy, m_surface, m_surface, m_ctx);
}

void AndroidOutputViewport::swapOutput() {
    // no-op：GLSurfaceView 在 onDrawFrame 返回后自动 swap，这里不重复交换。
}

AndroidOutput::AndroidOutput(Application::ApplicationContext& context, VideoDriver& driver,
        EGLDisplay dpy, EGLSurface surface, EGLContext ctx)
    : Output::Output(context, driver), m_dpy(dpy), m_surface(surface), m_ctx(ctx) {
    // 注册一个默认 viewport。没有它，getViewports() 返回空，
    // dispatchEventQueue 的渲染循环和 makeAnyViewportCurrent 都会空转 → 黑屏。
    EGLint w = 1, h = 1;
    if (dpy != EGL_NO_DISPLAY && surface != EGL_NO_SURFACE) {
        eglQuerySurface(dpy, surface, EGL_WIDTH, &w);
        eglQuerySurface(dpy, surface, EGL_HEIGHT, &h);
    }
    auto* vp = new AndroidOutputViewport(glm::ivec4(0, 0, w, h), "default", dpy, surface, ctx);
    this->m_viewports["default"] = vp;
    this->m_fullWidth = w;
    this->m_fullHeight = h;
    wpeFileLog("DRIVER", "AndroidOutput viewport 注册, size=" + std::to_string(w) + "x" + std::to_string(h));
}

void AndroidOutput::reset() {}
bool AndroidOutput::renderVFlip() const { return true; }
bool AndroidOutput::renderMultiple() const { return false; }
bool AndroidOutput::haveImageBuffer() const { return false; }
void* AndroidOutput::getImageBuffer() const { return nullptr; }
uint32_t AndroidOutput::getImageBufferSize() const { return 0; }
void AndroidOutput::updateRender() const {}

AndroidVideoDriver::AndroidVideoDriver(Application::WallpaperApplication& app,
        Input::MouseInput& mouseInput, ANativeWindow* window)
    : VideoDriver(app, mouseInput), m_window(window) {
    // 复用 GLSurfaceView 已 current 的 EGL 上下文，而不是自己建一套。
    // wpCreate 在 GLSurfaceView.onSurfaceCreated 里被调用，此刻上下文已 current。
    wpeFileLog("DRIVER", "AndroidVideoDriver 构造开始, window=" + std::to_string(reinterpret_cast<long>(window)));
    m_dpy = eglGetCurrentDisplay();
    m_ctx = eglGetCurrentContext();
    m_surface = eglGetCurrentSurface(EGL_DRAW);
    wpeFileLog("DRIVER", "eglGetCurrent: dpy=" + std::to_string(reinterpret_cast<long>(m_dpy)) +
               " ctx=" + std::to_string(reinterpret_cast<long>(m_ctx)) +
               " surface=" + std::to_string(reinterpret_cast<long>(m_surface)));

    if (m_dpy == EGL_NO_DISPLAY || m_ctx == EGL_NO_CONTEXT) {
        wpeFileLog("DRIVER", "EGL context not current at wpCreate time!");
        return;
    }

    m_output = new AndroidOutput(app.getContext(), *this, m_dpy, m_surface, m_ctx);
    wpeFileLog("DRIVER", "EGL ready (reusing GLSurfaceView context)");
}

AndroidVideoDriver::~AndroidVideoDriver() {
    // 复用的 EGL 对象归 GLSurfaceView 所有，这里只释放 Output 里的 viewport。
    if (m_output != nullptr) {
        for (auto& [name, vp] : m_output->getViewports()) {
            delete vp;
        }
        delete m_output;
        m_output = nullptr;
    }
    // 不 eglTerminate / eglDestroyContext / eglDestroySurface —— 那是 GLSurfaceView 的。
}

Output::Output& AndroidVideoDriver::getOutput() { return *m_output; }

float AndroidVideoDriver::getRenderTime() const {
    // g_Time 从驱动启动起算（秒），驱动 shader 动画；不要用系统 epoch 巨大数。
    return std::chrono::duration<float>(std::chrono::steady_clock::now() - m_startTime).count();
}

bool AndroidVideoDriver::closeRequested() { return false; }

void AndroidVideoDriver::resizeWindow(glm::ivec2 size) {
    // GLSurfaceView 自己处理尺寸（onSurfaceChanged），这里不主动改 buffer。
    (void) size;
}
void AndroidVideoDriver::resizeWindow(glm::ivec4 s) { (void) s; }
void AndroidVideoDriver::showWindow() {}
void AndroidVideoDriver::hideWindow() {}

glm::ivec2 AndroidVideoDriver::getFramebufferSize() const {
    if (m_dpy != EGL_NO_DISPLAY && m_surface != EGL_NO_SURFACE) {
        EGLint w = 1, h = 1;
        eglQuerySurface(m_dpy, m_surface, EGL_WIDTH, &w);
        eglQuerySurface(m_dpy, m_surface, EGL_HEIGHT, &h);
        return { w, h };
    }
    return { 1, 1 };
}

uint32_t AndroidVideoDriver::getFrameCounter() const { return m_frameCounter; }

void* AndroidVideoDriver::getProcAddress(const char* name) const {
    return reinterpret_cast<void*>(eglGetProcAddress(name));
}

void AndroidVideoDriver::dispatchEventQueue() {
    // 与上游 GLFW 驱动一致：这里才是真正的每帧渲染入口。
    if (m_output == nullptr) return;

    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

    for (const auto& [screen, viewport] : m_output->getViewports()) {
        // 每帧同步 surface 尺寸（GLSurfaceView 尺寸变化后 viewport 要跟着变）
        EGLint w = 1, h = 1;
        if (m_dpy != EGL_NO_DISPLAY && m_surface != EGL_NO_SURFACE) {
            eglQuerySurface(m_dpy, m_surface, EGL_WIDTH, &w);
            eglQuerySurface(m_dpy, m_surface, EGL_HEIGHT, &h);
        }
        viewport->viewport = glm::ivec4(0, 0, w, h);
        this->getApp().update(viewport);
    }

    ++m_frameCounter;
}
