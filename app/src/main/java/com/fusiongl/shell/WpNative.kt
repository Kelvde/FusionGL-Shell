// SPDX-License-Identifier: GPL-3.0-or-later
// com.fusiongl.shell.WpNative
// Wallpaper Engine 完整 C++ 渲染引擎的 JNI 接口。
// 对应 native 库：libwengine.so（上游 linux-wallpaperengine 完整移植）
package com.fusiongl.shell

object WpNative {
    init {
        runCatching { System.loadLibrary("wengine") }
    }

    /** 加载工程缓存目录，构造完整应用，返回 handle（0=失败） */
    external fun wpCreate(cacheDir: String, assetsDir: String, surface: android.view.Surface): Long

    /** 渲染一帧（GLSurfaceView.onDrawFrame 调用） */
    external fun wpRender(handle: Long)

    /** 销毁应用 */
    external fun wpDestroy(handle: Long)

    /** 诊断信息 */
    external fun wpInfo(handle: Long): String

    /** 引擎版本 */
    external fun wpVersion(): String
}
