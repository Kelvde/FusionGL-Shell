package com.tungsten.fclcore.download;

import com.tungsten.fclcore.game.Library;
import com.tungsten.fclcore.game.Version;

import java.util.Locale;

/**
 * FusionGL 替身：mod loader 识别器。
 *
 * 上游会从版本 JSON 的 libraries 里推断装了哪些 loader，用于决定注入哪些参数
 * （例如 Forge 需要 forgePatches、Cleanroom 需要额外 JVM 参数）。
 * 这里只保留 {@code DefaultLauncher} 用到的 analyze/has 两个方法。
 */
public final class LibraryAnalyzer {

    public enum LibraryType {
        FORGE,
        CLEANROOM,
        NEO_FORGE,
        OPTIFINE,
        LITELOADER,
        FABRIC,
        LEGACY_FABRIC,
        QUILT
    }

    private final Version version;

    private LibraryAnalyzer(Version version) {
        this.version = version;
    }

    public static LibraryAnalyzer analyze(Version version, String gameVersion) {
        return new LibraryAnalyzer(version);
    }

    public boolean has(LibraryType type) {
        if (version == null || version.getLibraries() == null) {
            return false;
        }
        for (Library lib : version.getLibraries()) {
            if (lib == null || lib.getName() == null) {
                continue;
            }
            String n = lib.getName().toLowerCase(Locale.ROOT);
            switch (type) {
                case FORGE:
                    if (n.startsWith("net.minecraftforge:forge:")
                            || n.startsWith("net.minecraftforge:fmlloader:")
                            || n.startsWith("net.minecraftforge:minecraftforge:")) {
                        return true;
                    }
                    break;
                case CLEANROOM:
                    if (n.startsWith("com.cleanroommc:") || n.contains("cleanroom")) {
                        return true;
                    }
                    break;
                case NEO_FORGE:
                    if (n.startsWith("net.neoforged:")) {
                        return true;
                    }
                    break;
                case OPTIFINE:
                    if (n.contains("optifine")) {
                        return true;
                    }
                    break;
                case LITELOADER:
                    if (n.startsWith("com.mumfrey:liteloader:") || n.contains("liteloader")) {
                        return true;
                    }
                    break;
                case FABRIC:
                    if (n.startsWith("net.fabricmc:fabric-loader:")) {
                        return true;
                    }
                    break;
                case LEGACY_FABRIC:
                    if (n.startsWith("net.legacyfabric:")) {
                        return true;
                    }
                    break;
                case QUILT:
                    if (n.startsWith("org.quiltmc:quilt-loader:")) {
                        return true;
                    }
                    break;
                default:
                    break;
            }
        }
        return false;
    }

    public Version getVersion() {
        return version;
    }
}
