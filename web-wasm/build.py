/*
 * 把 7zz（7-Zip 24.09 的 WASM 构建）从 node_modules 同步到 vendor/，并做基础自检。
 * 用法：
 *   npm i 7z-wasm@1.2.0
 *   python build.py
 *   python build.py --check      # 只校验，不拷贝
 */
import argparse
import hashlib
import pathlib
import shutil
import sys

HERE = pathlib.Path(__file__).parent
VENDOR = HERE / "vendor"
NODE_MODULES = [HERE / "node_modules" / "7z-wasm"]

REQUIRED = ["index.html", "app.js", "worker.js", "probe.js", "_headers"]
VENDORED = {
    "7zz.umd.js": "7zz.umd.js",
    "7zz.wasm": "7zz.wasm",
    "License.txt": "7-Zip-License.txt",
    "unRarLicense.txt": "unRar-License.txt",
}


def sha256(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def find_pkg():
    for p in NODE_MODULES:
        if (p / "7zz.wasm").exists():
            return p
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="只校验，不拷贝")
    args = ap.parse_args()

    VENDOR.mkdir(exist_ok=True)
    pkg = find_pkg()

    if not args.check:
        if not pkg:
            print("找不到 7z-wasm 包，先跑：npm i 7z-wasm@1.2.0")
            return 2
        for src, dst in VENDORED.items():
            s = pkg / src
            d = VENDOR / dst
            if s.exists():
                shutil.copyfile(s, d)
                print("同步 %-20s -> %s" % (src, dst))
        fflate = HERE.parent / "web" / "_fflate.js"
        if fflate.exists():
            shutil.copyfile(fflate, VENDOR / "_fflate.js")
            print("同步 _fflate.js（沿用主网页版那份）")

    ok = True
    for name in REQUIRED:
        p = HERE / name
        if not p.exists():
            print("缺文件：%s" % name)
            ok = False
    for name in ["7zz.umd.js", "7zz.wasm", "_fflate.js"]:
        p = VENDOR / name
        if not p.exists():
            print("缺依赖：vendor/%s" % name)
            ok = False
        else:
            size = p.stat().st_size
            if name == "7zz.wasm" and size < 1_000_000:
                print("7zz.wasm 只有 %d 字节，明显不对" % size)
                ok = False
            print("%-28s %9d B  sha256=%s" % ("vendor/" + name, size, sha256(p)[:16]))

    if not ok:
        print("\n自检失败")
        return 1

    print("\n自检通过。部署：wrangler pages deploy . --project-name=do-archive-web")
    return 0


if __name__ == "__main__":
    sys.exit(main())
