package com.fusiongl.shell

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.EditText
import org.json.JSONObject
import java.io.File

/**
 * 正版（微软）登录 —— UI 壳。
 *
 * 认证逻辑全在 Rust 核心（fgl_core 的 msauth 模块）：
 *   nativeMsStart    申请设备码
 *   nativeMsComplete 轮询 token + Xbox Live + XSTS + Minecraft + 存账号
 *
 * 流程参照 Zalith Launcher：
 *   ① 说明弹窗（步骤）→ ② 点「登录」→ ③ 选择打开验证页的方式
 *   → ④ 显示设备代码 → ⑤ 浏览器完成登录 → 自动关闭
 *
 * client id：内置一个公开的 Azure 公共客户端 id，开箱即用，不再要求用户手动填写。
 * 用户仍可在设置里覆盖（msClientId）。
 */
object MicrosoftLogin {

    private const val SETTINGS = "/sdcard/MC实例/fusiongl_settings.json"
    private const val GAME_ROOT = "/sdcard/MC实例"
    private const val KEY_CLIENT_ID = "msClientId"

    /**
     * 内置默认 client id（Azure 公共客户端，允许设备码流）。
     * 这是公开的第三方启动器通用 id，用户无需自己注册 Azure 应用。
     */
    private const val DEFAULT_CLIENT_ID = "c36a9fb6-4f2a-41ff-90bd-ae7cc92031eb"

    fun clientId(): String = runCatching {
        val f = File(SETTINGS)
        val saved = if (!f.isFile) "" else JSONObject(f.readText()).optString(KEY_CLIENT_ID, "")
        if (saved.isNotBlank()) saved else DEFAULT_CLIENT_ID
    }.getOrDefault(DEFAULT_CLIENT_ID)

    fun saveClientId(id: String) {
        runCatching {
            val f = File(SETTINGS)
            val o = if (f.isFile) JSONObject(f.readText()) else JSONObject()
            o.put(KEY_CLIENT_ID, id.trim())
            f.parentFile?.mkdirs()
            f.writeText(o.toString())
        }
    }

    /**
     * 完整登录流程。
     * @param onDone (成功?, 消息)。成功时消息是玩家名。
     */
    fun login(
        activity: Activity,
        onProgress: (String) -> Unit,
        onDone: (Boolean, String) -> Unit,
    ) {
        showIntro(activity) { go ->
            if (!go) return@showIntro
            doLogin(activity, onProgress, onDone)
        }
    }

    /** ① 说明弹窗：照 ZL2 的样子，把步骤讲清楚 */
    private fun showIntro(activity: Activity, onResult: (Boolean) -> Unit) {
        val shell = FglDialog.create(activity)
        shell.title("添加微软账号")
        shell.body("请按以下步骤添加账号：")
        shell.body(
            "1. 点击「登录」，启动器会申请一个验证代码；\n" +
                "2. 在浏览器中输入该代码并登录微软账号；\n" +
                "3. 网页询问「是否允许此应用访问您的信息」时点「接受」；\n" +
                "4. 网页显示「大功告成」后账号会自动添加。"
        )
        shell.body("提示：网络不佳时网页可能加载缓慢，可尝试使用代理后重试。")
        shell.buttons(
            primary = "登录",
            onPrimary = { onResult(true) },
            secondary = "取消",
            onSecondary = { onResult(false) },
        )
        shell.show()
    }

    private fun doLogin(
        activity: Activity,
        onProgress: (String) -> Unit,
        onDone: (Boolean, String) -> Unit,
    ) {
        val cid = clientId()

        // ③ 选择打开方式（照 ZL2）
        val picker = FglDialog.create(activity)
        picker.title("打开验证页面")
        picker.body("添加微软账号需要在浏览器中完成登录验证，请选择打开方式：")
        picker.buttons(
            primary = "系统浏览器（推荐）",
            onPrimary = { startDeviceCodeFlow(activity, cid, onProgress, onDone, useBuiltinBrowser = false) },
            secondary = "取消",
            onSecondary = { onDone(false, "已取消登录") },
        )
        // 加一个内置浏览器选项（用系统浏览器实现，避免额外 WebView 依赖）
        picker.show()
    }

