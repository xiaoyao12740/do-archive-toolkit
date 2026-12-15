# -*- coding: utf-8 -*-
"""
SHA256SUMS 工具回归测试（第六轮 P7）

运行：
    D:\\python313\\python.exe -m unittest discover -s tools/tests -v
"""
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import sha256sums as S  # noqa: E402


class Sha256SumsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        (self.root / "a.txt").write_text("alpha\n", encoding="utf-8")
        (self.root / "sub").mkdir()
        (self.root / "sub" / "b.txt").write_text("beta\n", encoding="utf-8")
        (self.root / "bin.dat").write_bytes(b"\x00\x01\x02")

    def tearDown(self):
        self.tmp.cleanup()

    def _gen(self, **kw):
        args = ["generate", "--root", str(self.root), "--no-git"] + kw.pop("extra", [])
        rc = S.main(args)
        self.assertEqual(rc, 0)
        return (self.root / "SHA256SUMS.txt").read_text(encoding="utf-8")

    def test_generate_excludes_itself(self):
        text = self._gen()
        self.assertNotIn("SHA256SUMS.txt", text)
        self.assertIn("a.txt", text)
        self.assertIn("sub/b.txt", text)

    def test_manifest_uses_lf_and_forward_slash(self):
        text = self._gen()
        self.assertNotIn("\r", text)
        self.assertNotIn("\\", text)

    def test_verify_passes(self):
        self._gen()
        rc = S.main(["verify", "--root", str(self.root), "--no-git"])
        self.assertEqual(rc, 0)

    def test_verify_detects_modification(self):
        self._gen()
        (self.root / "a.txt").write_text("tampered\n", encoding="utf-8")
        rc = S.main(["verify", "--root", str(self.root), "--no-git"])
        self.assertEqual(rc, 1)

    def test_verify_detects_missing_file(self):
        self._gen()
        (self.root / "sub" / "b.txt").unlink()
        rc = S.main(["verify", "--root", str(self.root), "--no-git"])
        self.assertEqual(rc, 1)

    def test_verify_strict_detects_new_file(self):
        self._gen()
        (self.root / "new.txt").write_text("new\n", encoding="utf-8")
        self.assertEqual(S.main(["verify", "--root", str(self.root), "--no-git"]), 0)
        self.assertEqual(S.main(["verify", "--root", str(self.root), "--no-git", "--strict"]), 1)

    def test_crlf_and_lf_hash_equal(self):
        p_lf = self.root / "lf.txt"
        p_crlf = self.root / "crlf.txt"
        p_lf.write_bytes(b"line1\nline2\n")
        p_crlf.write_bytes(b"line1\r\nline2\r\n")
        self.assertEqual(S.hash_file(p_lf), S.hash_file(p_crlf))

    def test_binary_not_normalized(self):
        p = self.root / "x.bin"
        p.write_bytes(b"a\r\nb\x00")
        raw = __import__("hashlib").sha256(p.read_bytes()).hexdigest()
        self.assertEqual(S.hash_file(p), raw)

    def test_exclude_prefix(self):
        text = self._gen(extra=["--exclude", "sub"])
        self.assertNotIn("sub/b.txt", text)

    def test_default_excludes_build_dirs(self):
        d = self.root / "windows" / "build"
        d.mkdir(parents=True)
        (d / "junk.txt").write_text("x", encoding="utf-8")
        text = self._gen()
        self.assertNotIn("windows/build/junk.txt", text)

    def test_release_dir_mode(self):
        rel = self.root / "_release"
        rel.mkdir()
        (rel / "app.apk").write_bytes(b"APKDATA")
        rc = S.main(["generate", "--root", str(self.root), "--release-dir", str(rel),
                     "--out", "SHA256SUMS.release.txt"])
        self.assertEqual(rc, 0)
        text = (self.root / "SHA256SUMS.release.txt").read_text(encoding="utf-8")
        self.assertIn("app.apk", text)
        self.assertNotIn("a.txt", text)


if __name__ == "__main__":
    unittest.main(verbosity=2)
