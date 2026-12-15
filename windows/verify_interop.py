#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
互通验证：自家产出的包，必须能被"别人家的工具"独立打开。

验证方式（不使用我们自己写的解压代码）：
  - zip      → Python 标准库 zipfile
  - tar      → Python 标准库 tarfile
  - zip / 7z / tar → 7-Zip 命令行（外部独立实现）

比对内容：文件相对路径集合 + 每个文件内容的 SHA-256。
任何一项不一致 → 退出码 1（CI 直接红）。

用法：
    python verify_interop.py            # 默认临时目录，跑完即清理
    python verify_interop.py --keep     # 保留临时目录便于排查
"""

import hashlib
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
CLI = HERE / "do_extract.py"
BUNDLED_7Z = HERE / "tools" / "7-Zip" / "7z.exe"

# CI（windows-latest）与部分英文环境的控制台是 cp1252，打印中文会 UnicodeEncodeError。
# 统一 UTF-8 输出，不可编码字符降级，绝不让打印把验证脚本打断。
for _stream in (sys.stdout, sys.stderr):
    try:
        _stream.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass


def find_7z():
    if BUNDLED_7Z.is_file():
        return BUNDLED_7Z
    for p in (r"C:\Program Files\7-Zip\7z.exe", r"C:\Program Files (x86)\7-Zip\7z.exe"):
        if Path(p).is_file():
            return Path(p)
    exe = shutil.which("7z")
    return Path(exe) if exe else None


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def snapshot(root: Path) -> dict:
    """相对路径 → 内容哈希（目录不参与比对）"""
    out = {}
    for p in sorted(root.rglob("*")):
        if p.is_file():
            out[p.relative_to(root).as_posix()] = sha256(p)
    return out


def build_sample(src: Path) -> dict:
    """造一批有代表性的样本：中文名、子目录、空文件、大一点的文件、随机二进制"""
    (src / "文档" / "子目录").mkdir(parents=True, exist_ok=True)
    (src / "空目录").mkdir(parents=True, exist_ok=True)

    (src / "readme.txt").write_text("do压缩包 互通验证\n" * 50, encoding="utf-8")
    (src / "empty.bin").write_bytes(b"")
    (src / "文档" / "中文文件名.txt").write_text("中文内容测试 ✅ emoji 也要能过\n", encoding="utf-8")
    (src / "文档" / "子目录" / "深层文件.txt").write_text("inner\n" * 20, encoding="utf-8")

    import random
    random.seed(20251215)
    (src / "random.bin").write_bytes(bytes(random.getrandbits(8) for _ in range(300_000)))
    # 可压缩的大文件：全零 2MB，检验分块写入
    (src / "zeros.bin").write_bytes(b"\0" * (2 << 20))

    for i in range(20):
        (src / "文档" / "子目录" / f"n{i:02d}.txt").write_text(f"#{i}\n", encoding="utf-8")
    return snapshot(src)


def run(cmd, **kw):
    r = subprocess.run([str(c) for c in cmd], capture_output=True, text=True,
                       encoding="utf-8", errors="replace", **kw)
    return r.returncode, (r.stdout or "") + (r.stderr or "")


def strip_root(snap: dict) -> dict:
    """压缩目录时包内会带上被压目录名作为顶层，比对前统一剥掉这一层"""
    roots = {k.split("/", 1)[0] for k in snap if "/" in k}
    top_files = {k for k in snap if "/" not in k}
    if len(roots) == 1 and not top_files:
        root = next(iter(roots))
        prefix = root + "/"
        return {k[len(prefix):]: v for k, v in snap.items() if k.startswith(prefix)}
    return snap


def check(label: str, expect: dict, actual: dict, problems: list):
    actual = strip_root(actual)
    if expect == actual:
        print(f"  [OK]   {label}：{len(expect)} 个文件，哈希全部一致")
        return
    only_expect = sorted(set(expect) - set(actual))
    only_actual = sorted(set(actual) - set(expect))
    diff = sorted(k for k in set(expect) & set(actual) if expect[k] != actual[k])
    problems.append(f"{label}: 缺 {len(only_expect)} / 多 {len(only_actual)} / 内容不同 {len(diff)}")
    print(f"  [FAIL] {label}")
    if only_expect:
        print(f"         缺失: {only_expect[:5]}")
    if only_actual:
        print(f"         多出: {only_actual[:5]}")
    if diff:
        print(f"         内容不一致: {diff[:5]}")


def main() -> int:
    keep = "--keep" in sys.argv
    seven_zip = find_7z()
    if seven_zip is None:
        print("找不到 7-Zip，无法做独立验证（把 7z.exe 放回 tools/7-Zip/ 再试）")
        return 1

    tmp = Path(tempfile.mkdtemp(prefix="dointerop_"))
    src = tmp / "src"
    src.mkdir()
    expect = build_sample(src)
    print(f"样本：{len(expect)} 个文件，位于 {src}")

    problems = []
    print(f"\n[1/3] 用本工具压缩（{seven_zip.name} 作为后端）")
    outs = {}
    for fmt in ("zip", "7z", "tar"):
        out = tmp / f"pkg.{fmt}"
        code, log = run([sys.executable, CLI, "c", src, "-o", out, "-f", fmt])
        if code != 0 or not out.is_file():
            print(f"  [FAIL] 压缩 {fmt} 失败：{log.strip()[-300:]}")
            problems.append(f"compress {fmt}")
            continue
        outs[fmt] = out
        print(f"  [OK]   {out.name}  {out.stat().st_size / 1024:.1f} KB")

    print("\n[2/3] 外部 7-Zip 独立解压")
    for fmt, out in outs.items():
        dst = tmp / f"7z_{fmt}"
        dst.mkdir()
        code, log = run([seven_zip, "x", out, f"-o{dst}", "-y"])
        if code != 0:
            print(f"  [FAIL] 7-Zip 打不开 {out.name}：{log.strip()[-300:]}")
            problems.append(f"7z {fmt}")
            continue
        check(f"7-Zip ← {out.name}", expect, snapshot(dst), problems)

    print("\n[3/3] Python 标准库独立解压")
    if "zip" in outs:
        dst = tmp / "py_zip"
        dst.mkdir()
        try:
            with zipfile.ZipFile(outs["zip"]) as z:
                z.extractall(dst)
            check("zipfile ← pkg.zip", expect, snapshot(dst), problems)
        except Exception as e:
            print(f"  [FAIL] zipfile 打不开：{e}")
            problems.append("zipfile")
    if "tar" in outs:
        dst = tmp / "py_tar"
        dst.mkdir()
        try:
            with tarfile.open(outs["tar"]) as t:
                try:
                    t.extractall(dst, filter="data")   # 3.12+ 明确过滤；旧版本会忽略该参数
                except TypeError:
                    t.extractall(dst)
            check("tarfile ← pkg.tar", expect, snapshot(dst), problems)
        except Exception as e:
            print(f"  [FAIL] tarfile 打不开：{e}")
            problems.append("tarfile")

    print("\n" + "=" * 52)
    if problems:
        print(f"互通验证失败：{len(problems)} 项")
        for p in problems:
            print("  - " + p)
        print(f"临时目录保留：{tmp}")
        return 1
    print("互通验证通过：自家产物可被 7-Zip / Python 标准库原样打开")
    if keep:
        print(f"临时目录：{tmp}")
    else:
        shutil.rmtree(tmp, ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
