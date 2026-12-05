package com.fusiongl.shell.fcl

import com.tungsten.fclcore.game.AssetIndex
import com.tungsten.fclcore.game.AssetObject
import com.tungsten.fclcore.game.GameRepository
import com.tungsten.fclcore.game.Library
import com.tungsten.fclcore.game.LoggingInfo
import com.tungsten.fclcore.game.Version
import com.tungsten.fclcore.game.VersionNotFoundException
import com.tungsten.fclcore.util.gson.JsonUtils
import java.io.File
import java.nio.file.Path
import java.util.Optional

/**
 * 基于磁盘的 GameRepository 实现（替身，替掉 FCL 的 DefaultGameRepository）。
 *
 * 只实现启动链真正会用到的方法：
 *   - 版本读取（我们的实例都是扁平化 JSON，无 inheritsFrom）
 *   - classpath / jar / libraries 路径
 *   - run 目录、mods 目录、assets 目录
 *
 * 资产索引、日志配置等只在「安装/修复」时才会用到，这里给出空实现。
 */
class FglGameRepository(private val gameRoot: File) : GameRepository {

    private val versionsDir = File(gameRoot, "versions")
    private val librariesDir = File(gameRoot, "libraries")
    private val assetsDir = File(gameRoot, "assets")
    private val cache = HashMap<String, Version>()

    // ===== 版本 =====

    override fun hasVersion(id: String): Boolean = versionJson(id).isFile

    override fun getVersion(id: String): Version {
        cache[id]?.let { return it }
        val json = versionJson(id)
        if (!json.isFile) throw VersionNotFoundException("版本不存在: $id")
        val v = JsonUtils.fromNonNullJson(json.readText(), Version::class.java)
        cache[id] = v
        return v
    }

    override fun getVersionCount(): Int = listIds().size

    override fun getVersions(): Collection<Version> =
        listIds().mapNotNull { runCatching { getVersion(it) }.getOrNull() }

    override fun refreshVersions() {
        cache.clear()
    }

    override fun getVersionRoot(id: String): File = File(versionsDir, id)

    /**
     * 游戏运行目录（--gameDir / -Duser.home）。
     *
     * 版本隔离**默认开启**：每个实例用自己的 versions/<id> 作为游戏目录，
     * mods/config/saves/options.txt 全部互不干扰。
     * 只有实例设置里显式把 isolated 关掉时才回落到共享根目录。
     */
    override fun getRunDirectory(id: String): File {
        val isolated = runCatching {
            val f = File(gameRoot, "fusiongl_instance_prefs.json")
            if (!f.isFile) return@runCatching true
            val all = org.json.JSONObject(f.readText())
            // 真实结构：{"instances":{"<实例名>":{"isolated":true,...}}}
            val one = all.optJSONObject("instances")?.optJSONObject(id)
            // 缺省 true：老实例没有这个键时也按隔离处理
            one?.optBoolean("isolated", true) ?: true
        }.getOrDefault(true)
        return if (isolated) File(versionsDir, id) else gameRoot
    }

    override fun renameVersion(from: String, to: String): Boolean = false

    // ===== 库 / jar =====

    override fun getLibrariesDirectory(version: Version): File = librariesDir

    override fun getLibraryFile(version: Version, lib: Library): File =
        File(librariesDir, lib.path)

    override fun getVersionJar(version: Version): File {
        // 优先用版本自己的 jar 名（jar 字段），其次用 id
        val name = version.jar?.takeIf { it.isNotEmpty() } ?: version.id
        val inRoot = File(getVersionRoot(version.id), "$name.jar")
        if (inRoot.isFile) return inRoot
        val own = File(getVersionRoot(version.id), "${version.id}.jar")
        if (own.isFile) return own
        // 回退：jar 字段指向的另一个版本
        version.jar?.takeIf { it.isNotEmpty() && it != version.id }?.let { j ->
            val alt = File(versionsDir, "$j/$j.jar")
            if (alt.isFile) return alt
        }
        return own
    }

    override fun getGameVersion(version: Version): Optional<String> {
        version.version?.takeIf { it.isNotEmpty() }?.let { return Optional.of(it) }
        version.jar?.takeIf { it.isNotEmpty() }?.let { return Optional.of(it) }
        return Optional.empty()
    }

    override fun getModsDirectory(id: String): Path = File(getRunDirectory(id), "mods").toPath()

    // ===== assets（启动链只需要目录存在）=====

    override fun getActualAssetDirectory(version: String, assetId: String): Path {
        // 对齐 FCL reconstructAssets：优先用 virtual/<assetId>（旧版资源被重排到那里的情况）
        val virtual = File(assetsDir, "virtual/$assetId")
        return if (virtual.isDirectory) virtual.toPath() else getAssetDirectory(version, assetId)
    }

    /**
     * --assetsDir 指向资源根目录（含 indexes/ 与 objects/），
     * 不是 objects 子目录。1.7.10 的 --assetIndex 靠 indexes/<id>.json 解析。
     */
    override fun getAssetDirectory(version: String, assetId: String): Path = assetsDir.toPath()

    override fun getAssetObject(version: String, assetId: String, name: String): Optional<Path> =
        Optional.empty()

    override fun getAssetObject(version: String, assetId: String, obj: AssetObject): Path =
        File(assetsDir, "objects/${obj.hash!!.substring(0, 2)}/${obj.hash}").toPath()

    override fun getAssetIndex(version: String, assetId: String): AssetIndex =
        throw UnsupportedOperationException("未实现资产索引读取")

    override fun getIndexFile(version: String, assetId: String): Path =
        File(assetsDir, "indexes/$assetId.json").toPath()

    override fun getLoggingObject(version: String, assetId: String, loggingInfo: LoggingInfo): Path =
        File(assetsDir, "log_configs/${loggingInfo.file?.id}").toPath()

    // ===== 内部 =====

    private fun versionJson(id: String) = File(getVersionRoot(id), "$id.json")

    private fun listIds(): List<String> =
        versionsDir.listFiles()
            ?.filter { it.isDirectory && File(it, "${it.name}.json").isFile }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
}
