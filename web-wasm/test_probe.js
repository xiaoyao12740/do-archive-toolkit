/*
 * 体积探测（7z l -slt）的 Node 侧自检
 * 网页版靠这一步在解压前算出"解压后总量"，所以多条目 / 25000 条目 / 加密包三种情况都要对。
 *
 * 样本路径规则和 test_wasm.js 一致：
 *   1) 命令行：node test_probe.js <vendor目录> <样本目录>
 *   2) 环境变量：DO_VENDOR / DO_SAMPLES
 *   3) 默认：./vendor、./samples（先跑 node make_samples.js）
 * 缺样本只 SKIP，不算失败。
 */
const fs = require("fs");
const path = require("path");

const vendorDir = process.argv[2] || process.env.DO_VENDOR || path.join(__dirname, "vendor");
const sampleDir = process.argv[3] || process.env.DO_SAMPLES || path.join(__dirname, "samples");

const wasmPath = path.join(vendorDir, "7zz.wasm");
if (!fs.existsSync(wasmPath)) {
  console.error("找不到 " + wasmPath);
  console.error("先把引擎同步到 vendor/：\n  npm i 7z-wasm@1.2.0\n  python build.py");
  process.exit(2);
}

const SevenZip = require(path.join(vendorDir, "7zz.umd.js"));
const wasmFile = fs.readFileSync(wasmPath);
const wasmBinary = wasmFile.buffer.slice(wasmFile.byteOffset, wasmFile.byteOffset + wasmFile.byteLength);

/** 跟 worker.js 的 probeSize 同一套解析：逐条累加 `Size = N` */
async function probe(file, password) {
  const out = [];
  const m = await SevenZip({
    wasmBinary,
    print: (s) => out.push(String(s)),
    printErr: () => {},
    noExitRuntime: true,
  });
  try { m.FS.mkdir("/w"); } catch (e) {}
  try { m.FS.mkdir("/w/in"); } catch (e) {}
  const p = "/w/in/" + path.basename(file);
  m.FS.writeFile(p, new Uint8Array(fs.readFileSync(file)));

  const args = ["l", p, "-slt", "-bsp0"]; // 别加 -bso0：列表结果要走 stdout
  if (password) args.push("-p" + password);
  try { m.callMain(args); } catch (e) {}

  const text = out.join("\n");
  const re = /^Size = (\d+)$/gm;
  let mm, total = 0, count = 0;
  while ((mm = re.exec(text))) { total += +mm[1]; count++; }
  return { total, count };
}

const S = (n) => path.join(sampleDir, n);
const has = (p) => !!p && fs.existsSync(p);

let pass = 0, skip = 0, fail = 0;
function check(name, got, want) {
  const ok = JSON.stringify(got) === JSON.stringify(want);
  console.log((ok ? "  PASS  " : "  FAIL  ") + name + "  " + JSON.stringify(got));
  ok ? pass++ : fail++;
}
function skipIt(name, why) {
  skip++;
  console.log("  SKIP  " + name + (why ? "  （" + why + "）" : ""));
}

(async () => {
  console.log("vendor=" + vendorDir + "  samples=" + sampleDir);

  if (has(S("multidir.zip"))) {
    const r = await probe(S("multidir.zip"), "");
    // 条目数取决于打包器是否记目录项（7z 记、python zipfile 不记），所以只要求"至少 16 个文件条目"
    check("multidir.zip 探测到 ≥16 个条目", r.count >= 16, true);
    check("multidir.zip 解压后总量 > 0", r.total > 0, true);
  } else {
    skipIt("multidir.zip", "缺 " + S("multidir.zip"));
  }

  if (has(S("lvl2.7z"))) {
    const noPw = await probe(S("lvl2.7z"), "");
    check("lvl2.7z 不给密码 → 读不到目录（0 条目）", noPw.count, 0);
    const ok = await probe(S("lvl2.7z"), "abc123");
    check("lvl2.7z 给 abc123 → 能读到目录（≥1 条目）", ok.count >= 1, true);
  } else {
    skipIt("lvl2.7z（-mhe=on）", "缺 " + S("lvl2.7z"));
  }

  {
    const ext = has(S("extreme.7z")) ? S("extreme.7z") : path.join(sampleDir, "..", "extreme.7z");
    if (has(ext)) {
      const r = await probe(ext, "");
      check("extreme.7z 25000 条目、25000 B", [r.count, r.total], [25000, 25000]);
    } else {
      skipIt("extreme.7z", "缺 " + S("extreme.7z"));
    }
  }

  console.log("\n结果：PASS " + pass + " / SKIP " + skip + " / FAIL " + fail);
  if (skip) {
    console.log("说明：SKIP 只代表缺样本，不是失败。生成默认样本：node make_samples.js");
  }
  process.exitCode = fail ? 1 : 0;
})();
