package com.fusiongl.shell.core.utils.string

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

private val GSON = Gson()

/**
 * 对齐：把参数数组里的 ${placeholder} 替换成 map 里的值。
 * 支持 JSON 里的条件参数（{ "rules": [...], "value": ... }）——本壳简化为：
 * 字符串直接用，对象取 value 字段。
 */
fun insertJSONValueList(array: Array<String>, varArgMap: Map<String, String>): Array<String> {
    val out = ArrayList<String>()
    for (item in array) {
        var s = item
        for ((k, v) in varArgMap) {
            s = s.replace("\${$k}", v)
        }
        out.add(s)
    }
    return out.toTypedArray()
}

/** 把 JsonElement（字符串或对象）展开成字符串列表，替换占位符 */
fun insertJsonElementList(
    array: List<JsonElement>,
    varArgMap: Map<String, String>,
    keepObject: ((JsonObject) -> Boolean)? = null
): List<String> {
    val out = ArrayList<String>()
    for (el in array) {
        when {
            el.isJsonPrimitive -> {
                var s = el.asString
                for ((k, v) in varArgMap) s = s.replace("\${$k}", v)
                out.add(s)
            }
            el.isJsonObject -> {
                val obj = el.asJsonObject
                if (keepObject != null && !keepObject(obj)) continue
                val valueEl = obj.get("value")
                when {
                    valueEl == null || valueEl.isJsonNull -> {}
                    valueEl.isJsonPrimitive -> {
                        var s = valueEl.asString
                        for ((k, v) in varArgMap) s = s.replace("\${$k}", v)
                        out.add(s)
                    }
                    valueEl.isJsonArray -> {
                        for (v in valueEl.asJsonArray) {
                            if (!v.isJsonPrimitive) continue
                            var s = v.asString
                            for ((k, val2) in varArgMap) s = s.replace("\${$k}", val2)
                            out.add(s)
                        }
                    }
                }
            }
        }
    }
    return out
}

fun parseJsonArray(text: String): JsonArray = GSON.fromJson(text, JsonArray::class.java)
