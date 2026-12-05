// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/libavcodec/avcodec.h
// Android 无 FFmpeg。场景壁纸不使用音频，这里仅提供类型声明满足头文件编译。
// AudioStream.cpp 不参与 Android 编译，这些类型不会被实际调用。
#pragma once
#define LIBAVUTIL_VERSION_MAJOR 58
struct AVCodecContext; struct AVCodec; struct AVCodecParameters;
struct AVPacket; struct AVFrame; struct AVRational { int num; int den; };
struct AVStream; struct AVFormatContext;
