package com.tungsten.fclauncher.utils;

/**
 * FusionGL 替身：FCL 的全局路径常量。
 *
 * 上游 FCL 是硬编码路径的静态类；这里改成运行期由 Kotlin
 * （{@code com.fusiongl.shell.FclPaths}）在 Application 启动时注入，
 * 其余代码对 FCLPath.X 的引用保持不变。
 */
public final class FCLPath {

    /** 根目录（= 我们的 gameRoot） */
    public static String ROOT_DIR = "";

    /** <root>/storage/jvm  —— JavaVersion.getJavaPath 拼 "$JAVA_PATH/$name" */
    public static String JAVA_PATH = "";

    /** <root>/cache */
    public static String CACHE_DIR = "";

    /** <root>/log */
    public static String LOG_DIR = "";

    /** <root>/runtime（jna 等） */
    public static String RUNTIME_DIR = "";

    /** <files>/lwjgl —— LWJGL natives 目录，DefaultLauncher 拼 $LWJGL_DIR/$ver/natives/<arch>/ */
    public static String LWJGL_DIR = "";

    /** cacio-agent（Java 17+）目录 */
    public static String CACIOCAVALLO_17_DIR = "";

    /** cacio-agent（Java 8）目录 */
    public static String CACIOCAVALLO_8_DIR = "";

    /** MioLibPatcher.jar —— 存在才加 -javaagent */
    public static String LIB_PATCHER_PATH = "";

    /** MioLaunchWrapper.jar —— 存在才加到 classpath 首位 */
    public static String MIO_LAUNCH_WRAPPER = "";

    private FCLPath() {
    }
}
