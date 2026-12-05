package com.fusiongl.shell.core.utils.string

/** 对齐 版本号比较工具 */
fun String.isLowerTo(other: String): Boolean = compareVersion(this, other) < 0

fun String.isEqualTo(other: String): Boolean = compareVersion(this, other) == 0

fun String.isLowerVer(other: String): Boolean = compareVersion(this, other) < 0

private fun compareVersion(a: String, b: String): Int {
    val pa = a.split('.', '-', '_').mapNotNull { it.toIntOrNull() }
    val pb = b.split('.', '-', '_').mapNotNull { it.toIntOrNull() }
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val x = pa.getOrElse(i) { 0 }
        val y = pb.getOrElse(i) { 0 }
        if (x != y) return x.compareTo(y)
    }
    return 0
}
