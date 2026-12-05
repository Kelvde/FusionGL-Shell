package com.mio.plugin;

import java.util.Collections;
import java.util.List;

/**
 * FusionGL 替身：Mio 的 lib 补丁器注入点。
 *
 * 上游会往命令行塞 -javaagent:$LIB_PATCHER_PATH。
 * 我们的等价能力在 native 层已经实现，所以这里默认关闭，
 * 接口保留以便后续按需打开。
 */
public final class MioLibPatcherManager {

    private static volatile boolean enabled = false;
    private static volatile List<String> jvmOptions = Collections.emptyList();

    public static boolean isEnabled() {
        return enabled && !jvmOptions.isEmpty();
    }

    public static List<String> getJvmOptions() {
        return jvmOptions;
    }

    public static void configure(boolean on, List<String> options) {
        enabled = on;
        jvmOptions = options == null ? Collections.emptyList() : options;
    }

    private MioLibPatcherManager() {
    }
}
