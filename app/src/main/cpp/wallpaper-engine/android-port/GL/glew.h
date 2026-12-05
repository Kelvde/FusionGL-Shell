// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/GL/glew.h
// GLEW 兼容层：把上游代码的 #include <GL/glew.h> 重定向到 Android GLES3。
// 上游来源：https://github.com/Almamu/linux-wallpaperengine
#pragma once
#include <GLES3/gl3.h>
#include <GLES3/gl3ext.h>

// GLEW 初始化 API（Android 上由 EGL 上下文管理，这里空实现）
#define GLEW_OK 0
#define GLEW_ERROR_NO_GLX_DISPLAY 1
#define GLEW_VERSION_4_5 0  // GLES3 无桌面 GL4.5 API（如 glReadnPixels），走兼容分支
static inline int glewInit() { return GLEW_OK; }
static inline const char* glewGetErrorString(int) { return "OK"; }
static inline int GLEW = 1;
static inline int glewExperimental = 1;

// 桌面 GL 常量在 GLES3 缺失的补定义
#ifndef GL_TEXTURE_MAX_ANISOTROPY_EXT
#define GL_TEXTURE_MAX_ANISOTROPY_EXT 0x84FE
#endif
#ifndef GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT
#define GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT 0x84FF
#endif
#ifndef GL_CLAMP
#define GL_CLAMP GL_CLAMP_TO_EDGE
#endif
// 桌面 GL 特有符号（GLES3 缺失），场景渲染不实际使用
#ifndef GL_DEBUG_SEVERITY_HIGH
#define GL_DEBUG_SEVERITY_HIGH 0x9146
#endif
#ifndef GL_DEBUG_SEVERITY_MEDIUM
#define GL_DEBUG_SEVERITY_MEDIUM 0x9147
#endif
// glReadnPixels 是 GL4.5 的 8 参数 API；GLES3 只有 7 参数 glReadPixels。
// 提供 inline 包装（忽略 bufferSize 参数），保证两个分支都能编译。
#ifndef GL_GLEXT_PROTOTYPES
#define GL_GLEXT_PROTOTYPES 1
#endif
static inline void fgl_ReadnPixels(GLint x, GLint y, GLsizei w, GLsizei h,
                                   GLenum fmt, GLenum type, GLsizei, void* data) {
    glReadPixels(x, y, w, h, fmt, type, data);
}
#define glReadnPixels fgl_ReadnPixels

// GLES3 缺失的桌面 GL 符号（场景壁纸不调用，仅供链接兼容）
#ifndef GL_TEXTURE_MAX_ANISOTROPY
#define GL_TEXTURE_MAX_ANISOTROPY GL_TEXTURE_MAX_ANISOTROPY_EXT
#endif
static inline void fgl_GetnTexImage(GLenum t, GLint l, GLenum f, GLenum ty, GLsizei, void* data) {
    (void)t;(void)l;(void)f;(void)ty;(void)data;  // Android 不支持读回纹理
}
static inline void fgl_GetTexImage(GLenum t, GLint l, GLenum f, GLenum ty, void* data) {
    (void)t;(void)l;(void)f;(void)ty;(void)data;
}
#define glGetnTexImage fgl_GetnTexImage
#define glGetTexImage fgl_GetTexImage

// ETC1（GLES2 扩展常量，gl3.h 不含）
#ifndef GL_ETC1_RGB8_OES
#define GL_ETC1_RGB8_OES 0x8D64
#endif

// DXT/S3TC 桌面压缩格式（GLES3 无；贴图由 Rust 解成 RGBA，不会走这些分支）
#ifndef GL_COMPRESSED_RGB_S3TC_DXT1_EXT
#define GL_COMPRESSED_RGB_S3TC_DXT1_EXT 0x83F0
#endif
#ifndef GL_COMPRESSED_RGBA_S3TC_DXT1_EXT
#define GL_COMPRESSED_RGBA_S3TC_DXT1_EXT 0x83F1
#endif
#ifndef GL_COMPRESSED_RGBA_S3TC_DXT3_EXT
#define GL_COMPRESSED_RGBA_S3TC_DXT3_EXT 0x83F2
#endif
#ifndef GL_COMPRESSED_RGBA_S3TC_DXT5_EXT
#define GL_COMPRESSED_RGBA_S3TC_DXT5_EXT 0x83F3
#endif

// GL_DEPTH_CLAMP（桌面 GL 能力；GLES3 无，粒子系统用了但可降级）
#ifndef GL_DEPTH_CLAMP
#define GL_DEPTH_CLAMP 0x864F
#endif

// GLES3 无 double uniform；shader 转 300es 后 double→float，这里做同样转换。
static inline void fgl_Uniform1d(GLint loc, double v) { glUniform1f(loc, (GLfloat)v); }
static inline void fgl_Uniform1dv(GLint loc, GLsizei n, const double* v) {
    if (n <= 0) return;
    GLfloat f[256];
    GLsizei k = n > 256 ? 256 : n;
    for (GLsizei i = 0; i < k; ++i) f[i] = (GLfloat)v[i];
    glUniform1fv(loc, k, f);
}
#define glUniform1d fgl_Uniform1d
#define glUniform1dv fgl_Uniform1dv
#ifndef GL_CLAMP_TO_BORDER
#define GL_CLAMP_TO_BORDER 0x812D
#endif

// 桌面 GL 调试 API（GLES3 无；Android 不启用调试输出）
#ifndef GL_DEBUG_OUTPUT_SYNCHRONOUS
#define GL_DEBUG_OUTPUT_SYNCHRONOUS 0x8242
#endif
typedef void (*fgl_debug_callback)(GLenum, GLenum, GLuint, GLenum, GLsizei, const GLchar*, const void*);
static inline void fgl_DebugMessageCallback(fgl_debug_callback, const void*) {}
#define glDebugMessageCallback fgl_DebugMessageCallback

// 桌面 GL 调试标签 API（GLES3 无；no-op）
#ifndef GL_DEBUG_SOURCE_APPLICATION
#define GL_DEBUG_SOURCE_APPLICATION 0x824A
#endif
static inline void fgl_ObjectLabel(GLenum, GLuint, GLsizei, const GLchar*) {}
static inline void fgl_PushDebugGroup(GLenum, GLuint, GLsizei, const GLchar*) {}
static inline void fgl_PopDebugGroup() {}
#define glObjectLabel fgl_ObjectLabel
#define glPushDebugGroup fgl_PushDebugGroup
#define glPopDebugGroup fgl_PopDebugGroup

// 桌面 GL 对象类型常量（debug label 用；GLES3 无）
#ifndef GL_BUFFER
#define GL_BUFFER 0x82E0
#endif
#ifndef GL_SHADER
#define GL_SHADER 0x8B4F
#endif
#ifndef GL_PROGRAM
#define GL_PROGRAM 0x8B42
#endif
#ifndef GL_VERTEX_ARRAY
#define GL_VERTEX_ARRAY 0x8074
#endif

// NDK 的 libGLESv2 桩把 VAO/Blit/DrawBuffers 导出为 OES/EXT 后缀名。
// 映射到标准 GLES3 名字，保证链接通过（运行时设备提供标准入口）。
// NDK 桩 so 把 VAO 导出为 OES 名字；这里声明 OES 入口并提供标准名 inline 转发。
// gl3.h 声明的标准名优先，我们只补 OES 声明供链接。
extern "C" {
void glGenVertexArraysOES(int n, unsigned int* arrays);
void glDeleteVertexArraysOES(int n, const unsigned int* arrays);
void glBindVertexArrayOES(unsigned int array);
}
