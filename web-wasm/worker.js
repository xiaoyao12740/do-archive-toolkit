/*
 * do压缩包 · 网页版 WASM 解压 worker
 *
 * 这里跑的是 7-Zip 24.09 官方源码编译出的 7zz（WebAssembly），
 * 所以网页版能真解 zip / 7z / rar / tar / gz / xz / bz2 / cab / iso，
 * 而不只是"识别一下然后让你去装客户端"。
 *
 * 两个设计取舍：
 * 1) 跑在 worker 里 —— 解大包时主线程不假死，界面还能转圈。
 * 2) 每解一层新开一个 7zz 实例 —— 7z 出错会走 exit()，复用实例状态不可靠；
 *    实例化只要几十毫秒，稳比省更值。
 */
importScripts("./probe.js");
importScripts("./vendor/7zz.umd.js");

var wasmBin = null;

function human(n) {
  if (n < 1024) return n + " B";
  if (n < 1048576) return (n / 1024).toFixed(1) + " KB";
  if (n < 1073741824) return (n / 1048576).toFixed(2) + " MB";
  return (n / 1073741824).toFixed(2) + " GB";
}

async function getWasm() {
  if (!wasmBin) {
    var r = await fetch("./vendor/7zz.wasm");
    if (!r.ok) throw new Error("wasm 加载失败：" + r.status);
    wasmBin = await r.arrayBuffer();
  }
  return wasmBin;
}

function walk(mod, dir, base, out) {
  var names;
  try {
    names = mod.FS.readdir(dir);
  } catch (e) {
    return;
  }
  for (var i = 0; i < names.length; i++) {
    var nm = names[i];
    if (nm === "." || nm === "..") continue;
    var p = dir + "/" + nm;
    var st;
    try {
      st = mod.FS.stat(p);
    } catch (e) {
      continue;
    }
    if (mod.FS.isDir(st.mode)) walk(mod, p, base + nm + "/", out);
    else out.push({ abs: p, path: base + nm, size: st.size });
  }
}

var FATAL = [
  "Wrong password",
  "Data Error",
  "Headers Error",
  "Can not open encrypted archive",
  "Cannot open the file as archive",
  "Can not open the file as archive",
  "Unsupported Method"
];

/* 解一层（单密码）：输入一卷或多卷 → 输出条目（含内容）。 */
async function extractLayerOnce(volumes, password) {
  var logs = [];
  var bin = await getWasm();
  var mod = await self.SevenZip({
    wasmBinary: bin,
    print: function () {},
    printErr: function (s) {
      logs.push(String(s));
    },
    noExitRuntime: true
  });

  try {
    mod.FS.mkdir("/w");
  } catch (e) {}
  try {
    mod.FS.mkdir("/w/in");
  } catch (e) {}
  try {
    mod.FS.mkdir("/w/out");
  } catch (e) {}

  var mainPath = "";
  for (var v = 0; v < volumes.length; v++) {
    var safe = String(volumes[v].name || "vol.bin")
      .replace(/[^\w.\-\u4e00-\u9fa5]/g, "_")
      .slice(-90);
    var p = "/w/in/" + safe;
    mod.FS.writeFile(p, volumes[v].data);
    if (v === 0) mainPath = p;
  }

  var args = ["x", mainPath, "-o/w/out", "-y", "-bso0", "-bsp0", "-bd"];
  if (password) args.push("-p" + password);

  var thrown = null;
  try {
    mod.callMain(args);
  } catch (e) {
    thrown = e;
  }

  var entries = [];
  walk(mod, "/w/out", "", entries);

  var errText = logs.join("\n");
  var fatal = "";
  for (var i = 0; i < FATAL.length; i++) {
    if (errText.indexOf(FATAL[i]) >= 0) {
      fatal = FATAL[i];
      break;
    }
  }

  if (!entries.length) {
    var why = "解不开（7z 没解出任何文件）";
    if (/Wrong password|Can not open encrypted|encrypted archive/i.test(errText)) {
      why = "这一层带密码，密码不对或没输入。在上面的密码框填正确密码再试";
    } else if (/Can not open|Cannot open/i.test(errText)) {
      why = "文件头不是有效压缩包，可能已损坏或被截断";
    } else if (/Unsupported Method/i.test(errText)) {
      why = "用了 7-Zip 也不支持的压缩算法";
    } else if (!errText && thrown) {
      // -mhe=on 的 7z 在不给密码时一句日志都不吐，只会 exit
      why = "解不开：这一层很可能带密码（连文件名都加密了），在上面的密码框输入密码再试";
    } else if (thrown && thrown.status) {
      why = "7zz 退出码 " + thrown.status + "，常见于包体损坏";
    }
    return { ok: false, reason: why, entries: [], raw: errText.slice(0, 800) };
  }
  if (fatal) {
    return {
      ok: false,
      reason: "这一层没解完（" + fatal + "）。常见原因是密码不对、分卷缺片或包体损坏",
      entries: entries,
      partial: true,
      raw: errText.slice(0, 800)
    };
  }

  var out = [];
  for (var k = 0; k < entries.length; k++) {
    var data;
    try {
      data = mod.FS.readFile(entries[k].abs);
    } catch (e) {
      continue;
    }
    out.push({ path: entries[k].path, data: data });
  }
  return { ok: true, entries: out };
}

