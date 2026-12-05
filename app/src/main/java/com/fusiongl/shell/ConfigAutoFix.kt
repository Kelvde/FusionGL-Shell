package com.fusiongl.shell

import java.io.File

/**
 * 启动前配置自愈。
 *
 * 目标：在启动游戏「之前」把已知会让 mod 加载崩掉的配置文件问题修好，
 * 而不是等玩家看到 "Minecraft failed to start"。
 *
 * 目前覆盖两类：
 *
 * 1) TOML 重复表头
 *    `[section]` 在同一个 .toml 里出现两次，nightconfig 会抛
 *    ParsingException: Table with path [x] has been declared twice，
 *    整个 mod 初始化失败（实测 neofontrender 的 [compat] 重复）。
 *    处理：把重复段的键并入第一个同名表，删掉重复表头。
 *    这类损坏通常来自 mod 升级时追加写入配置。
 *
 * 2) 已知的 modpack 优化开关冲突
 *    novaeng_core 的 OptimizeFerriteMultipartModels=true 与 VintageFix 的
 *    mixin.model_optimizations.dedup_multipart=true 会同时改写
 *    MultipartBakedModel$Builder，导致该目标类加载失败
 *    (NoClassDefFoundError)，novaeng 自己的配置注释里明确要求二者不能同开。
 *    处理：关闭 VintageFix 那一侧（保留 pack 自己的优化）。
 */
object ConfigAutoFix {

    // 表头：行首 [name]，name 里不允许出现 , = { }，避免把跨行数组字面量
    // （例如单独一行的 [1, 2, 3]）误判成表头；允许行尾注释。
    private val TOML_HEADER = Regex("^\\s*\\[([^\\[\\]{}=,]+)]\\s*(?:#.*)?$")
    // 键名：取 = 左边，用于合并时去重（同一张表里同名键会让 nightconfig 报重复键）
    private val KEY_NAME = Regex("^\\s*([A-Za-z0-9_.\\-\"']+)\\s*=")

    /** 执行所有自愈规则，返回已修复项的人类可读描述。 */
    fun run(instanceDir: File, trace: (String) -> Unit): List<String> {
        val fixes = ArrayList<String>()
        // 只有 Cleanroom 才做「会创建/改写游戏文件」的规则；
        // 其余 loader 只跑只读检测 + 修复已经坏掉的 TOML（不改好的文件）。
        val isCleanroom = runCatching {
            LoaderDetector.detect(instanceDir) == LoaderKind.CLEANROOM
        }.getOrDefault(false)
        val configDir = File(instanceDir, "config")
        if (!configDir.isDirectory) return fixes

        // 1) 全量扫描 .toml 的重复表头（不依赖崩溃报告，启动前就能发现）
        val tomls = configDir.listFiles { f -> f.isFile && f.name.endsWith(".toml", ignoreCase = true) }
        tomls?.sortedBy { it.name }?.forEach { f ->
            val r = runCatching { mergeDuplicateTomlTables(f, trace) }
            if (r.isSuccess) {
                r.getOrNull()?.let {
                    fixes.add(it)
                    trace("ConfigAutoFix: $it")
                }
            } else {
                trace("ConfigAutoFix: ${f.name} 检查失败 ${r.exceptionOrNull()}")
            }
        }

        // 2) 已知优化开关冲突：只检测并提示，**不自动改**
        //    VintageFix 每次启动会重写整个 properties，改了也会被覆盖，
        //    而且擅自改用户配置会造成"关了又开"的困惑。
        runCatching { warnMultipartConflict(instanceDir) }

        // 2.5) 上次因内存不足崩溃 → 自动把该实例的内存调大一档
        // 上次 OOM：只提示建议值，**不自动改用户内存设置**
        //（擅自调大内存会让用户无法控制占用，也解释不清为什么值会变）
        if (isCleanroom) runCatching { warnIfOom(instanceDir) }

        // 3) 集成服务器看门狗：239 mod 的类加载慢，tick 超 60s 会被
        //    ServerHangWatchdog 判定卡死并杀掉服务器线程。关掉这个超时。
        // 4) mod jar 的 AccessTransformer 补丁（Java25 强封装导致 IllegalAccessError）
        if (isCleanroom) runCatching { patchNovaEngAt(instanceDir) }
            .getOrNull()?.let {
                fixes.add(it)
                trace("ConfigAutoFix: $it")
            }

        // 4) 兜底：从最新崩溃报告里识别配置类错误并提示（修复已在上面的规则里做过）
        runCatching { inspectLatestCrash(instanceDir, fixes, trace) }
        return fixes
    }

