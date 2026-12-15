package com.example.extractor.engine

import java.io.File

/**
 * 批量去密码（对应桌面端 unlock 子命令的同一套逻辑）：
 *
 *   1) 逐层下钻：外层解到临时目录，若里面只有一个压缩包就继续钻，直到内容层（最多 10 层）
 *   2) 反向重打包：从最内层往外交替重压，每层用【原格式 + 原文件名】，全程不加密
 *   3) 校验：新包逐层"空密码"必须能解，且最内层文件数与原包一致，否则回滚保留原包
 *   4) 落位：原包先改名为备份 → 新包改名到原位 → 删备份；任何一步失败都还原
 *
 * 平台限制：安卓只能读 rar、不能生成 rar（需要 WinRAR 的 Rar.exe），
 * rar 层会被判为不支持，原包原样保留并给出提示。
 */
object UnlockEngine {

    private const val MAX_DEPTH = 10

    enum class Status { DONE, UNKNOWN, FAIL, SKIP }

    data class Layer(val name: String, val format: String, val encrypted: Boolean)

    data class UResult(
        val status: Status,
        val message: String,
        val layers: List<Layer> = emptyList()
    )

    fun isSupported(f: File): Boolean = toCFormat(ArchiveEngine.detectFormat(f)) != null

    private fun toCFormat(fmt: ArchiveEngine.Format): CompressEngine.CFormat? = when (fmt) {
        ArchiveEngine.Format.ZIP -> CompressEngine.CFormat.ZIP
        ArchiveEngine.Format.SEVENZ -> CompressEngine.CFormat.SEVENZ
        ArchiveEngine.Format.TAR -> CompressEngine.CFormat.TAR
        else -> null
    }

    private fun countFiles(d: File): Int = d.walkTopDown().count { it.isFile }

    private fun innerArchives(d: File): List<File> =
        d.walkTopDown().filter {
            it.isFile && ArchiveEngine.detectFormat(it) != ArchiveEngine.Format.UNKNOWN
        }.toList()

