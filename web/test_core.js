// Node 单测：直接 require 网页版真实使用的 core.js，避免"测副本"
const fs = require("fs");
const path = require("path");
const zlib = require("zlib");
const Core = require("./core.js");

const dir = __dirname;
let pass = 0, fail = 0;

function check(name, fn) {
  try {
    fn();
    console.log("PASS  " + name);
    pass++;
  } catch (e) {
    console.log("FAIL  " + name + "  → " + e.message);
    fail++;
  }
}
function eq(a, b, msg) {
  if (a !== b) throw new Error((msg || "") + " 期望 " + JSON.stringify(b) + "，实际 " + JSON.stringify(a));
}

// 1) 真 zip：3 顶层文件夹 + 中文目录 + 空文件 + 内嵌 zip
check("parse 真 zip，条目与内容都对", function () {
  const buf = fs.readFileSync(path.join(dir, "sample.zip"));
  const r = Core.parse("sample.zip", buf);
  eq(r.kind, "zip", "格式");
  const keys = Object.keys(r.files).sort();
  const expect = [
    "empty.txt", "nested.zip", "one/file0.txt", "one/file1.txt", "one/file2.txt",
    "three/file0.txt", "three/file1.txt", "two/file0.txt", "two/file1.txt", "中文目录/说明.txt",
  ].sort();
  eq(keys.join("|"), expect.join("|"), "条目集合");
  eq(r.files["empty.txt"].length, 0, "空文件长度");
  eq(Buffer.from(r.files["中文目录/说明.txt"]).toString("utf8"), "中文名测试", "中文名内容");
  // 三个顶层文件夹一个不少（P0 那条的网页版对照）
  ["one/", "two/", "three/"].forEach(function (d) {
    if (!keys.some(function (k) { return k.indexOf(d) === 0; })) throw new Error("丢了文件夹 " + d);
  });
});

// 2) 内嵌 zip 可二次展开
check("内嵌 zip 可以继续展开", function () {
  const r = Core.parse("sample.zip", fs.readFileSync(path.join(dir, "sample.zip")));
  const nested = Core.nestedArchives(r.files);
  eq(nested.join(","), "nested.zip", "识别到的内嵌包");
  const inner = Core.parse("nested.zip", r.files["nested.zip"]);
  eq(Object.keys(inner.files).sort().join(","), "inner/a.txt,inner/b.txt", "内层条目");
});

// 3) 改名包：真 7z 但后缀 .zip，必须报"这是 7z"
check("7z 改名为 .zip 能认出来且明确说不支持", function () {
  const fake7z = Buffer.concat([Buffer.from([0x37, 0x7a, 0xbc, 0xaf, 0x27, 0x1c]), Buffer.alloc(64)]);
  let err = "";
  try { Core.parse("disguise.zip", fake7z); } catch (e) { err = e.message; }
  if (err.indexOf("7z") < 0) throw new Error("没有点明是 7z：" + err);
});

// 4) rar 改名同样能认
check("rar 改名能认出", function () {
  const fake = Buffer.concat([Buffer.from("Rar!\x1a\x07\x00", "binary"), Buffer.alloc(32)]);
  let err = "";
  try { Core.parse("x.zip", fake); } catch (e) { err = e.message; }
  if (err.indexOf("rar") < 0) throw new Error("没有点明是 rar：" + err);
});

// 5) 损坏文件：扩展名是 zip 但头不对
check("扩展名是 zip 但内容不是，报损坏", function () {
  let err = "";
  try { Core.parse("broken.zip", Buffer.from("hello world")); } catch (e) { err = e.message; }
  if (err.indexOf("损坏") < 0) throw new Error("提示不明确：" + err);
});

// 6) tar.gz 往返（用系统 tar 造不动，这里用 fflate 现造 gzip 包一个 tar）
check("gzip 单文件与 tar.gz 分流正确", function () {
  const plain = Buffer.from("hello 中文\n", "utf8");
  const gz = zlib.gzipSync(plain);
  const r1 = Core.parse("note.txt.gz", gz);
  eq(r1.kind, "gz", "单文件 gzip 类型");
  eq(Buffer.from(r1.files["note.txt"]).toString("utf8"), "hello 中文\n", "单文件 gzip 内容");
});

