package com.fusiongl.shell.core.game.path

import com.fusiongl.shell.core.path.PathManager
import java.io.File

/** 对齐：游戏目录下的各类子目录 */
fun getGameHome(): String = PathManager.DIR_GAME.absolutePath

fun getGameHome(gameHome: String): String = gameHome

fun getMinecraftPath(gameHome: String): String = gameHome

fun getAssetsHome(gameHome: String): String = File(gameHome, "assets").absolutePath

fun getLibrariesHome(gameHome: String): String = File(gameHome, "libraries").absolutePath

fun getVersionsHome(gameHome: String): String = File(gameHome, "versions").absolutePath
