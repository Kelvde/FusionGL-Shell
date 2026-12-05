package com.fusiongl.shell

import android.content.Context

/** Java 侧可访问的 Application Context 持有者（FglBridge 回调需要） */
object AppContext {
    @JvmField
    var ctx: Context? = null

    @JvmStatic
    fun init(context: Context) { ctx = context.applicationContext }
}
