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

  /*
   * 资源上限（C2）：浏览器的内存比手机更脆，解压前必须先把"要占多少"算清楚。
   * 默认值按"普通用户能解大图包、大安装包"的量级，仍能拦住 zip bomb。
   */
  var LIMITS = {
    maxEntries: 20000,
    maxSingleBytes: 256 * 1024 * 1024,
    maxTotalBytes: 512 * 1024 * 1024
  };
  var LIMIT_PREFIX = "已超出资源限制";

  function setLimits(o) {
    LIMITS = {
      maxEntries: (o && o.maxEntries) || LIMITS.maxEntries,
      maxSingleBytes: (o && o.maxSingleBytes) || LIMITS.maxSingleBytes,
      maxTotalBytes: (o && o.maxTotalBytes) || LIMITS.maxTotalBytes
    };
    return LIMITS;
  }

  function limitError(msg) {
    return new Error(LIMIT_PREFIX + "：" + msg);
  }

  /**
   * 读 zip 中央目录，算出条目数 / 单文件最大值 / 总量。
   * 只读目录不碰数据，代价极低；解析不了就返回 null（交给上层按原流程走，
   * 因为绝大多数恶意包都有合法目录，真正的兜底是下面的条目级检查）。
   */
  function zipDeclared(u8) {
    try {
      var eocd = -1;
      var from = Math.max(0, u8.length - 65557);
      for (var i = u8.length - 22; i >= from; i--) {
        if (u8[i] === 0x50 && u8[i + 1] === 0x4b && u8[i + 2] === 0x05 && u8[i + 3] === 0x06) { eocd = i; break; }
      }
      if (eocd < 0) return null;
      var dv = new DataView(u8.buffer, u8.byteOffset, u8.byteLength);
      var cdCount = dv.getUint16(eocd + 10, true);
      var cdSize = dv.getUint32(eocd + 12, true);
      var cdOff = dv.getUint32(eocd + 16, true);
      // ZIP64：EOCD 里字段被写满时改用 ZIP64 目录定位器
      if (cdOff === 0xffffffff || cdCount === 0xffff || cdSize === 0xffffffff) {
        for (var j = eocd - 20; j >= 0 && j >= eocd - 1024; j--) {
          if (u8[j] === 0x50 && u8[j + 1] === 0x4b && u8[j + 2] === 0x06 && u8[j + 3] === 0x07) {
            var z64 = Number(dv.getBigUint64(j + 8, true));
            cdSize = Number(dv.getBigUint64(z64 + 40, true));
            cdOff = Number(dv.getBigUint64(z64 + 48, true));
            cdCount = -1;
            break;
          }
        }
      }
      if (cdOff <= 0 || cdOff >= u8.length) return null;
      // 逐个遍历目录项：不信任 EOCD 里的计数，自己数
      var p = cdOff, entries = 0, files = 0, total = 0, biggest = 0, end = Math.min(u8.length, cdOff + (cdSize || (u8.length - cdOff)));
      while (p + 46 <= end) {
        if (!(u8[p] === 0x50 && u8[p + 1] === 0x4b && u8[p + 2] === 0x01 && u8[p + 3] === 0x02)) break;
        entries++;
        var nameLen = dv.getUint16(p + 28, true);
        var extraLen = dv.getUint16(p + 30, true);
        var cmtLen = dv.getUint16(p + 32, true);
        var usize = dv.getUint32(p + 24, true);
        var isDir = /\/$/.test(String.fromCharCode.apply(null, u8.subarray(p + 46, p + 46 + Math.min(nameLen, 1))));
        if (usize === 0xffffffff && extraLen >= 4) {
          // ZIP64 扩展字段 0x0001：先 8 字节原始大小
          var ep = p + 46 + nameLen;
          var eEnd = ep + extraLen;
          while (ep + 4 <= eEnd) {
            var hid = dv.getUint16(ep, true), hsz = dv.getUint16(ep + 2, true);
            if (hid === 0x0001 && hsz >= 8) { usize = Number(dv.getBigUint64(ep + 4, true)); break; }
            ep += 4 + hsz;
          }
        }
        if (!isDir) { files++; total += usize; if (usize > biggest) biggest = usize; }
        p += 46 + nameLen + extraLen + cmtLen;
      }
      if (entries === 0) return null;
      return { entries: entries, files: files, total: total, biggest: biggest };
    } catch (e) {
      return null;
    }
  }

  function assertDeclared(d) {
    if (!d) return;
    if (d.entries > LIMITS.maxEntries) {
      throw limitError("包内 " + d.entries + " 个条目，超过上限 " + LIMITS.maxEntries + " 个（浏览器内存有限，请用客户端）");
    }
    if (d.biggest > LIMITS.maxSingleBytes) {
      throw limitError("包内单个文件 " + human(d.biggest) + "，超过单文件上限 " + human(LIMITS.maxSingleBytes) + "（请用客户端）");
    }
    if (d.total > LIMITS.maxTotalBytes) {
      throw limitError("包内解压总量 " + human(d.total) + "，超过上限 " + human(LIMITS.maxTotalBytes) + "（请用客户端）");
    }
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

  /** 极简 tar（只读普通文件、目录、长名 GNU/PAX 由 ustar prefix 兜底）；带条目数/体积上限 */
  function untar(u8, limits) {
    var L = limits || LIMITS;
    var out = {}, off = 0, zeroRuns = 0, entries = 0, total = 0;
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
      entries++;
      if (entries > L.maxEntries) {
        throw limitError("tar 条目数超过上限 " + L.maxEntries + " 个（已到第 " + entries + " 个）");
      }
      var nameRaw = dec.decode(block.subarray(0, 100)).replace(/\0.*$/, "");
      var prefix = dec.decode(block.subarray(345, 500)).replace(/\0.*$/, "");
      var sizeStr = dec.decode(block.subarray(124, 136)).replace(/\0.*$/, "").trim();
      var type = String.fromCharCode(block[156] || 48);
      var size = parseInt(sizeStr, 8) || 0;
      var name = prefix ? prefix + "/" + nameRaw : nameRaw;
      off += 512;
      if (size < 0) throw limitError("tar 条目声明了异常的负长度：" + name);
      if (type === "0" || type === "\0" || type === "7") {
        if (size > L.maxSingleBytes) {
          throw limitError("tar 内单个文件声明 " + human(size) + "，超过单文件上限 " + human(L.maxSingleBytes) + "：" + name);
        }
        total += size;
        if (total > L.maxTotalBytes) {
          throw limitError("tar 解压总量超过上限 " + human(L.maxTotalBytes) + "（已累计 " + human(total) + "）");
        }
        if (off + size > u8.length) {
          throw new Error("tar 数据被截断（" + name + " 声明 " + size + " 字节，实际不足）");
        }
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
      // 解压前先看目录声明，明显超限就别把整个包解进内存
      assertDeclared(zipDeclared(u8));
      var files;
      try {
        files = fflate.unzipSync(u8);
      } catch (e) {
        var m = String((e && e.message) || e);
        if (/encrypt|password|invalid|unsupport/i.test(m)) {
          throw new Error("这个包加密了：网页版不处理密码，请用客户端解压或先去密码");
        }
        throw new Error("zip 读取失败：" + m);
      }
      // 解出后再核一次（目录可能撒谎）
      var keys = Object.keys(files), total = 0;
      if (keys.length > LIMITS.maxEntries) {
        throw limitError("zip 实际解出 " + keys.length + " 个条目，超过上限 " + LIMITS.maxEntries + " 个");
      }
      for (var ki = 0; ki < keys.length; ki++) {
        var len = files[keys[ki]].length;
        if (len > LIMITS.maxSingleBytes) {
          throw limitError("zip 内 " + keys[ki] + " 解出 " + human(len) + "，超过单文件上限 " + human(LIMITS.maxSingleBytes));
        }
        total += len;
        if (total > LIMITS.maxTotalBytes) {
          throw limitError("zip 实际解压量超过上限 " + human(LIMITS.maxTotalBytes));
        }
      }
      return { kind: "zip", files: files };
    }
    if (kind === "gzip") {
      // gzip 尾部 ISIZE 是原始长度（低 32 位），先据此拒绝明显超限
      if (u8.length >= 4) {
        var dv = new DataView(u8.buffer, u8.byteOffset, u8.byteLength);
        var isize = dv.getUint32(u8.length - 4, true);
        if (isize > LIMITS.maxTotalBytes) {
          throw limitError("gzip 声明解压后约 " + human(isize) + "，超过上限 " + human(LIMITS.maxTotalBytes) + "（请用客户端）");
        }
      }
      var raw = fflate.gunzipSync(u8);
      if (sniff(raw) === "tar") return { kind: "tar.gz", files: untar(raw) };
      if (raw.length > LIMITS.maxSingleBytes) {
        throw limitError("gzip 解出 " + human(raw.length) + "，超过单文件上限 " + human(LIMITS.maxSingleBytes));
      }
      var single = {};
      single[(name || "解压结果").replace(/\.(gz|tgz)$/i, "") || "解压结果"] = raw;
      return { kind: "gz", files: single };
    }
    if (kind === "tar") return { kind: "tar", files: untar(u8) };
    if (kind === "7z") {
      throw new Error("这是 7z 包（后缀可能被改过）。网页版暂不支持 7z，请用客户端；客户端的「包检测」能直接看出真实格式");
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

  return {
    human: human, sniff: sniff, untar: untar, parse: parse, nestedArchives: nestedArchives,
    zipDeclared: zipDeclared, setLimits: setLimits, limits: function () { return LIMITS; },
    LIMIT_PREFIX: LIMIT_PREFIX
  };
});