    /**
     * @param pwd      已知密码；为空表示没有密码（遇到加密层会判 UNKNOWN）
     * @param workRoot 本次批处理的临时根目录，调用方负责最终清理
     * @param log      逐层反馈（"第1层 xxx.zip（zip）已解开"）
     */
    fun unlockOne(archive: File, pwd: String?, workRoot: File, log: (String) -> Unit): UResult {
        if (!archive.isFile) return UResult(Status.SKIP, "不是文件，已跳过")
        if (!isSupported(archive)) {
            val fmt = ArchiveEngine.detectFormat(archive).name.lowercase()
            return UResult(Status.SKIP, "不支持的格式（$fmt），已原样保留")
        }

        val layers = mutableListOf<Layer>()
        var cur = archive
        var depth = 0

        // ---------- 1) 逐层下钻 ----------
        while (depth < MAX_DEPTH) {
            val fmt = ArchiveEngine.detectFormat(cur)
            if (toCFormat(fmt) == null) break
            val d = File(workRoot, "L$depth")
            d.deleteRecursively(); d.mkdirs()

            var encrypted = false
            var r = ArchiveEngine.extract(cur, d, null)
            if (!r.ok) {
                d.deleteRecursively(); d.mkdirs()
                encrypted = true
                if (pwd.isNullOrEmpty()) {
                    cleanup(workRoot)
                    return UResult(Status.UNKNOWN, "第 ${depth + 1} 层 ${cur.name} 需要密码，未提供密码")
                }
                r = ArchiveEngine.extract(cur, d, pwd)
                if (!r.ok) {
                    cleanup(workRoot)
                    return UResult(Status.UNKNOWN,
                        "第 ${depth + 1} 层 ${cur.name} 密码不对或解不开" +
                            if (r.reason.isNotBlank()) "（${r.reason}）" else "")
                }
            }
            layers.add(Layer(cur.name, fmt.name.lowercase(), encrypted))
            log("第${depth + 1}层 ${cur.name}（${fmt.name.lowercase()}，" +
                (if (encrypted) "有密码 → 已解开" else "原本无密码") + "）")

            val inner = innerArchives(d)
            if (inner.size == 1 && depth + 1 < MAX_DEPTH) {
                cur = inner[0]
                depth++
                continue
            }
            break
        }

        if (layers.isEmpty()) {
            cleanup(workRoot)
            return UResult(Status.SKIP, "没有可识别的压缩包层，已原样保留")
        }

        // 整条链都没有密码 → 不必重打包，原样保留（省时且零风险）
        if (layers.none { it.encrypted }) {
            cleanup(workRoot)
            return UResult(Status.SKIP, "全程无密码（${layers.size} 层），已原样保留")
        }

        // ---------- 2) 反向重打包：最内层 → 外层，原格式原文件名，不加密 ----------
        var prev: File? = null
        var pkg: File? = null
        for (i in layers.indices.reversed()) {
            val L = layers[i]
            val cf = toCFormat(
                when (L.format) {
                    "zip" -> ArchiveEngine.Format.ZIP
                    // ArchiveEngine.Format 的枚举名是 SEVENZ，小写后是 "sevenz"；"7z" 兼容旧写法
                    "7z", "sevenz" -> ArchiveEngine.Format.SEVENZ
                    else -> ArchiveEngine.Format.TAR
                }
            ) ?: run {
                cleanup(workRoot)
                return UResult(Status.SKIP, "第 ${i + 1} 层格式 ${L.format} 无法重打包，已原样保留")
            }
            val outDir = File(workRoot, "rebuilt_$i")
            outDir.mkdirs()
            val out = File(outDir, L.name)
            val items: List<File> = if (prev == null) {
                File(workRoot, "L$i").listFiles()?.toList() ?: emptyList()
            } else listOf(prev!!)
            if (items.isEmpty()) {
                cleanup(workRoot)
                return UResult(Status.FAIL, "最内层解出来是空的，已保留原包")
            }
            val cr = CompressEngine.compressPlainItems(items, out, cf)
            if (!cr.ok) {
                cleanup(workRoot)
                return UResult(Status.FAIL, "第 ${i + 1} 层（${L.name}）重打包失败：${cr.reason}")
            }
            // 硬闸门：产物真实格式必须和原层一致，防止“扩展名是 .7z、内容却是 tar”这种静默降级
            val wantFmt = when (cf) {
                CompressEngine.CFormat.ZIP -> ArchiveEngine.Format.ZIP
                CompressEngine.CFormat.SEVENZ -> ArchiveEngine.Format.SEVENZ
                else -> ArchiveEngine.Format.TAR
            }
            val realFmt = ArchiveEngine.detectFormat(out)
            if (realFmt != wantFmt) {
                cleanup(workRoot)
                return UResult(Status.FAIL,
                    "第 ${i + 1} 层（${L.name}）重打包产物格式不符（要 ${wantFmt.name.lowercase()}，" +
                        "实得 ${realFmt.name.lowercase()}），已保留原包")
            }
            prev = out
            pkg = out
        }

        // ---------- 3) 校验：逐层空密码可解 + 最内层文件数一致 ----------
        val origFiles = countFiles(File(workRoot, "L${layers.size - 1}"))
        var curV = pkg!!
        var v = 0
        var newFiles = -1
        while (v < MAX_DEPTH) {
            val vd = File(workRoot, "V$v")
            vd.deleteRecursively(); vd.mkdirs()
            val rv = ArchiveEngine.extract(curV, vd, null)
            if (!rv.ok) {
                cleanup(workRoot)
                return UResult(Status.FAIL, "新包第 ${v + 1} 层仍打不开（密码没去干净），已保留原包")
            }
            val inner = innerArchives(vd)
            if (inner.size == 1 && v + 1 < MAX_DEPTH) {
                curV = inner[0]
                v++
                continue
            }
            newFiles = countFiles(vd)
            break
        }
        if (newFiles >= 0 && newFiles != origFiles) {
            cleanup(workRoot)
            return UResult(Status.FAIL, "新包内容不一致（$origFiles → $newFiles 个文件），已保留原包")
        }

        // ---------- 4) 落位：备份 → 换新 → 删备份 ----------
        val backup = File(workRoot, "backup_${archive.name}")
        try {
            if (backup.exists()) backup.delete()
            if (!archive.renameTo(backup)) archive.copyTo(backup, overwrite = true)
            if (!pkg.renameTo(archive)) {
                pkg.copyTo(archive, overwrite = true)
                pkg.delete()
            }
            if (!archive.isFile || archive.length() <= 0L) throw IllegalStateException("新包为空")
        } catch (e: Exception) {
            try {
                if (backup.exists() && !archive.exists()) backup.copyTo(archive, overwrite = true)
            } catch (_: Exception) {
            }
            cleanup(workRoot)
            return UResult(Status.FAIL, "落位失败：${e.message}，已保留原包")
        }
        try { backup.delete() } catch (_: Exception) {}

        val desc = layers.joinToString(" → ") { "${it.name}[${it.format}]" }
        cleanup(workRoot)
        return UResult(
            Status.DONE,
            "已去密码并放回原位（${layers.size} 层：$desc），校验通过 $origFiles 个文件一致",
            layers
        )
    }

    /** 每处理完一个包就清掉自己的临时目录，避免长时间占用空间 */
    private fun cleanup(workRoot: File) {
        try { workRoot.deleteRecursively() } catch (_: Exception) {}
    }
}