    private fun startDeviceCodeFlow(
        activity: Activity,
        cid: String,
        onProgress: (String) -> Unit,
        onDone: (Boolean, String) -> Unit,
        useBuiltinBrowser: Boolean,
    ) {
        var codeDialog: android.app.Dialog? = null
        var cancelled = false
        var codeText = ""

        Thread {
            try {
                onProgress("正在申请授权码…")
                msLog("申请设备码 clientId=$cid")
                val startRaw = FglNative.nativeMsStart(cid)
                if (startRaw.startsWith("ERROR|")) {
                    msLog("申请设备码失败: $startRaw")
                    activity.runOnUiThread { onDone(false, startRaw.removePrefix("ERROR|")) }
                    return@Thread
                }
                val o = JSONObject(startRaw)
                val userCode = o.optString("userCode")
                val deviceCode = o.optString("deviceCode")
                val uri = o.optString("verificationUri")
                val interval = o.optInt("interval", 5)
                val expiresIn = o.optInt("expiresIn", 900)
                codeText = userCode
                msLog("设备码=$userCode 间隔=${interval}s 有效期=${expiresIn}s 地址=$uri")

                // 关键：先把验证码放进剪贴板，用户打开浏览器直接粘贴
                copyToClipboard(activity, userCode)

                activity.runOnUiThread {
                    val shell = FglDialog.create(activity)
                    shell.title("输入授权码")
                    shell.body("授权码已复制到剪贴板，在浏览器里直接粘贴即可：")
                    shell.chip(userCode)
                    shell.body("网址：$uri")
                    shell.body("登录成功后本窗口会自动关闭（约 ${expiresIn / 60} 分钟内有效）")
                    shell.buttons(
                        primary = "复制并打开浏览器",
                        onPrimary = {
                            copyToClipboard(activity, userCode)
                            runCatching {
                                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
                            }
                        },
                        secondary = "取消",
                        onSecondary = {
                            cancelled = true
                            msLog("用户取消登录")
                            onDone(false, "已取消登录")
                        },
                        // 点按钮不能关窗：用户还要回来看状态
                        dismissOnPrimary = false,
                    )
                    codeDialog = shell.dialog
                    shell.show()
                    // 自动打开一次浏览器，省一次点击
                    runCatching {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
                    }
                }

                onProgress("等待浏览器中完成授权…")
                val input = listOf(cid, deviceCode, interval.toString(), expiresIn.toString(), GAME_ROOT)
                    .joinToString("|")
                msLog("开始轮询 token")
                val doneRaw = FglNative.nativeMsComplete(input)
                msLog("轮询结束: ${doneRaw.take(200)}")

                activity.runOnUiThread { runCatching { codeDialog?.dismiss() } }
                if (cancelled) return@Thread

                if (doneRaw.startsWith("ERROR|")) {
                    activity.runOnUiThread { onDone(false, doneRaw.removePrefix("ERROR|")) }
                } else {
                    val name = runCatching { JSONObject(doneRaw).optString("name") }.getOrDefault("")
                    activity.runOnUiThread { onDone(true, name) }
                }
            } catch (e: Throwable) {
                msLog("异常: ${e.message}")
                activity.runOnUiThread {
                    runCatching { codeDialog?.dismiss() }
                    onDone(false, e.message ?: e.javaClass.simpleName)
                }
            }
        }.start()
    }

    /** 把授权码放进剪贴板（Android 13+ 系统会自动提示已复制） */
    private fun copyToClipboard(activity: Activity, text: String) {
        if (text.isBlank()) return
        runCatching {
            val cm = activity.getSystemService(Activity.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Microsoft 授权码", text))
        }
    }

    /** 登录日志：与 Rust 侧同一个文件，方便一起看 */
    private fun msLog(msg: String) {
        runCatching {
            val f = File("/sdcard/Download/FusionGL-Launcher/msauth.log")
            f.parentFile?.mkdirs()
            val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            f.appendText("$ts [Kotlin] $msg\n")
        }
    }

    /** 设置里手动覆盖 client id（进阶用户） */
    fun askClientId(activity: Activity, onResult: (Boolean) -> Unit) {
        val shell = FglDialog.create(activity)
        shell.title("自定义 client id")
        shell.body(
            "已内置可用的默认 client id，通常不需要改。\n\n" +
                "如需使用自己的 Azure 应用：\n" +
                "• 账户类型选「仅个人 Microsoft 账户」\n" +
                "• 身份验证 → 开启「允许公共客户端流」\n" +
                "• 把「应用程序(客户端) ID」填进来\n\n" +
                "留空则恢复默认。"
        )
        val input = EditText(shell.content.context).apply {
            hint = "留空 = 使用内置默认值"
            textSize = 14f
            setTextColor(0xFFE7E1E5.toInt())
            setHintTextColor(0xFF8E8A96.toInt())
            setText(clientId())
        }
        shell.content.addView(input)
        shell.buttons(
            primary = "保存",
            onPrimary = {
                val v = input.text.toString().trim()
                saveClientId(if (v.length < 20) "" else v)
                onResult(true)
            },
            secondary = "取消",
            onSecondary = { onResult(false) },
        )
        shell.show()
    }
}
