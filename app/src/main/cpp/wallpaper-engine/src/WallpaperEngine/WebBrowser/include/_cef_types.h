// SPDX-License-Identifier: GPL-3.0-or-later
// Android CEF 占位类型（只满足 CWeb 头文件编译；网页壁纸在 Android 不渲染）。
#pragma once
template<typename T> class CefRefPtr {
public:
    CefRefPtr() = default;
    CefRefPtr(std::nullptr_t) {}
    T* get() const { return nullptr; }
    T* operator->() const { return nullptr; }
    explicit operator bool() const { return false; }
    bool operator==(std::nullptr_t) const { return true; }
};
template<typename T> using CefRawPtr = T*;
struct CefRect { int x, y, width, height; };
enum PaintElementType { PET_VIEW, PET_POPUP };
using RectList = std::vector<CefRect>;
#define IMPLEMENT_REFCOUNTING(x)
class CefBase { public: virtual ~CefBase() = default; };
class CefBrowser : public CefBase {};
class CefRenderHandler : public CefBase {
public:
    virtual void GetViewRect(CefRefPtr<CefBrowser>, CefRect&) {}
    virtual void OnPaint(CefRefPtr<CefBrowser>, PaintElementType, const RectList&, const void*, int, int) {}
};
class CefClient : public CefBase {
public:
    virtual CefRefPtr<CefRenderHandler> GetRenderHandler() { return nullptr; }
};
class CefApp : public CefBase {
public:
    virtual void OnRegisterCustomSchemes(CefRawPtr<void>) {}
};
class CefResourceHandler : public CefBase {};
class CefSchemeHandlerFactory : public CefBase {};
class CefCommandLine : public CefBase {};
class CefValue : public CefBase {};
