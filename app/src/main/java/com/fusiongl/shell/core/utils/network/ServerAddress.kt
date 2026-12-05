package com.fusiongl.shell.core.utils.network

import java.net.IDN

/** 对齐 */
data class ServerAddress(val host: String, val port: Int = DEFAULT_PORT) {
    fun getASCIIHost(): String = runCatching { IDN.toASCII(host) }.getOrDefault(host)

    override fun toString(): String = if (port == DEFAULT_PORT) host else "$host:$port"

    companion object {
        const val DEFAULT_PORT = 25565

        @JvmStatic
        fun parse(address: String): ServerAddress {
            val idx = address.lastIndexOf(':')
            return if (idx > 0 && idx < address.length - 1) {
                ServerAddress(
                    address.substring(0, idx),
                    address.substring(idx + 1).toIntOrNull() ?: DEFAULT_PORT
                )
            } else ServerAddress(address, DEFAULT_PORT)
        }
    }
}
