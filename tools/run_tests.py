# -*- coding: utf-8 -*-
"""
统一测试入口（第六轮 P6）

一条命令跑完本机所有可跑的测试集合，输出统一汇总，任一失败退出码非 0。
CI 用的是同一批命令，避免"本地绿/CI 红"和"只编译没测试"。

    python tools/run_tests.py                # Windows(Python) + Web(JS) + 完整性
    python tools/run_tests.py --android      # 额外跑 Android JVM 单测（需要 JDK + Android SDK + gradle）
    python tools/run_tests.py --skip-integrity

注意：Android 单测在**含中文的路径**下会因 JVM 类路径解码问题报 ClassNotFoundException；
这是环境限制，不是代码问题（CI 在 ASCII 路径下运行）。脚本检测到非 ASCII 路径时会提示。
"""
from __future__ import annotations

import argparse
import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PY = sys.executable


def run(name: str, cmd, cwd=None, shell=False):
    print(f"\n=== {name} ===")
    print("$ " + " ".join(cmd) if isinstance(cmd, list) else "$ " + str(cmd))
    r = subprocess.run(cmd, cwd=str(cwd or ROOT), shell=shell)
    ok = r.returncode == 0
    print(f"--- {name}: {'PASS' if ok else 'FAIL'} (exit={r.returncode})")
    return ok


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--android", action="store_true", help="同时跑 Android JVM 单测")
    ap.add_argument("--gradle", default=os.environ.get("GRADLE_BIN", "gradle"),
                    help="gradle 可执行文件（默认取 PATH 里的 gradle）")
    ap.add_argument("--skip-integrity", action="store_true")
    args = ap.parse_args(argv)

    results = []

    results.append(run("Windows 端测试（tar 安全 + 分卷）",
                       [PY, "-m", "unittest", "discover", "-s", "windows/tests", "-t", ".", "-v"]))
    results.append(run("工具测试（SHA256SUMS）",
                       [PY, "-m", "unittest", "discover", "-s", "tools/tests", "-t", ".", "-v"]))
    results.append(run("Web 核心逻辑", ["node", "web/test_core.js"]))
    results.append(run("Web-WASM 探针", ["node", "web-wasm/test_probe.js"]))

    if not args.skip_integrity:
        results.append(run("SHA256SUMS 校验", [PY, "tools/sha256sums.py", "verify", "--strict"]))

    if args.android:
        if any(ord(ch) > 127 for ch in str(ROOT)):
            print("\n[提示] 仓库路径含非 ASCII 字符，Android 单测的测试类可能加载失败；"
                  "请在纯 ASCII 路径下重跑或依赖 CI。")
        results.append(run("Android JVM 单测",
                           [args.gradle, ":app:testDebugUnitTest", "--no-daemon"],
                           cwd=ROOT / "android" / "source"))

    total, passed = len(results), sum(1 for r in results if r)
    print("\n" + "=" * 60)
    print(f"汇总：{passed}/{total} 通过")
    print("=" * 60)
    return 0 if passed == total else 1


if __name__ == "__main__":
    sys.exit(main())