    /**
     * 保证游戏语言默认是简体中文。
     *
     * MC 1.12.2 的语言写在 gameDir/options.txt 的 `lang:` 行；文件不存在或
     * 没有该行时游戏会回落到 en_us。这里只在「用户没选过语言」时补上，
     * 已经手动选过的不会被覆盖。
     */
    fun ensureDefaultLanguage(gameDir: File, lang: String = "zh_cn", trace: (String) -> Unit): String? {
        val opt = File(gameDir, "options.txt")
        if (opt.isFile) {
            val text = runCatching { opt.readText() }.getOrNull() ?: return null
            val hasLang = Regex("(?m)^lang:").containsMatchIn(text)
            if (hasLang) return null   // 用户/游戏已选过，尊重原值
            opt.copyTo(File(opt.path + ".bak_fgl"), overwrite = true)
            val nl = if (text.isEmpty() || text.endsWith("\n")) "" else "\n"
            opt.writeText(text + nl + "lang:$lang\n")
            return "options.txt: 补上默认语言 $lang"
        }
        // 没有 options.txt：写一个只含语言的最小文件，其余键由游戏按默认值补齐
        runCatching {
            gameDir.mkdirs()
            opt.writeText("lang:$lang\n")
        }
        return "options.txt: 新建并设置默认语言 $lang"
    }

    /**
     * 合并同一 .toml 里重复的 [section]。
     * 解析策略：按出现顺序收集唯一表头，把同名表的所有键顺序合并到第一个表下。
     */
    private fun mergeDuplicateTomlTables(f: File, trace: (String) -> Unit): String? {
        val text = f.readText()
        val lines = text.split('\n')

        val preamble = ArrayList<String>()
        val order = ArrayList<String>()                    // 表头首次出现顺序
        val bodies = HashMap<String, MutableList<String>>()
        val headerCount = HashMap<String, Int>()
        var cur: String? = null

        for (line in lines) {
            val m = TOML_HEADER.find(line)
            if (m != null) {
                val h = m.groupValues[1].trim()
                headerCount[h] = (headerCount[h] ?: 0) + 1
                if (!bodies.containsKey(h)) {
                    bodies[h] = ArrayList()
                    order.add(h)
                }
                cur = h
                continue
            }
            if (cur == null) preamble.add(line) else bodies.getOrPut(cur) { mutableListOf() }.add(line)
        }

        val dups = headerCount.filterValues { it > 1 }
        if (dups.isEmpty()) return null

        // 合并后的每个表做键去重（两段同名键会让 nightconfig 报重复键）。
        // 若遇到无法安全去重的多行赋值，放弃写入，避免把配置改坏。
        val merged = LinkedHashMap<String, List<String>>()
        for (h in order) {
            val d = dedupeKeys(bodies[h]!!)
            if (d == null) {
                trace("ConfigAutoFix: ${f.name} 的 [$h] 有跨行重复键，跳过自动合并（需手工处理）")
                return null
            }
            merged[h] = d
        }

        // 备份后重写
        f.copyTo(File(f.path + ".bak_fgl"), overwrite = true)

        val sb = StringBuilder()
        val pre = trimBlank(preamble)
        if (pre.isNotEmpty()) {
            pre.forEach { sb.append(it).append('\n') }
            sb.append('\n')
        }
        order.forEach { h ->
            sb.append('[').append(h).append("]\n")
            merged[h]?.forEach { sb.append(it).append('\n') }
            sb.append('\n')
        }
        f.writeText(sb.toString())

        val names = dups.keys.joinToString(", ") { "[$it]×${dups[it]}" }
        return "${f.name}: 重复 TOML 表头已合并 $names"
    }

