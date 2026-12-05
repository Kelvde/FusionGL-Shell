package com.tungsten.fclauncher;

import android.content.Context;

import com.mio.data.Renderer;

/**
 * FusionGL 替身：FCL 的启动配置载体。
 *
 * 上游由 {@code DefaultLauncher.launch()} 组装后交给 {@code FCLauncher.launchMinecraft()}。
 * 这里保留同样的字段与构造签名，实际执行由 Kotlin 侧读取本对象后走我们自己的 native 链。
 */
public class FCLConfig {

    /** 已安装的 mod loader 标志，供启动器决定注入哪些参数 */
    public static class InstalledModLoaders {
        public final boolean forge;
        public final boolean cleanroom;
        public final boolean neoForge;
        public final boolean optiFine;
        public final boolean liteLoader;
        public final boolean fabric;
        public final boolean quilt;

        public InstalledModLoaders(boolean forge, boolean cleanroom, boolean neoForge,
                                   boolean optiFine, boolean liteLoader, boolean fabric, boolean quilt) {
            this.forge = forge;
            this.cleanroom = cleanroom;
            this.neoForge = neoForge;
            this.optiFine = optiFine;
            this.liteLoader = liteLoader;
            this.fabric = fabric;
            this.quilt = quilt;
        }
    }

    private final Context context;
    private final String logDir;
    private final String javaPath;
    private final String gameDir;
    private final Renderer renderer;
    private final String[] args;

    private boolean useVKDriverSystem = false;
    private InstalledModLoaders installedModLoaders;
    private String lwjglVersion = "3.3.3";

    public FCLConfig(Context context, String logDir, String javaPath, String gameDir,
                     Renderer renderer, String[] args) {
        this.context = context;
        this.logDir = logDir;
        this.javaPath = javaPath;
        this.gameDir = gameDir;
        this.renderer = renderer;
        this.args = args;
    }

    public Context getContext() {
        return context;
    }

    public String getLogDir() {
        return logDir;
    }

    public String getJavaPath() {
        return javaPath;
    }

    public String getGameDir() {
        return gameDir;
    }

    public Renderer getRenderer() {
        return renderer;
    }

    public String[] getArgs() {
        return args;
    }

    public boolean isUseVKDriverSystem() {
        return useVKDriverSystem;
    }

    public void setUseVKDriverSystem(boolean useVKDriverSystem) {
        this.useVKDriverSystem = useVKDriverSystem;
    }

    public InstalledModLoaders getInstalledModLoaders() {
        return installedModLoaders;
    }

    public void setInstalledModLoaders(InstalledModLoaders installedModLoaders) {
        this.installedModLoaders = installedModLoaders;
    }

    public String getLwjglVersion() {
        return lwjglVersion;
    }

    public void setLwjglVersion(String lwjglVersion) {
        this.lwjglVersion = lwjglVersion;
    }
}
