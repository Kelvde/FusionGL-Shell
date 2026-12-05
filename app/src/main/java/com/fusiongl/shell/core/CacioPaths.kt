package com.fusiongl.shell.core

import android.content.Context
import java.io.File

/** 启动器自带组件（caciocavallo / 补丁 jar）的路径。全部位于应用私有目录。 */
object CacioPaths {
    fun components(ctx: Context): File = File(ctx.filesDir, "components").apply { mkdirs() }
    fun launcher(ctx: Context): File = File(components(ctx), "launcher").apply { mkdirs() }
    fun cacio17(ctx: Context): File = File(components(ctx), "caciocavallo17").apply { mkdirs() }
    fun cacio8(ctx: Context): File = File(components(ctx), "caciocavallo").apply { mkdirs() }
    fun agent(ctx: Context): File = File(cacio17(ctx), "cacio-agent.jar")
}
