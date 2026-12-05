package com.fusiongl.shell.core.context

import android.content.Context

/** 全局 Application Context：全局 Application Context */
var GlobalContext: Context? = null

fun refreshContext(context: Context) { GlobalContext = context }
