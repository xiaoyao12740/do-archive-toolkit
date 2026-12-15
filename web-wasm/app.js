/*
 * do压缩包 · 网页版主线程
 *
 * 只做四件事：收文件、看一眼文件头、把字节丢给 worker、把结果摆成能点的表。
 * 解压本身全部在 worker 的 7zz（WASM）里跑，主线程不卡。
 *
 * 分卷：一次可以给多卷（part1/part2…、z01+zip、001/002…），也认「只拖了 part2」
 * 这种情况——会直接告诉你缺第几卷，而不是丢一句解压失败。
 */
(function () {
  "use strict";

  var $ = function (id) {
    return document.getElementById(id);
  };

  var el = {
    drop: $("drop"),
    file: $("file"),
    info: $("info"),
    meta: $("meta"),
    fakeNotice: $("fakeNotice"),
    pwd: $("pwd"),
    eye: $("eye"),
    addpwd: $("addpwd"),
    pwdHint: $("pwdHint"),
    go: $("go"),
    reset: $("reset"),
    progressCard: $("progressCard"),
    barFill: $("barFill"),
    log: $("log"),
    result: $("result")
  };

  var state = { name: "", bytes: null, files: null, volumes: [], busy: false };
  var MAX_BYTES = 600 * 1024 * 1024; // 与 worker 的 LIMIT_PACK 保持一致
  var worker = new Worker("./worker.js");

  function human(n) {
    if (n < 1024) return n + " B";
    if (n < 1048576) return (n / 1024).toFixed(1) + " KB";
    if (n < 1073741824) return (n / 1048576).toFixed(2) + " MB";
    return (n / 1073741824).toFixed(2) + " GB";
  }

  function logLine(t) {
    el.log.textContent += (el.log.textContent ? "\n" : "") + t;
    el.log.scrollTop = el.log.scrollHeight;
  }

  function setBar(p) {
    el.barFill.style.width = Math.max(0, Math.min(100, p)) + "%";
    el.barFill.style.background = "var(--purple)";
  }

  function msg(kind, text) {
    var d = document.createElement("div");
    d.className = "msg " + kind;
    d.textContent = text;
    return d;
  }

  /* ---------- 密码池 ---------- */

  function readPasswords() {
    return String(el.pwd.value || "")
      .split(/\r?\n/)
      .map(function (s) {
        return s.trim();
      })
      .filter(function (s) {
        return s.length > 0;
      });
  }

  function refreshPwdHint() {
    var n = readPasswords().length;
    if (!n) {
      el.pwdHint.innerHTML =
        "多个密码请 <b>回车换行</b>（<span class='kbd'>Enter</span>），一行一个；也可点「＋ 加一个」。会从第 1 个开始试，命中就停。";
    } else if (n === 1) {
      el.pwdHint.innerHTML = "已识别 <b>1 个</b>密码。要再加一个？按 <span class='kbd'>Enter</span> 换行接着写，或点「＋ 加一个」。";
    } else {
      el.pwdHint.innerHTML =
        "已识别 <b>" + n + " 个</b>密码（第 1 个 → 第 " + n + " 个依次试，命中就停）。";
    }
  }

  el.pwd.addEventListener("input", refreshPwdHint);

  // 明确教会"一行一个"：点一下就在末尾加一行，光标跟过去
  el.addpwd.addEventListener("click", function () {
    var v = el.pwd.value;
    if (v && !/\n$/.test(v)) v += "\n";
    el.pwd.value = v;
    el.pwd.focus();
    el.pwd.selectionStart = el.pwd.selectionEnd = v.length;
    refreshPwdHint();
  });

  var pwdVisible = false;
  el.eye.addEventListener("click", function () {
    pwdVisible = !pwdVisible;
    el.pwd.classList.toggle("mask", !pwdVisible);
    el.eye.textContent = pwdVisible ? "🙈 隐藏" : "👁 显示";
  });

  function save(name, u8) {
    var blob = new Blob([u8], { type: "application/octet-stream" });
    var url = URL.createObjectURL(blob);
    var a = document.createElement("a");
    a.href = url;
    a.download = name;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(function () {
      URL.revokeObjectURL(url);
    }, 5000);
  }

  /* ---------- 分卷识别 ---------- */

  function volInfo(name) {
    var m;
    if ((m = /^(.*)\.part(\d+)\.(rar|7z|zip)$/i.exec(name))) {
      return { key: m[1].toLowerCase(), idx: +m[2], ext: m[3].toLowerCase() };
    }
    if ((m = /^(.*)\.z(\d{2})$/i.exec(name))) {
      return { key: m[1].toLowerCase(), idx: 100 + +m[2], ext: "zip" };
    }
    if ((m = /^(.*)\.r(\d{2})$/i.exec(name))) {
      return { key: m[1].toLowerCase(), idx: 100 + +m[2], ext: "rar" };
    }
    if ((m = /^(.*)\.(\d{3})$/i.exec(name))) {
      return { key: m[1].toLowerCase(), idx: +m[2], ext: "" };
    }
    return null;
  }

  /* 从一堆文件里挑出一组（主卷 + 其余卷） */
  function pickGroup(list) {
    if (!list.length) return null;
    if (list.length === 1) return { main: list[0], vols: list };

    var infos = list.map(function (f) {
      return { f: f, v: volInfo(f.name) };
    });
    var first = null;
    for (var i = 0; i < infos.length; i++) {
      if (infos[i].v) {
        first = infos[i];
        break;
      }
    }
    if (!first) return { main: list[0], vols: [list[0]] };

    var key = first.v.key;
    var ext = first.v.ext;
    var group = infos
      .filter(function (x) {
        return x.v && x.v.key === key;
      })
      .sort(function (a, b) {
        return a.v.idx - b.v.idx;
      });

    var plainMain = null;
    for (var j = 0; j < infos.length; j++) {
      var x = infos[j];
      if (!x.v && x.f.name.toLowerCase() === (key + (ext ? "." + ext : "")).toLowerCase()) {
        plainMain = x.f;
        break;
      }
    }

    var vols = group.map(function (g) {
      return g.f;
    });
    if (plainMain) vols.unshift(plainMain);
    vols = vols.filter(function (f, idx) {
      return vols.indexOf(f) === idx;
    });
    return { main: plainMain || vols[0], vols: vols };
  }

  /* ---------- 选文件 ---------- */

  /*
   * 体积判定的唯一入口：选文件、点解压、以及自动化自测都调这一个函数，
   * 避免出现"文案写 600 MB、代码里拦 1 MB"这类两套标准。
   */
  function checkPackBytes(n) {
    return { ok: n <= MAX_BYTES, bytes: n, limit: MAX_BYTES, text: human(n) };
  }

  function pickFiles(list) {
    var arr = Array.prototype.slice.call(list || []);
    if (!arr.length) return;
    var g = pickGroup(arr);
    var main = g.main;

    var groupBytes = 0;
    for (var gi = 0; gi < g.vols.length; gi++) groupBytes += g.vols[gi].size || 0;

    state.name = main.name;
    state.volumes = g.vols;
    el.result.innerHTML = "";
    el.progressCard.classList.add("hidden");
    el.log.textContent = "";
    setBar(0);

    function addMeta(label, value) {
      var span = document.createElement("span");
      span.innerHTML = label + " <b></b>";
      span.querySelector("b").textContent = value;
      el.meta.appendChild(span);
    }
    el.meta.innerHTML = "";
    el.fakeNotice.innerHTML = "";
    el.info.classList.remove("hidden");

    // 先按体积决定"读不读"：超线的包连读都不读，避免白等一遍
    if (!checkPackBytes(groupBytes).ok) {
      addMeta("文件名", main.name);
      addMeta("合计大小", human(groupBytes) + (g.vols.length > 1 ? "（" + g.vols.length + " 卷）" : ""));
      el.fakeNotice.appendChild(
        msg(
          "err",
          "超过网页版上限 " + human(MAX_BYTES) + "。这个量级在浏览器里解会吃满内存、页面可能直接崩，" +
            "请换 Windows / 安卓客户端（流式写盘，几个 GB 都行）。包本身没被读取，随时可以删。"
        )
      );
      el.go.disabled = true;
      el.go.textContent = "请用客户端";
      return;
    }

    main.arrayBuffer().then(function (buf) {
      state.bytes = new Uint8Array(buf);
      var d = Probe.describe(main.name, state.bytes);

      addMeta("文件名", main.name);
      addMeta("大小", human(state.bytes.length) + "（" + state.bytes.length + " 字节）");
      addMeta("真实格式", d.kind === "unknown" ? "没认出来" : d.kind);
      if (g.vols.length > 1) addMeta("分卷", g.vols.length + " 卷一起解（合计 " + human(groupBytes) + "）");

      if (d.fake) {
        el.fakeNotice.appendChild(msg("warn", "❗ " + d.fake + "。本页照样能解，不用改名。"));
      }

      var v = volInfo(main.name);
      if (v && v.idx > 1 && g.vols.length === 1) {
        el.fakeNotice.appendChild(
          msg("warn", "这是第 " + v.idx + " 卷，但不是第一卷。要把 part1 也一起选进来才能解。")
        );
      }
      if (!d.canLocal && d.kind !== "unknown") {
        el.fakeNotice.appendChild(msg("err", "7-Zip 也不认这个格式，可能不是压缩包。"));
      }
      if (state.bytes.length > 200 * 1024 * 1024) {
        el.fakeNotice.appendChild(
          msg("warn", "包体 " + human(state.bytes.length) + "，已接近网页版舒适区上限，解起来会慢、也吃内存。")
        );
      }

      el.go.disabled = false;
      el.go.textContent = "开始解压";
    });
  }

  el.drop.addEventListener("click", function (e) {
    if (e.target.tagName !== "INPUT") el.file.click();
  });
  el.file.addEventListener("change", function () {
    pickFiles(el.file.files);
  });
  ["dragenter", "dragover"].forEach(function (t) {
    el.drop.addEventListener(t, function (e) {
      e.preventDefault();
      el.drop.classList.add("over");
    });
  });
  el.drop.addEventListener("dragleave", function (e) {
    e.preventDefault();
    el.drop.classList.remove("over");
  });
  el.drop.addEventListener("drop", function (e) {
    e.preventDefault();
    el.drop.classList.remove("over");
    if (e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files.length) {
      pickFiles(e.dataTransfer.files);
    }
  });

  el.reset.addEventListener("click", function () {
    state = { name: "", bytes: null, files: null, volumes: [], busy: false };
    el.info.classList.add("hidden");
    el.progressCard.classList.add("hidden");
    el.result.innerHTML = "";
    el.file.value = "";
    el.pwd.value = "";
    refreshPwdHint();
  });

  /* ---------- 解压 ---------- */

  el.go.addEventListener("click", function () {
    if (!state.name || state.busy) return;

    var totalVolBytes = 0;
    for (var svi = 0; svi < state.volumes.length; svi++) totalVolBytes += state.volumes[svi].size || 0;
    if (!checkPackBytes(totalVolBytes).ok) {
      el.result.appendChild(
        msg("err", "包体（含分卷合计）" + human(totalVolBytes) + "，超过网页版上限 " + human(MAX_BYTES) + "，请用客户端解。")
      );
      return;
    }

    state.busy = true;
    el.go.disabled = true;
    el.go.textContent = "解压中…";
    el.result.innerHTML = "";
    el.progressCard.classList.remove("hidden");
    el.log.textContent = "";
    setBar(8);

    // 每一卷都读一遍（主卷也重读一份，握手失败要重试时原作还在）
    Promise.all(
      state.volumes.map(function (f) {
        return f.arrayBuffer().then(function (b) {
          return { name: f.name, bytes: b };
        });
      })
    )
      .then(function (payload) {
        var transfer = payload.map(function (p) {
          return p.bytes;
        });
        worker.postMessage(
          { type: "extract", name: state.name, files: payload, passwords: readPasswords() },
          transfer
        );
      })
      .catch(function (e) {
        state.busy = false;
        el.go.disabled = false;
        el.go.textContent = "重试";
        el.result.appendChild(msg("err", "读文件失败：" + ((e && e.message) || e)));
      });
  });

  worker.onmessage = function (ev) {
    var d = ev.data || {};
    if (d.type === "ready") return;

    if (d.type === "log") {
      logLine(d.text);
      var t = d.text;
      if (/载入/.test(t)) setBar(15);
      else if (/引擎就绪/.test(t)) setBar(24);
      else if (/第 1 层/.test(t)) setBar(40);
      else if (/第 2 层/.test(t)) setBar(55);
      else if (/第 3 层/.test(t)) setBar(65);
      else if (/继续往下钻/.test(t)) setBar(70);
      return;
    }

    if (d.type === "fail") {
      state.busy = false;
      el.go.disabled = false;
      el.go.textContent = "重试";
      setBar(100);
      el.barFill.style.background = "var(--err)";
      var box = msg("err", "✘ " + d.reason);
      if (d.useClient) {
        var a = document.createElement("a");
        a.href = "https://github.com/xiaoyao12740/do-archive-toolkit/releases/latest";
        a.target = "_blank";
        a.rel = "noopener";
        a.textContent = " → 下载 Windows / 安卓客户端";
        a.style.fontWeight = "600";
        box.appendChild(a);
      }
      el.result.appendChild(box);
      var typed = readPasswords();
      if (typed.length === 1 && /[,，;；]/.test(typed[0])) {
        el.result.appendChild(
          msg("warn", "你填的这一行里有逗号/分号。本页按「一行一个密码」识别，请把它们拆成多行（按 Enter 换行），或点「＋ 加一个」。")
        );
      }
      return;
    }

    if (d.type === "done") {
      state.busy = false;
      el.go.disabled = false;
      el.go.textContent = "重新解压";
      setBar(100);
      el.barFill.style.background = "var(--ok)";
      render(d);
    }
  };

  worker.onerror = function (e) {
    state.busy = false;
    el.go.disabled = false;
    el.go.textContent = "重试";
    el.result.appendChild(msg("err", "✘ 引擎出错：" + (e.message || "未知错误")));
  };

  /* ---------- 结果表 ---------- */

  function render(d) {
    var files = (d.files || []).map(function (f) {
      return { path: f.path.replace(/^\.?\//, ""), size: f.size, buf: f.buf };
    });
    files.sort(function (a, b) {
      return a.path.localeCompare(b.path);
    });
    state.files = files;

    el.result.innerHTML = "";
    el.result.appendChild(
      msg("ok", "✔ 解出 " + files.length + " 个文件，共 " + human(d.total || 0) + "，全程没有离开这台设备")
    );
    if (d.warning) el.result.appendChild(msg("warn", "注意：" + d.warning));
    if (d.hitPwd) el.result.appendChild(msg("warn", "本次用到的密码：" + d.hitPwd + "（可记下来，下次同类包先用它）"));

    var card = document.createElement("div");
    card.className = "card";
    var head = document.createElement("div");
    head.className = "row";
    var btnAll = document.createElement("button");
    btnAll.className = "primary";
    btnAll.textContent = "打包下载全部（zip）";
    btnAll.onclick = function () {
      saveAll(files);
    };
    head.appendChild(btnAll);
    var tips = document.createElement("span");
    tips.className = "sub";
    tips.textContent = "单个文件也可以直接点右侧「下载」";
    head.appendChild(tips);
    card.appendChild(head);

    var table = document.createElement("table");
    var thead = document.createElement("thead");
    thead.innerHTML = "<tr><th>路径</th><th>大小</th><th class='act'>操作</th></tr>";
    table.appendChild(thead);
    var tb = document.createElement("tbody");
    files.forEach(function (f) {
      var tr = document.createElement("tr");
      var td1 = document.createElement("td");
      td1.className = "name";
      td1.textContent = f.path;
      var td2 = document.createElement("td");
      td2.textContent = human(f.size);
      var td3 = document.createElement("td");
      td3.className = "act";
      var b = document.createElement("button");
      b.className = "mini";
      b.textContent = "下载";
      b.onclick = function () {
        save(f.path.split("/").pop() || "file", f.buf);
      };
      td3.appendChild(b);
      tr.appendChild(td1);
      tr.appendChild(td2);
      tr.appendChild(td3);
      tb.appendChild(tr);
    });
    table.appendChild(tb);
    card.appendChild(table);
    el.result.appendChild(card);
  }

  function saveAll(files) {
    if (!files || !files.length) return;
    var obj = {};
    files.forEach(function (f) {
      var p = f.path || "file";
      obj[p] = f.buf instanceof Uint8Array ? f.buf : new Uint8Array(f.buf);
    });
    var zipped;
    try {
      // level 0：内容多半已压缩过，再压一次只费 CPU 不省体积
      zipped = fflate.zipSync(obj, { level: 0 });
    } catch (e) {
      el.result.appendChild(msg("err", "打包失败：" + ((e && e.message) || e)));
      return;
    }
    var base = (state.name || "archive").replace(/\.[^.]+$/, "");
    save(base + "_解压结果.zip", zipped);
  }

  worker.postMessage({ type: "ping" });
  refreshPwdHint();

  /*
   * 给自动化自测用的只读探针（不改任何状态、不读文件）。
   * 有了它，"600 MB 这条线到底卡在哪"可以直接在真浏览器里断言，而不是靠人眼看提示。
   */
  window.__doWeb = {
    maxBytes: MAX_BYTES,
    limitUnpack: 768 * 1024 * 1024,
    checkPackBytes: checkPackBytes,
    version: "v5.2.0"
  };
})();
