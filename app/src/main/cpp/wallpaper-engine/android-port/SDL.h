// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
typedef struct SDL_mutex SDL_mutex;
typedef struct SDL_cond SDL_cond;
typedef struct SDL_Thread SDL_Thread;
typedef unsigned int SDL_AudioDeviceID;
struct SDL_AudioSpec { int freq; unsigned short format; unsigned char channels; unsigned short samples; };
inline void SDL_Quit() {}
inline void SDL_Init(unsigned) {}
