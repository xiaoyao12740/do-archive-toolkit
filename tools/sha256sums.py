# -*- coding: utf-8 -*-
"""
SHA256SUMS 生成 / 校验工具（第六轮 P7）

设计要点（都是踩过的坑）：
1. **不把清单自身纳入校验**：生成与校验都硬排除 SHA256SUMS.txt / *.sums，否则每次生成都会自我失效。
2. **跨平台换行**：Git 在 Windows 上可能把文本文件 checkout 成 CRLF，直接哈希原始字节会让
   "同一提交在两台机器上哈希不同"。这里对文本文件（前 8 KiB 无 NUL 字节）先做 CRLF→LF
   归一化再哈希；二进制文件按原始字节哈希。清单本身始终以 LF 写入。
3. **路径统一正斜杠**：清单里不出现反斜杠，避免 Windows 生成的清单在 Linux 上对不上。
4. **排除构建产物 / 临时文件**：见 DEFAULT_EXCLUDES，可用 --exclude 追加。
5. **只证明完整性，不证明来源**：清单能被篡改者一起改掉，它不能替代签名 / 发布校验。

用法：
    python tools/sha256sums.py generate            # 写 ./SHA256SUMS.txt（仓库完整性清单）
    python tools/sha256sums.py verify              # 校验，失败退出码 1
    python tools/sha256sums.py verify --strict     # 额外把"清单外的新文件"也算失败
    python tools/sha256sums.py generate --release-dir _release --out SHA256SUMS.release.txt
"""
from __future__ import annotations

import argparse
import hashlib
import os
import subprocess
import sys
from pathlib import Path

DEFAULT_MANIFEST = "SHA256SUMS.txt"

# 目录前缀（相对仓库根，统一正斜杠）
DEFAULT_EXCLUDE_DIRS = (
    ".git/",
    "node_modules/",
    "windows/build/",
    "windows/dist/",
    "android/source/build/",
    "android/source/.gradle/",
    "android/source/app/build/",
    "_release/",
    "__pycache__/",
    ".gradle/",
    "web-wasm/samples/",
)

# 文件名 / 后缀
DEFAULT_EXCLUDE_NAMES = (DEFAULT_MANIFEST, "SHA256SUMS.release.txt")
DEFAULT_EXCLUDE_SUFFIXES = (".pyc", ".log", ".part")

TEXT_PROBE = 8192


def _is_text(path: Path) -> bool:
    try:
        with open(path, "rb") as f:
            head = f.read(TEXT_PROBE)
    except OSError:
        return False
    return b"\x00" not in head


def hash_file(path: Path, normalize_newlines: bool = True) -> str:
    """算 SHA-256；文本文件先归一化换行，保证跨平台一致。"""
    h = hashlib.sha256()
    text = normalize_newlines and _is_text(path)
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            if text:
                chunk = chunk.replace(b"\r\n", b"\n")
            h.update(chunk)
    return h.hexdigest()


def _norm(p: str) -> str:
    return p.replace("\\", "/")


def default_excluded(rel: str, manifest_name: str) -> bool:
    rel = _norm(rel)
    if rel == manifest_name:
        return True
    for d in DEFAULT_EXCLUDE_DIRS:
        if rel.startswith(d):
            return True
    base = rel.rsplit("/", 1)[-1]
    if base in DEFAULT_EXCLUDE_NAMES:
        return True
    return rel.lower().endswith(DEFAULT_EXCLUDE_SUFFIXES)


