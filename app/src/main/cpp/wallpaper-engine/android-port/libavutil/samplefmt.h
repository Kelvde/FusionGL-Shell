// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/libavutil/samplefmt.h
// Android 无 FFmpeg，提供 AVSampleFormat 枚举占位，仅满足类型依赖。
// 场景壁纸不使用音频；音频由 Kotlin/OpenAL 另行处理。
#pragma once
enum AVSampleFormat {
    AV_SAMPLE_FMT_NONE = -1,
    AV_SAMPLE_FMT_U8,
    AV_SAMPLE_FMT_S16,
    AV_SAMPLE_FMT_S32,
    AV_SAMPLE_FMT_FLT,
    AV_SAMPLE_FMT_DBL,
    AV_SAMPLE_FMT_U8P,
    AV_SAMPLE_FMT_S16P,
    AV_SAMPLE_FMT_S32P,
    AV_SAMPLE_FMT_FLTP,
    AV_SAMPLE_FMT_DBLP,
    AV_SAMPLE_FMT_S64,
    AV_SAMPLE_FMT_S64P,
    AV_SAMPLE_FMT_NB
};
