// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/AndroidDesktopStubs.cpp
// Android 平台缺失符号的实现：
//  1) GL 标准名 → NDK 桩 so 的 OES 名转发
//  2) 桌面专属类（视频/网页/音频/调试/媒体封面）的空实现——
//     场景壁纸不使用这些功能，但上游应用主体引用了它们的构造/析构。
#include <GLES3/gl3.h>
#include "WallpaperEngine/Audio/AudioContext.h"
#include "WallpaperEngine/Audio/AudioStream.h"
#include "WallpaperEngine/Audio/Drivers/SDLAudioDriver.h"
#include "WallpaperEngine/Audio/Drivers/Recorders/PulseAudioPlaybackRecorder.h"
#include "WallpaperEngine/Audio/Drivers/Detectors/PulseAudioPlayingDetector.h"
#include "WallpaperEngine/Media/DBusMediaSource.h"
#include "WallpaperEngine/FileSystem/Adapters/MediaCover.h"
#include "WallpaperEngine/Debugging/CallStack.h"
#include "WallpaperEngine/WebBrowser/WebBrowserContext.h"
#include "WallpaperEngine/Application/WallpaperApplication.h"
#include "WallpaperEngine/VideoPlayback/MPV/GLPlayer.h"
#include "WallpaperEngine/Render/Wallpapers/CVideo.h"
#include "WallpaperEngine/Render/Wallpapers/CWeb.h"

// ---- 1. GL 标准名转发 ----
// NDK 桩 so（链接时）不导出部分 GLES3 核心符号，但设备运行时的 libGLESv2 一定有。
// 用 dlsym 从全局命名空间动态解析，解析到就调用真实实现，解析不到降级 no-op。
#include <dlfcn.h>
extern "C" {
void glGenVertexArraysOES(int, unsigned int*);
void glDeleteVertexArraysOES(int, const unsigned int*);
void glBindVertexArrayOES(unsigned int);
void glGenVertexArrays(GLsizei n, GLuint* a) { glGenVertexArraysOES(n, a); }
void glDeleteVertexArrays(GLsizei n, const GLuint* a) { glDeleteVertexArraysOES(n, a); }
void glBindVertexArray(GLuint a) { glBindVertexArrayOES(a); }

// 从 libGLESv2.so 显式解析 GLES3 核心 API。
// 不能用 dlsym(RTLD_DEFAULT, ...)：那会解析到本文件自己定义的 glDrawBuffers，
// 导致 fn 指向自己 → 无限递归 → 栈溢出崩溃（正是上一版崩溃根因）。
static void* gles2Handle() {
    static void* h = dlopen("libGLESv2.so", RTLD_NOW | RTLD_GLOBAL);
    return h;
}

// glDrawBuffers：FBO 多渲染目标（CFBO.cpp 使用），GLES3 核心 API。
typedef void (*PFN_glDrawBuffers)(GLsizei, const GLenum*);
void glDrawBuffers(GLsizei n, const GLenum* bufs) {
    static PFN_glDrawBuffers fn = nullptr;
    static bool tried = false;
    if (!tried) {
        tried = true;
        void* h = gles2Handle();
        if (h) fn = (PFN_glDrawBuffers)dlsym(h, "glDrawBuffers");
    }
    if (fn) fn(n, bufs);
}

// glBlitFramebuffer：粒子系统 FBO 拷贝（CParticle.cpp 两处使用），GLES3 核心 API。
typedef void (*PFN_glBlitFramebuffer)(GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLbitfield, GLenum);
void glBlitFramebuffer(GLint a, GLint b, GLint c, GLint d, GLint e, GLint f, GLint g, GLint h,
                       GLbitfield mask, GLenum filter) {
    static PFN_glBlitFramebuffer fn = nullptr;
    static bool tried = false;
    if (!tried) {
        tried = true;
        void* h = gles2Handle();
        if (h) fn = (PFN_glBlitFramebuffer)dlsym(h, "glBlitFramebuffer");
    }
    if (fn) fn(a, b, c, d, e, f, g, h, mask, filter);
}
}

// ---- 2. 桌面类空实现 ----
using namespace WallpaperEngine;

// AudioContext（桌面音频上下文）
namespace WallpaperEngine::Audio {
AudioContext::AudioContext(Drivers::AudioDriver& d) : m_driver(d) {}
int AudioContext::addStream(AudioStream*) const { return 0; }
void AudioContext::removeStream(int) const {}
Drivers::Recorders::PlaybackRecorder& AudioContext::getRecorder() const {
    static Drivers::Recorders::PlaybackRecorder rec; return rec;
}
AVSampleFormat AudioContext::getFormat() const { return AV_SAMPLE_FMT_FLTP; }
}

