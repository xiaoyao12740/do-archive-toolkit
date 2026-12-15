"""把 fflate 与 core.js 内联进单文件 index.html，并顺手做语法自检。

产物：web/index.html（单文件，双击即可用，无外部依赖、无 CDN）
"""
import io, re, subprocess, sys, os

base = os.path.dirname(os.path.abspath(__file__))
tpl = io.open(os.path.join(base, "_app.html"), encoding="utf-8").read()
lib = io.open(os.path.join(base, "_fflate.js"), encoding="utf-8").read()
core = io.open(os.path.join(base, "core.js"), encoding="utf-8").read()

for name, src in (("fflate", lib), ("core", core)):
    if "</script" in src.lower():
        print("ERR: %s 里含 </script，无法内联" % name)
        sys.exit(1)

for ph in ("/*__FFLATE__*/", "/*__CORE__*/"):
    if ph not in tpl:
        print("ERR: 模板缺少占位符 " + ph)
        sys.exit(1)

out = tpl.replace("/*__FFLATE__*/", lib).replace("/*__CORE__*/", core)
path = os.path.join(base, "index.html")
io.open(path, "w", encoding="utf-8", newline="\n").write(out)

# 语法自检：抽出每个内联 <script>，交给 node --check
node = os.environ.get("NODE_BIN") or "node"
scripts = re.findall(r"<script>(.*?)</script>", out, re.S)
print("内联脚本段数:", len(scripts))
ok = True
for i, s in enumerate(scripts):
    tmp = os.path.join(base, "_chk%d.js" % i)
    io.open(tmp, "w", encoding="utf-8", newline="\n").write(s)
    try:
        r = subprocess.run([node, "--check", tmp], capture_output=True, text=True, timeout=120)
    except FileNotFoundError:
        print("（没有 node，跳过语法自检）")
        os.remove(tmp)
        break
    finally:
        if os.path.exists(tmp):
            os.remove(tmp)
    if r.returncode != 0:
        ok = False
        print("语法错误 段%d: %s" % (i, r.stderr.strip()[:500]))

print("index.html:", len(out.encode("utf-8")), "bytes")
print("语法自检:", "通过" if ok else "失败")

# 同步一份到 docs/web/，供 GitHub Pages 直接托管（Pages 只支持 root 或 /docs）
import shutil
pub = os.path.join(base, "..", "docs", "web")
os.makedirs(pub, exist_ok=True)
shutil.copyfile(path, os.path.join(pub, "index.html"))
sample = os.path.join(base, "sample.zip")
if os.path.exists(sample):
    shutil.copyfile(sample, os.path.join(pub, "sample.zip"))
print("已同步到 docs/web/")

sys.exit(0 if ok else 1)