/*
 * 解一层（密码池）：跟客户端 PASSWORD_LIST 一个思路 ——
 * 用户给几个就按顺序挨个试，命中即停；一旦确认不是密码问题（文件坏了 / 算法不支持）
 * 就不再白试，避免"20 个密码 × 5 层"把浏览器拖死。
 */
async function extractLayer(volumes, pool) {
  // 先不带密码试一次：没密码的包占绝大多数，也避免"给无密码包套了个假密码"的误报
  var r0 = await extractLayerOnce(volumes, "");
  if (r0.ok) {
    r0.pwdIndex = -1;
    r0.pwd = "";
    return r0;
  }
  // 确认不是密码问题（文件坏了 / 算法不支持）就别白试一遍池子
  if (!/密码|password|encrypted/i.test(r0.reason || "")) return r0;

  var list = pool && pool.length ? pool : [];
  var last = r0;
  for (var i = 0; i < list.length; i++) {
    if (!list[i]) continue;
    var r = await extractLayerOnce(volumes, list[i]);
    if (r.ok) {
      r.pwdIndex = i;
      r.pwd = list[i];
      return r;
    }
    last = r;
    if (!/密码|password|encrypted/i.test(r.reason || "")) break;
  }
  return last;
}

function maskPwd(p) {
  if (!p) return "";
  if (p.length <= 2) return "**";
  return p[0] + "***" + p[p.length - 1];
}

/* 递归钻套娃：只有当"解出来的全是压缩包"时才继续，跟客户端判定一致 */
async function drill(volumes, name, password, ctx) {  if (ctx.depth >= ctx.maxDepth) {
    ctx.log("已到 " + ctx.maxDepth + " 层上限，剩下的内层包原样留给你");
    return [];
  }
  var mainSize = volumes[0] ? volumes[0].data.length : 0;
  ctx.log(
    "第 " + (ctx.depth + 1) + " 层：" + name + "（" + human(mainSize) +
      (volumes.length > 1 ? "，+ " + (volumes.length - 1) + " 个分卷" : "") + "）"
  );

  var r = await extractLayer(volumes, password);
  if (r.ok && r.pwd) {
    ctx.log("  ↳ 用密码池里的第 " + (r.pwdIndex + 1) + " 个密码（" + maskPwd(r.pwd) + "）解开");
    ctx.hitPwd = maskPwd(r.pwd);
  }
  if (!r.ok) {
    if (!ctx.fail.value) ctx.fail.value = r.reason;
    if (r.partial && r.entries.length) {
      // 缺卷/损坏时 7z 会吐一堆 0 字节残片，别拿去糊弄用户
      var salvaged = r.entries.filter(function (e) {
        return e.data && e.data.length > 0;
      });
      if (salvaged.length) {
        ctx.log("  ↳ 只解出 " + salvaged.length + " 个完整文件，先把这些交给你");
        return salvaged.map(function (e) {
          return { path: e.path, data: e.data };
        });
      }
    }
    return [];
  }

  var inner = [];
  var plain = [];
  for (var i = 0; i < r.entries.length; i++) {
    var e = r.entries[i];
    var base = e.path.split("/").pop();
    if (Probe.isArchive(base)) inner.push(e);
    else plain.push(e);
  }

  if (inner.length && plain.length === 0) {
    ctx.log("  ↳ 这一层全是压缩包（" + inner.length + " 个），继续往下钻");
    var acc = [];
    for (var j = 0; j < inner.length; j++) {
      var a = inner[j];
      var shortName = a.path.split("/").pop();
      var prefix = shortName.replace(/\.[^.]+$/, "");
      if (a.data.length > ctx.perFileLimit) {
        ctx.log("  ↳ " + a.path + " 超过单层上限，不再下钻");
        acc.push({ path: a.path, data: a.data });
        continue;
      }
      var sub = await drill([{ name: shortName, data: a.data }], shortName, password, {
        log: ctx.log,
        depth: ctx.depth + 1,
        maxDepth: ctx.maxDepth,
        perFileLimit: ctx.perFileLimit,
        fail: ctx.fail
      });
      if (sub.length) {
        for (var m = 0; m < sub.length; m++) {
          acc.push({ path: prefix + "/" + sub[m].path, data: sub[m].data });
        }
      } else {
        acc.push({ path: a.path, data: a.data });
      }
    }
    return acc;
  }

  return plain.concat(inner);
}

