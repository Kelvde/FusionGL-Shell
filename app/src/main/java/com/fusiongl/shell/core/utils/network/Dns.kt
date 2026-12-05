package com.fusiongl.shell.core.utils.network

/** 对齐：Android 上 /etc/resolv.conf 不可读，回退公共 DNS */
fun getSystemDnsServerAddresses(): List<String> =
    listOf("223.5.5.5", "114.114.114.114")
