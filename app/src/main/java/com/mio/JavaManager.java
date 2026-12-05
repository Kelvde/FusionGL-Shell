package com.mio;

import com.tungsten.fclcore.game.JavaVersion;
import com.tungsten.fclcore.game.Version;

/**
 * FusionGL 替身：Mio 分支的 Java 自动选择器。
 *
 * 上游按 MC 版本挑 JRE；我们由 Kotlin 侧（RuntimeInstaller）决定实际 JRE，
 * 通过 {@link #setResolver} 注入，避免这里重复一套版本判断逻辑。
 */
public final class JavaManager {

    /** Kotlin 侧注入的解析器 */
    public interface Resolver {
        JavaVersion resolve(Version version);
    }

    private static volatile Resolver resolver;

    public static void setResolver(Resolver r) {
        resolver = r;
    }

    public static JavaVersion getSuitableJavaVersion(Version version) {
        Resolver r = resolver;
        if (r != null) {
            JavaVersion v = r.resolve(version);
            if (v != null) {
                return v;
            }
        }
        // 兜底：非 auto 实例，避免 JavaVersion.getJavaPath 递归
        return new JavaVersion(false, "1.8", "jre8");
    }

    private JavaManager() {
    }
}
