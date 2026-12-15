package com.example.extractor.engine

import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.File
import java.util.Locale

/**
 * 包检测 / 嵌套树 / 解压后大小预估。
 *
 * 设计原则：
 *  - 只读：不修改、不移动用户任何文件；嵌套树在 cacheDir 的临时目录里做，做完清理。
 *  - 失败即降级：任何一项探测失败都不抛异常，只把该项标记为"未知"，报告照出。
 *  - 大小预估只为"解压完整性校验"服务，不参与展示口径的精确性承诺（流式格式无法预估）。
 */
object ArchiveProbe {

    /** 元数据探测结果；未知项用 -1 / null 表示 */
    data class Meta(
        val format: ArchiveEngine.Format,
        val formatName: String,
        val entries: Int = -1,        // 条目总数（含目录）
        val files: Int = -1,          // 文件数（不含目录）
        val totalBytes: Long = -1L,   // 预期解压总字节
        val encrypted: Boolean? = null,
        val encryptKind: String? = null,
        val split: VolumeInfo? = null,
        val note: String = ""
    )

    /** 分卷完整性 */
    data class VolumeInfo(
        val first: String,
        val present: List<String>,
        val missing: List<String>,
        val complete: Boolean
    )

    /** 后缀名与真实格式是否一致（"看不出是压缩包"的核心判断） */
    data class NameCheck(val ext: String, val mismatch: Boolean, val hint: String)

    // ---------------- 格式名 ----------------

    fun formatName(f: File, fmt: ArchiveEngine.Format): String {
        val n = f.name.lowercase(Locale.US)
        return when (fmt) {
            ArchiveEngine.Format.ZIP -> if (n.endsWith(".jar") || n.endsWith(".apk") || n.endsWith(".docx") || n.endsWith(".xlsx") || n.endsWith(".pptx")) "ZIP 容器（${n.substringAfterLast('.')}）" else "ZIP"
            ArchiveEngine.Format.RAR -> "RAR"
            ArchiveEngine.Format.SEVENZ -> "7z"
            ArchiveEngine.Format.LZ4 -> "LZ4"
            ArchiveEngine.Format.BZIP2 -> "bzip2"
            ArchiveEngine.Format.TAR -> when {
                n.endsWith(".tar.gz") || n.endsWith(".tgz") -> "gzip + tar"
                n.endsWith(".tar.bz2") || n.endsWith(".tbz2") -> "bzip2 + tar"
                n.endsWith(".tar.xz") || n.endsWith(".txz") -> "xz + tar"
                n.endsWith(".gz") -> "gzip"
                n.endsWith(".xz") -> "xz"
                n.endsWith(".tar") -> "tar"
                else -> "tar/gzip"
            }
            ArchiveEngine.Format.UNKNOWN -> "未知（不是压缩包，或格式暂不支持）"
        }
    }

    // ---------------- 后缀检查 ----------------

    private val knownExt = listOf(
        "zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "lz4",
        "jar", "apk", "docx", "xlsx", "pptx", "001", "z01", "exe"
    )

    fun checkName(f: File, fmt: ArchiveEngine.Format): NameCheck {
        val n = f.name.lowercase(Locale.US)
        val ext = if (n.contains('.')) n.substringAfterLast('.') else ""
        if (fmt == ArchiveEngine.Format.UNKNOWN) return NameCheck(ext, false, "未识别为压缩包")
        val realName = formatName(f, fmt)
        val looksArchive = ext in knownExt || n.contains(".part")
        if (!looksArchive) {
            return NameCheck(ext, true, "后缀 .$ext 不是压缩包后缀，但内容真实是 $realName（多数解压软件会因为后缀而拒开）")
        }
        // 后缀是压缩包后缀、但和真实格式不符（例如 7z 包被改名成 .zip）：手机上看不出来，最容易卡在这一步
        val extFmt = when (ext) {
            "zip" -> ArchiveEngine.Format.ZIP
            "7z" -> ArchiveEngine.Format.SEVENZ
            "rar" -> ArchiveEngine.Format.RAR
            "tar", "gz", "tgz", "bz2", "tbz", "xz", "lz4" -> ArchiveEngine.Format.TAR
            else -> null
        }
        if (extFmt != null && extFmt != fmt) {
            val good = when (fmt) {
                ArchiveEngine.Format.ZIP -> "zip"
                ArchiveEngine.Format.SEVENZ -> "7z"
                ArchiveEngine.Format.RAR -> "rar"
                else -> "tar"
            }
            return NameCheck(ext, true,
                "后缀是 .$ext，内容真实是 $realName（改名成 .$good 后多数解压软件能直接打开）")
        }
        return NameCheck(ext, false, "后缀与内容一致")
    }

