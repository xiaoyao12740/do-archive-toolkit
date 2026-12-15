# -*- coding: utf-8 -*-
"""
Windows 端 TAR 安全解压回归测试（对应安全审计 P0-2）

覆盖：正常 tar、../ 穿越、绝对路径、Windows ..\\ 穿越、UNC、
      符号链接、硬链接、重复文件名、安全与不安全成员混排（不得部分写入）。

运行：
    D:\\python313\\python.exe -m unittest discover -s windows/tests -v
"""
import io
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]   # windows/
sys.path.insert(0, str(ROOT))
import do_extract  # noqa: E402

REG = tarfile.REGTYPE
DIR = tarfile.DIRTYPE
SYM = tarfile.SYMTYPE
LNK = tarfile.LNKTYPE


def _write_tar(path, entries):
    """entries: [(name, data|None, type, linkname|None)]"""
    with tarfile.open(str(path), "w") as tf:
        for name, data, typ, link in entries:
            ti = tarfile.TarInfo(name=name)
            ti.type = typ
            if typ in (SYM, LNK):
                ti.linkname = link or ""
                tf.addfile(ti)
            elif typ == DIR:
                tf.addfile(ti)
            else:
                raw = (data or "").encode("utf-8")
                ti.size = len(raw)
                tf.addfile(ti, io.BytesIO(raw))


class TarSafetyTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.base = Path(self.tmp.name)
        self.dest = self.base / "out"
        self.dest.mkdir()

    def tearDown(self):
        self.tmp.cleanup()

    def _run(self, entries):
        arc = self.base / "sample.tar"
        _write_tar(arc, entries)
        return do_extract.u_extract(arc, None, self.dest)

    def _assert_rejected(self, ok, msg):
        self.assertFalse(ok, f"应当拒绝，却返回成功：{msg}")
        self.assertIn("不安全", msg)
        leftovers = [str(p) for p in self.dest.rglob("*")]
        self.assertEqual(leftovers, [], f"拒绝时不应写入任何文件，实际写入：{leftovers}")
        self.assertFalse((self.base / "evil.txt").exists(), "不得在目标目录之外生成文件")

    # --- 正常包必须照旧可用 ---
    def test_normal_tar(self):
        ok, msg = self._run([
            ("a", None, DIR, None),
            ("a/b.txt", "hello", REG, None),
            ("c.txt", "world", REG, None),
        ])
        self.assertTrue(ok, msg)
        self.assertEqual((self.dest / "a" / "b.txt").read_text(encoding="utf-8"), "hello")
        self.assertEqual((self.dest / "c.txt").read_text(encoding="utf-8"), "world")

    def test_normal_tar_with_dir_permissions(self):
        ok, msg = self._run([("sub/deep/x.txt", "ok", REG, None)])
        self.assertTrue(ok, msg)
        self.assertTrue((self.dest / "sub" / "deep" / "x.txt").is_file())

    # --- 恶意成员必须整体拒绝 ---
    def test_parent_traversal(self):
        self._assert_rejected(*self._run([("../../evil.txt", "pwn", REG, None)]))

    def test_parent_traversal_inside_name(self):
        self._assert_rejected(*self._run([("a/../../evil.txt", "pwn", REG, None)]))

    def test_windows_backslash_traversal(self):
        self._assert_rejected(*self._run([("..\\evil.txt", "pwn", REG, None)]))

    def test_absolute_posix_path(self):
        self._assert_rejected(*self._run([("/evil.txt", "pwn", REG, None)]))

    def test_absolute_windows_path(self):
        self._assert_rejected(*self._run([("C:\\Windows\\evil.txt", "pwn", REG, None)]))

    def test_unc_path(self):
        self._assert_rejected(*self._run([("//server/share/evil.txt", "pwn", REG, None)]))

    def test_symlink(self):
        self._assert_rejected(*self._run([("link", None, SYM, "C:/Windows")]))

    def test_hardlink(self):
        self._assert_rejected(*self._run([
            ("c.txt", "data", REG, None),
            ("hard", None, LNK, "c.txt"),
        ]))

    def test_no_partial_write(self):
        """安全成员排在前面、恶意成员排在后面，仍不得写入任何文件"""
        self._assert_rejected(*self._run([
            ("good.txt", "ok", REG, None),
            ("../evil.txt", "pwn", REG, None),
        ]))

    def test_duplicate_names(self):
        """重复文件名允许存在，但必须都落在目标目录内"""
        ok, msg = self._run([
            ("dup.txt", "first", REG, None),
            ("dup.txt", "second", REG, None),
        ])
        self.assertTrue(ok, msg)
        self.assertEqual((self.dest / "dup.txt").read_text(encoding="utf-8"), "second")
        self.assertFalse((self.base / "evil.txt").exists())


if __name__ == "__main__":
    unittest.main(verbosity=2)
