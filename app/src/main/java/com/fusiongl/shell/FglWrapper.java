package com.fusiongl.shell;

import java.lang.reflect.Method;
import java.util.Map;

/**
 * 启动包装器：对齐 ZL2 的 mio.Wrapper —— 只反射调用真实主类，
 * 不安装 UncaughtExceptionHandler、不 catch 异常、不主动 System.exit。
 * FML 1.7.10 靠 ExitTrappedException + 特定栈深度实现重启/退出拦截，
 * 任何额外的异常处理层都会破坏它（ArrayIndexOutOfBoundsException: 5）。
 *
 * 仅当 -Dfgl.shutdownDump=true（Cleanroom 实例）时注册一个只读的
 * shutdown hook：把退出瞬间所有线程的堆栈写到文件，用来定位是谁调了 exit。
 * 该 hook 不阻止退出、不改栈深度，因此不影响 FML 的 ExitTrappedException。
 */
public final class FglWrapper {

    public static void main(String[] args) throws Throwable {
        if (args.length == 0) return;
        installShutdownDumpIfNeeded();
        // ===== Cleanroom 判定（照 FCL 的做法：同一 JVM 内直接静态调用）=====
        // FCL 在 FCLBridge.launch() 里直接 CallbackBridge.setCleanroomActive(...)，
        // 不依赖任何 JVM 参数或环境变量。这里同样在启动游戏前设置。
        // 判据用主类名：Cleanroom 的主类是 top.outlands.foundation.boot.Foundation，
        // 其它加载器（Forge/Fabric/NeoForge/LaunchWrapper）都不是这个名字。
        try {
            boolean cleanroom = args[0].toLowerCase(java.util.Locale.ROOT)
                    .contains("foundation");
            Class<?> cb = ClassLoader.getSystemClassLoader()
                    .loadClass("org.lwjgl.glfw.CallbackBridge");
            cb.getMethod("setCleanroom", boolean.class).invoke(null, cleanroom);
            System.err.println("[FGL] cleanroom=" + cleanroom + " (mainClass=" + args[0] + ")");
        } catch (Throwable t) {
            System.err.println("[FGL] cleanroom detect failed: " + t);
        }
        String[] rest = new String[args.length - 1];
        System.arraycopy(args, 1, rest, 0, rest.length);
        Class<?> target = ClassLoader.getSystemClassLoader().loadClass(args[0]);
        Method m = target.getDeclaredMethod("main", String[].class);
        m.setAccessible(true);
        // 不 catch：让 FML 的 ExitTrappedException 等异常按原栈传播
        m.invoke(null, (Object) rest);
    }

    /** 只在显式开启时注册（Cleanroom 实例），避免影响 GTNH 等依赖 ExitTrappedException 的实例 */
    private static void installShutdownDumpIfNeeded() {
        if (!"true".equals(System.getProperty("fgl.shutdownDump"))) return;
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(FglWrapper::dumpAllThreads, "FGL-ShutdownDump"));
        } catch (Throwable ignored) {
        }
    }

    private static void dumpAllThreads() {
        try {
            StringBuilder sb = new StringBuilder(16384);
            sb.append("\n\n========== SHUTDOWN DUMP ==========\n");
            sb.append("time=").append(new java.util.Date()).append('\n');
            for (Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
                Thread t = e.getKey();
                sb.append("\n--- ").append(t.getName())
                  .append(" | state=").append(t.getState())
                  .append(" | daemon=").append(t.isDaemon())
                  .append(" ---\n");
                StackTraceElement[] st = e.getValue();
                int n = Math.min(st.length, 60);
                for (int i = 0; i < n; i++) sb.append("    at ").append(st[i]).append('\n');
            }
            sb.append("========== END SHUTDOWN DUMP ==========\n");
            try (java.io.FileWriter fw = new java.io.FileWriter(
                    "/sdcard/Download/FusionGL-Launcher/shutdown-dump.txt", true)) {
                fw.write(sb.toString());
            }
        } catch (Throwable ignored) {
        }
    }

    private FglWrapper() {}
}