    // ---------------- 分卷 ----------------

    private val partRe = Regex("""^(.*)\.part(\d+)\.(rar|7z|zip|exe)$""", RegexOption.IGNORE_CASE)
    private val numRe = Regex("""^(.*)\.(\d{3})$""")

    fun checkVolumes(f: File): VolumeInfo? {
        val parent = f.parentFile ?: return null
        val name = f.name

        partRe.find(name)?.let { m ->
            val base = m.groupValues[1]
            val re = Regex("""^${Regex.escape(base)}\.part(\d+)\.(rar|7z|zip|exe)$""", RegexOption.IGNORE_CASE)
            val found = parent.listFiles()?.mapNotNull { it.name }?.mapNotNull { nm ->
                val idx = re.find(nm)?.groupValues?.get(1)?.toIntOrNull()
                if (idx == null) null else idx to nm
            } ?: return null
            if (found.isEmpty()) return null
            val max = found.maxOf { it.first }
            val present = found.map { it.first }.toSet()
            val missing = (1..max).filter { it !in present }.map { "$base.part$it.${m.groupValues[3]}" }
            val first = found.filter { it.first == 1 }.map { it.second }.firstOrNull() ?: "$base.part1.${m.groupValues[3]}"
            return VolumeInfo(first, found.sortedBy { it.first }.map { it.second }, missing, missing.isEmpty())
        }

        numRe.find(name)?.let { m ->
            val base = m.groupValues[1]
            val re = Regex("""^${Regex.escape(base)}\.(\d{3})$""")
            val found = parent.listFiles()?.mapNotNull { it.name }?.mapNotNull { nm ->
                val idx = re.find(nm)?.groupValues?.get(1)?.toIntOrNull()
                if (idx == null) null else idx to nm
            } ?: return null
            if (found.isEmpty()) return null
            val max = found.maxOf { it.first }
            val present = found.map { it.first }.toSet()
            val missing = (1..max).filter { it !in present }.map { "$base.${"%03d".format(it)}" }
            val first = found.filter { it.first == 1 }.map { it.second }.firstOrNull() ?: "$base.001"
            return VolumeInfo(first, found.sortedBy { it.first }.map { it.second }, missing, missing.isEmpty())
        }
        return null
    }

    // ---------------- 元数据 ----------------

    /**
     * 只看文件头判断格式名（不落盘、不复制整包）。
     *
     * 用途：目录扫描时，一个叫 photo.jpg 的文件也可能是 zip，
     * 只按后缀筛会漏；先读前 300 字节嗅一遍，成本几乎为 0。
     * 返回 null 表示不是已知压缩格式。gz/xz 也认，但它们在安卓端不可解，清单里会标注。
     */
    fun sniffHead(head: ByteArray): String? {
        fun b(i: Int) = if (i < head.size) head[i].toInt() and 0xFF else -1
        if (head.size < 4) return null
        if (b(0) == 0x50 && b(1) == 0x4B) return "zip"
        if (b(0) == 0x37 && b(1) == 0x7A && b(2) == 0xBC && b(3) == 0xAF) return "7z"
        if (b(0) == 0x52 && b(1) == 0x61 && b(2) == 0x72 && b(3) == 0x21) return "rar"
        if (b(0) == 0x1F && b(1) == 0x8B) return "gz"
        if (b(0) == 0xFD && b(1) == 0x37 && b(2) == 0x7A && b(3) == 0x58) return "xz"
        if (b(0) == 0x42 && b(1) == 0x5A && b(2) == 0x68) return "bz2"
        if (b(0) == 0x04 && b(1) == 0x22 && b(2) == 0x4D && b(3) == 0x18) return "lz4"
        if (head.size > 262 && String(head, 257, 5, Charsets.US_ASCII) == "ustar") return "tar"
        return null
    }

    /** ZIP 加密状态三态。UNKNOWN 表示结构读不出来，不得当成“未加密”放行 */
    enum class ZipEncryption { NONE, ENCRYPTED, UNKNOWN }

    /** 密码校验结论。只有完整读到加密条目末尾才允许返回 VERIFIED */
    enum class PwdCheck { VERIFIED, WRONG, INCOMPLETE, NOT_ENCRYPTED, ERROR }

