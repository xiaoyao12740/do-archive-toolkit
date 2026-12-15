package com.example.extractor.engine

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 解压引擎安全回归（纯 JVM，可在 CI 跑，不需要真机）。
 *
 * 覆盖 P1 审计项：
 *  - Zip Slip / 绝对路径 / 反斜杠穿越必须拒绝，且不得在目标目录之外落盘
 *  - 正常包必须照旧解出（防止"为了安全把功能弄坏"）
 *  - tar 符号链接条目不得创建（避免借链接写到目录外）
 *  - zip 分卷缺片必须明确报缺片，而不是拼出残包后报含糊的 CRC 错
 */
class ArchiveEngineSecurityTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun zipWith(vararg entries: Pair<String, String>): File {
        val f = tmp.newFile("t-${System.nanoTime()}.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            for ((name, body) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(body.toByteArray())
                z.closeEntry()
            }
        }
        return f
    }

    private fun tarWith(vararg entries: Triple<String, Byte, String>): File {
        val f = tmp.newFile("t-${System.nanoTime()}.tar")
        TarArchiveOutputStream(f.outputStream()).use { t ->
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for ((name, type, body) in entries) {
                val isLink = type.toInt() == TarArchiveEntry.LF_SYMLINK.toInt()
                val e = if (isLink) TarArchiveEntry(name, TarArchiveEntry.LF_SYMLINK) else TarArchiveEntry(name)
                e.setModTime(0)
                if (isLink) {
                    e.setLinkName(body)
                    e.setSize(0)
                } else {
                    e.setSize(body.toByteArray().size.toLong())
                }
                t.putArchiveEntry(e)
                if (!isLink) t.write(body.toByteArray())
                t.closeArchiveEntry()
            }
        }
        return f
    }

    private fun dest(): File = tmp.newFolder("out-${System.nanoTime()}")

    @Test
    fun `zip 成员名带上级目录被拒绝且不越界落盘`() {
        val z = zipWith("../evil.txt" to "PWNED")
        val d = dest()
        val r = ArchiveEngine.extract(z, d, null)
        assertFalse("必须拒绝 ../ 穿越", r.ok)
        assertTrue("原因应说明成员路径不安全，实际: ${r.reason}", r.reason.contains(ArchiveEngine.UNSAFE_PATH_PREFIX))
        assertFalse("不得在目标目录外写入", File(d.parentFile, "evil.txt").exists())
    }

    @Test
    fun `zip 绝对路径成员被拒绝`() {
        val z = zipWith("/abs_evil.txt" to "PWNED")
        val r = ArchiveEngine.extract(z, dest(), null)
        assertFalse("必须拒绝绝对路径", r.ok)
    }

    @Test
    fun `zip 反斜杠穿越被拒绝`() {
        val z = zipWith("..\\..\\evil_win.txt" to "PWNED")
        val r = ArchiveEngine.extract(z, dest(), null)
        assertFalse("必须拒绝反斜杠穿越", r.ok)
    }

    @Test
    fun `正常 zip 仍然正常解出`() {
        val z = zipWith("a.txt" to "AAA", "sub/b.txt" to "BBB")
        val d = dest()
        val r = ArchiveEngine.extract(z, d, null)
        assertTrue("正常包必须解出，实际: ${r.reason}", r.ok)
        assertEquals("AAA", File(d, "a.txt").readText())
        assertEquals("BBB", File(d, "sub/b.txt").readText())
    }

    @Test
    fun `tar 穿越成员被拒绝`() {
        val t = tarWith(Triple("../tar_evil.txt", TarArchiveEntry.LF_NORMAL, "PWNED"))
        val d = dest()
        val r = ArchiveEngine.extract(t, d, null)
        assertFalse("tar 穿越必须拒绝", r.ok)
        assertFalse(File(d.parentFile, "tar_evil.txt").exists())
    }

    @Test
    fun `tar 符号链接条目不会被创建`() {
        val t = tarWith(Triple("link_out", TarArchiveEntry.LF_SYMLINK, "../.."))
        val d = dest()
        val r = ArchiveEngine.extract(t, d, null)
        assertTrue("只有链接条目时不应报错: ${r.reason}", r.ok)
        assertFalse("不得创建符号链接", File(d, "link_out").exists())
    }

    @Test
    fun `zip 分卷缺片时报缺片而不是残包错误`() {
        val dir = tmp.newFolder("vol-${System.nanoTime()}")
        File(dir, "v.zip.001").writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0, 0, 0))
        File(dir, "v.zip.003").writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0, 0, 0))
        val r = ArchiveEngine.extract(File(dir, "v.zip.003"), dest(), null)
        assertFalse(r.ok)
        assertTrue("应提示分卷编号不连续，实际: ${r.reason}", r.reason.contains("分卷编号不连续"))
    }
}
