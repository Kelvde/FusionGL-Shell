package com.mio.data;

/**
 * FusionGL 替身：Mio 分支引入的渲染器描述。
 *
 * 上游 FCL（Mio 版）用它表示 GL 后端，并在 rebaseArgs 时替换
 * ${gl_lib_name} / ${egl_lib_name} 两个占位符。
 * 我们的渲染器是自有 FusionGL 插件，路径由 Kotlin 侧按插件目录填好。
 */
public class Renderer {

    private final String name;
    private final String path;
    private final String glPath;
    private final String eglPath;

    public Renderer(String name, String path, String glPath, String eglPath) {
        this.name = name;
        this.path = path;
        this.glPath = glPath;
        this.eglPath = eglPath;
    }

    public String getName() {
        return name;
    }

    /** 渲染器 so 所在目录 */
    public String getPath() {
        return path;
    }

    /** 实际传给 -Dorg.lwjgl.opengl.libname 的值（GL 库文件名） */
    public String getGLPath() {
        return glPath;
    }

    /** 实际传给 -Dorg.lwjgl.egl.libname 的值 */
    public String getEGLPath() {
        return eglPath;
    }

    @Override
    public String toString() {
        return "Renderer{" + name + " gl=" + glPath + " @ " + path + "}";
    }
}
