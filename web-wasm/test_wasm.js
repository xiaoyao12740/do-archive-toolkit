/*
 * 网页版 WASM 引擎的 Node 侧自检
 * 直接跑 7zz.wasm，验证：普通 zip / 加密 7z / 改名伪装 / 极端条目数 / rar 分卷 / 缺卷残片
 *
 * 样本从哪来（优先级从高到低）：
 *   1) 命令行参数：node test_wasm.js <vendor目录> <样本目录> <rar分卷目录>
 *   2) 环境变量：  DO_VENDOR / DO_SAMPLES / DO_RAR_SAMPLES
 *   3) 默认值：    ./vendor、./samples（样本先跑 node make_samples.js 生成）
 *
 * 缺样本只 SKIP、不算失败，所以新 clone 的仓库直接跑也不会一片红；
 * 但 rar 分卷样本没法用 7-Zip 造（它只读不写 rar），要测就自备并用 DO_RAR_SAMPLES 指过来。
 */
const fs = require("fs");
const path = require("path");

const vendorDir = process.argv[2] || process.env.DO_VENDOR || path.join(__dirname, "vendor");
const sampleDir = process.argv[3] || process.env.DO_SAMPLES || path.join(__dirname, "samples");
const rarDir = process.argv[4] || process.env.DO_RAR_SAMPLES || "";

const wasmPath = path.join(vendorDir, "7zz.wasm");
if (!fs.existsSync(wasmPath)) {
  console.error("找不到 " + wasmPath);
  console.error("先把引擎同步到 vendor/：");
  console.error("  npm i 7z-wasm@1.2.0");
  console.error("  python build.py");
  process.exit(2);
}

const SevenZip = require(path.join(vendorDir, "7zz.umd.js"));

// Node 的 Buffer.buffer 是整块内存池，必须按偏移切出来，否则喂进去的是别人的字节
const wasmFile = fs.readFileSync(wasmPath);
const wasmBinary = wasmFile.buffer.slice(wasmFile.byteOffset, wasmFile.byteOffset + wasmFile.byteLength);

function human(n) {
  if (n < 1024) return n + " B";
  if (n < 1048576) return (n / 1024).toFixed(1) + " KB";
  return (n / 1048576).toFixed(2) + " MB";
}

function walk(m, dir, base, out) {
  let names;
  try {
    names = m.FS.readdir(dir);
  } catch (e) {
    return;
  }
  for (const nm of names) {
    if (nm === "." || nm === "..") continue;
    const p = dir + "/" + nm;
    const st = m.FS.stat(p);
    if (m.FS.isDir(st.mode)) walk(m, p, base + nm + "/", out);
    else out.push({ abs: p, path: base + nm, size: st.size });
  }
}

/** vols: [{name, data}]，第一个是主卷 */
async function extract(vols, password) {
  const logs = [];
  const m = await SevenZip({
    wasmBinary,
    print: () => {},
    printErr: (s) => logs.push(String(s)),
    noExitRuntime: true
  });
  try {
    m.FS.mkdir("/w");
  } catch (e) {}
  try {
    m.FS.mkdir("/w/in");
  } catch (e) {}
  try {
    m.FS.mkdir("/w/out");
  } catch (e) {}

  let mainPath = "";
  vols.forEach((v, i) => {
    const p = "/w/in/" + v.name.replace(/[^\w.\-\u4e00-\u9fa5]/g, "_");
    m.FS.writeFile(p, new Uint8Array(v.data));
    if (i === 0) mainPath = p;
  });

  const args = ["x", mainPath, "-o/w/out", "-y", "-bso0", "-bsp0", "-bd"];
  if (password) args.push("-p" + password);
  let thrown = null;
  try {
    m.callMain(args);
  } catch (e) {
    thrown = e;
  }
  const entries = [];
  walk(m, "/w/out", "", entries);
  const out = [];
  for (const e of entries) out.push({ path: e.path, size: e.size, data: m.FS.readFile(e.abs) });
  return { entries: out, logs: logs.join("\n"), thrown: thrown ? String(thrown.status || thrown) : "" };
}

const one = (file, name) => [{ name: name || path.basename(file), data: fs.readFileSync(file) }];
const S = (n) => path.join(sampleDir, n);
const has = (p) => !!p && fs.existsSync(p);

