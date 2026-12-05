package com.tungsten.fclauncher;

import android.content.Context;

import com.tungsten.fclauncher.bridge.FCLBridge;
import com.tungsten.fclauncher.utils.Architecture;
import com.tungsten.fclauncher.utils.FCLPath;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * FusionGL 替身：FCL 的 JVM 启动入口。
 *
 * 上游在这里做 setLdLibraryPath → setupExitTrap → initializeHooks → VMLauncher.launchJVM。
 * 我们的 native 链已经在 Kotlin（GameActivity）里实现，所以这里只负责上游
 * 真正属于「启动器」的部分：把 DefaultLauncher 组装的 argv 做占位符替换
 * （rebaseArgs），并算好 LD_LIBRARY_PATH 与环境变量，交给 Kotlin 执行。
 */
public final class FCLauncher {

    private static volatile FCLConfig pending;
    private static volatile String libraryPathOverride;

    /** Kotlin 侧已算好的 LD_LIBRARY_PATH（含 JRE lib/jli/server、系统库、natives） */
    public static void setLibraryPath(String path) {
        libraryPathOverride = path;
    }

    /** 供 Kotlin 取走待启动配置 */
    public static FCLConfig takePendingConfig() {
        FCLConfig c = pending;
        pending = null;
        return c;
    }

    public static FCLConfig peekPendingConfig() {
        return pending;
    }

    public static FCLBridge launchMinecraft(FCLConfig config) {
        String libraryPath = libraryPathOverride != null ? libraryPathOverride : getLibraryPath(config);
        String[] args = rebaseArgs(config, libraryPath);

        FCLBridge bridge = new FCLBridge();
        bridge.setLogPath(config.getLogDir() + "/latest_game_log.txt");
        bridge.setArgs(args);
        bridge.setLibraryPath(libraryPath);
        bridge.setEnv(addCommonEnv(config));
        pending = config;
        return bridge;
    }

    /** 对齐上游 rebaseArgs：补 java 可执行文件、替换 natives/GL 占位符 */
    private static String[] rebaseArgs(FCLConfig config, String libraryPath) {
        String[] raw = config.getArgs();
        String[] out = new String[raw.length + 1];
        out[0] = config.getJavaPath() + "/bin/java";
        String glLib = config.getRenderer() == null ? null : config.getRenderer().getGLPath();
        String eglLib = config.getRenderer() == null ? null : config.getRenderer().getEGLPath();
        for (int i = 0; i < raw.length; i++) {
            String a = raw[i];
            if (a.contains("-Djava.library.path")) {
                a = "-Djava.library.path=${natives_directory}";
            }
            a = a.replace("${natives_directory}", libraryPath);
            if (glLib != null) {
                a = a.replace("${gl_lib_name}", glLib);
            }
            if (eglLib != null) {
                a = a.replace("${egl_lib_name}", eglLib);
            }
            out[i + 1] = a;
        }
        return out;
    }

    private static String getLibraryPath(FCLConfig config) {
        StringBuilder sb = new StringBuilder();
        String javaPath = config.getJavaPath();
        if (javaPath != null && !javaPath.isEmpty()) {
            File jreSub = new File(javaPath, "jre");
            boolean jdk8 = jreSub.isDirectory();
            String lib = javaPath + "/lib";
            sb.append(lib).append(':');
            sb.append(lib).append("/jli").append(':');
            sb.append(lib).append("/server").append(':');
            if (jdk8) {
                String jreLib = javaPath + "/jre/lib";
                sb.append(jreLib).append(':');
                sb.append(jreLib).append("/jli").append(':');
                sb.append(jreLib).append("/server").append(':');
            }
        }
        Context ctx = config.getContext();
        if (ctx != null) {
            sb.append(ctx.getApplicationInfo().nativeLibraryDir).append(':');
        }
        if (config.getRenderer() != null && config.getRenderer().getPath() != null) {
            sb.append(config.getRenderer().getPath()).append(':');
        }
        String lwjglNatives = FCLPath.LWJGL_DIR + "/" + config.getLwjglVersion()
                + "/natives/" + Architecture.archAsStringAndroid(Architecture.getDeviceArchitecture());
        sb.append(lwjglNatives).append(':');
        sb.append("/system/lib64:/vendor/lib64:/vendor/lib64/hw:/system_ext/lib64");
        return sb.toString();
    }

    /** 对齐上游 addCommonEnv 的必要子集；其余环境变量由 Kotlin 侧的 native 链负责 */
    private static Map<String, String> addCommonEnv(FCLConfig config) {
        Map<String, String> env = new HashMap<>();
        env.put("HOME", config.getGameDir());
        env.put("JAVA_HOME", config.getJavaPath());
        Context ctx = config.getContext();
        if (ctx != null) {
            env.put("FCL_NATIVEDIR", ctx.getApplicationInfo().nativeLibraryDir);
            env.put("POJAV_NATIVEDIR", ctx.getApplicationInfo().nativeLibraryDir);
            env.put("TMPDIR", ctx.getCacheDir().getAbsolutePath());
        }
        env.put("PATH", "/system/bin:/system/xbin:/vendor/bin");
        return env;
    }

    public static String getSocName() {
        String soc = android.os.Build.SOC_MODEL;
        if (soc == null || soc.isEmpty() || "unknown".equalsIgnoreCase(soc)) {
            soc = android.os.Build.HARDWARE;
        }
        return soc == null ? "unknown" : soc;
    }

    private FCLauncher() {
    }
}
