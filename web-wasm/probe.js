/*
 * do压缩包 · 网页版文件头探测（主线程与 worker 共用）
 *
 * 只做一件事：不信后缀，只认文件头。跟客户端同一套判据，
 * 这样"改名伪装的包"在浏览器里也能被点破，而不是丢一句"无法打开"。
 */
(function (root) {
  "use strict";

  function sniff(u8) {
    if (!u8 || u8.length < 4) return "empty";
    if (u8[0] === 0x50 && u8[1] === 0x4b) return "zip";
    if (u8[0] === 0x1f && u8[1] === 0x8b) return "gzip";
    if (u8[0] === 0x37 && u8[1] === 0x7a && u8[2] === 0xbc && u8[3] === 0xaf) return "7z";
    if (u8[0] === 0x52 && u8[1] === 0x61 && u8[2] === 0x72 && u8[3] === 0x21) return "rar";
    if (u8[0] === 0x42 && u8[1] === 0x5a && u8[2] === 0x68) return "bzip2";
    if (u8[0] === 0xfd && u8[1] === 0x37 && u8[2] === 0x7a && u8[3] === 0x58) return "xz";
    if (u8[0] === 0x4d && u8[1] === 0x53 && u8[2] === 0x43 && u8[3] === 0x46) return "cab";
    if (u8[0] === 0x37 && u8[1] === 0x7a && u8[2] === 0xbc && u8[3] === 0xaf) return "7z";
    if (u8.length > 262) {
      var s = "";
      for (var i = 257; i < 262; i++) s += String.fromCharCode(u8[i]);
      if (s === "ustar") return "tar";
    }
    return "unknown";
  }

  function extOf(name) {
    var m = /\.([A-Za-z0-9]+)$/.exec(name || "");
    return m ? m[1].toLowerCase() : "";
  }

  var ARCHIVE_EXT = ["zip", "7z", "rar", "tar", "gz", "tgz", "xz", "bz2", "cab", "iso"];

  function isArchive(name) {
    return ARCHIVE_EXT.indexOf(extOf(name)) >= 0;
  }

  /*
   * 返回给界面的一句话结论：
   *   kind     真实格式
   *   fake     后缀与内容不符时给出人话提示
   *   canLocal 7zz 能否直接解
   */
  function describe(name, u8) {
    var kind = sniff(u8);
    var ext = extOf(name);
    var fake = "";
    if (kind === "zip" && ext !== "zip") {
      fake = "后缀是 ." + (ext || "?") + "，内容其实是 zip（多数解压软件会因为后缀而拒开）";
    } else if (kind === "7z" && ext !== "7z") {
      fake = "后缀是 ." + (ext || "?") + "，内容其实是 7z（改名成 .7z 后多数软件才认）";
    } else if (kind === "rar" && ext !== "rar") {
      fake = "后缀是 ." + (ext || "?") + "，内容其实是 rar";
    }
    var canLocal = ["zip", "7z", "rar", "tar", "gzip", "bzip2", "xz", "cab"].indexOf(kind) >= 0;
    return { kind: kind, ext: ext, fake: fake, canLocal: canLocal, isArchiveName: isArchive(name) };
  }

  root.Probe = { sniff: sniff, extOf: extOf, isArchive: isArchive, describe: describe, ARCHIVE_EXT: ARCHIVE_EXT };
})(typeof self !== "undefined" ? self : this);
