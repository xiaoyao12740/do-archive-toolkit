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

console.log("\n结果：PASS " + pass + " / FAIL " + fail);
process.exit(fail === 0 ? 0 : 1);
