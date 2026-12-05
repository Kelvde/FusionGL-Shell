// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <chrono>
namespace WallpaperEngine {
namespace Application { class ApplicationContext; }
namespace Render { namespace Drivers { namespace Detectors { class FullScreenDetector; } } }
namespace Audio { namespace Drivers {
    namespace Detectors { class AudioPlayingDetector; }
    namespace Recorders { class PlaybackRecorder; }
    class AudioDriver;
} }
namespace Media { class MediaSource; }
namespace Input { class MouseInput; }
}
namespace WPEAndroid {
WallpaperEngine::Render::Drivers::Detectors::FullScreenDetector* createFullScreenDetector(WallpaperEngine::Application::ApplicationContext& c);
WallpaperEngine::Audio::Drivers::Detectors::AudioPlayingDetector* createAudioDetector(WallpaperEngine::Application::ApplicationContext& c, const WallpaperEngine::Render::Drivers::Detectors::FullScreenDetector& f);
WallpaperEngine::Audio::Drivers::Recorders::PlaybackRecorder* createRecorder();
WallpaperEngine::Audio::Drivers::AudioDriver* createAudioDriver(WallpaperEngine::Application::ApplicationContext& c, WallpaperEngine::Audio::Drivers::Detectors::AudioPlayingDetector& d, WallpaperEngine::Audio::Drivers::Recorders::PlaybackRecorder& r);
WallpaperEngine::Media::MediaSource* createMediaSource();
WallpaperEngine::Input::MouseInput* createMouseInput();
}
