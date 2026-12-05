package com.fusiongl.shell.core.utils.string

/** 对齐 字符串工具 */
fun String.isEmptyOrBlank(): Boolean = this.isBlank()

fun String.isNotEmptyOrBlank(): Boolean = this.isNotBlank()

/** 按空格切分但保留引号内的内容（对齐） */
fun String.splitPreservingQuotes(): List<String> {
    val out = ArrayList<String>()
    val cur = StringBuilder()
    var inQuote = false
    var quoteChar = ' '
    for (c in this) {
        when {
            inQuote -> {
                if (c == quoteChar) inQuote = false else cur.append(c)
            }
            c == '"' || c == '\'' -> { inQuote = true; quoteChar = c }
            c == ' ' || c == '\t' || c == '\n' -> {
                if (cur.isNotEmpty()) { out.add(cur.toString()); cur.clear() }
            }
            else -> cur.append(c)
        }
    }
    if (cur.isNotEmpty()) out.add(cur.toString())
    return out
}

/** 把字符串中不受支持的字符转成 Unicode 转义 */
fun String.toUnicodeEscaped(): String = buildString {
    for (c in this@toUnicodeEscaped) {
        if (c.code in 32..126) append(c) else append("\\u%04x".format(c.code))
    }
}
