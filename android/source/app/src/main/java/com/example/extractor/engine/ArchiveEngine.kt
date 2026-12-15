package com.example.extractor.engine

import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import net.jpountz.lz4.LZ4FrameInputStream
import java.io.File
import java.io.FileInputStream
import java.io.BufferedInputStream

/**
 * 解压引擎。
 * - zip / tar / lz4 / 无密码 7z / rar4：纯 Java 实现
 * - rar5 分卷 / 加密 7z / 加密 zip：走 libarchive JNI（LibArchiveBridge）
 */
object ArchiveEngine {

    enum class Format { ZIP, RAR, SEVENZ, TAR, LZ4, BZIP2, UNKNOWN }

    /** 按文件头 magic 检测格式 */
    fun detectFormat(file: File): Format {
        if (!file.isFile) return Format.UNKNOWN
        return try {
            val buf = ByteArray(512)
            BufferedInputStream(FileInputStream(file)).use { it.read(buf) }
            // rar4: 52 61 72 21 1A 07 00 ; rar5: 52 61 72 21 1A 07 01 00
            if (buf[0] == 'R'.code.toByte() && buf[1] == 'a'.code.toByte() &&
                buf[2] == 'r'.code.toByte() && buf[3] == '!'.code.toByte()) return Format.RAR
            // zip: PK\x03\x04 或 PK\x05\x06 或 PK\x07\x08
            if (buf[0] == 'P'.code.toByte() && buf[1] == 'K'.code.toByte()) return Format.ZIP
            // 7z: 37 7A BC AF 27 1C
            if (buf[0] == 0x37.toByte() && buf[1] == 0x7A.toByte() && buf[2] == 0xBC.toByte() && buf[3] == 0xAF.toByte()) return Format.SEVENZ
            // tar: offset 257 处 "ustar"（纯 tar）
            if (buf.size > 262 &&
                buf[257] == 'u'.code.toByte() && buf[258] == 's'.code.toByte() &&
                buf[259] == 't'.code.toByte() && buf[260] == 'a'.code.toByte() && buf[261] == 'r'.code.toByte()) return Format.TAR
            // gzip 头（tar.gz 或纯 gz）
            if (buf[0] == 0x1F.toByte() && buf[1] == 0x8B.toByte()) return Format.TAR
            // bzip2 头: BZh
            if (buf[0] == 'B'.code.toByte() && buf[1] == 'Z'.code.toByte() && buf[2] == 'h'.code.toByte()) return Format.BZIP2
            // lz4 帧 magic：标准 04 22 4D 18；legacy 02 21 4C 18
            if (buf[0] == 0x04.toByte() && buf[1] == 0x22.toByte() && buf[2] == 0x4D.toByte() && buf[3] == 0x18.toByte()) return Format.LZ4
            if (buf[0] == 0x02.toByte() && buf[1] == 0x21.toByte() && buf[2] == 0x4C.toByte() && buf[3] == 0x18.toByte()) return Format.LZ4
            Format.UNKNOWN
        } catch (e: Exception) {
            Format.UNKNOWN
        }
    }

    data class Result(val ok: Boolean, val reason: String = "")

    /**
     * 解压入口；密码可为空。onProgress 可选：回调包内解压进度百分比 0-100（仅 zip/7z 字节级、流式近似）。
     * limits 为资源上限（C1）：条目数 / 单文件 / 总量 / 剩余空间，默认值对正常用户无感。
     */
    fun extract(file: File, dest: File, password: String?, onProgress: ((Int) -> Unit)? = null,
                limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        val fmt = detectFormat(file)
        return try {
            // 声明值预检：只用来"提前拒绝明显异常"，真正的防线在写入过程里的流式计数
            quotaPrecheck(file, dest, limits)?.let { return it }
            when (fmt) {
                Format.ZIP -> extractZip(file, dest, password, onProgress, limits)
                Format.TAR -> extractTar(file, dest, onProgress, limits)
                Format.LZ4 -> extractLz4Chain(file, dest, password, onProgress, limits)
                Format.BZIP2 -> extractBzip2(file, dest, onProgress, limits)
                Format.RAR -> extractRar(file, dest, password, onProgress, limits)
                Format.SEVENZ -> {
                    // A3：极端 7z（"每字节一个块"的膨胀样本）会把内存打爆。
                    // 先用 header 信息做一次廉价预检，能快速失败就别等 OOM。
                    val blocked = sevenzGuard(file)
                    if (blocked != null) Result(false, blocked)
                    else extractSevenz(file, dest, password, onProgress, limits)
                }
                else -> Result(false, "无法识别的压缩格式: ${file.name}")
            }
        } catch (e: LimitExceededException) {
            Result(false, e.message ?: "$LIMIT_PREFIX，已停止解压")
        } catch (e: OutOfMemoryError) {
            // A3：极端结构包（如"每字节一个数据块"的测试样本）可能把内存打爆
            Result(false, "内存不足：该包结构过于极端（疑似膨胀测试样本），建议改用电脑端 7-Zip 解压")
        } catch (e: Exception) {
            Result(false, friendlyError(e, fmt))
        }
    }

