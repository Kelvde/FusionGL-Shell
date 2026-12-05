package com.fusiongl.shell.core.setting

import com.fusiongl.shell.core.path.PathManager
import org.json.JSONObject
import java.io.File

/** 一个可从设置读写的值 */
class SettingValue<T>(private val key: String, private val def: T, private val parse: (JSONObject) -> T?) {
    fun getValue(): T = runCatching {
        val f = File(PathManager.DIR_GAME, "fusiongl_settings.json")
        if (!f.isFile) return def
        parse(JSONObject(f.readText())) ?: def
    }.getOrElse { def }
}

/** 对齐 */
object GameSettings {
    @JvmStatic
    val javaRuntime: SettingValue<String> = SettingValue("jreOverride", "") { o ->
        o.optString("jreOverride", "").takeIf { it.isNotEmpty() }
    }

    @JvmStatic
    val autoPickJavaRuntime: SettingValue<Boolean> = SettingValue("autoPickJava", true) { o ->
        o.optBoolean("autoPickJava", true)
    }

    @JvmStatic
    val jvmArgs: SettingValue<String> = SettingValue("jvmArgsString", "") { o ->
        o.optJSONArray("vmArgs")?.let { arr ->
            (0 until arr.length()).joinToString(" ") { arr.optString(it) }
        }
    }
}

/** 对齐：本壳渲染器固定 FusionGL */
object RendererSettings {
    @JvmStatic
    val sustainedPerformance: SettingValue<Boolean> = SettingValue("sustainedPerf", false) { o ->
        o.optBoolean("sustainedPerf", false)
    }
}
