// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/pulse/pulseaudio.h — Android 无 PulseAudio，占位头。
#pragma once
struct pa_context {}; struct pa_stream {}; struct pa_mainloop {};
struct pa_mainloop_api {}; struct pa_operation {};
typedef struct pa_context pa_context_t; typedef struct pa_stream pa_stream_t;