// AudioStream（桌面音频流）
namespace WallpaperEngine::Audio {
AudioStream::AudioStream(AudioContext& c, const std::string&) : m_audioContext(c) {}
AudioStream::AudioStream(AudioContext& c, const ReadStreamSharedPtr&) : m_audioContext(c) {}
AudioStream::AudioStream(AudioContext& c, AVCodecContext*) : m_audioContext(c) {}
AudioStream::~AudioStream() {}
void AudioStream::setRepeat(bool) {}
}

// DBusMediaSource
namespace WallpaperEngine::Media {
DBusMediaSource::DBusMediaSource(std::chrono::milliseconds i) : MediaSource(i) {}
}

// CallStack（桌面调用栈）
namespace WallpaperEngine::Debugging {
CallStack::CallStack() {}
CallStack::~CallStack() {}
void CallStack::GetCalls(std::vector<CallStack::CallInfo>&) {}
}

// WebBrowserContext（网页壁纸上下文）
namespace WallpaperEngine::WebBrowser {
WebBrowserContext::WebBrowserContext(Application::WallpaperApplication& a) : m_wallpaperApplication(a) {}
WebBrowserContext::~WebBrowserContext() {}
}

// GLPlayer（视频播放器）+ CVideo/CWeb（视频/网页壁纸）
namespace WallpaperEngine::VideoPlayback::MPV {
GLPlayer::GLPlayer(Render::RenderContext& c, GLuint, const std::filesystem::path&, int64_t, int64_t, GLuint) : ContextAware(c) {}
GLPlayer::GLPlayer(Render::RenderContext& c, GLuint, MemoryStreamProtocolUniquePtr, int64_t, int64_t, GLuint) : ContextAware(c) {}
GLPlayer::~GLPlayer() {}
void GLPlayer::setVolume(double) {}
void GLPlayer::setUntimed() {}
void GLPlayer::setMuted() {}
void GLPlayer::render() const {}
void GLPlayer::incrementUsageCount() {}
void GLPlayer::decrementUsageCount() {}
}
namespace WallpaperEngine::Render::Wallpapers {
CVideo::CVideo(const Wallpaper& w, RenderContext& c, Audio::AudioContext& a,
               const WallpaperState::TextureUVsScaling& s, const uint32_t& cl)
    : CWallpaper(w, c, a, s, cl) {}
CVideo::~CVideo() {}
void CVideo::renderFrame(const glm::ivec4&) {}
void CVideo::setPause(bool) {}
int CVideo::getWidth() const { return 16; }
int CVideo::getHeight() const { return 16; }
CWeb::CWeb(const Wallpaper& w, RenderContext& c, Audio::AudioContext& a,
           WebBrowser::WebBrowserContext& b, const WallpaperState::TextureUVsScaling& s, const uint32_t& cl)
    : CWallpaper(w, c, a, s, cl), m_browserContext(b) {}
CWeb::~CWeb() {}
void CWeb::renderFrame(const glm::ivec4&) {}
}

// ---- 3. 桌面音频/媒体类的完整 stub（vtable + 虚方法）----
// SDLAudioDriver（Android 用 AndroidAudioDriver，但应用主体引用此类）
namespace WallpaperEngine::Audio::Drivers {
SDLAudioDriver::SDLAudioDriver(Application::ApplicationContext& c,
        Detectors::AudioPlayingDetector& d, Recorders::PlaybackRecorder& r)
    : AudioDriver(c, d, r) {}
SDLAudioDriver::~SDLAudioDriver() {}
int SDLAudioDriver::addStream(AudioStream*) { return 0; }
void SDLAudioDriver::removeStream(int) {}
AVSampleFormat SDLAudioDriver::getFormat() const { return AV_SAMPLE_FMT_FLTP; }
int SDLAudioDriver::getSampleRate() const { return 48000; }
int SDLAudioDriver::getChannels() const { return 2; }
}
// PulseAudioPlaybackRecorder
namespace WallpaperEngine::Audio::Drivers::Recorders {
PulseAudioPlaybackRecorder::PulseAudioPlaybackRecorder() {}
PulseAudioPlaybackRecorder::~PulseAudioPlaybackRecorder() {}
void PulseAudioPlaybackRecorder::update() {}
}
// PulseAudioPlayingDetector
namespace WallpaperEngine::Audio::Drivers::Detectors {
PulseAudioPlayingDetector::PulseAudioPlayingDetector(
    Application::ApplicationContext& c, const Render::Drivers::Detectors::FullScreenDetector& f)
    : AudioPlayingDetector(c, f) {}
PulseAudioPlayingDetector::~PulseAudioPlayingDetector() {}
void PulseAudioPlayingDetector::update() { this->setIsPlaying(false); }
}
// DBusMediaSource
namespace WallpaperEngine::Media {
DBusMediaSource::~DBusMediaSource() {}
void DBusMediaSource::update() {}
void DBusMediaSource::performUpdate() {}
}

// MediaCoverFactory 的真实实现来自上游 MediaCover.cpp（已加回编译）
