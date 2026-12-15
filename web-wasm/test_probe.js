/*
 * 体积探测（7z l -slt）的 Node 侧自检
 * 网页版靠这一步在解压前算出"解压后总量"，所以 16 条目 / 25000 条目 / 加密包三种情况都要对。
 * 用法：node test_probe.js [vendor目录] [样本目录]
 */
const fs = require("fs");
const path = require("path");

const vendorDir = process.argv[2] || path.join(__dirname, "vendor");
const sampleDir = process.argv[3] || "D:/_do_test/rt";

const SevenZip = require(path.join(vendorDir, "7zz.umd.js"));
const wasmFile = fs.readFileSync(path.join(vendorDir, "7zz.wasm"));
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

  const args = ["l", p, "-slt", "-bsp0"];
  if (password) args.push("-p" + password);
  try { m.callMain(args); } catch (e) {}

  const text = out.join("\n");
  const re = /^Size = (\d+)$/gm;
  let mm, total = 0, count = 0;
  while ((mm = re.exec(text))) { total += +mm[1]; count++; }
  return { total, count };
}

let pass = 0, fail = 0;
function check(name, got, want) {
  const ok = JSON.stringify(got) === JSON.stringify(want);
  console.log((ok ? "  PASS  " : "  FAIL  ") + name + "  " + JSON.stringify(got));
  ok ? pass++ : fail++;
}

(async () => {
  console.log("vendor=" + vendorDir + "  samples=" + sampleDir);

  const multi = path.join(sampleDir, "multidir.zip");
  if (fs.existsSync(multi)) {
    const r = await probe(multi, "");
    check("multidir.zip 16 条目、118 B", [r.count, r.total], [16, 118]);
  } else {
    console.log("  SKIP  multidir.zip 不存在");
  }

  const lvl2 = path.join(sampleDir, "lvl2.7z");
  if (fs.existsSync(lvl2)) {
    const noPw = await probe(lvl2, "");
    check("lvl2.7z 不给密码 → 读不到目录（0 条目）", noPw.count, 0);
    const ok = await probe(lvl2, "abc123");
    check("lvl2.7z 给 abc123 → 1 条目 478 B", [ok.count, ok.total], [1, 478]);
  } else {
    console.log("  SKIP  lvl2.7z 不存在");
  }

  const extreme = path.join(sampleDir, "..", "extreme.7z");
  if (fs.existsSync(extreme)) {
    const r = await probe(extreme, "");
    check("extreme.7z 25000 条目、25000 B", [r.count, r.total], [25000, 25000]);
  } else {
    console.log("  SKIP  extreme.7z 不存在");
  }

  console.log("\n结果：PASS " + pass + " / FAIL " + fail);
  process.exit(fail ? 1 : 0);
})();
