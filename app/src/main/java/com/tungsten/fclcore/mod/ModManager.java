package com.tungsten.fclcore.mod;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tungsten.fclcore.game.GameRepository;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * FusionGL 替身：mod 扫描器。
 *
 * 上游 fclcore.mod 有 9600 行（图标、依赖树、更新检查等）。启动链只需要
 * 「找出 mods 目录里哪些 jar 是 lwjgl3ify」，所以这里实现一个最小但真实的扫描：
 *
 *   1.7.10  → mcmod.info（modListVersion 1 / 2）
 *   1.13+   → META-INF/mods.toml 的 modId
 *   Fabric  → fabric.mod.json 的 id
 */
public final class ModManager {

    private static final Pattern TOML_MOD_ID = Pattern.compile("(?m)^\\s*modId\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern TOML_VERSION = Pattern.compile("(?m)^\\s*version\\s*=\\s*\"([^\"]+)\"");

    private final GameRepository repository;
    private final String versionId;

    private ModManager(GameRepository repository, String versionId) {
        this.repository = repository;
        this.versionId = versionId;
    }

    public static ModManager of(GameRepository repository, String versionId) {
        return new ModManager(repository, versionId);
    }

    public List<LocalModFile> getMods() {
        File runDir;
        try {
            runDir = repository.getRunDirectory(versionId);
        } catch (Throwable t) {
            return Collections.emptyList();
        }
        File modsDir = new File(runDir, "mods");
        File[] files = modsDir.listFiles();
        if (files == null) {
            return Collections.emptyList();
        }
        List<LocalModFile> result = new ArrayList<>();
        for (File f : files) {
            if (!f.isFile()) continue;
            String name = f.getName().toLowerCase();
            boolean active = true;
            if (name.endsWith(".disabled")) {
                active = false;
                name = name.substring(0, name.length() - ".disabled".length());
            }
            if (!name.endsWith(".jar") && !name.endsWith(".zip")) continue;
            try {
                LocalModFile mod = readMod(f.toPath(), active);
                if (mod != null) result.add(mod);
            } catch (Throwable ignored) {
                // 坏 jar 跳过，不影响启动
            }
        }
        return result;
    }

    private static LocalModFile readMod(Path path, boolean active) throws Exception {
        try (ZipFile zip = new ZipFile(path.toFile())) {
            // 1) mcmod.info（1.7.10 及部分 1.12）
            ZipEntry mcmod = zip.getEntry("mcmod.info");
            if (mcmod != null) {
                String text = readText(zip, mcmod);
                LocalModFile mod = parseMcmodInfo(text, path, active);
                if (mod != null) return mod;
            }
            // 2) mods.toml（Forge 1.13+）
            ZipEntry toml = zip.getEntry("META-INF/mods.toml");
            if (toml != null) {
                String text = readText(zip, toml);
                Matcher id = TOML_MOD_ID.matcher(text);
                if (id.find()) {
                    String version = "";
                    Matcher v = TOML_VERSION.matcher(text);
                    if (v.find()) version = v.group(1);
                    return new LocalModFile(id.group(1), version, path, active);
                }
            }
            // 3) fabric.mod.json
            ZipEntry fabric = zip.getEntry("fabric.mod.json");
            if (fabric != null) {
                JsonObject obj = JsonParser.parseString(readText(zip, fabric)).getAsJsonObject();
                String id = obj.has("id") ? obj.get("id").getAsString() : null;
                String version = obj.has("version") ? obj.get("version").getAsString() : "";
                if (id != null) return new LocalModFile(id, version, path, active);
            }
        }
        return null;
    }

    private static LocalModFile parseMcmodInfo(String text, Path path, boolean active) {
        try {
            JsonElement root = JsonParser.parseString(text);
            if (root.isJsonArray()) {
                // modListVersion 1：裸数组
                for (JsonElement e : root.getAsJsonArray()) {
                    JsonObject o = e.getAsJsonObject();
                    if (o.has("modid")) {
                        return new LocalModFile(o.get("modid").getAsString(),
                                o.has("version") ? o.get("version").getAsString() : "", path, active);
                    }
                }
            } else if (root.isJsonObject()) {
                JsonObject o = root.getAsJsonObject();
                if (o.has("modList")) {
                    JsonArray list = o.getAsJsonArray("modList");
                    for (JsonElement e : list) {
                        JsonObject m = e.getAsJsonObject();
                        if (m.has("modid")) {
                            return new LocalModFile(m.get("modid").getAsString(),
                                    m.has("version") ? m.get("version").getAsString() : "", path, active);
                        }
                    }
                } else if (o.has("modid")) {
                    return new LocalModFile(o.get("modid").getAsString(),
                            o.has("version") ? o.get("version").getAsString() : "", path, active);
                }
            }
        } catch (Throwable ignored) {
            // mcmod.info 经常不是严格 JSON，解析失败就当作无元数据
        }
        return null;
    }

    private static String readText(ZipFile zip, ZipEntry entry) throws Exception {
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }
}
