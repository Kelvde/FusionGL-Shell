// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/GLFW/glfw3.h
// Android 无 GLFW；提供常量占位，满足头文件 include 依赖。
// 实际窗口/输入由 AndroidVideoDriver + AndroidMouseInput 处理。
#pragma once
#define GLFW_TRUE 1
#define GLFW_FALSE 0
#define GLFW_RELEASE 0
#define GLFW_PRESS 1
#define GLFW_CONTEXT_VERSION_MAJOR 0x0002
#define GLFW_CONTEXT_VERSION_MINOR 0x0003
#define GLFW_OPENGL_CORE_PROFILE 0x00032001
#define GLFW_OPENGL_DEBUG_CONTEXT 0x00020007
#define GLFW_OPENGL_PROFILE 0x0003
#define GLFW_RESIZABLE 0x00030003
#define GLFW_VISIBLE 0x00030004
#define GLFW_DECORATED 0x00030005
#define GLFW_FLOATING 0x00030007
#define GLFW_SAMPLES 0x00031001
#define GLFW_MOUSE_BUTTON_LEFT 0
#define GLFW_MOUSE_BUTTON_RIGHT 1
struct GLFWwindow {};
