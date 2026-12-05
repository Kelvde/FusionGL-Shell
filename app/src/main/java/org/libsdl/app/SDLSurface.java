package org.libsdl.app;

import android.view.Surface;

/** 最小 SDL Surface 包装（替身）：本启动器用 TextureView，Surface 由 native 侧直接接管 */
public class SDLSurface {

    private static Surface sNativeSurface;
    private Surface mSurface;

    public SDLSurface() {}
    public SDLSurface(android.content.Context context) {}

    public static void setNativeSurface(Surface surface) { sNativeSurface = surface; }
    public void setNativeSurfaceInternal(Surface surface) { mSurface = surface; sNativeSurface = surface; }
    public static Surface getNativeSurface() { return sNativeSurface; }

    public void surfaceChanged() {}

    public void surfaceCreated() {}

    public void surfaceDestroyed() {}

    public void nativeResize(int width, int height) {
        SDLActivity.nativeSetScreenResolution(width, height, width, height, 1.0f, 60.0f);
        SDLActivity.onNativeResize();
    }

    public static void clearNativeSurface() {}
}
