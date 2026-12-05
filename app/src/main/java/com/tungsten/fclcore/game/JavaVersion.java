package com.tungsten.fclcore.game;

import com.mio.JavaManager;
import com.tungsten.fclauncher.utils.FCLPath;

/**
 * 上游为 JavaVersion.kt；这里等价改写成 Java，便于与其余 fclcore 源码一起编译。
 * 行为与 Kotlin 版本一致：auto 时委托 JavaManager 解析。
 */
public class JavaVersion {

    public static final int JAVA_VERSION_8 = 8;
    public static final int JAVA_VERSION_17 = 17;
    public static final int JAVA_VERSION_21 = 21;
    public static final int JAVA_VERSION_25 = 25;

    public static final JavaVersion JAVA_AUTO = new JavaVersion(true, "1.8", "Auto");

    private final boolean isAuto;
    private final String versionName;
    private final String name;

    public JavaVersion(boolean isAuto, String versionName, String name) {
        this.isAuto = isAuto;
        this.versionName = versionName;
        this.name = name;
    }

    public boolean isAuto() {
        return isAuto;
    }

    public String getVersionName() {
        return versionName;
    }

    public String getName() {
        return name;
    }

    public String getJavaPath(Version version) {
        JavaVersion javaVersion = isAuto ? JavaManager.getSuitableJavaVersion(version) : this;
        return FCLPath.JAVA_PATH + "/" + javaVersion.name;
    }

    public int getVersion() {
        String[] split = versionName.split("\\.");
        if ("1".equals(split[0])) {
            return Integer.parseInt(split[1]);
        }
        return Integer.parseInt(split[0]);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof JavaVersion)) {
            return false;
        }
        return name.equals(((JavaVersion) other).name);
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }

    @Override
    public String toString() {
        return name;
    }
}