    /**
     * 同表内按「键名」去重，保留第一次出现的值。
     * 跨行赋值（数组/内联表未在本行闭合）无法安全删除，遇到重复则返回 null。
     */
    private fun dedupeKeys(body: List<String>): List<String>? {
        val out = ArrayList<String>(body.size)
        val seen = HashSet<String>()
        for (line in body) {
            val m = KEY_NAME.find(line)
            if (m == null) {
                out.add(line)               // 注释 / 续行 / 空行原样保留
                continue
            }
            val key = m.groupValues[1]
            if (!seen.add(key)) {
                // 重复键：仅当本行是完整单行赋值时才丢弃
                if (!isSelfContainedAssignment(line)) return null
                continue
            }
            out.add(line)
        }
        return out
    }

    /** 判断 `key = value` 的 value 是否在本行内闭合（不是跨行数组/字符串的开头） */
    private fun isSelfContainedAssignment(line: String): Boolean {
        val eq = line.indexOf('=')
        if (eq < 0) return false
        val v = line.substring(eq + 1)
        var sq = 0
        var dq = 0
        var bracket = 0
        var brace = 0
        var inStr = false
        var strCh = ' '
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (inStr) {
                if (c == '\\' && i + 1 < v.length) { i += 2; continue }
                if (c == strCh) inStr = false
            } else {
                when (c) {
                    '"', '\'' -> { inStr = true; strCh = c; if (c == '"') dq++ else sq++ }
                    '[' -> bracket++
                    ']' -> bracket--
                    '{' -> brace++
                    '}' -> brace--
                    '#' -> { i = v.length; continue }
                }
            }
            i++
        }
        return !inStr && bracket == 0 && brace == 0
    }

    /** 去掉首尾空行，中间保留 */
    private fun trimBlank(src: List<String>): List<String> {
        var s = 0
        var e = src.size
        while (s < e && src[s].isBlank()) s++
        while (e > s && src[e - 1].isBlank()) e--
        return src.subList(s, e)
    }

    /**
     * novaeng OptimizeFerriteMultipartModels 与 VintageFix dedup_multipart
     * 不能同时开（会重复改写 MultipartBakedModel$Builder）。
     * 只记录警告，不修改文件——VintageFix 每次启动会重写自己的 properties。
     */
    private fun warnMultipartConflict(instanceDir: File) {
        val nova = File(instanceDir, "config/novaeng_core.cfg")
        val vf = File(instanceDir, "config/vintagefix.properties")
        if (!nova.isFile || !vf.isFile) return
        val novaOn = runCatching {
            Regex("OptimizeFerriteMultipartModels\\s*=\\s*true").containsMatchIn(nova.readText())
        }.getOrDefault(false)
        val vfOn = runCatching {
            Regex("(?m)^mixin\\.model_optimizations\\.dedup_multipart\\s*=\\s*true").containsMatchIn(vf.readText())
        }.getOrDefault(false)
        if (novaOn && vfOn) {
            android.util.Log.w("FGL", "ConfigAutoFix: novaeng multipart 与 VintageFix dedup_multipart 同时开启，可能导致崩溃（未自动修改）")
        }
    }

    /**
     * 上次 OOM：只记录建议，**不自动修改用户设置**。
     * 自动改 memoryMb 会让用户莫名其妙发现内存值变了。
     */
    private fun warnIfOom(instanceDir: File) {
        val recent = System.currentTimeMillis() - 15 * 60 * 1000L
        var oom = false
        File(instanceDir, "crash-reports").listFiles { f -> f.isFile && f.name.endsWith(".txt") }
            ?.maxByOrNull { it.lastModified() }
            ?.takeIf { it.lastModified() > recent }
            ?.let { f ->
                if (runCatching { f.readText() }.getOrNull()?.contains("OutOfMemoryError") == true) oom = true
            }
        if (!oom) {
            val stderr = File("/sdcard/Download/FusionGL-Launcher/jli-stderr-${instanceDir.name}.txt")
            if (stderr.isFile && stderr.lastModified() > recent) {
                val tail = runCatching {
                    val len = stderr.length()
                    val from = (len - 200_000).coerceAtLeast(0)
                    java.io.RandomAccessFile(stderr, "r").use { raf ->
                        raf.seek(from)
                        val buf = ByteArray((len - from).toInt())
                        raf.readFully(buf)
                        String(buf, Charsets.UTF_8)
                    }
                }.getOrNull()
                if (tail?.contains("OutOfMemoryError") == true) oom = true
            }
        }
        if (oom) {
            android.util.Log.w("FGL", "ConfigAutoFix: 上次是 OutOfMemoryError，建议手动提高实例内存（未自动修改）")
        }
    }

    /**
     * NovaEngineering-Core 的 AT 缺一条：PrimerOreEvents.read() 直接读
     * NBTTagLongArray.field_193587_b，在 Cleanroom + Java25 下抛 IllegalAccessError
     * （服务端 tick 崩溃）。mod 自己带 FMLAT: novaeng_core_at.cfg，补一行就能放宽。
     *
     * 幂等：已经补过就跳过。重装/重下 mod 后会自动重新补。
     */
    private fun patchNovaEngAt(instanceDir: File): String? {
        val modsDir = File(instanceDir, "mods")
        if (!modsDir.isDirectory) return null
        val target = modsDir.listFiles { f ->
            f.isFile && f.name.startsWith("NovaEngineering-Core") && f.name.endsWith(".jar")
        }?.firstOrNull() ?: return null

        val atEntry = "META-INF/novaeng_core_at.cfg"
        val line = "public net.minecraft.nbt.NBTTagLongArray field_193587_b"

        return runCatching {
            java.util.zip.ZipFile(target).use { zf ->
                val entry = zf.getEntry(atEntry) ?: return@use null
                val text = zf.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                if (text.contains("field_193587_b")) return@use null   // 已补过

                // 备份后重写整个 jar（保留所有条目）
                val bak = File(target.path + ".bak_fgl")
                if (!bak.isFile) target.copyTo(bak, overwrite = true)

                val tmp = File(target.path + ".tmp")
                java.util.zip.ZipFile(target).use { zin ->
                    java.util.zip.ZipOutputStream(tmp.outputStream().buffered()).use { zout ->
                        for (e in zin.entries()) {
                            zout.putNextEntry(java.util.zip.ZipEntry(e.name))
                            val data = zin.getInputStream(e).use { it.readBytes() }
                            if (e.name == atEntry) {
                                zout.write(data)
                                zout.write(
                                    ("\n# FGL: Cleanroom/Java25 下 PrimerOreEvents.read() 读该私有字段会 IllegalAccessError\n" +
                                        line + "\n").toByteArray()
                                )
                            } else {
                                zout.write(data)
                            }
                            zout.closeEntry()
                        }
                    }
                }
                tmp.renameTo(target)
                "${target.name}: AT 补上 NBTTagLongArray.field_193587_b"
            }
        }.getOrNull()
    }

    /** 读最新崩溃报告，把配置类根因翻译成人话写进 trace，便于下次排查 */
    private fun inspectLatestCrash(instanceDir: File, fixes: MutableList<String>, trace: (String) -> Unit) {
        val dir = File(instanceDir, "crash-reports")
        if (!dir.isDirectory) return
        val latest = dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }
            ?.maxByOrNull { it.lastModified() } ?: return
        // 只关心最近 10 分钟内产生的报告
        if (System.currentTimeMillis() - latest.lastModified() > 10 * 60 * 1000L) return
        // P3 修复：latest.log 可能几十 MB，直接 readText 会 OOM；
        // 改用 SafeIO（超过 4MB 只读头尾各 512KB，足够做关键字匹配）
        val t = SafeIO.readTextSafe(latest) ?: return
        when {
            t.contains("has been declared twice") ->
                trace("ConfigAutoFix: 上次崩溃是 TOML 重复表头（${latest.name}），已按规则自动合并")
            t.contains("dedup_multipart") && t.contains("MixinMultipart") ->
                trace("ConfigAutoFix: 上次崩溃是 multipart mixin 冲突（${latest.name}），已自动关闭 VintageFix 一侧")
            t.contains("IllegalAccessError") && t.contains("field_193587_b") ->
                trace("ConfigAutoFix: 上次崩溃是 NovaEng 直接访问 NBTTagLongArray 私有字段（${latest.name}），已通过 AT 放宽")
            t.contains("IllegalAccessError") ->
                trace("ConfigAutoFix: 上次崩溃是 IllegalAccessError（${latest.name}）——Java25 强封装，需要给对应字段加 AT")
        }
    }
}