def git_tracked_files(root: Path):
    """优先用 git 的跟踪清单（天然排除构建产物与未跟踪文件）；失败返回 None。"""
    try:
        r = subprocess.run(["git", "ls-files", "-z"], cwd=str(root),
                           stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        if r.returncode != 0:
            return None
        names = [n for n in r.stdout.decode("utf-8", "surrogateescape").split("\0") if n]
        return names or None
    except Exception:
        return None


def walk_files(root: Path):
    out = []
    for p in root.rglob("*"):
        if p.is_file():
            out.append(_norm(str(p.relative_to(root))))
    return out


def collect(root: Path, use_git: bool = True, extra_excludes=(), manifest_name=DEFAULT_MANIFEST):
    names = git_tracked_files(root) if use_git else None
    if names is None:
        names = walk_files(root)
    extra = tuple(_norm(e) for e in extra_excludes)
    picked = []
    for n in names:
        rel = _norm(n)
        if default_excluded(rel, manifest_name):
            continue
        if any(rel.startswith(e) or rel == e for e in extra):
            continue
        if (root / rel).is_file():
            picked.append(rel)
    return sorted(set(picked))


def build_manifest(root: Path, use_git=True, extra_excludes=(), manifest_name=DEFAULT_MANIFEST):
    lines = []
    for rel in collect(root, use_git, extra_excludes, manifest_name):
        lines.append(f"{hash_file(root / rel)}  {rel}")
    return "\n".join(lines) + ("\n" if lines else "")


def parse_manifest(text: str):
    """返回 [(sha, rel)]；容忍 `hash *path`（GNU 二进制模式）与空行/注释。"""
    out = []
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split(None, 1)
        if len(parts) != 2:
            continue
        sha, rel = parts
        rel = rel[1:] if rel.startswith("*") else rel
        out.append((sha.lower(), _norm(rel)))
    return out


def verify(root: Path, manifest: Path, strict=False, use_git=True):
    """返回 (ok, 报告行列表, 统计)"""
    if not manifest.is_file():
        return False, [f"清单不存在：{manifest}"], {}
    entries = parse_manifest(manifest.read_text(encoding="utf-8"))
    if not entries:
        return False, ["清单为空或格式不正确"], {}
    bad, missing, okn = [], [], 0
    for sha, rel in entries:
        p = root / rel
        if not p.is_file():
            missing.append(rel)
            continue
        got = hash_file(p)
        if got == sha:
            okn += 1
        else:
            bad.append(rel)
    listed = {r for _, r in entries}
    extra = [r for r in collect(root, use_git, (), manifest.name) if r not in listed] if strict else []
    stats = {"total": len(entries), "ok": okn, "mismatch": len(bad),
             "missing": len(missing), "extra": len(extra)}
    lines = [f"清单 {manifest.name}：{len(entries)} 条，通过 {okn}，不匹配 {len(bad)}，缺失 {len(missing)}"
             + (f"，清单外新增 {len(extra)}" if strict else "")]
    lines += [f"  ✘ 不匹配：{r}" for r in bad]
    lines += [f"  ✘ 缺失：{r}" for r in missing]
    lines += [f"  ✘ 未登记：{r}" for r in extra]
    ok = not bad and not missing and not extra
    return ok, lines, stats


def write_manifest(root: Path, out: Path, text: str):
    out.parent.mkdir(parents=True, exist_ok=True)
    # 始终 LF，避免 Windows 生成 CRLF 后与 Linux 校验结果打架
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def main(argv=None):
    ap = argparse.ArgumentParser(description="SHA256SUMS 生成 / 校验")
    ap.add_argument("action", choices=["generate", "verify"])
    ap.add_argument("--root", default=".", help="仓库根目录（默认当前目录）")
    ap.add_argument("--out", default=DEFAULT_MANIFEST, help="清单路径（相对 root）")
    ap.add_argument("--exclude", action="append", default=[], help="额外排除的路径前缀，可重复")
    ap.add_argument("--no-git", action="store_true", help="不用 git ls-files，直接遍历目录")
    ap.add_argument("--strict", action="store_true", help="verify 时把清单外新增文件也算失败")
    ap.add_argument("--release-dir", default=None,
                    help="对发布目录做清单（目录内全部文件，忽略默认排除规则）")
    args = ap.parse_args(argv)

    root = Path(args.root).resolve()
    out = (root / args.out) if not Path(args.out).is_absolute() else Path(args.out)

    if args.action == "generate":
        if args.release_dir:
            rel_root = Path(args.release_dir)
            if not rel_root.is_absolute():
                rel_root = root / rel_root
            if not rel_root.is_dir():
                print(f"发布目录不存在：{rel_root}", file=sys.stderr)
                return 2
            lines = []
            for p in sorted(rel_root.rglob("*")):
                if p.is_file() and p.name != out.name:
                    lines.append(f"{hash_file(p)}  {_norm(str(p.relative_to(rel_root)))}")
            text = "\n".join(lines) + ("\n" if lines else "")
        else:
            text = build_manifest(root, not args.no_git, args.exclude, out.name)
        write_manifest(root, out, text)
        n = text.count("\n")
        print(f"已写入 {out}（{n} 条，换行 LF，路径正斜杠）")
        return 0

    ok, lines, _stats = verify(root, out, args.strict, not args.no_git)
    for line in lines:
        print(line)
    print("结果：" + ("PASS" if ok else "FAIL"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
