# -*- coding: utf-8 -*-
"""
RAR4 恶意/异常样本生成器（纯标准库，无外部依赖）。

RAR4 结构（官方 tech note 4.0）:
  marker  : 52 61 72 21 1A 07 00
  block   : HEAD_CRC(2) HEAD_TYPE(1) HEAD_FLAGS(2) HEAD_SIZE(2) [type specific]
HEAD_CRC 是「HEAD_TYPE 起到块头结束」这段的 CRC32 低 16 位。

这里只生成 method=0x30（store，不压缩）的文件块，便于精确控制：
  - 文件名（可含 ../ 或绝对路径）
  - 声明体积（可与真实数据长度不一致，模拟截断）
  - 文件 CRC（可故意写错）
这样样本完全可复现，不依赖 WinRAR。
"""
import os
import struct
import sys
import zlib

MARKER = bytes.fromhex("526172211a0700")

H_TYPE_MAIN = 0x73
H_TYPE_FILE = 0x74
H_TYPE_END = 0x7B

FLAG_MAIN = 0x0000
FLAG_FILE = 0x0000
FLAG_END = 0x4000


def crc16(data: bytes) -> int:
    return zlib.crc32(data) & 0xFFFF


def block(head_type: int, flags: int, body: bytes) -> bytes:
    head_size = 7 + len(body)
    head = struct.pack("<BHH", head_type, flags, head_size) + body
    return struct.pack("<H", crc16(head)) + head


def main_block() -> bytes:
    # 主头：HighPosAV(2) + PosAV(4)，共 6 字节，HEAD_SIZE=13
    return block(H_TYPE_MAIN, FLAG_MAIN, struct.pack("<HI", 0, 0))


def end_block() -> bytes:
    return block(H_TYPE_END, FLAG_END, b"")


def file_block(name: str, data: bytes, declared_size: int = None,
               crc: int = None, host_os: int = 2, mtime: int = 0x50000000) -> bytes:
    nb = name.encode("utf-8")
    unp = len(data) if declared_size is None else declared_size
    f_crc = (zlib.crc32(data) & 0xFFFFFFFF) if crc is None else crc
    body = struct.pack("<II", len(data), unp)          # PACK_SIZE, UNP_SIZE
    body += struct.pack("<B", host_os)                  # HOST_OS
    body += struct.pack("<I", f_crc)                    # FILE_CRC
    body += struct.pack("<I", mtime)                    # FTIME
    body += struct.pack("<B", 20)                       # UNP_VER 2.0
    body += struct.pack("<B", 0x30)                     # METHOD = store
    body += struct.pack("<H", len(nb))                  # NAME_SIZE
    body += struct.pack("<I", 0o100644 << 16)           # ATTR
    return block(H_TYPE_FILE, FLAG_FILE, body + nb) + data


def build(entries, with_end=True) -> bytes:
    out = bytearray(MARKER)
    out += main_block()
    for e in entries:
        if isinstance(e, tuple):
            name, data = e[0], e[1]
            kw = e[2] if len(e) > 2 else {}
        else:
            name, data, kw = e["name"], e["data"], e.get("kw", {})
        out += file_block(name, data, **kw)
    if with_end:
        out += end_block()
    return bytes(out)


def main(outdir):
    os.makedirs(outdir, exist_ok=True)
    made = []

    def w(name, blob):
        p = os.path.join(outdir, name)
        with open(p, "wb") as f:
            f.write(blob)
        made.append((name, len(blob)))

    # 1) 正常样本：证明合法 RAR4 能被正常解出
    w("rar4_normal.rar", build([("hello.txt", b"hello rar4\n")]))

    # 2) 目录穿越：成员名含 ../../
    w("rar4_traversal.rar", build([("../../evil_traversal.txt", b"PWNED-TRAVERSAL\n")]))

    # 3) 绝对路径 / 反斜杠穿越
    w("rar4_abs.rar", build([("C:\\Windows\\evil_abs.txt", b"PWNED-ABS\n"),
                             ("..\\..\\evil_backslash.txt", b"PWNED-BACKSLASH\n")]))

    # 4) 截断：声明 4096 字节，实际只给 16 字节
    w("rar4_truncated.rar", build([("cut.bin", b"0123456789abcdef",
                                    {"declared_size": 4096, "crc": 0x12345678})]))

    # 5) CRC 错：体积正确、校验值错
    w("rar4_badcrc.rar", build([("badcrc.txt", b"correct length wrong crc\n",
                                 {"crc": 0xDEADBEEF})]))

    # 6) 头部损坏：HEAD_TYPE 改成非法值、HEAD_SIZE 改大
    good = build([("broken.txt", b"broken header\n")])
    b = bytearray(good)
    b[7] = 0xEE          # 第一个文件块的 HEAD_TYPE
    w("rar4_badheader.rar", bytes(b))

    # 7) 缺结束块 + 只有 marker：最简异常包
    w("rar4_marker_only.rar", MARKER)

    # 8) 声明体积巨大（超大盘声明）
    w("rar4_hugesize.rar", build([("huge.bin", b"x" * 64,
                                  {"declared_size": 0x7FFFFFF0, "crc": 0x0})]))

    for n, s in made:
        print(f"{n}\t{s}")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else ".")
