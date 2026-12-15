package com.example.extractor.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * P0（C1）资源限制测试：条目数 / 单文件 / 总量 / 声明值 / 清理。
 * 全部是纯 JVM 测试，不需要真机。
 */
class ResourceLimitsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun zipWith(count: Int, sizePerEntry: Int, name: (Int) -> String = { "f$it.bin" }): File {
        val z = tmp.newFile("in_${count}_$sizePerEntry.zip")
        ZipOutputStream(FileOutputStream(z)).use { out ->
            val buf = ByteArray(sizePerEntry)
            for (i in 0 until count) {
                out.putNextEntry(ZipEntry(name(i)))
                out.write(buf)
                out.closeEntry()
            }
        }
        return z
    }

    private fun dest(): File = File(tmp.root, "out")

    @Test
    fun `正常包在默认限制下解压成功`() {
        val z = zipWith(5, 1024)
        val r = ArchiveEngine.extract(z, dest(), null)
        assertTrue(r.reason, r.ok)
        assertEquals(5, dest().listFiles()!!.count { it.isFile })
    }

    @Test
    fun `条目数超限被拦截且报出原因`() {
        val z = zipWith(6, 8)
        val limits = ExtractLimits(maxEntries = 5, maxSingleFileBytes = 1L shl 30, maxTotalBytes = 1L shl 30)
        val r = ArchiveEngine.extract(z, dest(), null, limits = limits)
        assertFalse(r.ok)
        assertTrue(r.reason, r.reason.startsWith(LIMIT_PREFIX))
        assertTrue(r.reason, r.reason.contains("条目数"))
    }

    @Test
    fun `单文件超限被拦截`() {
        val z = zipWith(1, 4096)
        val limits = ExtractLimits(maxEntries = 100, maxSingleFileBytes = 1024, maxTotalBytes = 1L shl 30)
        val r = ArchiveEngine.extract(z, dest(), null, limits = limits)
        assertFalse(r.ok)
        assertTrue(r.reason, r.reason.startsWith(LIMIT_PREFIX))
        assertTrue(r.reason, r.reason.contains("单个文件") || r.reason.contains("单文件"))
    }

    @Test
    fun `总量超限被拦截`() {
        val z = zipWith(8, 1024) // 共 8 KiB
        val limits = ExtractLimits(maxEntries = 100, maxSingleFileBytes = 4096, maxTotalBytes = 4096)
        val r = ArchiveEngine.extract(z, dest(), null, limits = limits)
        assertFalse(r.ok)
        assertTrue(r.reason, r.reason.startsWith(LIMIT_PREFIX))
    }

    @Test
    fun `写入过程按真实字节计数，不依赖包头声明`() {
        // 声明 100 字节，实际写 5000：必须靠流式计数拦住
        val g = ResourceGuard(ExtractLimits(maxEntries = 10, maxSingleFileBytes = 1000, maxTotalBytes = 100_000))
        g.beginEntry(100L, "lying.bin")
        var caught: LimitExceededException? = null
        try {
            val sink = java.io.ByteArrayOutputStream()
            val out = g.wrap(sink)
            out.write(ByteArray(5000))
            out.flush()
        } catch (e: LimitExceededException) {
            caught = e
        }
        assertTrue("声明值撒谎时应由实际写入量触发限制", caught != null)
        assertTrue(caught!!.message!!.startsWith(LIMIT_PREFIX))
    }

    @Test
    fun `声明异常值（未知大小）仍然受流式限制约束`() {
        val g = ResourceGuard(ExtractLimits(maxEntries = 10, maxSingleFileBytes = 4096, maxTotalBytes = 8192))
        // 负的声明值当作未知，不抛；但实际写入仍受限
        g.beginEntry(-1L, "unknown")
        val total = java.io.ByteArrayOutputStream()
        var caught: LimitExceededException? = null
        try {
            val out = g.wrap(total)
            out.write(ByteArray(9000))
            out.flush()
        } catch (e: LimitExceededException) {
            caught = e
        }
        assertTrue("超出总量必须抛异常", caught != null)
    }

    @Test
    fun `声明单文件超过上限直接拒绝`() {
        val g = ResourceGuard(ExtractLimits(maxEntries = 10, maxSingleFileBytes = 1024, maxTotalBytes = 1L shl 40))
        var caught: LimitExceededException? = null
        try {
            g.beginEntry(1025L, "big.iso")
        } catch (e: LimitExceededException) {
            caught = e
        }
        assertTrue(caught != null)
    }

    @Test
    fun `极端的 Long MAX 声明不会溢出绕过`() {
        val g = ResourceGuard(ExtractLimits(maxEntries = 10, maxSingleFileBytes = 1024, maxTotalBytes = 4096))
        var caught: LimitExceededException? = null
        try {
            g.beginEntry(Long.MAX_VALUE, "overflow.bin")
        } catch (e: LimitExceededException) {
            caught = e
        }
        assertTrue("Long.MAX_VALUE 声明必须被拦下", caught != null)
    }

    @Test
    fun `超限后不联网也能确定原包保留`() {
        val z = zipWith(3, 1024)
        val before = z.length()
        val limits = ExtractLimits(maxEntries = 1, maxSingleFileBytes = 1L shl 30, maxTotalBytes = 1L shl 30)
        val r = ArchiveEngine.extract(z, dest(), null, limits = limits)
        assertFalse(r.ok)
        assertTrue("原包不得被删除", z.exists())
        assertEquals(before, z.length())
    }

    @Test
    fun `tar 包同样受条目数限制`() {
        val tar = tmp.newFile("in.tar")
        org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(FileOutputStream(tar)).use { t ->
            for (i in 0 until 6) {
                val data = ByteArray(64)
                val e = org.apache.commons.compress.archivers.tar.TarArchiveEntry("t$i.txt")
                e.size = data.size.toLong()
                t.putArchiveEntry(e)
                t.write(data)
                t.closeArchiveEntry()
            }
        }
        val limits = ExtractLimits(maxEntries = 5, maxSingleFileBytes = 1L shl 30, maxTotalBytes = 1L shl 30)
        val r = ArchiveEngine.extract(tar, dest(), null, limits = limits)
        assertFalse(r.ok)
        assertTrue(r.reason, r.reason.startsWith(LIMIT_PREFIX))
    }
}