    /**
     * 判断 ZIP 是否加密：遍历全部条目，任一文件条目带加密标记即为加密。
     * 只看 central directory 的标记，不解压数据。结构读不出来时返回 UNKNOWN（失败关闭）。
     */
    fun zipEncryption(f: File): ZipEncryption {
        return try {
            val enc = ZipFile(f, Charsets.UTF_8.name()).use { zip ->
                var found = false
                val it = zip.entries
                while (it.hasMoreElements()) {
                    if (entryIsEncrypted(it.nextElement())) { found = true; break }
                }
                found
            }
            if (enc) ZipEncryption.ENCRYPTED else ZipEncryption.NONE
        } catch (e: Exception) {
            ZipEncryption.UNKNOWN
        }
    }

    /** 兼容旧调用：只回答“是否确认加密”，UNKNOWN 按未确认处理 */
    fun isEncryptedZip(f: File): Boolean = zipEncryption(f) == ZipEncryption.ENCRYPTED

    /**
     * 条目加密标记的三重判定：通用标志 bit 0（usesEncryption）、压缩方法 99（AES）、
     * 0x9901 AES 扩展字段。任一成立即视为加密，避免只靠单一标志漏判。
     */
    private fun entryIsEncrypted(e: org.apache.commons.compress.archivers.zip.ZipArchiveEntry): Boolean {
        if (e.isDirectory) return false
        if (e.generalPurposeBit?.usesEncryption() == true) return true
        if (e.method == 99) return true
        return hasAesExtra(e.extra)
    }

    /**
     * 用 zip4j 实际解一遍第一个【加密】文件条目，判断密码是否正确。
     *
     * 不再取“第一个文件条目”：普通 ZIP 常把未加密的说明文件放在最前，
     * 拿它验证等于用空密码通过，会把错误密码误判为正确。
     * AES 条目要读到流末尾才做 MAC 校验，所以这里一直读到 EOF，不设大小截断；
     * 读到异常中断时返回 INCOMPLETE，绝不当作验证通过。
     * 不落盘、不打日志、不写解密本。
     */
    fun verifyZipPassword(f: File, pwd: String): PwdCheck {
        val z = try {
            net.lingala.zip4j.ZipFile(f, pwd.toCharArray())
        } catch (e: Exception) {
            return PwdCheck.ERROR
        }
        try {
            val target = try {
                z.fileHeaders.firstOrNull { !it.isDirectory && it.isEncrypted }
            } catch (e: Exception) {
                return PwdCheck.ERROR
            } ?: return PwdCheck.NOT_ENCRYPTED

            val buf = ByteArray(64 * 1024)
            try {
                z.getInputStream(target).use { ins ->
                    while (ins.read(buf) != -1) {
                        // 流式读完，不缓存整包；不为速度提前退出，否则 MAC 校验不成立
                    }
                }
            } catch (e: net.lingala.zip4j.exception.ZipException) {
                val m = (e.message ?: "").lowercase(Locale.US)
                return if (m.contains("password") || m.contains("mac")) PwdCheck.WRONG else PwdCheck.ERROR
            } catch (e: Exception) {
                return PwdCheck.INCOMPLETE
            }
            return PwdCheck.VERIFIED
        } finally {
            try { z.close() } catch (_: Exception) {}
        }
    }

    fun headerOf(f: File): String? = try {
        val buf = ByteArray(300)
        var n = 0
        java.io.BufferedInputStream(java.io.FileInputStream(f)).use { ins ->
            while (n < buf.size) {
                val r = ins.read(buf, n, buf.size - n)
                if (r <= 0) break
                n += r
            }
        }
        sniffHead(if (n == buf.size) buf else buf.copyOf(n))
    } catch (e: Exception) {
        null
    }

    /** 清单用的一行摘要：真实格式 + 后缀是否相符 + 大小 */
    fun oneLine(f: File): String {
        val meta = try { probe(f) } catch (e: Exception) {
            Meta(ArchiveEngine.Format.UNKNOWN, "未知", note = e.message ?: "")
        }
        val head = headerOf(f)
        val realName = if (meta.format == ArchiveEngine.Format.UNKNOWN && head != null) {
            "$head（暂不支持解压）"
        } else meta.formatName
        val n = checkName(f, meta.format)
        val warn = if (n.mismatch && head != null) "  ⚠ 后缀是 .${n.ext}，内容其实是 $head" else ""
        val enc = if (meta.encrypted == true) "  🔒 ${meta.encryptKind ?: "加密"}" else ""
        val cnt = if (meta.files >= 0) "  ${meta.files} 个文件" else ""
        return "$realName$warn$enc$cnt  ·  ${fmtSize(f.length())}"
    }

