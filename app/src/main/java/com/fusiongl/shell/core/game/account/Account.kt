package com.fusiongl.shell.core.game.account

/** 账号模型（本壳只做离线 + 外置验证服务器） */
data class Account(
    val accountType: String = TYPE_LOCAL,
    val username: String = "",
    val profileId: String = "",
    val accessToken: String = "0",
    val xUid: String? = null,
    val otherBaseUrl: String? = null,
    val skinModel: String? = null
) {
    companion object {
        const val TYPE_LOCAL = "local"
        const val TYPE_MICROSOFT = "microsoft"
        const val TYPE_AUTH_SERVER = "auth_server"
    }
}

fun Account.isLocalAccount(): Boolean = accountType == Account.TYPE_LOCAL

fun Account.isMicrosoftAccount(): Boolean = accountType == Account.TYPE_MICROSOFT

fun Account.isAuthServerAccount(): Boolean =
    accountType == Account.TYPE_AUTH_SERVER && !otherBaseUrl.isNullOrBlank()
