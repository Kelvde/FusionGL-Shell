package com.mio.plugin;

import java.util.Collections;
import java.util.Map;

/**
 * FusionGL 替身：Mio 的 native 库插件注入点。
 *
 * 上游向游戏 JVM 注入 MIO_* 环境变量；我们由 native 层直接 setenv，
 * 这里默认空表。
 */
public final class NativeLibPlugin {

    private static volatile Map<String, String> jvmEnv = Collections.emptyMap();

    public static Map<String, String> getJVMEnv() {
        return jvmEnv;
    }

    public static void setJVMEnv(Map<String, String> env) {
        jvmEnv = env == null ? Collections.emptyMap() : env;
    }

    private NativeLibPlugin() {
    }
}
