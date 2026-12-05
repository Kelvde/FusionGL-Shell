// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/AndroidStubs.cpp
// Android 平台适配实现：场景壁纸不使用桌面媒体/音频采集/鼠标，
// 但上游类型系统需要这些对象。这里提供遵守真实构造签名的实现。
#include "AndroidStubs.h"
#include "WallpaperEngine/Application/ApplicationContext.h"
#include "WallpaperEngine/Render/Drivers/Detectors/FullScreenDetector.h"
#include "WallpaperEngine/Audio/Drivers/Detectors/AudioPlayingDetector.h"
#include "WallpaperEngine/Audio/Drivers/Recorders/PlaybackRecorder.h"
#include "WallpaperEngine/Audio/Drivers/AudioDriver.h"
#include "WallpaperEngine/Media/MediaSource.h"
#include "WallpaperEngine/Input/MouseInput.h"
#include <chrono>

using namespace WallpaperEngine;

// ---------- AndroidFullScreenDetector（桌面全屏检测不适用）----------
namespace WallpaperEngine::Render::Drivers::Detectors {
class AndroidFullScreenDetector final : public FullScreenDetector {
public:
    explicit AndroidFullScreenDetector(Application::ApplicationContext& c) : FullScreenDetector(c) {}
};
}

// ---------- AndroidAudioPlayingDetector ----------
namespace WallpaperEngine::Audio::Drivers::Detectors {
class AndroidAudioPlayingDetector final : public AudioPlayingDetector {
public:
    AndroidAudioPlayingDetector(Application::ApplicationContext& c,
                                const Render::Drivers::Detectors::FullScreenDetector& f)
        : AudioPlayingDetector(c, f) {}
    void update() override { this->setIsPlaying(false); }
};
}

// ---------- AndroidPlaybackRecorder ----------
namespace WallpaperEngine::Audio::Drivers::Recorders {
class AndroidPlaybackRecorder final : public PlaybackRecorder {
public:
    void update() override {}
};
}

// ---------- AndroidAudioDriver ----------
namespace WallpaperEngine::Audio::Drivers {
class AndroidAudioDriver final : public AudioDriver {
public:
    AndroidAudioDriver(Application::ApplicationContext& c,
                       Detectors::AudioPlayingDetector& d,
                       Recorders::PlaybackRecorder& r)
        : AudioDriver(c, d, r) {}
    int addStream(AudioStream*) override { return 0; }
    void removeStream(int) override {}
    AVSampleFormat getFormat() const override { return AV_SAMPLE_FMT_FLTP; }
    int getSampleRate() const override { return 48000; }
    int getChannels() const override { return 2; }
};
}

// ---------- AndroidMediaSource ----------
namespace WallpaperEngine::Media {
class AndroidMediaSource final : public MediaSource {
public:
    AndroidMediaSource() : MediaSource(std::chrono::milliseconds(500)) {}
    void performUpdate() override {}
};
}

// ---------- AndroidMouseInput（用户明确不要鼠标交互）----------
namespace WallpaperEngine::Input {
class AndroidMouseInput final : public MouseInput {
public:
    void update() override {}
    glm::dvec2 position() const override { return {0.5, 0.5}; }
    MouseClickStatus leftClick() const override { return Released; }
    MouseClickStatus rightClick() const override { return Released; }
};
}

// ---------- 工厂（供 JNI 层组装）----------
namespace WPEAndroid {
Render::Drivers::Detectors::FullScreenDetector* createFullScreenDetector(Application::ApplicationContext& c) {
    return new Render::Drivers::Detectors::AndroidFullScreenDetector(c);
}
Audio::Drivers::Detectors::AudioPlayingDetector* createAudioDetector(
    Application::ApplicationContext& c, const Render::Drivers::Detectors::FullScreenDetector& f) {
    return new Audio::Drivers::Detectors::AndroidAudioPlayingDetector(c, f);
}
Audio::Drivers::Recorders::PlaybackRecorder* createRecorder() {
    return new Audio::Drivers::Recorders::AndroidPlaybackRecorder();
}
Audio::Drivers::AudioDriver* createAudioDriver(
    Application::ApplicationContext& c, Audio::Drivers::Detectors::AudioPlayingDetector& d,
    Audio::Drivers::Recorders::PlaybackRecorder& r) {
    return new Audio::Drivers::AndroidAudioDriver(c, d, r);
}
Media::MediaSource* createMediaSource() { return new Media::AndroidMediaSource(); }
Input::MouseInput* createMouseInput() { return new Input::AndroidMouseInput(); }
}
