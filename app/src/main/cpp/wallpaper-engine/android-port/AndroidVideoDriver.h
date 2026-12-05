// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/AndroidVideoDriver.h
// 严格对照上游 VideoDriver/Output/OutputViewport 接口实现。
#pragma once
#include "WallpaperEngine/Render/Drivers/VideoDriver.h"
#include "WallpaperEngine/Render/Drivers/Output/Output.h"
#include "WallpaperEngine/Render/Drivers/Output/OutputViewport.h"
#include <EGL/egl.h>
#include <chrono>
struct ANativeWindow;

namespace WallpaperEngine::Render::Drivers {

class AndroidOutputViewport final : public Output::OutputViewport {
public:
    AndroidOutputViewport(glm::ivec4 vp, std::string name, EGLDisplay dpy, EGLSurface surface, EGLContext ctx);
    void makeCurrent() override;
    void swapOutput() override;
private:
    EGLDisplay m_dpy; EGLSurface m_surface; EGLContext m_ctx;
};

class AndroidOutput final : public Output::Output {
public:
    AndroidOutput(Application::ApplicationContext& context, VideoDriver& driver,
                  EGLDisplay dpy, EGLSurface surface, EGLContext ctx);
    void reset() override;
    bool renderVFlip() const override;
    bool renderMultiple() const override;
    bool haveImageBuffer() const override;
    void* getImageBuffer() const override;
    uint32_t getImageBufferSize() const override;
    void updateRender() const override;
private:
    EGLDisplay m_dpy; EGLSurface m_surface; EGLContext m_ctx;
};

class AndroidVideoDriver final : public VideoDriver {
public:
    AndroidVideoDriver(Application::WallpaperApplication& app, Input::MouseInput& mouseInput, ANativeWindow* window);
    ~AndroidVideoDriver() override;
    Output::Output& getOutput() override;
    float getRenderTime() const override;
    bool closeRequested() override;
    void resizeWindow(glm::ivec2 size) override;
    void resizeWindow(glm::ivec4 sizeAndPos) override;
    void showWindow() override;
    void hideWindow() override;
    glm::ivec2 getFramebufferSize() const override;
    uint32_t getFrameCounter() const override;
    void* getProcAddress(const char* name) const override;
    void dispatchEventQueue() override;
private:
    ANativeWindow* m_window = nullptr;
    EGLDisplay m_dpy = EGL_NO_DISPLAY;
    EGLSurface m_surface = EGL_NO_SURFACE;
    EGLContext m_ctx = EGL_NO_CONTEXT;
    AndroidOutput* m_output = nullptr;
    uint32_t m_frameCounter = 0;
    std::chrono::steady_clock::time_point m_startTime = std::chrono::steady_clock::now();
};

} // namespace
