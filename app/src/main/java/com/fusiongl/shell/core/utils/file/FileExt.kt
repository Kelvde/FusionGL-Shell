package com.fusiongl.shell.core.utils.file

import java.io.File

/** 对齐 的 File 扩展 */
fun File.child(vararg paths: String): File {
    var f = this
    paths.forEach { p -> p.split('/').filter { it.isNotEmpty() }.forEach { f = File(f, it) } }
    return f
}

fun File.file(name: String): File = File(this, name)

fun File.ensureDirectorySilently(): Boolean = runCatching {
    if (isDirectory) true else mkdirs()
}.getOrDefault(false)

fun File.ensureFileSilently(): Boolean = runCatching {
    if (isFile) true else { parentFile?.mkdirs(); createNewFile() }
}.getOrDefault(false)
