/*
 * do压缩包 · 网页版核心逻辑（浏览器与 Node 共用，便于单测）
 *
 * 设计原则：不信后缀，只认文件头。这一点和客户端保持一致——
 * 一个 7z 包改名成 .zip，网页版也应该认出它是 7z 并说清"不支持"，
 * 而不是丢一句"无法打开"。
 */
(function (root, factory) {
  if (typeof module === "object" && module.exports) {
    module.exports = factory(require("./_fflate.js"));
  } else {
    root.Core = factory(root.fflate);
  }
})(typeof self !== "undefined" ? self : this, function (fflate) {
  "use strict";

  function human(n) {
    if (n < 1024) return n + " B";
    if (n < 1048576) return (n / 1024).toFixed(1) + " KB";
    if (n < 1073741824) return (n / 1048576).toFixed(2) + " MB";
    return (n / 1073741824).toFixed(2) + " GB";
  }

  function sniff(u8) {
    if (!u8 || u8.length < 4) return "empty";
    if (u8[0] === 0x50 && u8[1] === 0x4b) return "zip";
    if (u8[0] === 0x1f && u8[1] === 0x8b) return "gzip";
    if (u8[0] === 0x37 && u8[1] === 0x7a && u8[2] === 0xbc && u8[3] === 0xaf) return "7z";
    if (u8[0] === 0x52 && u8[1] === 0x61 && u8[2] === 0x72 && u8[3] === 0x21) return "rar";
    if (u8[0] === 0x42 && u8[1] === 0x5a && u8[2] === 0x68) return "bzip2";
    if (u8[0] === 0xfd && u8[1] === 0x37 && u8[2] === 0x7a && u8[3] === 0x58) return "xz";
    if (u8.length > 262) {
      var s = "";
      for (var i = 257; i < 262; i++) s += String.fromCharCode(u8[i]);
      if (s === "ustar") return "tar";
    }
    return "unknown";
  }

  /** 极简 tar（只读普通文件、目录、长名 GNU/PAX 由 ustar prefix 兜底） */
  function untar(u8) {
    var out = {}, off = 0, zeroRuns = 0;
    var dec = new TextDecoder("utf-8");
    while (off + 512 <= u8.length) {
      var block = u8.subarray(off, off + 512);
      var allZero = true;
      for (var i = 0; i < 512; i++) {
        if (block[i] !== 0) { allZero = false; break; }
      }
      if (allZero) {
        zeroRuns++;
        if (zeroRuns > 1) break;
        off += 512;
        continue;
      }
      zeroRuns = 0;
      var nameRaw = dec.decode(block.subarray(0, 100)).replace(/\0.*$/, "");
      var prefix = dec.decode(block.subarray(345, 500)).replace(/\0.*$/, "");
      var sizeStr = dec.decode(block.subarray(124, 136)).replace(/\0.*$/, "").trim();
      var type = String.fromCharCode(block[156] || 48);
      var size = parseInt(sizeStr, 8) || 0;
      var name = prefix ? prefix + "/" + nameRaw : nameRaw;
      off += 512;
      if (type === "0" || type === "\0" || type === "7") {
        if (type !== "7") out[name] = u8.slice(off, off + size);
      } else if (type === "5") {
        if (!/\/$/.test(name)) name += "/";
        out[name] = new Uint8Array(0);
      }
      off += Math.ceil(size / 512) * 512;
    }
    return out;
  }

  /** 主入口：吃「文件名 + 字节」，吐「识别到的格式 + 文件表」 */
  function parse(name, buf) {
    var u8 = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
    var kind = sniff(u8);
    var ext = (/\.([A-Za-z0-9]+)$/.exec(name || "") || [])[1];
    ext = ext ? ext.toLowerCase() : "";

    if (kind === "zip") {
      try {
        return { kind: "zip", files: fflate.unzipSync(u8) };
      } catch (e) {
        var m = String((e && e.message) || e);
        if (/encrypt|password|invalid|unsupport/i.test(m)) {
          throw new Error("这个包加密了：网页版不处理密码，请用客户端解压或先去密码");
        }
        throw new Error("zip 读取失败：" + m);
      }
    }
    if (kind === "gzip") {
      var raw = fflate.gunzipSync(u8);
      if (sniff(raw) === "tar") return { kind: "tar.gz", files: untar(raw) };
      var single = {};
      single[(name || "解压结果").replace(/\.(gz|tgz)$/i, "") || "解压结果"] = raw;
      return { kind: "gz", files: single };
    }
    if (kind === "tar") return { kind: "tar", files: untar(u8) };
    if (kind === "7z") {
      throw new Error("这是 7z 包（后缀可能被改过）。网页版暂不支持 7z，请用客户端；客户端的「包体检」能直接看出真实格式");
    }
    if (kind === "rar") {
      throw new Error("这是 rar 包（后缀可能被改过）。网页版暂不支持 rar，请用客户端解压");
    }
    if (kind === "bzip2" || kind === "xz") {
      throw new Error("这是 " + kind + " 包，网页版暂不支持，请用客户端");
    }
    if (ext === "zip" || ext === "7z" || ext === "rar") {
      throw new Error("文件头不像压缩包，可能已损坏或被截断");
    }
    throw new Error("没认出这是什么格式（文件头不匹配已知压缩格式）");
  }

  /** 判断解出来的条目里还有哪些是压缩包（用于"继续展开"） */
  function nestedArchives(files) {
    return Object.keys(files).filter(function (k) {
      return !/\/$/.test(k) && /\.(zip|7z|rar|tar|gz|tgz)$/i.test(k);
    });
  }

  return { human: human, sniff: sniff, untar: untar, parse: parse, nestedArchives: nestedArchives };
});
