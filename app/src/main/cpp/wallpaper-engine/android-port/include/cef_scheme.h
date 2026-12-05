// SPDX-License-Identifier: GPL-3.0-or-later
// android-port/include/cef_scheme.h — Android 无 CEF，提供最小类型占位。
// 场景壁纸不使用网页壁纸；此头仅让 CWeb 类型在 Android 编译通过。
#pragma once
namespace WallpaperEngine { namespace WebBrowser { namespace CEF {
// 占位：不实际创建 CEF 对象
}} }
// 全局占位类型（上游 CWeb.h 引用 CefRefPtr<CefBrowser> 等）
template<typename T> class CefRefPtr { public: T* get() const { return nullptr; } T* operator->() const { return nullptr; } explicit operator bool() const { return false; } };
class CefBrowser {};
class CefResourceHandler {};
class CefSchemeHandlerFactory { public: virtual ~CefSchemeHandlerFactory() = default; };