    /**
     * 声明值预检（C1）：条目数 / 声明总量 / 剩余空间。
     * - 加密包读不到可信 header，跳过（交给流式限制）
     * - 探测本身失败也不阻断（流式限制仍然生效），避免因探测异常把正常包判死
     * - 声明值异常（负数、溢出）一律按不可信处理，不据此放行
     */
    private fun quotaPrecheck(file: File, dest: File, limits: ExtractLimits): Result? {
        val meta = try { ArchiveProbe.probe(file) } catch (e: Exception) { return null }
        if (meta.encrypted == true) return null
        if (meta.files >= 0 && meta.files > limits.maxEntries) {
            return Result(false, "$LIMIT_PREFIX：包内共有 ${meta.files} 个文件条目，条目数超过上限 " +
                "${limits.maxEntries} 个，已停止解压且未写入任何文件")
        }
        val total = meta.totalBytes
        if (total > 0) {
            if (total > limits.maxTotalBytes) {
                return Result(false, "$LIMIT_PREFIX：包内声明解压总量 ${ResourceGuard.human(total)}，" +
                    "超过上限 ${ResourceGuard.human(limits.maxTotalBytes)}，已停止解压且未写入任何文件")
            }
            val g = ResourceGuard(limits)
            try {
                g.ensureSpace(dest, total)
            } catch (e: LimitExceededException) {
                return Result(false, e.message ?: "$LIMIT_PREFIX：剩余空间不足")
            }
        }
        return null
    }

    /** 把底层异常翻译成人能看懂的原因（对标 7-Zip/PeaZip 的错误提示口径） */
    private fun friendlyError(e: Throwable, fmt: Format): String {
        val m = (e.message ?: "").lowercase()
        return when {
            m.contains("password") || m.contains("passphrase") || m.contains("encrypt") ->
                "需要密码，或密码不正确"
            m.contains("crc") || m.contains("checksum") ->
                "数据校验失败（包已损坏或不完整）"
            m.contains("no space") || m.contains("enospc") ->
                "存储空间不足"
            else -> e.message ?: e.javaClass.simpleName
        } ?: "解压失败"
    }

    /** 每层解压结束后补一次 100，确保包内进度收敛到满 */
    private fun finishProgress(onProgress: ((Int) -> Unit)?) {
        onProgress?.invoke(100)
    }

    /** unrar 内部有非线程安全全局状态，必须串行调用 */
    private val unrarLock = Any()

    /** rar 用 RARLAB unrar（JNI，完整支持 rar4/rar5 加密分卷）；失败回退 libarchive */
    private fun extractRar(file: File, dest: File, password: String?, onProgress: ((Int) -> Unit)? = null,
                           limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        if (UnrarBridge.isAvailable) {
            return synchronized(unrarLock) {
                try {
                    dest.mkdirs()
                    val err = UnrarBridge.extract(file.absolutePath, dest.absolutePath, password)
                    if (err.isEmpty()) { finishProgress(onProgress); Result(true) }
                    else extractNative(file, dest, password, onProgress, limits)
                } catch (e: Exception) {
                    extractNative(file, dest, password, onProgress, limits)
                }
            }
        }
        return extractNative(file, dest, password, onProgress, limits)
    }

