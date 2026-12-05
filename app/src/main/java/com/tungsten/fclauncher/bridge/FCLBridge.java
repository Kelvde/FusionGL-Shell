package com.tungsten.fclauncher.bridge;

import java.util.HashMap;
import java.util.Map;

/**
 * FusionGL 替身：FCL 的 JNI 桥接句柄。
 *
 * 上游这个类持有 native 句柄并暴露 setLdLibraryPath / setupExitTrap / initializeHooks 等。
 * 我们的等价实现是 {@code com.fusiongl.shell.bridge.FglBridge}；这里作为
 * {@code FCLauncher.launchMinecraft()} 的返回值，把「组装好的完整 argv / 库路径 / 环境变量」
 * 交给 Kotlin 侧执行，避免重复实现 native 链。
 */
public class FCLBridge {

    private String logPath;
    private boolean cleanroomActive;
    private String[] args;
    private String libraryPath;
    private Map<String, String> env = new HashMap<>();

    public String getLogPath() {
        return logPath;
    }

    public void setLogPath(String logPath) {
        this.logPath = logPath;
    }

    public boolean isCleanroomActive() {
        return cleanroomActive;
    }

    public void setCleanroomActive(boolean cleanroomActive) {
        this.cleanroomActive = cleanroomActive;
    }

    /** 完整 argv，[0] 是 <javaPath>/bin/java */
    public String[] getArgs() {
        return args;
    }

    public void setArgs(String[] args) {
        this.args = args;
    }

    /** 传给 setLdLibraryPath 的值 */
    public String getLibraryPath() {
        return libraryPath;
    }

    public void setLibraryPath(String libraryPath) {
        this.libraryPath = libraryPath;
    }

    public Map<String, String> getEnv() {
        return env;
    }

    public void setEnv(Map<String, String> env) {
        this.env = env;
    }
}