    fun probe(f: File): Meta {
        if (!f.isFile) return Meta(ArchiveEngine.Format.UNKNOWN, "不是文件")
        val fmt = ArchiveEngine.detectFormat(f)
        val fmtName = formatName(f, fmt)
        val split = checkVolumes(f)
        return try {
            when (fmt) {
                ArchiveEngine.Format.ZIP -> probeZip(f, fmtName, split)
                ArchiveEngine.Format.SEVENZ -> probe7z(f, fmtName, split)
                ArchiveEngine.Format.RAR -> Meta(fmt, fmtName, split = split, note = "RAR 条目数需专用库，未预估")
                else -> Meta(fmt, fmtName, split = split, note = "流式/顺序格式无法预估内部条目")
            }
        } catch (e: Exception) {
            Meta(fmt, fmtName, split = split, note = "探测受限：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun probeZip(f: File, fmtName: String, split: VolumeInfo?): Meta {
        ZipFile(f, Charsets.UTF_8.name()).use { zip ->
            var files = 0; var bytes = 0L; var enc = false; var aes = false
            val it = zip.entries
            while (it.hasMoreElements()) {
                val e = it.nextElement()
                if (e.isDirectory) continue
                files++
                if (e.size > 0) bytes += e.size
                if (e.generalPurposeBit?.usesEncryption() == true) {
                    enc = true
                    if (e.method == 99 || hasAesExtra(e.extra)) aes = true
                }
            }
            return Meta(
                ArchiveEngine.Format.ZIP, fmtName, files + countDirs(zip), files, bytes,
                if (enc) true else false,
                if (!enc) "无" else if (aes) "AES（zip4j 可解）" else "ZipCrypto（较弱，多数软件可解）",
                split, ""
            )
        }
    }

    private fun countDirs(zip: ZipFile): Int {
        var d = 0
        val it = zip.entries
        while (it.hasMoreElements()) if (it.nextElement().isDirectory) d++
        return d
    }

    /** AES 条目在 extra field 里带 0x9901 头 */
    private fun hasAesExtra(extra: ByteArray?): Boolean {
        if (extra == null || extra.size < 4) return false
        var i = 0
        while (i + 4 <= extra.size) {
            val id = (extra[i].toInt() and 0xFF) or ((extra[i + 1].toInt() and 0xFF) shl 8)
            val len = (extra[i + 2].toInt() and 0xFF) or ((extra[i + 3].toInt() and 0xFF) shl 8)
            if (id == 0x9901) return true
            i += 4 + len
        }
        return false
    }

    private fun probe7z(f: File, fmtName: String, split: VolumeInfo?): Meta {
        return try {
            SevenZFile(f).use { z ->
                var files = 0; var bytes = 0L
                var e = z.nextEntry
                while (e != null) {
                    if (!e.isDirectory) { files++; if (e.size > 0) bytes += e.size }
                    e = z.nextEntry
                }
                Meta(ArchiveEngine.Format.SEVENZ, fmtName, files, files, bytes,
                    encrypted = false, encryptKind = "无（头部未加密）", split = split)
            }
        } catch (e: Exception) {
            // 头部加密的 7z 直接读会抛异常 —— 这本身就是"加密"的证据
            Meta(ArchiveEngine.Format.SEVENZ, fmtName,
                encrypted = true, encryptKind = "7z AES-256（含文件名加密，需密码）", split = split,
                note = "头部已加密，条目数无法预估")
        }
    }

    // ---------------- 嵌套树（真解到临时目录，逐层记录） ----------------

    data class TreeLayer(val depth: Int, val name: String, val format: String, val ok: Boolean, val reason: String)

    /** 逐层钻取，返回每层信息；tempRoot 必须由调用方提供（cacheDir 下），函数内部清理 */
    fun probeTree(first: File, tempRoot: File, maxDepth: Int = 8): List<TreeLayer> {
        val out = mutableListOf<TreeLayer>()
        var cur: File = first
        var depth = 0
        var dir = tempRoot
        while (depth < maxDepth) {
            val fmt = ArchiveEngine.detectFormat(cur)
            if (fmt == ArchiveEngine.Format.UNKNOWN) break
            dir = File(tempRoot, "L$depth")
            dir.mkdirs()
            val r = ArchiveEngine.extract(cur, dir, null)
            out.add(TreeLayer(depth, cur.name, formatName(cur, fmt), r.ok,
                if (r.ok) "" else humanize(r.reason)))
            if (!r.ok) break
            val next = findInnerArchive(dir)
            if (next == null) break
            cur = next
            depth++
        }
        return out
    }

    /** 把各解压引擎抛出的英文异常翻成用户能照做的一句话 */
    private fun humanize(r: String): String {
        val raw = r.trim()
        if (raw.isEmpty()) return "需要密码或格式不支持"
        val s = raw.lowercase()
        return when {
            s.contains("password") || s.contains("encrypt") ->
                "这一层带密码，先用「🔓 去密码」输入密码解开它，再回来检测"
            s.contains("no such file") || s.contains("file not found") ->
                "文件不存在或已被移动（分卷缺片时也会这样）"
            s.contains("corrupt") || s.contains("unexpected end") || s.contains("crc") ->
                "数据不完整或已损坏（可能没下载完，或分卷缺片）"
            s.contains("unsupported") || s.contains("not implemented") || s.contains("invalid") ->
                "这一层的格式暂不支持解压，或结构异常"
            else -> raw
        }
    }

    /** 在解出的目录里找"唯一一个"内层压缩包（多个则不猜，停止钻取） */
    private fun findInnerArchive(dir: File): File? {
        val list = mutableListOf<File>()
        fun walk(f: File) {
            f.listFiles()?.forEach { if (it.isDirectory) walk(it) else list.add(it) }
        }
        walk(dir)
        val archives = list.filter { ArchiveEngine.detectFormat(it) != ArchiveEngine.Format.UNKNOWN }
        return if (archives.size == 1) archives[0] else null
    }

    // ---------------- 报告 ----------------

    fun report(f: File, tempRoot: File = File(System.getProperty("java.io.tmpdir") ?: "/tmp")): String {
        val sb = StringBuilder()
        val meta = probe(f)
        val nameChk = checkName(f, meta.format)
        sb.appendLine("📋 包检测报告")
        sb.appendLine("文件：${f.name}")
        sb.appendLine("大小：${fmtSize(f.length())}（${f.length()} 字节）")
        sb.appendLine("真实格式：${meta.formatName}")
        if (nameChk.mismatch) sb.appendLine("后缀提醒：${nameChk.hint}")
        meta.split?.let { v ->
            if (v.complete) sb.appendLine("分卷：共 ${v.present.size} 片，完整 ✔")
            else sb.appendLine("分卷：缺 ${v.missing.size} 片 ← 这就是打不开的原因\n        缺：${v.missing.take(5).joinToString("、")}${if (v.missing.size > 5) " …" else ""}")
        }
        meta.encrypted?.let {
            sb.appendLine("加密：${if (it) meta.encryptKind ?: "是" else "否"}")
        }
        if (meta.files >= 0) sb.appendLine("条目：${meta.files} 个文件" + (if (meta.totalBytes >= 0) "，解压后约 ${fmtSize(meta.totalBytes)}" else ""))
        if (meta.note.isNotBlank()) sb.appendLine("备注：${meta.note}")

        // 膨胀包识别（Evihcra 那类"标准格式但故意变大"的样本）
        if (meta.totalBytes > 0 && f.length() > 0) {
            val ratio = f.length() * 100.0 / meta.totalBytes
            if (ratio > 200) {
                sb.appendLine("异常：包体是原始内容的 ${"%.0f".format(ratio)}%，属于「膨胀包」（教学/测试样本），可解但会很慢")
            }
        }

        sb.appendLine()
        sb.appendLine("建议：${advice(meta, nameChk)}")

        // 嵌套树
        val tree = try { probeTree(f, tempRoot) } catch (_: Exception) { emptyList() }
        if (tree.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("嵌套结构（共 ${tree.size} 层）：")
            tree.forEach { l ->
                val indent = "  ".repeat(l.depth + 1)
                if (l.ok) sb.appendLine("$indent└─ ${l.name}  [${l.format}]")
                else sb.appendLine("$indent└─ ${l.name}  [${l.format}]  ✘ 断在第 ${l.depth + 1} 层：${l.reason}")
            }
            if (tree.all { it.ok }) sb.appendLine("  ✔ 可一路解到最内层内容")
        }
        try { tempRoot.deleteRecursively() } catch (_: Exception) {}
        return sb.toString()
    }

    private fun advice(m: Meta, n: NameCheck): String = when {
        m.format == ArchiveEngine.Format.UNKNOWN -> "不是压缩包，或者格式目前不支持（如 brotli/.br、zstd）"
        m.split != null && !m.split.complete -> "补齐缺失分卷后重试；只解第一片（${m.split.first}）"
        n.mismatch -> "直接拖进本工具解压即可；其它软件可能需要先改回正确后缀"
        m.encrypted == true -> "需要密码；先把候选密码加入「解密本」，会自动逐个尝试"
        else -> "可直接解压"
    }

    private fun fmtSize(n: Long): String {
        if (n < 0) return "未知"
        if (n < 1024) return "${n}B"
        val kb = n / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1fKB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.2fMB", mb)
        return String.format(Locale.US, "%.2fGB", mb / 1024)
    }
}