    private fun extractZip(file: File, dest: File, password: String?, onProgress: ((Int) -> Unit)? = null,
                           limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        val guard = ResourceGuard(limits)
        // zip 分卷：先按序拼接 .001~.NNN 成完整 zip（WinZip spanning，libarchive 不认多卷 zip）
        // 缺片时不拼接（拼出来必然是残包），直接明确报缺哪一片
        zipVolumeGap(file)?.let { return Result(false, it) }
        val merged = mergeZipVolumes(file)
        val work = merged ?: file
        // 加密 zip：用 zip4j（支持 zipcrypto + AES，完整解出所有文件）；zip4j 无字节回调，包内进度由调用方按"解压中"处理
        if (password != null) {
            try {
                net.lingala.zip4j.ZipFile(work.absolutePath, password.toCharArray()).use { zf ->
                    // 不用 extractAll 直接落盘：先整体校验成员名，再逐条解出，路径完全由本类决定
                    val headers = zf.fileHeaders
                    headers.forEach { requireSafeMember(dest, it.fileName) }
                    for (h in headers) {
                        val out = requireSafeMember(dest, h.fileName)
                        if (h.isDirectory) { out.mkdirs(); continue }
                        guard.beginEntry(h.uncompressedSize, h.fileName)
                        out.parentFile?.mkdirs()
                        zf.getInputStream(h).use { input ->
                            guard.wrap(out.outputStream()).use { output ->
                                val buf = ByteArray(65536); var n: Int
                                while (input.read(buf).also { n = it } > 0) output.write(buf, 0, n)
                            }
                        }
                    }
                }
                merged?.delete()
                finishProgress(onProgress)
                return Result(true)
            } catch (e: SecurityException) {
                merged?.delete()
                return Result(false, e.message ?: "包内存在不安全的成员路径")
            } catch (e: LimitExceededException) {
                // 超限：绝不回退到其它后端重解一次（那等于绕过限制）
                merged?.delete()
                return Result(false, e.message ?: "$LIMIT_PREFIX，已停止解压")
            } catch (e: Exception) {
                merged?.delete()
                if (!LibArchiveBridge.isAvailable()) {
                    return Result(false, e.message ?: "加密 zip 解压失败")
                }
                // 否则回退 libarchive（可能密码不对，保留错误上报）
                return extractNative(file, dest, password, onProgress, limits)
            }
        }
        return try {
            ZipFile(work, pickZipCharset(work)).use { zip ->
                val entries = zip.entries.toList()
                // 先整体校验成员路径，任何一项不安全立即中止，避免写到一半才失败
                entries.forEach { requireSafeMember(dest, it.name) }
                val totalBytes = entries.filter { !it.isDirectory }.sumOf { it.size }
                // 声明总量与剩余空间：明显装不下就别开始写
                if (totalBytes > 0) {
                    if (totalBytes > limits.maxTotalBytes) {
                        throw LimitExceededException("$LIMIT_PREFIX：包内声明解压总量 ${ResourceGuard.human(totalBytes)}，" +
                            "超过上限 ${ResourceGuard.human(limits.maxTotalBytes)}，已停止解压且未写入任何文件")
                    }
                    guard.ensureSpace(dest, totalBytes)
                }
                var written = 0L; var lastPct = -1
                for (e in entries) {
                    val out = requireSafeMember(dest, e.name)
                    if (e.isDirectory) out.mkdirs()
                    else {
                        guard.beginEntry(e.size, e.name)
                        out.parentFile?.mkdirs()
                        zip.getInputStream(e).use { input ->
                            guard.wrap(out.outputStream()).use { output ->
                                val buf = ByteArray(65536); var n: Int
                                while (input.read(buf).also { n = it } > 0) {
                                    output.write(buf, 0, n); written += n
                                    if (totalBytes > 0) {
                                        val pct = (written * 100 / totalBytes).toInt()
                                        if (pct != lastPct) { lastPct = pct; onProgress?.invoke(pct.coerceIn(0, 100)) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            finishProgress(onProgress)
            Result(true)
        } catch (e: SecurityException) {
            // 路径校验失败：不再回退其它后端重解，直接上报
            Result(false, e.message ?: "包内存在不安全的成员路径")
        } catch (e: LimitExceededException) {
            // 超限同样不回退：回退等于绕开限制再解一遍
            Result(false, e.message ?: "$LIMIT_PREFIX，已停止解压")
        } catch (e: Exception) {
            if (LibArchiveBridge.isAvailable()) extractNative(file, dest, password, onProgress, limits)
            else Result(false, e.message ?: "zip 解压失败")
        }.also { merged?.delete() }
    }

    /**
     * zip 文件名编码探测（对标 The Unarchiver / 7-Zip 的做法）：
     * 未置 UTF-8 标志的 zip 用的是本机代码页，中文环境下多为 GBK。
     * 先用 UTF-8 读，出现替换符 U+FFFD 说明解码错了，改用 GBK 重读。
     */
    private fun pickZipCharset(f: File): String {
        return try {
            ZipFile(f, Charsets.UTF_8.name()).use { z ->
                val it = z.entries
                var bad = false
                while (it.hasMoreElements()) {
                    if (it.nextElement().name.contains('\uFFFD')) { bad = true; break }
                }
                if (bad) "GBK" else Charsets.UTF_8.name()
            }
        } catch (_: Exception) { Charsets.UTF_8.name() }
    }

    /**
     * 分卷编号连续性检查：xxx.001 起必须 1..N 连续。
     * 缺卷时拼出来的"包"必然是残包，先明确报缺哪一片，不要让底层报含糊的 CRC 错。
     */
    private fun zipVolumeGap(file: File): String? {
        val m = Regex("""^(.*)\.(\d{3})$""").find(file.name) ?: return null
        val base = m.groupValues[1]
        val dir = file.parentFile ?: return null
        val nums = (dir.listFiles { f ->
            f.isFile && Regex("""^${Regex.escape(base)}\.\d{3}$""").matches(f.name)
        } ?: return null).map { it.name.substringAfterLast('.').toInt() }.sorted()
        if (nums.isEmpty()) return null
        if (nums != (1..nums.size).toList()) {
            val missing = (1..nums.max()).filter { it !in nums }
            return "分卷编号不连续（缺第 ${missing.joinToString("、")} 片），无法拼接成完整压缩包"
        }
        return null
    }

    /** 若文件是 .NNN 结尾的 zip 分卷（xxx.zip.001 / xxx.001），按序拼接成完整 zip 临时文件 */
    private fun mergeZipVolumes(file: File): File? {
        val m = Regex("""^(.*)\.(\d{3})$""").find(file.name) ?: return null
        val base = m.groupValues[1]
        val dir = file.parentFile ?: return null
        val vols = (dir.listFiles { f ->
            f.isFile && Regex("""^${Regex.escape(base)}\.\d{3}$""").matches(f.name)
        } ?: return null).sortedBy { it.name.substringAfterLast('.').toInt() }
        if (vols.isEmpty()) return null
        // 流式拼接：大分卷不整卷读进内存（旧实现 readBytes + appendBytes 会连续复制，
        // 几 GB 分卷直接 OOM，且拷贝量随片数平方增长）
        val merged = File(dir, "$base.merged.zip")
        try {
            java.io.FileOutputStream(merged).use { out ->
                val buf = ByteArray(1024 * 1024)
                for (v in vols) {
                    java.io.FileInputStream(v).use { input ->
                        var n: Int
                        while (input.read(buf).also { n = it } > 0) out.write(buf, 0, n)
                    }
                }
            }
        } catch (e: Exception) {
            merged.delete()
            throw e
        }
        return merged
    }

    private fun extractTar(file: File, dest: File, onProgress: ((Int) -> Unit)? = null,
                           limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        val packSize = file.length()
        val guard = ResourceGuard(limits)
        try {
            return java.io.BufferedInputStream(java.io.FileInputStream(file)).use { base ->
                if (isGzip(base)) {
                    val gz = org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream(base)
                    val gzBuf = java.io.BufferedInputStream(gz)
                    if (isUstar(gzBuf)) {
                        tarPrecheck(file, dest, true)?.let { return it }
                        org.apache.commons.compress.archivers.tar.TarArchiveInputStream(gzBuf).use { tar ->
                            var entry = tar.nextEntry
                            while (entry != null) {
                                if (isSpecialEntry(entry)) { entry = tar.nextEntry; continue }
                                val out = safeResolveStrict(dest, entry.name)
                                    ?: throw SecurityException("包内存在不安全的成员路径，已中止解压：${entry.name}")
                                if (entry.isDirectory) out.mkdirs()
                                else {
                                    guard.beginEntry(entry.size, entry.name)
                                    out.parentFile?.mkdirs()
                                    copyCounted(tar, guard.wrap(out.outputStream()), packSize, onProgress)
                                }
                                entry = tar.nextEntry
                            }
                        }
                        Result(true)
                    } else {
                        // 纯 gzip：优先用 gzip 头里的原始文件名，否则用包名去 .gz
                        // 头部文件名属于压缩包自带内容，按不可信输入处理：不安全即拒绝，不改名后继续写
                        val meta = gz.getMetaData()
                        val innerName = meta?.getFilename()?.takeIf { it.isNotBlank() }
                            ?: file.name.removeSuffix(".gz").removeSuffix(".GZ")
                        val out = safeResolveStrict(dest, innerName)
                            ?: return Result(false, "包内记录的文件名不安全，已中止解压：$innerName")
                        guard.beginEntry(-1L, innerName)
                        out.parentFile?.mkdirs()
                        copyCounted(gzBuf, guard.wrap(out.outputStream()), packSize, onProgress)
                        Result(true)
                    }
                } else {
                    tarPrecheck(file, dest, false)?.let { return it }
                    org.apache.commons.compress.archivers.tar.TarArchiveInputStream(base).use { tar ->
                        var entry = tar.nextEntry
                        while (entry != null) {
                            if (isSpecialEntry(entry)) { entry = tar.nextEntry; continue }
                            val out = safeResolveStrict(dest, entry.name)
                                ?: throw SecurityException("包内存在不安全的成员路径，已中止解压：${entry.name}")
                            if (entry.isDirectory) out.mkdirs()
                            else {
                                guard.beginEntry(entry.size, entry.name)
                                out.parentFile?.mkdirs()
                                copyCounted(tar, guard.wrap(out.outputStream()), packSize, onProgress)
                            }
                            entry = tar.nextEntry
                        }
                    }
                    Result(true)
                }
            }
        } catch (e: Exception) {
            return Result(false, e.message ?: "tar 解压失败")
        }
    }

    /** 按解压流已读字节 / 压缩包大小近似回调进度（流式格式无法预知解出总量，取 min(100)） */
    private fun copyCounted(input: java.io.InputStream, output: java.io.OutputStream,
                            packSize: Long, onProgress: ((Int) -> Unit)?): Long {
        val buf = ByteArray(65536); var n: Int; var read = 0L; var lastPct = -1
        while (input.read(buf).also { n = it } > 0) {
            output.write(buf, 0, n); read += n
            if (packSize > 0) {
                val pct = (read * 100 / packSize).toInt()
                if (pct != lastPct) { lastPct = pct; onProgress?.invoke(pct.coerceIn(0, 100)) }
            }
        }
        return read
    }

    private fun isGzip(stream: java.io.BufferedInputStream): Boolean {
        stream.mark(2)
        val b1 = stream.read()
        val b2 = stream.read()
        stream.reset()
        return b1 == 0x1F && b2 == 0x8B
    }

    /** 判断流解压后是否为 tar（offset 257 处有 "ustar" 头） */
    private fun isUstar(stream: java.io.BufferedInputStream): Boolean {
        return try {
            val b = ByteArray(512)
            stream.mark(512)
            var off = 0
            while (off < b.size) { val n = stream.read(b, off, b.size - off); if (n < 0) break; off += n }
            stream.reset()
            b.size > 262 &&
                b[257] == 'u'.code.toByte() && b[258] == 's'.code.toByte() &&
                b[259] == 't'.code.toByte() && b[260] == 'a'.code.toByte() && b[261] == 'r'.code.toByte()
        } catch (e: Exception) { false }
    }

    /** lz4 解出内层文件，再继续按内容递归解压（对应 PC 端套娃逻辑） */
    private fun extractLz4Chain(file: File, dest: File, password: String?, onProgress: ((Int) -> Unit)? = null,
                                limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        val inner = File(dest, file.name.removeSuffix(".lz4").removeSuffix(".LZ4"))
        val guard = ResourceGuard(limits)
        try {
            inner.parentFile?.mkdirs()
            guard.beginEntry(-1L, inner.name)
            LZ4FrameInputStream(BufferedInputStream(FileInputStream(file))).use { lz4 ->
                inner.outputStream().use { output -> copyCounted(lz4, guard.wrap(output), file.length(), onProgress) }
            }
            if (!inner.isFile) return Result(false, "lz4 解压产物缺失")
            // 内层若是压缩包则继续套娃
            val innerFmt = detectFormat(inner)
            return if (innerFmt != Format.UNKNOWN) extract(inner, dest, password, limits = limits)
            else Result(true)
        } catch (e: Exception) {
            return Result(false, e.message ?: "lz4 解压失败")
        }
    }

    /** bzip2：流压缩（压单个文件），解出内层文件；若内层仍是压缩包由调用方(nestedExtract)续解 */
    private fun extractBzip2(file: File, dest: File, onProgress: ((Int) -> Unit)? = null,
                             limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        val inner = File(dest, file.name.removeSuffix(".bz2").removeSuffix(".bzip2").removeSuffix(".BZ2"))
        val guard = ResourceGuard(limits)
        try {
            inner.parentFile?.mkdirs()
            guard.beginEntry(-1L, inner.name)
            BZip2CompressorInputStream(BufferedInputStream(FileInputStream(file))).use { bz ->
                inner.outputStream().use { o -> copyCounted(bz, guard.wrap(o), file.length(), onProgress) }
            }
            if (!inner.isFile) return Result(false, "bzip2 解压产物缺失")
            return Result(true)
        } catch (e: Exception) {
            return Result(false, e.message ?: "bzip2 解压失败")
        }
    }

    /**
     * A3：7z 极端样本预检。
     *
     * "每字节一个 Block" 这类教学/压力样本，条目数极多而包体极小。安卓端解压会为每个
     * folder 分配解码缓冲，最终 OOM 闪退。这里用 header 的条目数与包体做一次廉价判断：
     * 平均每条目不足 64 字节且条目超过 2 万，判为极端结构，直接快速失败并给出可执行建议。
     *
     * 加密包读不到可信的 header，一律放行（交给正常的密码流程）。
     */
    private fun sevenzGuard(file: File): String? = try {
        val meta = ArchiveProbe.probe(file)
        if (meta.encrypted == true) null
        else {
            val files = meta.files
            val size = file.length()
            if (files > 20000 && size > 0 && size / files < 64) {
                "该 7z 结构异常：$files 个条目、平均每条目仅 ${size / files} 字节，" +
                    "属于「每字节一个块」类的极端样本。安卓端解压极易内存不足，" +
                    "建议改用电脑端 7-Zip 处理（本包不会被改动）"
            } else null
        }
    } catch (e: Exception) {
        null
    }

    /** 7z：加密走 sevenzipjbinding（官方 7-Zip，AES 加密完整解压）；无加密走 libarchive/纯 Java */
    private fun extractSevenz(file: File, dest: File, password: String?, onProgress: ((Int) -> Unit)? = null,
                              limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        if (password != null) {
            val r = extract7zSevenZip(file, dest, password, onProgress, limits)
            if (r.ok) return r
            // 安全校验失败绝不回退到其它后端（否则等于绕开路径校验再解一次）
            if (r.reason.startsWith(UNSAFE_PATH_PREFIX)) return r
            if (r.reason.startsWith(LIMIT_PREFIX)) return r
            // sevenzip 失败（可能密码错）回退 libarchive 上报原因
            return extractNative(file, dest, password, onProgress, limits)
        }
        return extractNative(file, dest, password, onProgress, limits)
    }

    /** 路径安全拒绝的统一前缀，用于阻止失败后回退到其它解压后端 */
    const val UNSAFE_PATH_PREFIX = "包内存在不安全的成员路径"

    /** 用 commons-compress SevenZFile 解加密 7z（纯 Java，支持 AES-256） */
    private fun extract7zSevenZip(file: File, dest: File, password: String, onProgress: ((Int) -> Unit)? = null,
                                  limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        val guard = ResourceGuard(limits)
        return try {
            val sevenZ = org.apache.commons.compress.archivers.sevenz.SevenZFile(file, password.toCharArray())
            try {
                val packSize = file.length()
                var written = 0L; var lastPct = -1
                var entry = sevenZ.nextEntry
                while (entry != null) {
                    val name = entry.name
                    val out = requireSafeMember(dest, name)
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else {
                        guard.beginEntry(entry.size, name)
                        out.parentFile?.mkdirs()
                        java.io.FileOutputStream(out).use { fos ->
                            val buf = ByteArray(8192)
                            var n: Int
                            val counted = guard.wrap(fos)
                            while (sevenZ.read(buf).also { n = it } > 0) {
                                counted.write(buf, 0, n); written += n
                                if (packSize > 0) {
                                    val pct = (written * 100 / packSize).toInt()
                                    if (pct != lastPct) { lastPct = pct; onProgress?.invoke(pct.coerceIn(0, 100)) }
                                }
                            }
                        }
                    }
                    entry = sevenZ.nextEntry
                }
            } finally {
                sevenZ.close()
            }
            finishProgress(onProgress)
            Result(true)
        } catch (e: LimitExceededException) {
            Result(false, e.message ?: "$LIMIT_PREFIX，已停止解压")
        } catch (e: Exception) {
            android.util.Log.e("SevenZip", "加密7z解压失败: ${e.message}")
            Result(false, e.message ?: "加密 7z 解压失败")
        }
    }

    /** rar / 7z：优先 libarchive（rar5/分卷/加密 7z），rar4 降级 junrar */
    private fun extractNative(file: File, dest: File, password: String?, onProgress: ((Int) -> Unit)? = null,
                              limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        if (LibArchiveBridge.isAvailable()) {
            val r = LibArchiveBridge.extract(file.absolutePath, dest.absolutePath, password)
            if (r.first) { finishProgress(onProgress); return Result(true) }
            // rar4 兜底：libarchive 失败且非加密时尝试 junrar
            if (detectFormat(file) == Format.RAR && password == null) {
                return extractRar4(file, dest, limits)
            }
            return Result(false, r.second)
        }
        // libarchive 未就绪：rar4 用 junrar，7z 用 commons-compress
        return when (detectFormat(file)) {
            Format.RAR -> extractRar4(file, dest, limits)
            Format.SEVENZ -> extract7zPlain(file, dest, password, onProgress, limits)
            else -> Result(false, "原生库不可用")
        }
    }

    /** 纯 Java 解 7z（无加密） */
    private fun extract7zPlain(file: File, dest: File, password: String?, onProgress: ((Int) -> Unit)? = null,
                               limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        val guard = ResourceGuard(limits)
        return try {
            val szf = if (password != null && LibArchiveBridge.isAvailable()) {
                val r = LibArchiveBridge.extract(file.absolutePath, dest.absolutePath, password)
                if (r.first) { finishProgress(onProgress); return Result(true) }
                return Result(false, r.second)
            } else {
                SevenZFile(file).use { sz ->
                    val packSize = file.length()
                    var written = 0L; var lastPct = -1
                    var entry = sz.nextEntry
                    while (entry != null) {
                        val out = requireSafeMember(dest, entry.name)
                        if (entry.isDirectory) out.mkdirs()
                        else {
                            guard.beginEntry(entry.size, entry.name)
                            out.parentFile?.mkdirs()
                            val buf = ByteArray(65536)
                            out.outputStream().use { output ->
                                val counted = guard.wrap(output)
                                var n = sz.read(buf)
                                while (n != -1) {
                                    counted.write(buf, 0, n); written += n
                                    if (packSize > 0) {
                                        val pct = (written * 100 / packSize).toInt()
                                        if (pct != lastPct) { lastPct = pct; onProgress?.invoke(pct.coerceIn(0, 100)) }
                                    }
                                    n = sz.read(buf)
                                }
                            }
                        }
                        entry = sz.nextEntry
                    }
                }
                finishProgress(onProgress)
            }
            Result(true)
        } catch (e: LimitExceededException) {
            Result(false, e.message ?: "$LIMIT_PREFIX，已停止解压")
        } catch (e: Exception) {
            Result(false, e.message ?: "7z 解压失败")
        }
    }

    private fun extractRar4(file: File, dest: File, limits: ExtractLimits = ExtractLimits.DEFAULT): Result {
        return try {
            // junrar 无法保证成员路径过滤，先预扫；预扫失败即拒绝，不进入解压
            rarPrecheck(file, dest, limits)?.let { return it }
            dest.mkdirs()
            com.github.junrar.Junrar.extract(file, dest)
            // junrar 拿不到写入流，只能在落盘后核对实际产出，超限即判失败（上层会整目录清理）
            postCheckQuota(dest, limits)
        } catch (e: Exception) {
            Result(false, e.message ?: "rar4 解压失败")
        }
    }

    /**
     * 预扫 tar 成员：全部安全返回 null；发现不安全成员**或预扫本身异常**都返回失败结果。
     * 失败关闭（fail-closed）：读结构失败一律当不安全处理，不继续写入。
     */
    private fun tarPrecheck(file: File, dest: File, gzipped: Boolean): Result? {
        var unsafeName: String? = null
        return try {
            java.io.BufferedInputStream(java.io.FileInputStream(file)).use { b ->
                val src: java.io.InputStream =
                    if (gzipped) java.io.BufferedInputStream(
                        org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream(b)
                    ) else b
                org.apache.commons.compress.archivers.tar.TarArchiveInputStream(src).use { tar ->
                    var e = tar.nextEntry
                    while (e != null) {
                        if (!isSpecialEntry(e) && safeResolveStrict(dest, e.name) == null) {
                            unsafeName = e.name
                            break
                        }
                        e = tar.nextEntry
                    }
                }
            }
            if (unsafeName != null) Result(false, "包内存在不安全的成员路径，已中止解压：$unsafeName")
            else null
        } catch (ex: Exception) {
            // 预扫失败不等于安全：直接拒绝，避免结构异常掩盖真实成员名
            Result(false, "压缩包结构预检失败，已中止解压且未写入任何文件：${ex.message ?: ex.javaClass.simpleName}")
        }
    }

    /** 预扫 rar4 成员名（junrar 无内置路径过滤保证，失败一律关闭） */
    private fun rarPrecheck(file: File, dest: File,
                            limits: ExtractLimits = ExtractLimits.DEFAULT): Result? {
        return try {
            com.github.junrar.Archive(file).use { ar ->
                val headers = ar.fileHeaders ?: return Result(false, "rar 结构预检失败：读不到文件表，已中止解压")
                // 读得到结构但一条文件都没有：结构异常（只剩 marker 的残包）或空包，
                // 不能算"解压成功"，否则用户会以为包是好的
                if (headers.isEmpty()) {
                    return Result(false, "包内没有任何文件条目（结构异常或空包），已中止解压且未写入任何文件")
                }
                if (headers.size > limits.maxEntries) {
                    return Result(false, "$LIMIT_PREFIX：包内声明 ${headers.size} 个条目，超过上限 " +
                        "${limits.maxEntries} 个，已停止解压且未写入任何文件")
                }
                for (h in headers) {
                    val name = h.fileName ?: continue
                    if (safeResolveStrict(dest, name) == null) {
                        return Result(false, "包内存在不安全的成员路径，已中止解压：$name")
                    }
                    // junrar 无法在写入时计数，只能靠声明值先拦一道；落盘后再用 postCheckQuota 复核
                    val declared = try { h.fullUnpackSize } catch (_: Throwable) { -1L }
                    if (declared > limits.maxSingleFileBytes) {
                        return Result(false, "$LIMIT_PREFIX：包内声明单个文件 ${ResourceGuard.human(declared)}，" +
                            "超过单文件上限 ${ResourceGuard.human(limits.maxSingleFileBytes)}（$name），已停止解压")
                    }
                }
            }
            null
        } catch (ex: Exception) {
            Result(false, "rar 结构预检失败，已中止解压且未写入任何文件：${ex.message ?: ex.javaClass.simpleName}")
        }
    }

    /**
     * 落盘后复核（用于无法拦截写入流的后端，例如 junrar）：
     * 实际文件数 / 单文件 / 总量 任一超限即判失败，由上层清理整目录。
     */
    private fun postCheckQuota(dest: File, limits: ExtractLimits): Result {
        var files = 0L
        var total = 0L
        var biggest = 0L
        try {
            dest.walkTopDown().forEach { f ->
                if (f.isFile) {
                    files += 1
                    total += f.length()
                    if (f.length() > biggest) biggest = f.length()
                }
            }
        } catch (_: Exception) {
            return Result(true) // 复核自身失败不改变解压结论
        }
        if (files > limits.maxEntries) {
            return Result(false, "$LIMIT_PREFIX：实际解出 $files 个文件，超过上限 ${limits.maxEntries} 个，已停止并清理")
        }
        if (biggest > limits.maxSingleFileBytes) {
            return Result(false, "$LIMIT_PREFIX：实际解出单个文件 ${ResourceGuard.human(biggest)}，" +
                "超过单文件上限 ${ResourceGuard.human(limits.maxSingleFileBytes)}，已停止并清理")
        }
        if (total > limits.maxTotalBytes) {
            return Result(false, "$LIMIT_PREFIX：实际解出总量 ${ResourceGuard.human(total)}，" +
                "超过上限 ${ResourceGuard.human(limits.maxTotalBytes)}，已停止并清理")
        }
        return Result(true)
    }
    /**
     * 严格防路径穿越：把成员名映射到 dest 内，遇到不可信的名字直接拒绝（返回 null）。
     * 拒绝的情况：空名、绝对路径、盘符路径、UNC 路径、含 .. 段、规范化后逃出 dest、含 NUL。
     */
    private fun safeResolveStrict(dest: File, name: String): File? {
        if (name.isBlank() || name.indexOf('\u0000') >= 0) return null
        val unified = name.replace('\\', '/').trim()
        if (unified.isEmpty()) return null
        if (unified.startsWith("/")) return null                      // 绝对路径 / UNC
        if (unified.length >= 2 && unified[1] == ':') return null     // 盘符路径
        for (seg in unified.split('/')) if (seg == "..") return null  // 上级目录穿越
        val base = dest.canonicalFile
        val target = File(base, unified).canonicalFile
        val basePath = base.path
        if (target.path != basePath && !target.path.startsWith(basePath + File.separator)) return null
        return target
    }

    /** 校验单个成员名，不安全即抛异常中止，绝不改名后继续写 */
    private fun requireSafeMember(dest: File, name: String): File =
        safeResolveStrict(dest, name)
            ?: throw SecurityException("包内存在不安全的成员路径，已中止解压：$name")

    /** tar 成员中的链接/设备/FIFO：不创建，避免后期借链接写到目标目录之外 */
    private fun isSpecialEntry(entry: org.apache.commons.compress.archivers.tar.TarArchiveEntry): Boolean =
        entry.isSymbolicLink || entry.isLink || entry.isCharacterDevice ||
            entry.isBlockDevice || entry.isFIFO
}
