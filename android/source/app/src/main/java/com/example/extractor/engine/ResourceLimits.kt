package com.example.extractor.engine

import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * 解压资源上限（P0：C1）。
 *
 * 设计原则：
 * 1. **不信任包头声明**。声明的条目数/大小只用于"提前拒绝明显异常"，真正的防线是
 *    写入过程中的累计计数（[ResourceGuard.addBytes]），头部撒谎也拦得住。
 * 2. **默认值宽松到正常用户无感**：单个 4 GiB、总量 32 GiB、20 万条目。
 *    手机上一个正常的影视包/游戏包远低于此，但足以拦住 zip bomb 与刷盘攻击。
 * 3. 上限可调：调用方（Service / 测试）可以传自己的 [ExtractLimits]。
 *
 * 所有超限都以 [LimitExceededException] 抛出，消息统一以 [LIMIT_PREFIX] 开头，
 * 上层据此显示原因、跳过重试、并清理本次产物。
 */
data class ExtractLimits(
    /** 单层压缩包内允许的条目数（含目录） */
    val maxEntries: Long = 200_000L,
    /** 单个文件解压后允许的字节数 */
    val maxSingleFileBytes: Long = 4L * 1024 * 1024 * 1024,
    /** 单层压缩包解压后允许的累计字节数 */
    val maxTotalBytes: Long = 32L * 1024 * 1024 * 1024,
) {
    companion object {
        val DEFAULT = ExtractLimits()
    }
}

/** 所有超限错误的统一前缀，上层用来区分"被限制拦住"和"包坏了" */
const val LIMIT_PREFIX = "已超出资源限制"

class LimitExceededException(message: String) : IOException(message)

/**
 * 解压资源闸门：条目数 / 单文件 / 总量 / 剩余空间。
 * 逐层解压时每层各建一个（嵌套层不共享预算，但每层都受限）。
 */
class ResourceGuard(val limits: ExtractLimits = ExtractLimits.DEFAULT) {

    /** 已开始的条目数（含目录） */
    var entries: Long = 0L
        private set

    /** 已实际写入的字节数 */
    var bytesWritten: Long = 0L
        private set

    private var entryBytes: Long = 0L

    /**
     * 开始一个条目。
     * @param declaredSize 包头声明的大小；-1 表示未知（流式格式）
     * @param name 条目名，仅用于错误消息
     */
    fun beginEntry(declaredSize: Long = -1L, name: String = "") {
        entries += 1
        entryBytes = 0L
        if (entries > limits.maxEntries) {
            throw LimitExceededException(
                "$LIMIT_PREFIX：包内条目数超过上限 ${limits.maxEntries} 个" +
                    "（已到第 $entries 个${if (name.isNotBlank()) "，当前：$name" else ""}），已停止解压"
            )
        }
        if (declaredSize > limits.maxSingleFileBytes) {
            throw LimitExceededException(
                "$LIMIT_PREFIX：包内声明单个文件 ${human(declaredSize)}，超过单文件上限 " +
                    "${human(limits.maxSingleFileBytes)}${if (name.isNotBlank()) "（$name）" else ""}，已停止解压"
            )
        }
        if (declaredSize > 0 && bytesWritten > limits.maxTotalBytes - declaredSize) {
            throw LimitExceededException(
                "$LIMIT_PREFIX：按包内声明累计解压量将超过上限 ${human(limits.maxTotalBytes)}" +
                    "${if (name.isNotBlank()) "（$name）" else ""}，已停止解压"
            )
        }
    }

    /** 实际写入计数（在数据流读取过程中调用，不依赖声明值） */
    fun addBytes(n: Long) {
        if (n <= 0) return
        entryBytes += n
        bytesWritten += n
        if (entryBytes > limits.maxSingleFileBytes) {
            throw LimitExceededException(
                "$LIMIT_PREFIX：单个文件解压后超过 ${human(limits.maxSingleFileBytes)}，已停止解压"
            )
        }
        if (bytesWritten > limits.maxTotalBytes) {
            throw LimitExceededException(
                "$LIMIT_PREFIX：累计解压量超过 ${human(limits.maxTotalBytes)}，已停止解压"
            )
        }
    }

    /** 解压前检查剩余空间：声明总量 + 余量 不得超过可用空间 */
    fun ensureSpace(dir: File, declaredTotal: Long) {
        if (declaredTotal <= 0) return
        val free = try { dir.usableSpace } catch (_: Exception) { -1L }
        if (free <= 0) return // 拿不到可用空间就不阻断，交给写入时的 ENOSPC
        if (declaredTotal > free - SPACE_RESERVE) {
            throw LimitExceededException(
                "$LIMIT_PREFIX：剩余空间不足（需要约 ${human(declaredTotal)}，可用 ${human(free)}" +
                    "，保留余量 ${human(SPACE_RESERVE)}），已停止解压"
            )
        }
    }

    /** 给输出流套一层计数；写入超限立即抛异常，由上层中止并清理 */
    fun wrap(out: OutputStream): OutputStream = object : FilterOutputStream(out) {
        override fun write(b: Int) {
            out.write(b)
            addBytes(1L)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            addBytes(len.toLong())
        }

        override fun close() {
            flush()
            out.close()
        }
    }

    fun summary(): String = "${entries} 个条目 / ${human(bytesWritten)}"

    companion object {
        /** 给系统留的余量，避免把存储写满导致系统异常 */
        const val SPACE_RESERVE = 64L * 1024 * 1024

        fun human(n: Long): String {
            if (n < 0) return "未知"
            val kb = 1024.0
            return when {
                n < 1024 -> "$n B"
                n < 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f KiB", n / kb)
                n < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MiB", n / kb / kb)
                else -> String.format(java.util.Locale.US, "%.2f GiB", n / kb / kb / kb)
            }
        }
    }
}