(async () => {
  let pass = 0,
    skip = 0,
    fail = 0;
  const check = (ok, label, extra) => {
    if (ok) {
      pass++;
      console.log("  PASS  " + label + (extra ? "  " + extra : ""));
    } else {
      fail++;
      console.log("  FAIL  " + label + (extra ? "  " + extra : ""));
    }
  };
  const skipIt = (label, why) => {
    skip++;
    console.log("  SKIP  " + label + (why ? "  （" + why + "）" : ""));
  };

  console.log("vendor=" + vendorDir + "  samples=" + sampleDir + (rarDir ? "  rar=" + rarDir : "  rar=（未指定）"));

  // 1. 普通多文件夹 zip
  if (has(S("multidir.zip"))) {
    const r = await extract(one(S("multidir.zip")));
    check(r.entries.length === 16, "multidir.zip 解出 16 个文件", "实际 " + r.entries.length);
    const dirs = new Set(r.entries.map((e) => e.path.split("/")[0]).filter((x) => x));
    check(dirs.size === 3, "三个顶层目录都在（one/two/three）", [...dirs].join(","));
  } else {
    skipIt("multidir.zip（16 文件 / 3 目录）", "缺 " + S("multidir.zip"));
  }

  // 2. 加密 7z（-mhe=on，连文件名一起加密）
  if (has(S("lvl2.7z"))) {
    const buf = fs.readFileSync(S("lvl2.7z"));
    const bad = await extract([{ name: "lvl2.7z", data: buf }], "wrongpass");
    check(bad.entries.length === 0, "错密码一个文件都不吐", "解出 " + bad.entries.length);
    const none = await extract([{ name: "lvl2.7z", data: buf }]);
    check(none.entries.length === 0, "不输密码同样解不开");
    const good = await extract([{ name: "lvl2.7z", data: buf }], "abc123");
    check(good.entries.length >= 1, "正确密码解开（文件名也是加密的）", "解出 " + good.entries.length + " 项");
  } else {
    skipIt("lvl2.7z（-pabc123 -mhe=on）", "缺 " + S("lvl2.7z"));
  }

  // 3. 后缀伪装
  {
    if (has(S("disguise.zip"))) {
      const a = await extract(one(S("disguise.zip")));
      check(a.entries.length === 1, "disguise.zip（真身 7z）被当 7z 解开", "解出 " + a.entries.length);
    } else {
      skipIt("disguise.zip（真身 7z 改后缀）", "缺 " + S("disguise.zip"));
    }
    if (has(S("photo.jpg"))) {
      const b = await extract(one(S("photo.jpg")));
      check(b.entries.length === 16, "photo.jpg（真身 zip）被解开", "解出 " + b.entries.length);
    } else {
      skipIt("photo.jpg（真身 zip 改后缀）", "缺 " + S("photo.jpg"));
    }
  }

  // 4. 极端 7z（25000 个 1 字节条目）—— 安卓端会拒，网页版必须能过
  {
    const ext = has(S("extreme.7z")) ? S("extreme.7z") : path.join(sampleDir, "..", "extreme.7z");
    if (has(ext)) {
      const t0 = Date.now();
      const r = await extract(one(ext));
      const dt = Date.now() - t0;
      check(r.entries.length === 25000, "extreme.7z 25000 条目全解出", dt + " ms");
    } else {
      skipIt("extreme.7z（25000 个 1 字节条目）", "缺 " + S("extreme.7z"));
    }
  }

  // 5. rar5 分卷三卷一起解（7-Zip 不产生 rar，样本得自备）
  if (rarDir && has(path.join(rarDir, "rar5_plain.part1.rar"))) {
    const vols = ["part1", "part2", "part3"].map((p) => {
      const f = path.join(rarDir, "rar5_plain." + p + ".rar");
      return { name: path.basename(f), data: fs.readFileSync(f) };
    });
    const r = await extract(vols);
    const bytes = r.entries.reduce((a, b) => a + b.size, 0);
    check(r.entries.length > 0, "rar5 三卷一起解出内容", r.entries.length + " 项 / " + human(bytes));
    if (r.entries.length) console.log("       条目：" + r.entries.map((e) => e.path).join(", ").slice(0, 160));
  } else {
    skipIt("rar5 三卷一起解", rarDir ? "缺 rar5_plain.part1.rar" : "未指定 DO_RAR_SAMPLES");
  }

  // 6. 只给 part2（缺第一卷）：7z 只能捞回残片且明确报缺卷，界面据此拦下
  if (rarDir && has(path.join(rarDir, "rar5_plain.part2.rar"))) {
    const f = path.join(rarDir, "rar5_plain.part2.rar");
    const r = await extract([{ name: "rar5_plain.part2.rar", data: fs.readFileSync(f) }]);
    check(/Missing volume/i.test(r.logs), "只给 part2 时 7z 明确报 Missing volume", "日志 " + r.logs.split("\n").filter(Boolean).length + " 行");
    const full = await extract([{ name: "rar5_plain.part2.rar", data: fs.readFileSync(f) }]);
    const good = full.entries.filter((e) => e.data && e.data.length > 0).length;
    check(good < 4, "残片能被过滤掉（完整应有 4 个）", "捞回 " + good + " 个完整文件");
  } else {
    skipIt("只给 part2 的缺卷提示", rarDir ? "缺 rar5_plain.part2.rar" : "未指定 DO_RAR_SAMPLES");
  }

  console.log("\n结果：PASS " + pass + " / SKIP " + skip + " / FAIL " + fail);
  if (skip) {
    console.log("说明：SKIP 只代表缺样本，不是失败。");
    console.log("  生成默认样本：node make_samples.js");
    console.log("  用自己的样本：DO_SAMPLES=<目录> node test_wasm.js（rar 分卷另用 DO_RAR_SAMPLES=<目录>）");
    console.log("  rar 分卷样本要自备：7-Zip 只读 rar，不能生成。");
  }
  process.exitCode = fail ? 1 : 0;
})().catch((e) => {
  console.error("崩溃：" + (e && e.stack ? e.stack : e));
  process.exitCode = 2;
});
