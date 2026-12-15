/*
 * 生成网页版（web-wasm）自测样本 —— 不依赖系统的 7-Zip，全部用 vendor 里的 7zz.wasm 现场打包。
 *
 * 用法：
 *   node make_samples.js                    # 输出到 ./samples
 *   node make_samples.js ./vendor ./samples # 指定 vendor / 输出目录
 *
 * 产出（和 test_wasm.js、test_probe.js 里的断言一一对应）：
 *   multidir.zip   one(8) / two(5) / three(3) 共 16 个文件的普通包
 *   lvl3.zip       最内层小包
 *   lvl2.7z        -pabc123 -mhe=on（连文件名一起加密）
 *   lvl1.zip       套着 lvl2.7z 的外层包
 *   disguise.zip   真身是 7z、后缀改成 .zip
 *   photo.jpg      真身是 zip、后缀改成 .jpg（16 条目）
 *   extreme.7z     25000 个 1 字节条目（安卓端会拒，网页版必须能过）
 *   note.txt       明文，给"不是压缩包"的用例
 *
 * 注意：**rar / rar5 分卷样本没法用 7-Zip 造**（7-Zip 只读不写 rar）。
 * rar 相关用例会自动 SKIP；要跑它们，自备 rar 分卷后用 DO_RAR_SAMPLES=<目录> 指过去。
 */
const fs = require("fs");
const path = require("path");

const vendorDir = process.argv[2] || path.join(__dirname, "vendor");
const outDir = process.argv[3] || path.join(__dirname, "samples");

const SevenZip = require(path.join(vendorDir, "7zz.umd.js"));
const wasmFile = fs.readFileSync(path.join(vendorDir, "7zz.wasm"));
const wasmBinary = wasmFile.buffer.slice(wasmFile.byteOffset, wasmFile.byteOffset + wasmFile.byteLength);

/** 每次打包开一个新实例：7zz 一旦 exit() 就不能复用，和 worker.js 的取舍一致 */
async function withZip(fn) {
  const logs = [];
  const m = await SevenZip({
    wasmBinary,
    print: (s) => logs.push(String(s)),
    printErr: (s) => logs.push(String(s)),
    noExitRuntime: true,
  });
  for (const d of ["/w", "/w/in", "/w/out", "/w/src"]) {
    try { m.FS.mkdir(d); } catch (e) {}
  }
  try {
    return await fn(m, logs);
  } finally {
    void logs;
  }
}

function emit(name, data) {
  fs.mkdirSync(outDir, { recursive: true });
  fs.writeFileSync(path.join(outDir, name), data);
  console.log("  " + name.padEnd(14) + String(data.length).padStart(9) + " B");
  return data;
}

/** 在实例里打一个包，返回它的字节 */
function pack(m, outName, type, sources, cwd, extra) {
  const args = ["a", "/w/out/" + outName].concat(sources, ["-t" + type, "-bso0", "-bsp0", "-bd"], extra || []);
  if (cwd) m.FS.chdir(cwd);
  try { m.callMain(args); } catch (e) {}
  return m.FS.readFile("/w/out/" + outName);
}

/** 建 16 个文件的多目录树 */
function buildMultidir(m, base) {
  m.FS.mkdir(base);
  const spec = { one: 8, two: 5, three: 3 };
  for (const dir of Object.keys(spec)) {
    m.FS.mkdir(base + "/" + dir);
    for (let i = 0; i < spec[dir]; i++) {
      m.FS.writeFile(base + "/" + dir + "/file" + i + ".txt", "f" + i + "\n");
    }
  }
}

(async () => {
  console.log("vendor=" + vendorDir);
  console.log("输出目录=" + outDir);

  // 1) multidir.zip —— 16 文件 / 3 个顶层目录
  const multiBytes = await withZip((m) => {
    buildMultidir(m, "/w/src/multidir");
    return pack(m, "multidir.zip", "zip", ["one", "two", "three"], "/w/src/multidir");
  });
  emit("multidir.zip", multiBytes);

  // 2) lvl3.zip —— 最内层
  const lvl3Bytes = await withZip((m) => {
    m.FS.mkdir("/w/src/l3");
    m.FS.writeFile("/w/src/l3/a.txt", "A\n");
    m.FS.writeFile("/w/src/l3/b.txt", "B\n");
    return pack(m, "lvl3.zip", "zip", ["a.txt", "b.txt"], "/w/src/l3");
  });
  emit("lvl3.zip", lvl3Bytes);

  // 3) lvl2.7z —— 加密文件名（-mhe=on），密码 abc123
  const lvl2Bytes = await withZip((m) => {
    m.FS.writeFile("/w/src/lvl3.zip", new Uint8Array(lvl3Bytes));
    return pack(m, "lvl2.7z", "7z", ["lvl3.zip"], "/w/src", ["-pabc123", "-mhe=on"]);
  });
  emit("lvl2.7z", lvl2Bytes);

  // 4) lvl1.zip —— 套着加密 7z
  emit(
    "lvl1.zip",
    await withZip((m) => {
      m.FS.writeFile("/w/src/lvl2.7z", new Uint8Array(lvl2Bytes));
      return pack(m, "lvl1.zip", "zip", ["lvl2.7z"], "/w/src");
    })
  );

  // 5) disguise.zip —— 真身 7z、后缀 .zip
  emit(
    "disguise.zip",
    await withZip((m) => {
      m.FS.writeFile("/w/src/note.txt", "not an archive, just text\n");
      return pack(m, "disguise.zip", "7z", ["note.txt"], "/w/src");
    })
  );

  // 6) photo.jpg —— 真身 zip、后缀 .jpg
  emit(
    "photo.jpg",
    await withZip((m) => {
      buildMultidir(m, "/w/src/multidir");
      return pack(m, "photo.jpg", "zip", ["one", "two", "three"], "/w/src/multidir");
    })
  );

  // 7) extreme.7z —— 25000 个 1 字节条目
  const t0 = Date.now();
  emit(
    "extreme.7z",
    await withZip((m) => {
      m.FS.mkdir("/w/src/many");
      for (let i = 0; i < 25000; i++) m.FS.writeFile("/w/src/many/f" + i, "x");
      return pack(m, "extreme.7z", "7z", ["."], "/w/src/many");
    })
  );
  console.log("        （25000 条目打包耗时 " + (Date.now() - t0) + " ms）");

  // 8) note.txt —— 明文
  emit("note.txt", Buffer.from("not an archive, just text\n", "utf8"));

  console.log("\n完成。接着跑：");
  console.log("  node test_wasm.js " + vendorDir + " " + outDir);
  console.log("  node test_probe.js " + vendorDir + " " + outDir);
  console.log("rar 分卷用例仍会 SKIP —— 7-Zip 不写 rar，需自备后用 DO_RAR_SAMPLES=<目录> 指定。");
})().catch((e) => {
  console.error("生成失败：" + (e && e.stack ? e.stack : e));
  process.exitCode = 1;
});
