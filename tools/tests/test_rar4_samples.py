# -*- coding: utf-8 -*-
"""
RAR4 恶意样本回归测试（第六轮 P2）

样本由 tools/make_rar4_samples.py 现场生成（纯标准库，可复现，不依赖 WinRAR）。
这里验证两件事：
  1. 生成出来的样本结构合法（marker / 主头 / 文件头 CRC 正确），不是"随便写点字节"
  2. 恶意样本里确实带着穿越 / 绝对路径成员名（否则测试等于自欺欺人）

真机行为（是否被拒、是否零残留）在 Android 实机上验证，见审计报告；
本文件只保证"样本是真的，且可重复生成"。
"""
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import make_rar4_samples as R  # noqa: E402

SZ = ROOT / "windows" / "tools" / "7-Zip" / "7z.exe"


def blocks(blob: bytes):
    """解析 RAR4 块序列，返回 [(type, flags, size, body)]；结构损坏抛 ValueError。"""
    out, off = [], 7  # 跳过 7 字节 marker
    if not blob.startswith(R.MARKER):
        raise ValueError("缺少 RAR4 marker")
    while off + 7 <= len(blob):
        crc, typ, flags, size = struct.unpack("<HBHH", blob[off:off + 7])
        if size < 7 or off + size > len(blob):
            raise ValueError(f"块长度非法 type={typ:#x} size={size}")
        head = blob[off + 2:off + size]
        if crc != (zlib.crc32(head) & 0xFFFF):
            raise ValueError(f"块头 CRC 不正确 type={typ:#x}")
        out.append((typ, flags, size, blob[off + 7:off + size]))
        if typ == R.H_TYPE_END:
            break
        # 文件块后面紧跟 PACK_SIZE 字节数据，必须跳过去才能找到下一块
        data_len = 0
        if typ == R.H_TYPE_FILE:
            data_len = struct.unpack("<I", blob[off + 7:off + 11])[0]
        off += size + data_len
    return out


class Rar4SampleTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        R.main(str(self.dir))

    def tearDown(self):
        self.tmp.cleanup()

    def test_normal_sample_is_structurally_valid(self):
        blob = (self.dir / "rar4_normal.rar").read_bytes()
        bl = blocks(blob)
        self.assertEqual(bl[0][0], R.H_TYPE_MAIN)
        types = [b[0] for b in bl]
        self.assertIn(R.H_TYPE_FILE, types)
        # 文件名在文件头里，紧跟 32 字节固定部分
        body = [b for b in bl if b[0] == R.H_TYPE_FILE][0][3]
        name_size = struct.unpack("<H", body[23:25])[0]
        self.assertEqual(body[25:25 + name_size].decode("utf-8"), "hello.txt")

    def test_traversal_name_present(self):
        blob = (self.dir / "rar4_traversal.rar").read_bytes()
        body = [b for b in blocks(blob) if b[0] == R.H_TYPE_FILE][0][3]
        n = struct.unpack("<H", body[23:25])[0]
        self.assertEqual(body[25:25 + n].decode("utf-8"), "../../evil_traversal.txt")

    def test_absolute_and_backslash_names_present(self):
        blob = (self.dir / "rar4_abs.rar").read_bytes()
        names = []
        for typ, _f, _s, body in blocks(blob):
            if typ == R.H_TYPE_FILE:
                n = struct.unpack("<H", body[23:25])[0]
                names.append(body[25:25 + n].decode("utf-8"))
        self.assertIn("C:\\Windows\\evil_abs.txt", names)
        self.assertIn("..\\..\\evil_backslash.txt", names)

    def test_truncated_sample_declares_more_than_delivered(self):
        blob = (self.dir / "rar4_truncated.rar").read_bytes()
        body = [b for b in blocks(blob) if b[0] == R.H_TYPE_FILE][0][3]
        pack, unp = struct.unpack("<II", body[0:8])
        self.assertEqual(pack, 16)
        self.assertEqual(unp, 4096)

    def test_marker_only_has_no_file_block(self):
        blob = (self.dir / "rar4_marker_only.rar").read_bytes()
        self.assertEqual(blob, R.MARKER)
        self.assertEqual(blocks(blob), [])

    @unittest.skipUnless(SZ.exists(), "需要 windows/tools/7-Zip/7z.exe")
    def test_7zip_recognizes_generated_rar4(self):
        r = subprocess.run([str(SZ), "l", str(self.dir / "rar4_normal.rar")],
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                           stdin=subprocess.DEVNULL)
        out = r.stdout.decode("utf-8", "ignore")
        self.assertEqual(r.returncode, 0, out)
        self.assertIn("Type = Rar", out)
        self.assertIn("hello.txt", out)


if __name__ == "__main__":
    unittest.main(verbosity=2)
