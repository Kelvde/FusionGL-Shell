package com.tungsten.fclcore.mod;

import java.nio.file.Path;

/**
 * FusionGL 替身：本地 mod 描述。
 *
 * 上游有完整实现（图标、依赖、冲突检测等）；启动链只用到
 * id / version / file / active 四个字段，这里按最小集合提供。
 */
public class LocalModFile {

    private final String id;
    private final String version;
    private final Path file;
    private final boolean active;

    public LocalModFile(String id, String version, Path file, boolean active) {
        this.id = id;
        this.version = version;
        this.file = file;
        this.active = active;
    }

    public String getId() {
        return id;
    }

    public String getVersion() {
        return version;
    }

    public Path getFile() {
        return file;
    }

    public boolean isActive() {
        return active;
    }

    @Override
    public String toString() {
        return id + " " + version + " (" + file.getFileName() + ")";
    }
}
