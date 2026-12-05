package com.fusiongl.shell

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 可编辑布局模型：读写 ZL2 格式（editorVersion 12），兼容导入 FCL 格式。
 *
 * 设计要点：每个控件内部保留原始 JSONObject（[raw]），编辑时只改已知字段，
 * 保存时回写 → **未知/高级字段原样保留**，不会因为我们的编辑器不支持就丢数据。
 */
class EditableLayout(
    val raw: JSONObject = defaultJson(),
    /** 布局文件路径（null = 新建，未落盘） */
    var path: File? = null,
) {
    companion object {
        /** 布局目录 */
        val DIR = File("/sdcard/FGL/control")

        fun defaultJson(): JSONObject = JSONObject().apply {
            put("info", JSONObject().apply {
                put("name", translatable("新布局"))
                put("author", translatable("FusionGL"))
                put("description", translatable(""))
                put("versionCode", 0)
                put("versionName", "1.0")
            })
            put("layers", JSONArray())
            put("styles", JSONArray())
            put("editorVersion", 12)
        }

        fun translatable(text: String): JSONObject = JSONObject().apply {
            put("default", text)
            put("matchQueue", JSONArray())
        }

        fun readTranslatable(o: JSONObject?): String =
            o?.optString("default", "") ?: ""

        fun uuid(): String = UUID.randomUUID().toString().replace("-", "").take(12)

        /** 列出可用布局文件 */
        fun listLayouts(): List<File> {
            DIR.mkdirs()
            return DIR.listFiles()?.filter { it.isFile && it.name.endsWith(".json", true) }
                ?.sortedBy { it.name.lowercase() } ?: emptyList()
        }

        /** 从文件加载（自动识别 ZL2 / FCL） */
        fun load(file: File): EditableLayout {
            val text = file.readText()
            val obj = JSONObject(text)
            return if (obj.has("layers")) {
                EditableLayout(obj, file)
            } else if (obj.has("viewGroups")) {
                // FCL 格式 → 转成 ZL2 结构
                EditableLayout(fclToZl2(obj), file)
            } else {
                throw IllegalArgumentException("无法识别的布局格式")
            }
        }

        /** FCL 布局 → ZL2 结构（导入用） */
        private fun fclToZl2(fcl: JSONObject): JSONObject {
            val out = defaultJson()
            out.getJSONObject("info").put("name", translatable(fcl.optString("name", "FCL 布局")))
            val layers = out.getJSONArray("layers")
            val layer = JSONObject().apply {
                put("name", "控件层 1")
                put("uuid", uuid())
                put("hide", false)
                put("visibilityType", "always")
                put("normalButtons", JSONArray())
                put("textBoxes", JSONArray())
                put("joystickButtons", JSONArray())
            }
            val buttons = layer.getJSONArray("normalButtons")
            val joysticks = layer.getJSONArray("joystickButtons")
            val groups = fcl.optJSONArray("viewGroups") ?: JSONArray()
            for (g in 0 until groups.length()) {
                val vd = groups.getJSONObject(g).optJSONObject("viewData") ?: continue
                val bl = vd.optJSONArray("buttonList")
                if (bl != null) for (i in 0 until bl.length()) {
                    val b = bl.getJSONObject(i)
                    val bi = b.optJSONObject("baseInfo") ?: continue
                    val ev = b.optJSONObject("event")?.optJSONObject("pressEvent")
                    val codes = ev?.optJSONArray("outputKeycodes") ?: JSONArray()
                    val clickEvents = JSONArray()
                    for (k in 0 until codes.length()) {
                        val c = codes.optInt(k)
                        if (c in 1000..1004) continue // 鼠标键暂不导入
                        val glfw = LayoutSystem.fclCodeToGlfw(c)
                        val name = LayoutSystem.glfwName(glfw) ?: continue
                        clickEvents.put(JSONObject().put("type", "key").put("key", name))
                    }
                    val pw = bi.optJSONObject("percentageWidth")?.optDouble("size", 100.0) ?: 100.0
                    val ph = bi.optJSONObject("percentageHeight")?.optDouble("size", 100.0) ?: 100.0
                    buttons.put(JSONObject().apply {
                        put("text", translatable(b.optString("text", "")))
                        put("uuid", uuid())
                        put("position", JSONObject()
                            .put("x", (bi.optDouble("xPosition", 0.0) * 10).toInt())
                            .put("y", (bi.optDouble("yPosition", 0.0) * 10).toInt()))
                        put("buttonSize", JSONObject()
                            .put("type", "percentage")
                            .put("widthDp", 50).put("heightDp", 50)
                            .put("widthPercentage", (pw * 10).toInt())
                            .put("heightPercentage", (ph * 10).toInt())
                            .put("widthReference", "screen_height")
                            .put("heightReference", "screen_height"))
                        put("buttonStyle", JSONObject.NULL)
                        put("visibilityType", "always")
                        put("clickEvents", clickEvents)
                        put("isSwipple", false)
                        put("isPenetrable", false)
                        put("isToggleable", false)
                    })
                }
                val dl = vd.optJSONArray("directionList")
                if (dl != null) for (i in 0 until dl.length()) {
                    val d = dl.getJSONObject(i)
                    val bi = d.optJSONObject("baseInfo") ?: continue
                    val ev = d.optJSONObject("event")
                    val j = JSONObject().apply {
                        put("uuid", uuid())
                        put("position", JSONObject()
                            .put("x", (bi.optDouble("xPosition", 0.0) * 10).toInt())
                            .put("y", (bi.optDouble("yPosition", 0.0) * 10).toInt()))
                        put("sizePercentage", 2000)
                        put("canLock", false)
                        put("directionEvents", JSONObject().apply {
                            put("up", dirArr(ev?.optJSONArray("upKeycodes")))
                            put("down", dirArr(ev?.optJSONArray("downKeycodes")))
                            put("left", dirArr(ev?.optJSONArray("leftKeycodes")))
                            put("right", dirArr(ev?.optJSONArray("rightKeycodes")))
                        })
                    }
                    joysticks.put(j)
                }
            }
            layers.put(layer)
            return out
        }

        private fun dirArr(arr: JSONArray?): JSONArray {
            val out = JSONArray()
            if (arr == null) return out
            for (k in 0 until arr.length()) {
                val c = arr.optInt(k)
                if (c in 1000..1004) continue
                val glfw = LayoutSystem.fclCodeToGlfw(c)
                val name = LayoutSystem.glfwName(glfw) ?: continue
                out.put(JSONObject().put("type", "key").put("key", name))
            }
            return out
        }
    }

    // ===== 基本信息 =====
    var name: String
        get() = readTranslatable(raw.optJSONObject("info")?.optJSONObject("name"))
        set(v) { raw.getJSONObject("info").put("name", translatable(v)) }

    var author: String
        get() = readTranslatable(raw.optJSONObject("info")?.optJSONObject("author"))
        set(v) { raw.getJSONObject("info").put("author", translatable(v)) }

    /** 控件层列表 */
    fun layers(): List<JSONObject> {
        val arr = raw.optJSONArray("layers") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    /** 取（必要时创建）某个数组字段，避免布局缺键时抛 JSONException */
    private fun ensureArray(o: JSONObject, key: String): JSONArray {
        var arr = o.optJSONArray(key)
        if (arr == null) { arr = JSONArray(); o.put(key, arr) }
        return arr
    }

    fun addLayer(name: String): JSONObject {
        val layer = JSONObject().apply {
            put("name", name)
            put("uuid", uuid())
            put("hide", false)
            put("visibilityType", "always")
            put("normalButtons", JSONArray())
            put("textBoxes", JSONArray())
            put("joystickButtons", JSONArray())
        }
        raw.getJSONArray("layers").put(layer)
        return layer
    }

    fun removeLayer(index: Int) {
        val arr = raw.optJSONArray("layers") ?: return
        if (index < 0 || index >= arr.length()) return
        val out = JSONArray()
        for (i in 0 until arr.length()) if (i != index) out.put(arr.get(i))
        raw.put("layers", out)
    }

    /** 移动控件层顺序 */
    fun moveLayer(from: Int, to: Int) {
        val arr = raw.optJSONArray("layers") ?: return
        val list = (0 until arr.length()).map { arr.get(it) }.toMutableList()
        if (from !in list.indices || to !in list.indices) return
        val item = list.removeAt(from)
        list.add(to, item)
        val out = JSONArray()
        list.forEach { out.put(it) }
        raw.put("layers", out)
    }

    /** 某层的按钮列表 */
    fun buttons(layer: JSONObject): List<JSONObject> {
        val arr = layer.optJSONArray("normalButtons") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    /** 某层的摇杆列表 */
    fun joysticks(layer: JSONObject): List<JSONObject> {
        val arr = layer.optJSONArray("joystickButtons") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    fun addButton(layer: JSONObject): JSONObject {
        val b = JSONObject().apply {
            put("text", translatable("键"))
            put("uuid", uuid())
            put("position", JSONObject().put("x", 5000).put("y", 5000))
            put("buttonSize", JSONObject()
                .put("type", "percentage")
                .put("widthDp", 50).put("heightDp", 50)
                .put("widthPercentage", 1000).put("heightPercentage", 1000)
                .put("widthReference", "screen_height")
                .put("heightReference", "screen_height"))
            put("buttonStyle", JSONObject.NULL)
            put("visibilityType", "always")
            put("clickEvents", JSONArray())
            put("isSwipple", false)
            put("isPenetrable", false)
            put("isToggleable", false)
        }
        ensureArray(layer, "normalButtons").put(b)
        return b
    }

    fun addJoystick(layer: JSONObject): JSONObject {
        val j = JSONObject().apply {
            put("uuid", uuid())
            put("position", JSONObject().put("x", 2000).put("y", 7000))
            put("sizePercentage", 2500)
            put("canLock", false)
            put("directionEvents", JSONObject().apply {
                put("up", keyEvent("GLFW_KEY_W"))
                put("down", keyEvent("GLFW_KEY_S"))
                put("left", keyEvent("GLFW_KEY_A"))
                put("right", keyEvent("GLFW_KEY_D"))
            })
        }
        ensureArray(layer, "joystickButtons").put(j)
        return j
    }

    fun addTextBox(layer: JSONObject): JSONObject {
        val t = JSONObject().apply {
            put("text", translatable("文本"))
            put("uuid", uuid())
            put("position", JSONObject().put("x", 5000).put("y", 3000))
            put("buttonSize", JSONObject()
                .put("type", "percentage")
                .put("widthDp", 80).put("heightDp", 30)
                .put("widthPercentage", 2000).put("heightPercentage", 800)
                .put("widthReference", "screen_height")
                .put("heightReference", "screen_height"))
            put("buttonStyle", JSONObject.NULL)
            put("visibilityType", "always")
        }
        ensureArray(layer, "textBoxes").put(t)
        return t
    }

    private fun keyEvent(name: String): JSONArray =
        JSONArray().put(JSONObject().put("type", "key").put("key", name))

    /** 从层里移除控件（按 uuid 在所有列表里找） */
    fun removeWidget(layer: JSONObject, uuid: String): Boolean {
        for (key in listOf("normalButtons", "textBoxes", "joystickButtons")) {
            val arr = layer.optJSONArray(key) ?: continue
            val out = JSONArray()
            var found = false
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString("uuid") == uuid) { found = true; continue }
                out.put(o)
            }
            if (found) { layer.put(key, out); return true }
        }
        return false
    }

    /** 复制控件到指定层 */
    fun cloneWidget(layer: JSONObject, uuid: String, target: JSONObject): Boolean {
        for (key in listOf("normalButtons", "textBoxes", "joystickButtons")) {
            val arr = layer.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString("uuid") != uuid) continue
                val copy = JSONObject(o.toString())
                copy.put("uuid", uuid())
                val pos = copy.optJSONObject("position")
                if (pos != null) {
                    pos.put("x", (pos.optInt("x") + 300).coerceAtMost(10000))
                    pos.put("y", (pos.optInt("y") + 300).coerceAtMost(10000))
                }
                ensureArray(target, key).put(copy)
                return true
            }
        }
        return false
    }

    /** 保存到文件（无路径则自动命名） */
    fun save(): File {
        DIR.mkdirs()
        val f = path ?: File(DIR, safeName(name) + ".json")
        // 同名防覆盖：加序号
        var target = f
        var i = 2
        while (target != path && target.exists()) {
            target = File(DIR, safeName(name) + "_$i.json")
            i++
        }
        target.writeText(raw.toString(2))
        path = target
        return target
    }

    private fun safeName(s: String): String {
        val cleaned = s.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim()
        return cleaned.ifBlank { "layout_" + System.currentTimeMillis() }
    }
}
