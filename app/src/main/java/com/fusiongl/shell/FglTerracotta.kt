package com.fusiongl.shell

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import net.burningtnt.terracotta.TerracottaAndroidAPI
import org.json.JSONObject
import java.io.File

/**
 * Terracotta 虚拟局域网管理（复用 GPLv3 的 libterracotta.so）。
 *
 * 与 ZL2 / HMCL 的 Terracotta 完全互通：同一个原生核心、同一套房间码。
 * 只做初始化、状态轮询、房间操作；VPN 隧道由 FglVpnService 建立。
 */
object FglTerracotta {

    private var initialized = false
    private var activityRef: java.lang.ref.WeakReference<Activity>? = null
    private val handler = Handler(Looper.getMainLooper())
    private var polling = false
    private var stateListener: ((JSONObject) -> Unit)? = null
    // L1 修复：原先这里还有一个 `private var hostActivity: Activity? = null`（强引用），
    // 会让 object 单例永久持有 Activity → 退出联机页后整棵 View 树无法回收。
    // 统一改用上面的 activityRef（WeakReference）。
    /** 供 UI 直接显示的诊断信息（不依赖 logcat） */
    var diag: String = "未初始化"
        private set

    fun rootDir(ctx: Context): File = File(ctx.filesDir, "terracotta").apply { mkdirs() }

    /** 初始化原生核心。root/log 路径必须稳定，房间配置存在这里。 */
    fun initialize(ctx: Context) {
        if (initialized) return
        activityRef = java.lang.ref.WeakReference(ctx as? Activity)
        try {
            val dir = rootDir(ctx)
            TerracottaAndroidAPI.initialize(
                dir.absolutePath,
                File(dir, "terracotta.log").absolutePath,
                object : TerracottaAndroidAPI.VpnServiceCallback {
                    override fun onStartVpnService() {
                        Log.i("FGLTerracotta", "请求建立 VPN 隧道")
                        handler.post { activityRef?.get()?.let { FglVpnService.requestVpn(it) } }
                    }
                },
            )
            initialized = true
            diag = "初始化成功"
            Log.i("FGLTerracotta", "Terracotta 初始化完成")
        } catch (e: Throwable) {
            diag = "初始化失败: ${e.javaClass.simpleName}: ${e.message}"
            Log.e("FGLTerracotta", "初始化失败: ${e.message}", e)
        }
    }

    /** 当前状态 JSON（原生 core 每帧更新） */
    fun state(): JSONObject = runCatching {
        JSONObject(TerracottaAndroidAPI.getState())
    }.getOrDefault(JSONObject())

    /** 轮询状态：有新状态（index 增大）时回调，用于刷新 UI。
     *  重复调用只替换 listener，不会叠加多个轮询循环。 */
    fun startPolling(listener: (JSONObject) -> Unit) {
        stateListener = listener   // 直接替换，避免多个 listener 叠加触发
        if (polling) return
        polling = true
        var lastIndex = -1L
        val tick = object : Runnable {
            override fun run() {
                if (!polling) return
                try {
                    val s = state()
                    val idx = s.optLong("index", -1L)
                    if (idx > lastIndex) {
                        lastIndex = idx
                        stateListener?.invoke(s)
                    }
                } catch (_: Throwable) {}
                handler.postDelayed(this, 300L)
            }
        }
        handler.post(tick)
    }

    fun stopPolling() { polling = false }

    /** 创建房间（房主）：setWaiting → setScanning，原生进入 HostOK 后状态里有房间码 */
    /**
     * 创建房间：先 setWaiting，等原生状态切到 Waiting 后再 setScanning。
     * setScanning 要求当前状态是 Waiting，否则会被原生忽略（这正是卡在 host-scanning 的原因）。
     */
    fun createRoom(playerName: String, nodes: List<String>) {
        if (!initialized) { diag = "未初始化"; return }
        diag = "已调用 setWaiting，等待原生状态…"
        runCatching { TerracottaAndroidAPI.setWaiting() }
            .onFailure { diag = "setWaiting失败: ${it.message}"; Log.e("FGLTerracotta", "setWaiting失败: ${it.message}") }
        // 轮询等待状态变为 waiting，再触发扫描
        var tries = 0
        val tick = object : Runnable {
            override fun run() {
                val st = state()
                val cur = st.optString("state", "")
                if (cur.equals("waiting", ignoreCase = true) || cur.equals("wait", ignoreCase = true)) {
                    runCatching {
                        TerracottaAndroidAPI.setScanning(null, playerName.ifBlank { "匿名玩家" }, nodes)
                        diag = "已触发 setScanning, state=$cur"
                        Log.i("FGLTerracotta", "已触发 setScanning, state=$cur")
                    }.onFailure { diag = "setScanning失败: ${it.message}"; Log.e("FGLTerracotta", "setScanning失败: ${it.message}") }
                } else if (tries++ < 30) {
                    handler.postDelayed(this, 100L)
                } else {
                    diag = "等待 waiting 超时, 最后state=$cur（检查网络/节点）"
                    Log.w("FGLTerracotta", "等待 waiting 状态超时, 最后state=$cur")
                }
            }
        }
        handler.post(tick)
    }

    /** 加入房间（房客） */
    fun joinRoom(code: String, playerName: String, nodes: List<String>): Boolean {
        if (!initialized) return false
        return runCatching {
            TerracottaAndroidAPI.setGuesting(code.trim(), playerName.ifBlank { "匿名玩家" }, nodes)
        }.getOrDefault(false)
    }

    /** 验证房间码是否有效（和别的启动器一致） */
    fun parseRoomCode(code: String): String? = runCatching {
        TerracottaAndroidAPI.parseRoomCode(code)?.name
    }.getOrNull()

    fun leave() {
        if (!initialized) return
        // Terracotta 无显式 leave；停止 VPN 服务即可断开
        runCatching { TerracottaAndroidAPI.setWaiting() }
    }
}
