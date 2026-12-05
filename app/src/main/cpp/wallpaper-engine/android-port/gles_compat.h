// SPDX-License-Identifier: GPL-3.0-or-later
// 文件：android-port/gles_compat.h
// 用途：Android GLES3 兼容层。把上游桌面 GLEW/GLFW 的 GL 调用映射到 GLES3，
//       让 WallpaperEngine 的 C++ 场景渲染代码无需大规模改写即可编译。
// 上游来源：https://github.com/Almamu/linux-wallpaperengine
#pragma once

#include <GLES3/gl3.h>
#include <GLES3/gl3ext.h>

// ---- GLEW 特有类型映射 ----
typedef GLuint GLhandleARB;

// ---- 桌面 GL 有但 GLES3 缺失的常量/函数 ----
#ifndef GL_TEXTURE_2D_MULTISAMPLE
#define GL_TEXTURE_2D_MULTISAMPLE 0x9100
#endif
#ifndef GL_CLAMP
#define GL_CLAMP GL_CLAMP_TO_EDGE
#endif
#ifndef GL_RGBA32F
#define GL_RGBA32F 0x8814
#endif
#ifndef GL_RGB32F
#define GL_RGB32F 0x8815
#endif
#ifndef GL_R32F
#define GL_R32F 0x822E
#endif
#ifndef GL_RG32F
#define GL_RG32F 0x8230
#endif
#ifndef GL_TEXTURE_MAX_ANISOTROPY_EXT
#define GL_TEXTURE_MAX_ANISOTROPY_EXT 0x84FE
#endif

// 桌面 GL 的 gl_FragData / gl_FragColor 在 GLES3 300es 下需改写，
// 这里提供 330 → 300 es 的 shader 源码转换（在 Shader.cpp 里调用）。
// 转换规则：
//   "#version 330"        → "#version 300 es"
//   "gl_FragColor"        → "out vec4 fgl_FragColor;"
//   "texture("            → "texture("
//   "layout(location="    → 保留（GLES3 支持）
//   varying (VS)          → in/out（按阶段）