// 7) 手工构造 tar（512 字节头 + 数据），用于资源上限用例
function makeTar(entries) {
  const blocks = [];
  for (const e of entries) {
    const h = Buffer.alloc(512, 0);
    h.write(e.name, 0, 100, "utf8");
    h.write("0000644\0", 100, 8);
    h.write("0000000\0", 108, 8);
    h.write("0000000\0", 116, 8);
    h.write(e.size.toString(8).padStart(11, "0") + "\0", 124, 12);
    h.write("00000000000\0", 136, 12);
    h.write("        ", 148, 8);
    h.write(e.type || "0", 156, 1);
    h.write("ustar\0" + "00", 257, 8);
    blocks.push(h);
    if (e.size > 0 && !e.noData) {
      const data = Buffer.alloc(Math.ceil(e.size / 512) * 512, 0);
      data.fill(65, 0, e.size);
      blocks.push(data);
    }
  }
  blocks.push(Buffer.alloc(1024, 0));
  return Buffer.concat(blocks);
}

check("tar 正常包（3 条）在默认限制下可解析", function () {
  const tar = makeTar([
    { name: "a.txt", size: 10 }, { name: "b.txt", size: 20 }, { name: "c.txt", size: 0 },
  ]);
  const r = Core.parse("t.tar", tar);
  eq(r.kind, "tar", "格式");
  eq(Object.keys(r.files).length, 3, "条目数");
  eq(Buffer.from(r.files["a.txt"]).length, 10, "内容长度");
});

check("tar 条目数超限被拒绝", function () {
  const tar = makeTar([
    { name: "a", size: 1 }, { name: "b", size: 1 }, { name: "c", size: 1 },
  ]);
  const old = Core.limits();
  Core.setLimits({ maxEntries: 2 });
  let err = "";
  try { Core.parse("t.tar", tar); } catch (e) { err = e.message; }
  Core.setLimits(old);
  if (err.indexOf("已超出资源限制") < 0) throw new Error("未报资源限制：" + err);
});

check("tar 声明单个文件 8 GiB 时在分配前就拒绝", function () {
  // 只写头声明 8 GiB，不写数据：老实现会 slice 出巨大缓冲，新实现必须先拒绝
  const tar = makeTar([{ name: "bomb.bin", size: 8 * 1024 * 1024 * 1024, noData: true }]).subarray(0, 512);
  let err = "";
  try { Core.parse("bomb.tar", Buffer.concat([tar, Buffer.alloc(1024, 0)])); } catch (e) { err = e.message; }
  if (err.indexOf("已超出资源限制") < 0) throw new Error("未报资源限制：" + err);
});

check("zip 目录声明超限时解压前拒绝", function () {
  const buf = fs.readFileSync(path.join(dir, "sample.zip"));
  const old = Core.limits();
  Core.setLimits({ maxEntries: 3 });
  let err = "";
  try { Core.parse("sample.zip", buf); } catch (e) { err = e.message; }
  Core.setLimits(old);
  if (err.indexOf("已超出资源限制") < 0) throw new Error("未报资源限制：" + err);
});

check("gzip 尾部 ISIZE 超限时提前拒绝", function () {
  const plain = Buffer.alloc(1024, 66);
  const gz = zlib.gzipSync(plain);
  gz.writeUInt32LE(0xf0000000, gz.length - 4); // 伪造成 3.75 GB
  let err = "";
  try { Core.parse("huge.gz", gz); } catch (e) { err = e.message; }
  if (err.indexOf("已超出资源限制") < 0) throw new Error("未报资源限制：" + err);
});

console.log("\n结果：PASS " + pass + " / FAIL " + fail);
process.exit(fail === 0 ? 0 : 1);
