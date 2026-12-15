# -*- coding: utf-8 -*-
"""
Windows 端分卷压缩包回归测试（对应安全审计 P1-2 / 第六轮 P3）

真实样本由 7-Zip 现场切分生成（不伪造），覆盖：
  1. 正常分卷（7z / zip 两种）—— 目录可读 + 数据可测
  2. 缺中间分卷 —— 必须在删源之前就被拦住
  3. 截断末尾分卷 —— 必须判失败
  4. 中间分卷数据损坏但目录仍可读 —— 证明"只用 7z l 不算验证"
  5. 开启删除源文件时，校验失败必须保留全部源文件

运行：
    D:\\python313\\python.exe -m unittest discover -s windows/tests -v

RAR 分卷：仓库内没有 rar.exe，无法合法生成，见报告中的 NOT TESTED 登记。
"""
import os
import random
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]   # windows/
sys.path.insert(0, str(ROOT))
import do_extract  # noqa: E402

SZ = do_extract.SEVEN_ZIP
VOL = "256k"          # 每片 256 KiB
DATA = 1024 * 1024     # 1 MiB 随机数据 → 5 片左右


def _make_payload(dirpath):
    p = Path(dirpath) / "big.bin"
    rnd = random.Random(20261215)
    p.write_bytes(bytes(rnd.getrandbits(8) for _ in range(DATA)))
    return p


def _make_volumes(dirpath, fmt):
    payload = _make_payload(dirpath)
    arc = Path(dirpath) / ("arc." + ("7z" if fmt == "7z" else "zip"))
    cmd = [SZ, "a", "-v" + VOL, "-mx1"]
    if fmt == "zip":
        cmd.append("-tzip")
    cmd += [str(arc), str(payload)]
    r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                       stdin=subprocess.DEVNULL)
    assert r.returncode == 0, r.stderr.decode("utf-8", "ignore")
    parts = sorted(Path(dirpath).glob(arc.name + ".*"))
    assert len(parts) >= 3, [p.name for p in parts]
    return parts


@unittest.skipUnless(SZ and Path(SZ).exists(), "需要 windows/tools/7-Zip/7z.exe")
class VolumeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.base = Path(self.tmp.name)
        self._del_backup = do_extract.DELETE_AFTER
        self._pwd_backup = list(do_extract.PASSWORD_LIST)
        do_extract.PASSWORD_LIST.clear()

    def tearDown(self):
        do_extract.DELETE_AFTER = self._del_backup
        do_extract.PASSWORD_LIST[:] = self._pwd_backup
        self.tmp.cleanup()

    # ---------- 1. 正常分卷 ----------
    def _normal(self, fmt):
        d = self.base / fmt
        d.mkdir()
        parts = _make_volumes(d, fmt)
        ok, detail = do_extract.verify_volume_set(parts[0])
        self.assertTrue(ok, f"{fmt} 正常分卷应通过，实际：{detail}")
        self.assertIn(str(len(parts)), detail)
        return d, parts

    def test_normal_7z_volumes(self):
        self._normal("7z")

    def test_normal_zip_volumes(self):
        self._normal("zip")

    # ---------- 2. 缺中间分卷 ----------
    def test_missing_middle_volume(self):
        d = self.base / "miss"
        d.mkdir()
        parts = _make_volumes(d, "7z")
        parts[1].unlink()                     # 删第 2 片
        ok, detail = do_extract.verify_volume_set(parts[0])
        self.assertFalse(ok, "缺中间分卷必须判失败")
        self.assertIn("不连续", detail)

    def test_missing_last_volume(self):
        d = self.base / "misslast"
        d.mkdir()
        parts = _make_volumes(d, "7z")
        parts[-1].unlink()
        ok, detail = do_extract.verify_volume_set(parts[0])
        self.assertFalse(ok, "缺末尾分卷必须判失败")

    # ---------- 3. 截断末尾分卷 ----------
    def test_truncated_last_volume(self):
        d = self.base / "trunc"
        d.mkdir()
        parts = _make_volumes(d, "7z")
        last = parts[-1]
        raw = last.read_bytes()
        last.write_bytes(raw[: max(1, len(raw) // 3)])
        ok, detail = do_extract.verify_volume_set(parts[0])
        self.assertFalse(ok, "截断末尾分卷必须判失败")

    # ---------- 4. 中间片数据损坏但目录仍可读 ----------
    def test_corrupted_middle_volume_list_ok_but_test_fails(self):
        d = self.base / "corrupt"
        d.mkdir()
        parts = _make_volumes(d, "7z")
        mid = parts[len(parts) // 2]
        raw = bytearray(mid.read_bytes())
        for i in range(0, len(raw), 97):      # 均匀打坏数据区
            raw[i] ^= 0xFF
        mid.write_bytes(bytes(raw))

        list_ok, list_detail = do_extract.verify_archive(parts[0])
        test_ok, test_detail = do_extract.verify_archive_full(parts[0])
        vol_ok, vol_detail = do_extract.verify_volume_set(parts[0])

        self.assertTrue(list_ok, f"目录仍应可读（说明 l 不足以验证数据）：{list_detail}")
        self.assertFalse(test_ok, "数据已损坏，7z t 必须判失败")
        self.assertFalse(vol_ok, f"分卷集合校验必须判失败：{vol_detail}")

    # ---------- 5. 校验失败必须保留源文件 ----------
    def test_del_after_keeps_sources_on_failure(self):
        d = self.base / "keep"
        d.mkdir()
        parts = _make_volumes(d, "7z")
        mid = parts[len(parts) // 2]
        raw = bytearray(mid.read_bytes())
        for i in range(0, len(raw), 97):
            raw[i] ^= 0xFF
        mid.write_bytes(bytes(raw))

        do_extract.DELETE_AFTER = True
        results, status = do_extract.process_one(parts[0])
        self.assertNotEqual(status, do_extract.STATUS_SUCCESS, "损坏分卷不得报成功")
        self.assertEqual(results, [])
        for p in parts:
            self.assertTrue(p.exists(), f"校验失败时源分卷必须保留：{p.name}")

    def test_del_after_normal_path_would_remove(self):
        """对照组：正常分卷解压成功后才允许删源（证明删除逻辑本身是对的）"""
        d = self.base / "delok"
        d.mkdir()
        parts = _make_volumes(d, "7z")
        do_extract.DELETE_AFTER = True
        ok, detail = do_extract.verify_volume_set(parts[0])
        self.assertTrue(ok, detail)
        results, status = do_extract.process_one(parts[0])
        self.assertEqual(status, do_extract.STATUS_SUCCESS, "正常分卷应解压成功")
        self.assertTrue(results)
        self.assertFalse(any(p.exists() for p in parts), "成功后源分卷应被删除")


if __name__ == "__main__":
    unittest.main(verbosity=2)