self.onmessage = async function (ev) {
  var d = ev.data || {};
  var log = function (t) {
    self.postMessage({ type: "log", text: t });
  };
  try {
    if (d.type === "ping") {
      await getWasm();
      self.postMessage({ type: "ready" });
      return;
    }
    if (d.type !== "extract") return;

    var totalLimit = 400 * 1024 * 1024; // 解压后总量上限，防浏览器 OOM
    var pool = (d.passwords || []).filter(function (x) {
      return typeof x === "string";
    });
    if (pool.length > 20) pool = pool.slice(0, 20);
    var ctx = {
      depth: 0,
      maxDepth: 5,
      perFileLimit: totalLimit,
      fail: { value: "" },
      hitPwd: "",
      log: log
    };
    if (pool.length > 1) log("密码池里 " + pool.length + " 个密码，会按顺序试");

    log("载入 7-Zip 引擎…");
    await getWasm();
    log("引擎就绪，开始解压（全程在本机内存里，不上传）");

    var volumes = [];
    var raw = d.files && d.files.length ? d.files : [{ name: d.name, bytes: d.bytes }];
    for (var vi = 0; vi < raw.length; vi++) {
      volumes.push({ name: raw[vi].name, data: new Uint8Array(raw[vi].bytes) });
    }

    // 分卷前置检查：只给了 part2/part3 这种续卷，7z 只会捞回残片，
    // 与其给用户一个残缺结果，不如直接说清缺哪一卷。
    var pm = /\.part(\d+)\.(rar|7z|zip)$/i.exec(d.name || "");
    if (pm && +pm[1] > 1 && volumes.length === 1) {
      self.postMessage({
        type: "fail",
        reason: "你给的是第 " + pm[1] + " 卷，缺前面的卷。把 " + d.name.replace(/\.part\d+\./i, ".part1.") + " 一起选进来才能完整解开"
      });
      return;
    }

    var files = await drill(volumes, d.name, pool, ctx);

    var total = 0;
    var i;
    for (i = 0; i < files.length; i++) total += files[i].data.length;
    if (total > totalLimit) {
      self.postMessage({
        type: "fail",
        reason: "解压后约 " + human(total) + "，超过网页版上限 " + human(totalLimit) + "，请用客户端处理"
      });
      return;
    }
    if (!files.length) {
      self.postMessage({ type: "fail", reason: ctx.fail.value || "没解出任何文件" });
      return;
    }

    var transfer = [];
    var list = [];
    for (i = 0; i < files.length; i++) {
      transfer.push(files[i].data.buffer);
      list.push({ path: files[i].path, size: files[i].data.length, buf: files[i].data.buffer });
    }
    self.postMessage(
      { type: "done", files: list, total: total, warning: ctx.fail.value || "", hitPwd: ctx.hitPwd || "" },
      transfer
    );
  } catch (e) {
    self.postMessage({ type: "fail", reason: String((e && e.message) || e) });
  }
};
