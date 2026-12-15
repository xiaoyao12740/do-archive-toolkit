# -*- coding: utf-8 -*-
"""
================================================================
 do压缩包  Windows 版  V5   (do Archive Toolkit for Windows)
----------------------------------------------------------------
 双语（中文 / English）· 解压 + 压缩 · 单文件或文件夹均可
 Bilingual (zh/en). Extract & compress. File or folder both OK.

 支持格式 / Formats:
   解压 extract : zip / 7z / rar / tar / gz / bz2 / xz / lz4 (含分卷 / incl. split volumes)
   压缩 compress: zip / 7z / tar (+gz/bz2/xz)，可设密码 (zip/7z)、可选分卷

 三种用法 / 3 ways:
   1) 双击 解压.bat / 压缩.bat / do压缩包.exe  -> 交互菜单 interactive menu
   2) 把文件/文件夹拖到 bat 上                    -> 拖拽 drag & drop
   3) 命令行 command line:
        do_extract.py x  <文件/目录> [--pwd P] [--del] [--lang en]
        do_extract.py c  <文件/目录...> -o out.7z [-f 7z|zip|tar] [--pwd P] [-v 100m] [--del]

 非商用开源 / Non-commercial open source. 详见仓库 LICENSE 与 README。
 本程序只是 7-Zip / lz4 / WinRAR 的命令行调用封装，不包含其专有代码。
 It only wraps the CLI of 7-Zip / lz4 / WinRAR and ships no proprietary code of them.
================================================================
"""

import os
import sys
import re
import json
import time
import shutil
import subprocess
import tempfile
import tarfile
import datetime
import getpass
import argparse
from pathlib import Path
from collections import deque

APP_VERSION = "5.2.0"

# Windows 控制台默认代码页是 GBK，输出 emoji 会抛 UnicodeEncodeError 把程序打断。
# 统一按 UTF-8 输出，遇到目标编码不支持的字符降级成替代符，绝不因为打印而失败。
for _stream in (sys.stdout, sys.stderr):
    try:
        _stream.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass

# =====================================================
# 多语言 i18n
# =====================================================

I18N = {
    "zh": {
        "title": "do压缩包  Windows 版 V5",
        "menu_title": "请选择操作",
        "m_extract": "1. 解压（单个文件或整个文件夹，自动递归+套娃）",
        "m_compress": "2. 压缩（把文件/文件夹打成 zip/7z/tar，可加密、可分卷）",
        "m_lang": "3. 切换语言 / Switch language",
        "m_unlock": "4. 批量去密码（加密包 → 解压 → 无密码重打包 → 放回原位）",
        "m_quit": "0. 退出",
        "choose": "请输入选项: ",
        "ask_target": "请输入或拖入【文件或文件夹】路径（多个用分号 ; 分隔）: ",
        "ask_pwd": "请输入解压密码（没有直接回车，可稍后再补）: ",
        "unlock_pwd": "🔑 请输入该包密码（直接回车 = 记不得，归入「密码暂时未知」）: ",
        "unlock_pwd_ok": "密码正确，记住它，后续包会先自动试",
        "unlock_unknown": "密码暂时未知",
        "ask_del": "成功后删除原压缩包/原文件吗？(y/N): ",
        "ask_out": "请输入输出压缩包完整路径（如 D:\\out\\资料.7z），回车=同目录自动命名: ",
        "ask_fmt": "压缩格式 7z / zip / tar（回车默认 7z）: ",
        "ask_cpwd": "请输入压缩密码（不要密码直接回车）: ",
        "ask_vol": "分卷大小（如 100m / 1g，回车=不分卷）: ",
        "bye": "再见！",
        "no_7z": "[错误] 未找到 7z.exe。请安装 7-Zip，或把绿色版放到 tools\\7-Zip\\。",
        "no_lz4": "[警告] 未找到 lz4.exe，.lz4 文件将无法处理。",
        "bad_target": "[错误] 路径不存在: ",
        "press_enter": "按回车键退出...",
        "scanning": "正在扫描...",
        "found_files": "发现文件数: ",
        "tasks": "压缩包任务数: ",
        "extracting": "正在解压: ",
        "compress_ok": "压缩完成: ",
        "success_n": "成功解压: ",
        "pwd_fail_n": "需密码未解压: ",
        "other_fail_n": "其他失败: ",
        "done": "全部结束",
        "retry_pwd": "上述包需要密码。输入密码重试；直接回车放弃；输入 q 退出: ",
        "lang_now": "当前语言: 中文",
        "delete_yes": "将在成功后删除原文件",
    },
    "en": {
        "title": "do Archive Toolkit for Windows  V5",
        "menu_title": "Choose an action",
        "m_extract": "1. Extract (a file or a whole folder; recursive + nested)",
        "m_compress": "2. Compress (zip/7z/tar; optional password & split volumes)",
        "m_lang": "3. 切换语言 / Switch language",
        "m_unlock": "4. Batch remove password (extract -> repack without password -> put back)",
        "m_quit": "0. Quit",
        "choose": "Enter choice: ",
        "ask_target": "Enter/drag a FILE or FOLDER path (use ; for multiple): ",
        "ask_pwd": "Password for extraction (Enter for none, can add later): ",
        "unlock_pwd": "🔑 Password for this archive (Enter = do not remember -> move to 'password unknown'): ",
        "unlock_pwd_ok": "Password OK, remembered for the rest of this batch",
        "unlock_unknown": "password-unknown",
        "ask_del": "Delete original archive/file after success? (y/N): ",
        "ask_out": "Output archive full path (e.g. D:\\out\\data.7z), Enter=auto: ",
        "ask_fmt": "Format 7z / zip / tar (Enter default 7z): ",
        "ask_cpwd": "Archive password (Enter for none): ",
        "ask_vol": "Split volume size (e.g. 100m / 1g, Enter=single file): ",
        "bye": "Bye!",
        "no_7z": "[ERROR] 7z.exe not found. Install 7-Zip or put the portable build in tools\\7-Zip\\.",
        "no_lz4": "[WARN] lz4.exe not found; .lz4 files cannot be handled.",
        "bad_target": "[ERROR] path not found: ",
        "press_enter": "Press Enter to exit...",
        "scanning": "Scanning...",
        "found_files": "Files found: ",
        "tasks": "Archive tasks: ",
        "extracting": "Extracting: ",
        "compress_ok": "Compressed: ",
        "success_n": "Extracted OK: ",
        "pwd_fail_n": "Need password: ",
        "other_fail_n": "Other failed: ",
        "done": "All done",
        "retry_pwd": "These need a password. Type one to retry; Enter to skip; q to quit: ",
        "lang_now": "Language: English",
        "delete_yes": "Originals will be deleted after success",
    },
}

LANG = "zh"
def T(k):
    return I18N[LANG].get(k, k)

# =====================================================
# Paths & bundled tools
# =====================================================
if getattr(sys, "frozen", False):
    APP_DIR = Path(sys.executable).resolve().parent
else:
    APP_DIR = Path(__file__).resolve().parent

BUNDLED_7Z = APP_DIR / "tools" / "7-Zip" / "7z.exe"
BUNDLED_LZ4 = APP_DIR / "tools" / "lz4" / "lz4.exe"

SEVEN_ZIP_CANDIDATES = [
    str(BUNDLED_7Z),
    r"C:\Program Files\7-Zip\7z.exe",
    r"C:\Program Files (x86)\7-Zip\7z.exe",
    r"D:\Program Files\7-Zip\7z.exe",
    r"D:\Program Files (x86)\7-Zip\7z.exe",
    r"C:\Windows\system32\7z.exe",
]
LZ4_CANDIDATES = [
    str(BUNDLED_LZ4),
    r"C:\Program Files\lz4\lz4.exe",
]

LOG_FILE = APP_DIR / "do_extract_log.txt"
PASSWORD_FAIL_DIR = "未解压_需要密码"
OTHER_FAIL_DIR = "未解压_其他原因"

ARCHIVE_SUFFIXES = (".zip", ".rar", ".7z", ".tar", ".lz4", ".gz", ".bz2", ".xz", ".tgz", ".tbz2", ".txz")

STATUS_SUCCESS = "success"
STATUS_PASSWORD = "password"
STATUS_OTHER = "other"
STATUS_NOT_ARCHIVE = "not_archive"

PASSWORD_LIST = []
success_count = 0
password_fail_count = 0
other_fail_count = 0
DELETE_AFTER = False  # 成功后是否删除原压缩包/原文件
QUIET = False         # --json 模式下抑制控制台输出（日志文件照写）
JSON_MODE = False


# ---------------- tool detection ----------------
def find_tool(candidates):
    for p in candidates:
        if p and os.path.exists(p):
            return p
    w = shutil.which("7z")
    return w if w else None

def find_lz4():
    for p in LZ4_CANDIDATES:
        if p and os.path.exists(p):
            return p
    return shutil.which("lz4")

SEVEN_ZIP = find_tool(SEVEN_ZIP_CANDIDATES)
LZ4_EXE = find_lz4()


def log(msg):
    line = f"[{datetime.datetime.now():%Y-%m-%d %H:%M:%S}] {msg}"
    if not QUIET:
        print(line)
    try:
        with open(LOG_FILE, "a", encoding="utf-8") as f:
            f.write(line + "\n")
    except Exception:
        pass

def mask_pwd(p):
    if not p:
        return "(empty)"
    if len(p) <= 2:
        return "*" * len(p)
    return p[0] + "*" * (len(p) - 2) + p[-1]


# =====================================================
# Format detection (header, not extension)
# =====================================================
def detect_header(path):
    try:
        with open(path, "rb") as f:
            data = f.read(512)
    except Exception:
        return None
    h = data[:32]
    if h.startswith(b"PK\x03\x04"):
        return "zip"
    if h.startswith(b"Rar!\x1a\x07"):
        return "rar"
    if h.startswith(b"7z\xbc\xaf\x27\x1c"):
        return "7z"
    if h.startswith(b"\x04\x22\x4d\x18") or h.startswith(b"\x02\x21\x4c\x18"):
        return "lz4"
    if len(data) >= 262 and data[257:262] == b"ustar":
        return "tar"
    if h[:2] == b"\x1f\x8b":
        return "gz"
    if h.startswith(b"BZh"):
        return "bz2"
    if h.startswith(b"\xfd7zXZ"):
        return "xz"
    return None

def get_volume_info(path):
    name = path.name
    m = re.match(r"^(.*)\.part(\d+)\.rar$", name, re.I)
    if m:
        return {"type": "rar", "base": m.group(1), "index": int(m.group(2))}
    m = re.match(r"^(.*)\.z(\d\d)$", name, re.I)
    if m:
        return {"type": "zip", "base": m.group(1), "index": int(m.group(2))}
    m = re.match(r"^(.*)\.(zip|7z)\.(\d+)$", name, re.I)
    if m:
        return {"type": m.group(2).lower(), "base": m.group(1), "index": int(m.group(3))}
    return None


class ArchiveGroup:
    def __init__(self, path, entry, members, atype):
        self.path = path
        self.entry = entry
        self.members = members
        self.type = atype


def build_volume_group(path):
    info = get_volume_info(path)
    folder = path.parent
    if info:
        members, entry = [], None
        if info["type"] == "rar":
            members = list(folder.glob(info["base"] + ".part*.rar"))
            for f in members:
                x = get_volume_info(f)
                if x and x["index"] == 1:
                    entry = f
                    break
        elif info["type"] == "zip":
            for pat in (info["base"] + ".zip", info["base"] + ".zip.*"):
                for f in folder.glob(pat):
                    if f not in members:
                        members.append(f)
            for f in folder.glob(info["base"] + ".z*"):
                if f.suffix.lower() != ".zip" and re.match(r"\.z\d+$", f.suffix, re.I):
                    members.append(f)
            def zidx(f):
                vi = get_volume_info(f)
                return vi["index"] if vi else 0
            if members:
                entry = min(members, key=zidx)
        elif info["type"] == "7z":
            members = list(folder.glob(info["base"] + ".7z.*"))
            for f in members:
                x = get_volume_info(f)
                if x and x["index"] == 1:
                    entry = f
                    break
        if not entry:
            return None
        members = list(dict.fromkeys(members))
        return ArchiveGroup(path, entry, members, info["type"])

    if path.suffix.lower() == ".zip":
        base = path.stem
        zparts = [f for f in folder.glob(base + ".z*") if re.match(r"\.z\d+$", f.suffix, re.I)]
        if zparts:
            members = list(dict.fromkeys([path] + zparts))
            return ArchiveGroup(path, path, members, "zip")

    return ArchiveGroup(path, path, [path], detect_header(path))


# =====================================================
# Extraction core
# =====================================================
def run_7z_extract(archive, output, password=None):
    cmd = [SEVEN_ZIP, "x", str(archive), f"-o{output}", "-y"]
    cmd.append(f"-p{password}" if password is not None else "-p")
    return subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, stdin=subprocess.DEVNULL)

def is_password_error(raw):
    out = raw.decode("utf-8", errors="ignore").lower()
    return any(m in out for m in ("wrong password", "cannot open encrypted archive",
                                  "password required", "data error in encrypted",
                                  "encrypted archive", "enter password"))

def clean_group(group):
    if not DELETE_AFTER:
        return
    n = 0
    for f in group.members:
        try:
            if f.exists():
                f.unlink(); n += 1
        except Exception as e:
            log(f"delete fail {f.name}: {e}")
    log(f"deleted {n}/{len(group.members)}")

def move_results(source, target):
    """把临时目录里的成果搬到目标目录。A2：重名绝不覆盖（文件加 -1/-2，目录合并时逐项避让）。"""
    out = []
    for item in source.iterdir():
        dst = target / item.name
        if dst.exists():
            if dst.is_dir() and item.is_dir():
                for sub in item.iterdir():
                    sdst = dst / sub.name
                    if sdst.exists():
                        sdst = unique_path(sdst)
                    shutil.move(str(sub), str(sdst))
                    out.append(sdst)
                try:
                    item.rmdir()
                except Exception:
                    pass
                continue
            dst = unique_path(dst)
        shutil.move(str(item), str(dst))
        out.append(dst)
    return out

def move_to_folder(path, folder_name, reason):
    if not path.exists():
        return
    g = build_volume_group(path)
    members = g.members if g else [path]
    dest = path.parent / folder_name
    dest.mkdir(exist_ok=True)
    for m in dict.fromkeys(members):
        if not m.exists():
            continue
        dst = dest / m.name
        n = 1
        while dst.exists():
            dst = dest / f"{m.stem}_{n}{m.suffix}"; n += 1
        try:
            shutil.move(str(m), str(dst))
        except Exception:
            pass

def process_lz4(group):
    entry = group.entry
    if not LZ4_EXE:
        log("lz4.exe missing -> cannot handle .lz4")
        return [], STATUS_OTHER
    tmp = Path(tempfile.mkdtemp(prefix="lz4_", dir=entry.parent))
    try:
        out_file = tmp / (entry.stem or "output")
        r = subprocess.run([LZ4_EXE, "-d", "-f", "-q", str(entry), str(out_file)],
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE, stdin=subprocess.DEVNULL)
        if r.returncode != 0:
            return [], STATUS_OTHER
        if not out_file.exists():
            items = [f for f in tmp.iterdir() if f.is_file()]
            if not items:
                return [], STATUS_OTHER
            out_file = items[0]
        dst = entry.parent / out_file.name
        n = 1
        while dst.exists():
            dst = entry.parent / f"{out_file.stem}_{n}{out_file.suffix}"; n += 1
        shutil.move(str(out_file), str(dst))
        clean_group(group)
        return [dst], STATUS_SUCCESS
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

def estimate_unpacked(path):
    """用 7-Zip 列表估算解压后总字节与条目数；取不到返回 (None, None)"""
    if not SEVEN_ZIP:
        return None, None
    try:
        r = subprocess.run([SEVEN_ZIP, "l", str(path), "-slt", "-bsp0"],
                           stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                           stdin=subprocess.DEVNULL)
        if r.returncode != 0:
            return None, None
        total = 0
        count = 0
        for line in r.stdout.decode("utf-8", "ignore").splitlines():
            if line.startswith("Size = "):
                try:
                    total += int(line[7:].strip())
                    count += 1
                except ValueError:
                    pass
        return (total if count else None), (count or None)
    except Exception:
        return None, None


def preflight_space(archive, dest_dir):
    """
    解压前预检（安全审计 P1-1）：磁盘余量不足时先停，不写半截再失败。
    同时监测异常压缩率，只提示不阻断。返回 True 表示可以继续解压。
    """
    total, count = estimate_unpacked(archive)
    if not total:
        return True
    try:
        free = shutil.disk_usage(str(dest_dir)).free
    except Exception:
        return True
    try:
        pack = Path(archive).stat().st_size
    except Exception:
        pack = 0
    if pack and count and total > 0 and total / pack > 200 and total > 2 * 1024 ** 3:
        log(f"注意：压缩率异常偏高（约 {int(total / pack)} 倍，解出约 {human(total)}），"
            + " / unusual compression ratio")
    need = total + min(64 * 1024 * 1024, max(total, 1))
    if free >= need:
        return True
    log(f"磁盘空间不足：解压后约需 {human(total)}，目标盘剩余 {human(free)}"
        + " / not enough disk space")
    if sys.stdin.isatty():
        return ask_yes_no("空间不足，仍要继续吗？(y/N): ", default=False)
    return False


def process_one(path, password=None):
    g = build_volume_group(path)
    if not g:
        return [], STATUS_OTHER
    atype = g.type or detect_header(g.entry)
    if atype is None:
        suffix = path.suffix.lower()
        if suffix in ARCHIVE_SUFFIXES or suffix in (".gz", ".bz2", ".xz"):
            # 7z 兜底处理 tar.gz 等
            atype = "sevenzip"
        else:
            return [], STATUS_NOT_ARCHIVE
    if atype == "lz4":
        return process_lz4(g)

    if not preflight_space(g.entry, g.entry.parent):
        log("空间不足，已跳过该包并保留原文件")
        return [], STATUS_OTHER

    attempts = [password] if password is not None else [None] + list(PASSWORD_LIST)
    log(T("extracting") + g.entry.name + f"  [{atype}]")
    tmp = Path(tempfile.mkdtemp(prefix="extract_", dir=g.entry.parent))
    allout = b""
    try:
        for pwd in attempts:
            if pwd is not None:
                log("try pwd " + mask_pwd(pwd))
            r = run_7z_extract(g.entry, tmp, password=pwd)
            allout += r.stdout + r.stderr
            if r.returncode == 0:
                # 先确认真的解出了东西（防半包），再落位，最后才删原包
                try:
                    emptied = not any(tmp.iterdir())
                except Exception:
                    emptied = True
                if emptied:
                    log("解压产物为空，已保留原包")
                    return [], STATUS_OTHER
                try:
                    moved = move_results(tmp, g.entry.parent)
                except Exception as e:
                    log(f"落位失败，已保留原包：{e}")
                    return [], STATUS_OTHER
                clean_group(g)
                return moved, STATUS_SUCCESS
        if is_password_error(allout):
            return [], STATUS_PASSWORD
        return [], STATUS_OTHER
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

def is_archive_file(path):
    if not path.is_file():
        return False
    if detect_header(path) is not None:
        return True
    return path.suffix.lower() in ARCHIVE_SUFFIXES

def is_candidate(path):
    if not path.is_file():
        return False
    return path.suffix.lower() in ARCHIVE_SUFFIXES or get_volume_info(path) or detect_header(path) is not None

def collect_files(inputs):
    res = []
    for item in inputs:
        p = Path(item.strip().strip('"'))
        if p.is_file():
            res.append(p)
        elif p.is_dir():
            res += [f for f in p.rglob("*") if f.is_file()]
    return res

def build_tasks(files):
    tasks, used, skipped = [], set(), 0
    for f in files:
        if str(f) in used:
            continue
        if not is_candidate(f):
            skipped += 1; continue
        info = get_volume_info(f)
        if info:
            g = build_volume_group(f)
            if g and str(g.entry) not in used:
                tasks.append(g.entry)
                for m in g.members:
                    used.add(str(m))
            continue
        tasks.append(f); used.add(str(f))
    return tasks, skipped

# ---------------- password prompt (Windows masked) ----------------
try:
    import msvcrt
except ImportError:
    msvcrt = None

def read_password(prompt):
    if os.name != "nt" or msvcrt is None:
        try:
            return getpass.getpass(prompt)
        except Exception:
            return input(prompt)
    sys.stdout.write(prompt); sys.stdout.flush()
    chars = []
    while True:
        ch = msvcrt.getwch()
        if ch in ("\r", "\n"):
            break
        if ch in ("\x08", "\x7f"):
            if chars: chars.pop()
        elif ch == "\x03":
            sys.stdout.write("\n"); return ""
        elif ch == "\x1b":
            chars.clear()
        elif ch in ("\x00", "\xe0"):
            msvcrt.getwch()
        else:
            chars.append(ch)
        sys.stdout.write("\r" + prompt + "*" * len(chars) + " \b")
        sys.stdout.flush()
    sys.stdout.write("\n")
    return "".join(chars)

def handle_pending(pending, queue):
    global success_count, password_fail_count, other_fail_count
    while pending:
        ans = read_password(T("retry_pwd")).strip()
        if ans.lower() in ("q", "exit"):
            for p in pending:
                move_to_folder(p, PASSWORD_FAIL_DIR, "user quit")
                password_fail_count += 1
            pending.clear(); sys.exit(0)
        if ans == "":
            for p in pending:
                move_to_folder(p, PASSWORD_FAIL_DIR, "no password")
                password_fail_count += 1
            pending.clear(); return
        if ans not in PASSWORD_LIST:
            PASSWORD_LIST.append(ans)
        still = []
        for p in pending:
            results, status = process_one(p, password=ans)
            if status == STATUS_SUCCESS:
                success_count += 1
                for f in results:
                    if f.exists() and is_archive_file(f):
                        queue.append(f)
            elif status == STATUS_PASSWORD:
                still.append(p)
            else:
                move_to_folder(p, OTHER_FAIL_DIR, "fail after pwd")
                other_fail_count += 1
        pending[:] = still

def run_extract(targets, init_pwd=None):
    global success_count, other_fail_count
    if init_pwd:
        PASSWORD_LIST.append(init_pwd)
    log(T("scanning"))
    files = collect_files(targets)
    log(T("found_files") + str(len(files)))
    tasks, skipped = build_tasks(files)
    log(T("tasks") + str(tasks) if False else T("tasks") + str(len(tasks)))
    queue = deque(tasks)
    pending = []
    while queue:
        cur = queue.popleft()
        if not cur.exists():
            continue
        results, status = process_one(cur)
        if status == STATUS_SUCCESS:
            success_count += 1
            for f in results:
                if f.exists() and is_archive_file(f):
                    queue.append(f)
        elif status == STATUS_PASSWORD:
            pending.append(cur)
            handle_pending(pending, queue)
        elif status == STATUS_OTHER:
            other_fail_count += 1
            move_to_folder(cur, OTHER_FAIL_DIR, "extract fail")


# =====================================================
# Compression core
# =====================================================
def unique_path(p):
    """A2：目标已存在则不覆盖，自动加 -1/-2"""
    p = Path(p)
    if not p.exists():
        return p
    n = 1
    while True:
        cand = p.with_name(f"{p.stem}-{n}{p.suffix}")
        if not cand.exists():
            return cand
        n += 1


def verify_archive(path, password=None):
    """A1 校验：能列出条目才算真产物（防止留下半包）。加密包要带密码再列。"""
    try:
        cmd = [SEVEN_ZIP, "l", "-ba"]
        if password:
            cmd.append(f"-p{password}")
        cmd.append(str(path))
        r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                           stdin=subprocess.DEVNULL)
        if r.returncode != 0:
            err = (r.stderr or b"").decode("utf-8", "ignore")
            if "Cannot open encrypted archive" in err or "Wrong password" in err:
                return True, "已加密，跳过条目校验"
            return False, "产物无法读取"
        lines = [l for l in r.stdout.decode("utf-8", "ignore").splitlines() if l.strip()]
        return (len(lines) > 0), f"{len(lines)} 个条目"
    except Exception as e:
        return False, str(e)


def verify_archive_full(path, password=None):
    """
    完整数据校验（对应安全审计 P1-2 复议）：用 7z t 真正读一遍解压数据。
    `7z l` 只解析目录，数据区损坏或分卷截断时仍可能列出条目，因此删除源文件前必须走 t。
    """
    try:
        cmd = [SEVEN_ZIP, "t", "-y"]
        if password:
            cmd.append(f"-p{password}")
        cmd.append(str(path))
        r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                           stdin=subprocess.DEVNULL)
        out = (r.stdout or b"").decode("utf-8", "ignore") + (r.stderr or b"").decode("utf-8", "ignore")
        if r.returncode == 0:
            n = re.search(r"Files:\s*(\d+)", out)
            return True, (f"{n.group(1)} 个文件数据校验通过" if n else "数据校验通过")
        if "Wrong password" in out or "Cannot open encrypted" in out:
            return False, "密码不正确，无法完成数据校验"
        if "Missing volume" in out or "Unexpected end" in out:
            return False, "分卷缺失或数据不完整"
        return False, f"数据校验失败（退出码 {r.returncode}）"
    except Exception as e:
        return False, str(e)


def verify_volume_set(first_part, password=None):
    """
    分卷集合独立校验（对应安全审计 P1-2）：
    1) 编号必须从 .001 起连续、无缺口；
    2) 用 7-Zip 以第一片为入口做完整数据测试（t），缺卷/损坏/口令不符都会失败。
    返回 (ok, 说明)。只有 ok 为真才允许执行 del_after 删除源文件。
    """
    first_part = Path(first_part)
    m = re.match(r"^(?P<base>.*)\.(\d{3})$", first_part.name)
    if not m:
        return False, "不是标准分卷命名（.001 起）"
    stem = first_part.parent / m.group("base")
    nums = []
    for p in stem.parent.glob(stem.name + ".*"):
        tail = p.name[len(stem.name):]
        if tail.startswith(".") and tail[1:].isdigit():
            nums.append(int(tail[1:]))
    if not nums:
        return False, "未发现任何分卷编号"
    nums.sort()
    if nums != list(range(1, len(nums) + 1)):
        return False, f"分卷编号不连续：{nums}"
    ok, detail = verify_archive_full(first_part, password)
    if not ok:
        return False, f"分卷集合数据测试未通过（{detail}）"
    return True, f"{len(nums)} 片连续，{detail}"


def run_compress(sources, out_path, fmt="7z", password=None, volume=None,
                 del_after=False, dry_run=False, target_size=None):
    """
    压缩（A1 原子写入 + A2 不覆盖 + 产物校验）。
    先写 <名字>.tmp，校验通过才改名到目标；中途失败/取消一律清理临时文件。
    target_size：按目标体积切分（等价 -v，每片不超过该体积，如 10M/500M）。
    """
    sources = [Path(s) for s in sources]
    if not sources:
        log("没有可压缩的源")
        return False
    out_path = unique_path(Path(out_path))
    out_path.parent.mkdir(parents=True, exist_ok=True)
    if dry_run:
        log(f"[plan] 将生成：{out_path}" + (f"（按 {target_size} 分片）" if target_size else ""))
        return True

    tmp = out_path.with_name(out_path.name + ".tmp")
    vol = volume or target_size
    try:
        if tmp.exists():
            tmp.unlink()
    except Exception:
        pass

    try:
        if fmt == "tar":
            cmd = [SEVEN_ZIP, "a", "-ttar", str(tmp)] + [str(s) for s in sources]
        else:
            t = "7z" if fmt == "7z" else "zip"
            cmd = [SEVEN_ZIP, "a", f"-t{t}", "-y", str(tmp)]
            if password:
                cmd.append(f"-p{password}")
                if fmt == "7z":
                    cmd.append("-mhe=on")  # 7z 连文件名一起加密
            if vol:
                cmd.append(f"-v{vol}")
            cmd += [str(s) for s in sources]
        r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                           stdin=subprocess.DEVNULL)
        if r.returncode != 0:
            sys.stdout.write(r.stdout.decode("utf-8", "ignore"))
            sys.stdout.write(r.stderr.decode("utf-8", "ignore"))
            return False

        produced = []
        if vol:
            parts = sorted(tmp.parent.glob(tmp.name + ".*"))
            if not parts:
                log("分卷产物缺失")
                return False
            for part in parts:
                suffix = part.name[len(tmp.name):]        # 如 ".001"
                dst = out_path.with_name(out_path.name + suffix)
                if dst.exists():
                    dst = unique_path(dst)
                part.replace(dst)
                produced.append(dst)
            # 分卷必须独立校验整条集合，校验不过就不删源、不报成功
            vol_ok, vol_detail = verify_volume_set(produced[0], password)
            if not vol_ok:
                log(f"分卷校验失败（{vol_detail}），已清理分卷产物并保留全部源文件")
                for p in produced:
                    try:
                        p.unlink()
                    except Exception:
                        pass
                return False
            log(f"分卷校验通过：{vol_detail}")
        else:
            if not tmp.is_file() or tmp.stat().st_size == 0:
                log("产物为空，已丢弃")
                return False
            ok_v, detail = verify_archive_full(tmp, password)
            if not ok_v:
                log(f"产物校验失败（{detail}），已丢弃临时文件")
                return False
            tmp.replace(out_path)
            produced.append(out_path)

        log(f"{T('compress_ok')}{out_path}" + (f"（共 {len(produced)} 片）" if vol else f"（{produced[0].stat().st_size} 字节）"))
        if del_after:
            for s in sources:
                try:
                    shutil.rmtree(s) if s.is_dir() else s.unlink()
                    log(f"已删除源：{s}")
                except Exception as e:
                    log(f"delete source fail {s}: {e}")
        return True
    except KeyboardInterrupt:
        log("已取消，临时文件已清理")
        return False
    finally:
        try:
            if tmp.exists():
                tmp.unlink()
        except Exception:
            pass


def auto_output(sources, fmt):
    base = Path(sources[0])
    stem = base.stem if base.is_file() else base.name
    parent = base.parent if base.is_file() else base.parent
    name = stem + "." + fmt
    out = parent / name
    n = 1
    while out.exists():
        out = parent / f"{stem}_{n}.{fmt}"; n += 1
    return out


# =====================================================
# 包检测 / 嵌套树 / 压缩率对比（D1 / D2 / D3）
# =====================================================
EXT_HINT = {
    ".zip": "zip", ".7z": "7z", ".rar": "rar", ".tar": "tar", ".gz": "gzip",
    ".tgz": "tar", ".bz2": "bzip2", ".tbz2": "tar", ".xz": "xz", ".txz": "tar",
    ".lz4": "lz4", ".z01": "zip", ".part1.rar": "rar",
}


def human(n):
    if n is None or n < 0:
        return "—"
    x = float(n)
    for u in ("B", "KB", "MB", "GB", "TB"):
        if x < 1024 or u == "TB":
            return (f"{int(x)} {u}" if u == "B" else f"{x:.1f} {u}")
        x /= 1024
    return f"{x:.1f} TB"


def archive_meta(path):
    """用 7z l -slt 读条目数 / 原始大小 / 是否有加密条目"""
    meta = {"entries": -1, "size": -1, "encrypted": False, "error": None}
    if not SEVEN_ZIP:
        meta["error"] = "未找到 7z"
        return meta
    try:
        r = subprocess.run([SEVEN_ZIP, "l", "-slt", str(path)],
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                           stdin=subprocess.DEVNULL)
    except Exception as e:
        meta["error"] = str(e)
        return meta
    text = r.stdout.decode("utf-8", "ignore")
    if r.returncode != 0 and "Everything is Ok" not in text:
        err = (r.stderr or b"").decode("utf-8", "ignore").strip()
        meta["error"] = err.splitlines()[-1] if err else "无法读取（可能整包加密或已损坏）"
    cur, entries, total = {}, 0, 0
    blocks = []
    for line in text.splitlines():
        s = line.strip()
        if not s:
            if cur:
                blocks.append(cur); cur = {}
            continue
        if " = " in s:
            k, v = s.split(" = ", 1)
            cur[k.strip()] = v.strip()
    if cur:
        blocks.append(cur)
    for b in blocks:
        p = b.get("Path", "")
        if not p or p == str(path) or b.get("Folder") == "+" and not b.get("Size"):
            continue
        entries += 1
        try:
            total += int(b.get("Size", "0") or 0)
        except Exception:
            pass
        if b.get("Encrypted", "").strip() == "+":
            meta["encrypted"] = True
    meta["entries"] = entries
    meta["size"] = total
    return meta


def volume_state(path):
    """分卷完整性：找出同组分卷，缺片就报出来"""
    info = get_volume_info(path)
    if not info:
        return None
    folder, base, typ = path.parent, info["base"], info["type"]
    if typ == "rar":
        parts = sorted(folder.glob(base + ".part*.rar"))
        idxs = []
        for q in parts:
            m = re.search(r"\.part(\d+)\.rar$", q.name, re.I)
            if m:
                idxs.append(int(m.group(1)))
    elif typ == "zip":
        parts = sorted(folder.glob(base + ".z[0-9][0-9]"))
        idxs = []
        for q in parts:
            m = re.search(r"\.z(\d\d)$", q.name, re.I)
            if m:
                idxs.append(int(m.group(1)))
    else:  # 7z / zip 的 .001 式
        parts = sorted(folder.glob(f"{base}.{typ}.[0-9][0-9][0-9]"))
        idxs = []
        for q in parts:
            m = re.search(r"\.(\d+)$", q.name)
            if m:
                idxs.append(int(m.group(1)))
    if not idxs:
        return None
    missing = [i for i in range(min(idxs), max(idxs) + 1) if i not in idxs]
    return {"count": len(idxs), "missing": missing, "first": parts[0].name if parts else ""}


def inspect_one(f):
    """对单个文件做检测，返回结构化结果（D1）"""
    f = Path(f)
    real = detect_header(f)
    ext = f.suffix.lower()
    size = f.stat().st_size if f.exists() else 0
    ext_guess = EXT_HINT.get(ext)
    if ext in (".gz", ".bz2", ".xz") and f.name.lower().endswith((".tar.gz", ".tar.bz2", ".tar.xz")):
        ext_guess = "tar"
    name_warn = ""
    ext_key = ext.lstrip(".")
    if real and ext_guess and real != ext_guess:
        name_warn = f"后缀写的是 {ext}，实际是 {real}"
    elif real and not ext_guess and ext and not ext.isdigit():
        name_warn = f"后缀 {ext} 看不出格式，实际是 {real}"
    elif real and ext_key and ext_key in ("zip", "7z", "rar") and real != ext_key:
        name_warn = f"后缀 {ext} 与真实格式 {real} 不符（可能改过后缀）"

    res = {
        "file": str(f),
        "size": size,
        "real_format": real,
        "ext": ext,
        "name_warning": name_warn,
        "entries": -1,
        "raw_size": -1,
        "encrypted": False,
        "ratio": None,
        "volumes": volume_state(f),
        "error": None,
    }
    if real:
        m = archive_meta(f)
        res["entries"] = m["entries"]
        res["raw_size"] = m["size"]
        res["encrypted"] = m["encrypted"]
        res["error"] = m["error"]
        if m["size"] > 0 and size > 0:
            res["ratio"] = round(size / m["size"] * 100, 1)
    return res


def advice_for(res):
    """按检测结果给出"该怎么办"的一句话建议"""
    if not res["real_format"]:
        if res["size"] == 0:
            return "空文件（0 字节）"
        return "不是可识别的压缩包（可能是被截断/加密的私有格式，或根本不是包）"
    tips = []
    if res["volumes"]:
        v = res["volumes"]
        if v["missing"]:
            tips.append(f"分卷缺片：第 {', '.join(map(str, v['missing']))} 片没找到，补齐后从第一片开始解")
        else:
            tips.append(f"分卷完整（{v['count']} 片），从 {v['first']} 开始解")
    if res["error"] and "密码" in (res["error"] or ""):
        tips.append("需要密码（或整包加密了文件名，7z -mhe=on 就是这种）；知道密码就用 `unlock` 批量去密码")
    if res["encrypted"]:
        tips.append("含加密条目，需要密码")
    if res["ratio"] and res["ratio"] > 200:
        tips.append(f"包体是原内容的 {res['ratio']}%，属于膨胀包/压力测试样本，解压后不会变小")
    if res["entries"] > 20000:
        tips.append(f"{res['entries']} 个条目偏多，安卓端建议先看内存")
    if not tips:
        tips.append("正常包，直接解即可")
    return "；".join(tips)


def quick_line(q):
    """清单用的一行摘要：真实格式 + 后缀是否相符 + 大小（不读内部条目，快）"""
    fmt = detect_header(q)
    ext = q.suffix.lower().lstrip(".")
    expect = {"tgz": "gz", "tbz": "bz2", "tbz2": "bz2"}.get(ext, ext)
    arch_exts = {"zip", "7z", "rar", "tar", "gz", "tgz", "xz", "bz2", "lz4"}
    warn = ""
    if fmt and expect in arch_exts and expect != fmt:
        warn = f"  ⚠ 后缀是 .{ext}，内容其实是 {fmt}"
    return f"{fmt or '未知'}{warn}  ·  {human(q.stat().st_size)}"


def cmd_inspect(targets, as_json=False):
    report, ok_any = [], False
    for t in targets:
        p = Path(str(t).strip().strip('"'))
        if not p.exists():
            log(f"路径不存在：{p}")
            continue
        if p.is_file():
            files = [p]
            total_files = 1
            candidates = [p]
        else:
            all_files = [q for q in sorted(p.rglob("*")) if q.is_file()]
            total_files = len(all_files)
            candidates = [q for q in all_files if detect_header(q)]
            files = candidates[:20]
        # 目录场景先给「哪些是压缩包」的清单，和安卓端保持一致
        if not p.is_file() and not as_json:
            print("=" * 60)
            print(f"📂 目录：{p}")
            more = f"（只检测前 {len(files)} 个，另有 {len(candidates) - len(files)} 个未处理）" \
                if len(candidates) > len(files) else ""
            print(f"   共扫描 {total_files} 个文件，其中 {len(candidates)} 个是压缩包{more}")
            if not candidates:
                print("   这个目录里没找到压缩包（后缀和文件头都试过了）")
                print()
            for i, q in enumerate(files, 1):
                print(f"   {i}. {q.name}  —  {quick_line(q)}")
            if candidates:
                print()
                print("—— 以下逐个检测 ——")
                print()
        for f in files:
            r = inspect_one(f)
            report.append(r)
            ok_any = True
            if as_json:
                continue
            print("=" * 60)
            print(f"📦 {f.name}    ({human(r['size'])})")
            print(f"   真实格式 : {r['real_format'] or '未知'}" + (f"   [后缀 {r['ext'] or '无'}]" if r['ext'] else ""))
            if r["name_warning"]:
                print(f"   ⚠ {r['name_warning']}")
            if r["real_format"]:
                print(f"   条目数   : {r['entries'] if r['entries'] >= 0 else '读不到'}")
                print(f"   解压后约 : {human(r['raw_size'])}" + (f"   （包体占 {r['ratio']}%）" if r["ratio"] else ""))
                print(f"   加密     : {'是' if r['encrypted'] else '否'}")
            if r["volumes"]:
                v = r["volumes"]
                print(f"   分卷     : {v['count']} 片" + (f"，缺 {v['missing']}" if v["missing"] else "，完整"))
            if r["error"]:
                print(f"   读取提示 : {r['error']}")
            print(f"   ➜ 建议   : {advice_for(r)}")
            print()
    if as_json:
        print(json.dumps({"ok": ok_any, "reports": report}, ensure_ascii=False, indent=2))
    return ok_any


def cmd_tree(path, max_depth=8, as_json=False):
    """嵌套树：逐层解到临时目录，看它能钻几层、断在哪层（D2）"""
    root = Path(str(path).strip().strip('"'))
    if not root.exists():
        log(f"路径不存在：{root}")
        return False
    layers, cur, depth = [], root, 0
    tmp = Path(tempfile.mkdtemp(prefix="do_tree_"))
    ok = True
    try:
        while depth < max_depth:
            fmt = detect_header(cur)
            if not fmt:
                layers.append({"depth": depth, "name": cur.name, "format": None,
                               "note": "不是压缩包，链到此为止"})
                break
            d = tmp / f"L{depth}"
            d.mkdir(parents=True, exist_ok=True)
            r = subprocess.run([SEVEN_ZIP, "x", "-y", f"-o{d}", str(cur)],
                               stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                               stdin=subprocess.DEVNULL)
            if r.returncode != 0:
                layers.append({"depth": depth, "name": cur.name, "format": fmt,
                               "note": "解不开（可能需要密码/分卷不全/损坏）"})
                ok = False
                break
            inner = [q for q in d.rglob("*") if q.is_file() and detect_header(q)]
            layers.append({"depth": depth, "name": cur.name, "format": fmt,
                           "children": len([q for q in d.rglob("*") if q.is_file()]),
                           "inner_archives": len(inner)})
            if len(inner) == 1:
                cur = inner[0]
                depth += 1
                continue
            elif len(inner) > 1:
                layers.append({"depth": depth + 1, "name": "—", "format": None,
                               "note": f"本层有 {len(inner)} 个压缩包，是多分支而不是单链，树到此为止"})
            break
        else:
            layers.append({"depth": depth, "name": "—", "format": None,
                           "note": f"已到 {max_depth} 层上限（默认深挖上限）"})
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    if as_json:
        print(json.dumps({"ok": ok, "layers": layers}, ensure_ascii=False, indent=2))
        return ok
    print("=" * 60)
    print(f"🪆 嵌套树：{root.name}")
    for i, L in enumerate(layers):
        if L.get("format"):
            print(f"  第 {L['depth'] + 1} 层  {L['name']}  →  {L['format']}"
                  + (f"（本层 {L.get('children', 0)} 个文件，其中 {L.get('inner_archives', 0)} 个仍是包）"
                     if L.get("children") is not None else ""))
        else:
            print(f"         ↳ {L.get('note')}")
    print()
    return ok


def _pad(s, w):
    """按显示宽度补空格（中文算 2 格），让表格不错位"""
    s = str(s)
    vis = sum(2 if ord(c) > 0x2E80 else 1 for c in s)
    return s + " " * max(0, w - vis)


def cmd_bench(sources, formats=("zip", "7z", "tar"), as_json=False):
    """压缩率对比实验室：同一批文件用不同格式各压一遍（D3）"""
    srcs = [Path(str(s).strip().strip('"')) for s in sources if Path(str(s).strip().strip('"')).exists()]
    if not srcs:
        log("没有可压缩的源")
        return False
    raw = 0
    for s in srcs:
        if s.is_dir():
            raw += sum(q.stat().st_size for q in s.rglob("*") if q.is_file())
        else:
            raw += s.stat().st_size
    tmp = Path(tempfile.mkdtemp(prefix="do_bench_"))
    rows, all_ok = [], True
    global QUIET
    old_q = QUIET
    QUIET = True
    try:
        for fmt in formats:
            out = tmp / f"bench_{len(rows)}.{fmt}"
            t0 = time.time()
            ok = run_compress(srcs, out, fmt=fmt)
            dt = time.time() - t0
            if not ok or not out.exists():
                all_ok = False
                rows.append({"format": fmt, "ok": False, "size": -1, "ratio": None, "seconds": round(dt, 2)})
                continue
            sz = out.stat().st_size
            rows.append({"format": fmt, "ok": True, "size": sz,
                         "ratio": round(sz / raw * 100, 1) if raw else None,
                         "seconds": round(dt, 2)})
    finally:
        QUIET = old_q
        shutil.rmtree(tmp, ignore_errors=True)

    if as_json:
        print(json.dumps({"ok": all_ok, "raw_size": raw, "rows": rows}, ensure_ascii=False, indent=2))
        return all_ok
    print("=" * 60)
    print(f"🧪 压缩率对比：{len(srcs)} 个源，原始 {human(raw)}")
    print(_pad("格式", 8) + _pad("产物大小", 12) + _pad("压缩率", 10) + "耗时")
    for r in rows:
        if not r["ok"]:
            print(_pad(r["format"], 8) + _pad("失败", 12) + _pad("—", 10) + f"{r['seconds']}s")
        else:
            print(_pad(r["format"], 8) + _pad(human(r["size"]), 12)
                  + _pad(f"{r['ratio']}%", 10) + f"{r['seconds']}s")
    best = [r for r in rows if r["ok"]]
    if best:
        b = min(best, key=lambda x: x["size"])
        print(f"\n最省体积：{b['format']}（{human(b['size'])}，原体积的 {b['ratio']}%）")
    print()
    return all_ok


# =====================================================
# Interactive / parsing
# =====================================================
# =====================================================
# 批量去密码（逻辑移植自「批量去压缩包密码 / Python 方案」，加固了原子写入与条目校验）
# 规则：未加密→跳过；已知密码→解压→无密码重打包→校验→放回原位→删原包；
#      记不得→原样移入「密码暂时未知」；任何一步失败都保留原包。
# =====================================================
UNLOCK_EXTS = (".zip", ".7z", ".rar", ".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz2")


def unlock_fmt(path):
    p = str(path).lower()
    if p.endswith((".tar.gz", ".tgz")):
        return "targz"
    if p.endswith((".tar.bz2", ".tbz2")):
        return "tarbz2"
    if p.endswith(".zip"):
        return "zip"
    if p.endswith(".7z"):
        return "7z"
    if p.endswith(".rar"):
        return "rar"
    if p.endswith(".tar"):
        return "tar"
    return "other"


def find_rar_exe():
    """重打包 rar 必须有 WinRAR 的 Rar.exe（7-Zip 只能解 rar，不能生成）"""
    cands = [
        APP_DIR / "tools" / "WinRAR" / "Rar.exe",
        Path(r"C:\Program Files\WinRAR\Rar.exe"),
        Path(r"C:\Program Files (x86)\WinRAR\Rar.exe"),
        Path(r"D:\Program Files\WinRAR\Rar.exe"),
    ]
    for c in cands:
        if c.exists():
            return str(c)
    return shutil.which("Rar") or shutil.which("rar")


def _tar_member_unsafe_reason(dest, member):
    """
    校验单个 tar 成员是否允许落地到 dest 内。
    返回 None 表示安全；返回字符串表示拒绝原因。
    拒绝：空名、NUL、绝对路径、盘符、UNC、.. 穿越、符号/硬链接、设备/FIFO、
          含 NTFS 备用数据流写法、规范化后逃出 dest。
    """
    name = member.name or ""
    if not name or "\x00" in name:
        return "成员名为空或含 NUL 字符"
    unified = name.replace("\\", "/")
    if unified.startswith("//"):
        return f"UNC 路径：{name}"
    if unified.startswith("/"):
        return f"绝对路径：{name}"
    if len(unified) >= 2 and unified[1] == ":":
        return f"盘符路径：{name}"
    parts = [p for p in unified.split("/") if p not in ("", ".")]
    if any(p == ".." for p in parts):
        return f"含上级目录引用：{name}"
    if any(len(p) == 2 and p[1] == ":" for p in parts):
        return f"内嵌盘符：{name}"
    if any(":" in p for p in parts):
        return f"含备用数据流写法：{name}"
    if member.issym() or member.islnk():
        return f"链接成员（不创建）：{name}"
    if member.ischr() or member.isblk() or member.isfifo() or member.isdev():
        return f"设备或 FIFO 成员（不创建）：{name}"
    base = Path(dest).resolve()
    target = (base / Path(*parts)).resolve() if parts else base
    try:
        target.relative_to(base)
    except ValueError:
        return f"规范化后逃出目标目录：{name}"
    return None


def u_test(archive, pwd):
    """只测密码，不落地解压"""
    fmt = unlock_fmt(archive)
    if fmt in ("tar", "targz", "tarbz2"):
        return True
    if not SEVEN_ZIP:
        return False
    args = [f"-p{pwd}"] if pwd else ["-p"]
    r = subprocess.run([SEVEN_ZIP, "t", "-y"] + args + [str(archive)],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                       stdin=subprocess.DEVNULL)
    return r.returncode == 0


def u_extract(archive, pwd, dest):
    Path(dest).mkdir(parents=True, exist_ok=True)
    fmt = unlock_fmt(archive)
    if fmt in ("tar", "targz", "tarbz2"):
        try:
            with tarfile.open(str(archive), "r:*") as tf:
                # 先全量校验成员路径，任何一项不安全都不落地任何文件
                unsafe = []
                for m in tf.getmembers():
                    why = _tar_member_unsafe_reason(dest, m)
                    if why:
                        unsafe.append(why)
                if unsafe:
                    return False, ("包内存在不安全的成员，已中止解压且未写入任何文件："
                                   + "；".join(unsafe[:5])
                                   + (f"（共 {len(unsafe)} 项）" if len(unsafe) > 5 else ""))
                # 校验通过：优先用标准库 data filter（3.12+ 默认具备），它再做一次同等约束
                if hasattr(tarfile, "data_filter"):
                    tf.extractall(str(dest), filter="data")
                else:
                    tf.extractall(str(dest))
            return True, "ok"
        except Exception as e:
            return False, str(e)
    args = [f"-p{pwd}"] if pwd else ["-p"]
    r = subprocess.run([SEVEN_ZIP, "x", "-y", f"-o{dest}"] + args + [str(archive)],
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                       stdin=subprocess.DEVNULL)
    return r.returncode == 0, (r.stderr or b"").decode("utf-8", "ignore")


def u_repack_in(cwd, names, out_archive, fmt):
    """
    把 cwd 下的一组顶层项（names）无密码打包为 out_archive。
    用 cwd + 名字而不是绝对路径，保证包内不出现盘符/上级目录，条目名与原包一致。
    """
    cwd = Path(cwd)
    names = [str(n) for n in names]
    if not names:
        return False, "没有可打包的内容"
    out_archive = Path(out_archive)
    out_archive.parent.mkdir(parents=True, exist_ok=True)
    if out_archive.exists():
        try:
            out_archive.unlink()
        except Exception:
            pass

    if fmt in ("tar", "targz", "tarbz2"):
        mode = {"tar": "w", "targz": "w:gz", "tarbz2": "w:bz2"}[fmt]
        try:
            with tarfile.open(str(out_archive), mode) as tf:
                for n in names:
                    tf.add(str(cwd / n), arcname=n)
            return True, "ok"
        except Exception as e:
            return False, str(e)

    if fmt == "rar":
        rar = find_rar_exe()
        if not rar:
            return False, "重打包 rar 需要 WinRAR 的 Rar.exe（7-Zip 只能解 rar，不能生成）"
        r = subprocess.run([rar, "a", "-ep1", "-r", "-y", "-idq", str(out_archive)] + names,
                           cwd=str(cwd), stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                           stdin=subprocess.DEVNULL)
        return r.returncode == 0, (r.stderr or b"").decode("utf-8", "ignore")

    if not SEVEN_ZIP:
        return False, "未找到 7z.exe"
    tflag = "-tzip" if fmt == "zip" else "-t7z"
    r = subprocess.run([SEVEN_ZIP, "a", tflag, "-y", "-mx=5", str(out_archive)] + names,
                       cwd=str(cwd), stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                       stdin=subprocess.DEVNULL)
    return r.returncode == 0, (r.stderr or b"").decode("utf-8", "ignore")


def u_repack(src_dir, out_archive, fmt):
    """把目录内容无密码重打包（不额外套一层目录）"""
    src = Path(src_dir)
    items = sorted([p.name for p in src.iterdir()])
    if not items:
        return False, "解出来的内容为空"
    return u_repack_in(src, items, out_archive, fmt)


def _u_count_files(d):
    return sum(1 for p in Path(d).rglob("*") if p.is_file())


def _u_count(path, pwd=None):
    """条目数，用于"重打包有没有丢东西"的对照"""
    try:
        m = archive_meta(path)
        return m["entries"]
    except Exception:
        return -1


def unlock_one(archive, last_pwd, unknown_dir, work_root, preset_pwd=None, trace=None):
    """
    处理单个包：按原嵌套层数逐层剥，每层用原格式、原文件名无密码重打包，最后套回原来的层序。
    返回 (状态, 说明, 记住的密码)。trace 传入 list 时，会把每层做了什么写进去。
    """
    archive = Path(archive)
    name = archive.name
    if unlock_fmt(archive) == "other":
        return "skip", "不是支持的压缩格式，已原样保留", last_pwd

    work = Path(work_root)
    MAX_DEPTH = 10
    layers = []            # 每层：文件名 / 格式 / 解压目录 / 原本是否加密
    cur = archive
    depth = 0

    def _to_unknown(why):
        Path(unknown_dir).mkdir(parents=True, exist_ok=True)
        dst = unique_path(Path(unknown_dir) / name)
        try:
            shutil.move(str(archive), str(dst))
        except Exception as e:
            return "fail", f"归入未知文件夹失败：{e}，已保留原包", last_pwd
        return "unknown", f"{why}，已归入「{Path(unknown_dir).name}」：{dst.name}", last_pwd

    # ---------- 1) 逐层下钻 ----------
    while depth < MAX_DEPTH:
        if not detect_header(cur):
            break
        fmt = unlock_fmt(cur)
        if fmt == "other":
            break
        enc = not u_test(cur, "")
        pwd_used = ""
        if enc:
            pwd_used = None
            for cand in (last_pwd, preset_pwd):
                if cand and u_test(cur, cand):
                    pwd_used = cand
                    break
            while pwd_used is None:
                # 非交互场景（脚本/管道）不反复问，直接判失败
                if preset_pwd and not sys.stdin.isatty() and preset_pwd != last_pwd:
                    return "fail", f"第 {depth + 1} 层 {cur.name} 命令行密码不对，已保留原包", last_pwd
                try:
                    pw = input(T("unlock_pwd") + f" [{depth + 1}/{cur.name}] ").strip()
                except EOFError:
                    pw = ""
                if pw == "":
                    return _to_unknown(f"第 {depth + 1} 层密码未提供")
                if u_test(cur, pw):
                    pwd_used = pw
                else:
                    print("  ❌ 密码错误或解不开，请重试")

        d = work / f"L{depth}"
        shutil.rmtree(d, ignore_errors=True)
        ok, out = u_extract(cur, pwd_used, d)
        if not ok:
            return "fail", f"第 {depth + 1} 层 {cur.name} 解压失败，已保留原包", last_pwd
        layers.append({"name": cur.name, "fmt": fmt, "dir": d, "encrypted": enc})
        if pwd_used:
            last_pwd = pwd_used
        if trace is not None:
            trace.append(f"第{depth + 1}层 {cur.name}（{fmt}，{'有密码→已解开' if enc else '原本无密码'}）")

        inner = [q for q in d.rglob("*") if q.is_file() and detect_header(q)]
        if len(inner) == 1 and depth + 1 < MAX_DEPTH:
            cur = inner[0]
            depth += 1
            continue
        break

    if not layers:
        return "skip", "没有可识别的压缩包层，已原样保留", last_pwd

    # 整条链都没有密码 → 不用重打包，原样保留（省时且零风险）
    if not any(L["encrypted"] for L in layers):
        return "skip", f"全程无密码（{len(layers)} 层），已原样保留", last_pwd

    # ---------- 2) 反向重打包：最内层 → 外层，每层沿用原格式与原文件名，全部不加密 ----------
    rebuild = work / "rebuild"
    prev = None
    pkg = None
    for i in range(len(layers) - 1, -1, -1):
        L = layers[i]
        out_dir = rebuild / f"L{i}"
        out_dir.mkdir(parents=True, exist_ok=True)
        out_path = out_dir / L["name"]
        if prev is None:
            cwd = Path(L["dir"])
            names = sorted(p.name for p in cwd.iterdir())
            if not names:
                return "fail", "最内层解出来是空的，已保留原包", last_pwd
        else:
            cwd = prev.parent
            names = [prev.name]
        ok, msg = u_repack_in(cwd, names, out_path, L["fmt"])
        if not ok:
            return "fail", f"第 {i + 1} 层（{L['name']}）重打包失败，已保留原包：{msg.strip()[-140:]}", last_pwd
        prev = out_path
        pkg = out_path

    # ---------- 3) 校验：新包逐层空密码可解 + 最内层文件数不缩水 ----------
    orig_files = _u_count_files(layers[-1]["dir"])
    vroot = work / "verify"
    cur_v, v = pkg, 0
    new_files = -1
    while detect_header(cur_v) and v < MAX_DEPTH:
        if not u_test(cur_v, ""):
            return "fail", f"新包第 {v + 1} 层仍有密码，已保留原包", last_pwd
        vd = vroot / f"V{v}"
        shutil.rmtree(vd, ignore_errors=True)
        ok, _ = u_extract(cur_v, "", vd)
        if not ok:
            return "fail", "新包解压校验失败，已保留原包", last_pwd
        inner = [q for q in vd.rglob("*") if q.is_file() and detect_header(q)]
        if len(inner) == 1 and v + 1 < MAX_DEPTH:
            cur_v = inner[0]
            v += 1
            continue
        new_files = _u_count_files(vd)
        break
    if new_files >= 0 and orig_files != new_files:
        return "fail", f"新包内容不一致（{orig_files} → {new_files} 个文件），已保留原包", last_pwd

    # ---------- 4) 落位：备份 → 换上新包 → 删备份 ----------
    backup = work / f"backup_{name}"
    try:
        shutil.move(str(archive), str(backup))
        shutil.move(str(pkg), str(archive))
    except Exception as e:
        if backup.exists() and not archive.exists():
            try:
                shutil.move(str(backup), str(archive))
            except Exception:
                pass
        return "fail", f"落位失败：{e}，已保留原包", last_pwd
    try:
        backup.unlink()
    except Exception:
        pass

    desc = " → ".join(f"{L['name']}[{L['fmt']}]" for L in layers)
    return "done", (f"已去密码并放回原位（{len(layers)} 层：{desc}），"
                    f"校验通过 {new_files if new_files >= 0 else orig_files} 个文件一致"), last_pwd


def cmd_unlock(targets, preset_pwd=None, as_json=False):
    """批量去密码入口（B 系列：支持 --json 与固定退出码）"""
    files = []
    for t in targets:
        p = Path(str(t).strip().strip('"'))
        if p.is_file() and p.name.lower().endswith(UNLOCK_EXTS):
            files.append(p)
        elif p.is_dir():
            for q in sorted(p.rglob("*")):
                if q.is_file() and q.name.lower().endswith(UNLOCK_EXTS):
                    files.append(q)
    if not files:
        print("没有找到可去密码的压缩包（支持 .zip .7z .rar .tar .tar.gz .tar.bz2）",
              file=sys.stderr)
        return None

    base_dir = files[0].parent
    unknown_dir = base_dir / T("unlock_unknown")
    try:
        base_dir.mkdir(parents=True, exist_ok=True)
        if not os.access(str(base_dir), os.W_OK):
            raise OSError
    except Exception:
        unknown_dir = APP_DIR / T("unlock_unknown")

    stats = {"done": 0, "unknown": 0, "fail": 0, "skip": 0}
    results = []
    last_pwd = None
    work_root = tempfile.mkdtemp(prefix="do_unlock_")
    try:
        for i, f in enumerate(files, 1):
            if not as_json:
                print("-" * 60)
                print(f"[{i}/{len(files)}] {f}")
            trace = []
            try:
                status, msg, last_pwd = unlock_one(f, last_pwd, unknown_dir, work_root,
                                                   preset_pwd, trace=trace)
            except KeyboardInterrupt:
                raise
            except Exception as e:
                status, msg = "fail", f"异常：{e}"
            stats[status] = stats.get(status, 0) + 1
            results.append({"file": str(f), "status": status, "message": msg,
                            "layers": trace})
            if not as_json:
                for line in trace:
                    print(f"    · {line}")
                icon = {"done": "✅", "unknown": "📁", "fail": "⚠", "skip": "⏭"}[status]
                print(f"  {icon} {msg}")
    finally:
        shutil.rmtree(work_root, ignore_errors=True)

    if as_json:
        print(json.dumps({"stats": stats, "results": results,
                          "unknown_dir": str(unknown_dir),
                          "temp_cleaned": not Path(work_root).exists()},
                         ensure_ascii=False, indent=2))
    else:
        print("-" * 60)
        print(f"本批完成：✅ {stats['done']} ｜ 📁 {stats['unknown']} ｜ "
              f"⚠ {stats['fail']} ｜ ⏭ {stats['skip']}")
        if stats["unknown"]:
            print(f"  未知文件夹：{unknown_dir}")
        print(f"  临时文件已清理：{not Path(work_root).exists()}")
    return stats


def split_paths(text):
    # 支持分号分隔；去引号空白
    return [x for x in re.split(r"[;；]", text) if x.strip()]

def ask_yes_no(prompt, default=False):
    a = input(prompt).strip().lower()
    if not a:
        return default
    return a in ("y", "yes", "是", "1")

def interactive():
    global DELETE_AFTER, LANG
    while True:
        print("\n" + "=" * 46)
        print(T("title"))
        print(T("lang_now"))
        print("=" * 46)
        print(T("m_extract"))
        print(T("m_compress"))
        print(T("m_unlock"))
        print(T("m_lang"))
        print(T("m_quit"))
        c = input(T("choose")).strip()
        if c == "0":
            print(T("bye")); break
        if c == "3":
            LANG = "en" if LANG == "zh" else "zh"
            continue
        if c == "1":
            raw = input(T("ask_target"))
            targets = split_paths(raw)
            targets = [t for t in targets if Path(t.strip().strip('"')).exists()]
            if not targets:
                print(T("bad_target") + raw); continue
            pwd = read_password(T("ask_pwd")).strip() or None
            DELETE_AFTER = ask_yes_no(T("ask_del"))
            if DELETE_AFTER:
                log(T("delete_yes"))
            run_extract(targets, init_pwd=pwd)
            _summary()
        elif c == "2":
            raw = input(T("ask_target"))
            srcs = [Path(x.strip().strip('"')) for x in split_paths(raw) if Path(x.strip().strip('"')).exists()]
            if not srcs:
                print(T("bad_target") + raw); continue
            fmt = (input(T("ask_fmt")).strip().lower() or "7z")
            if fmt not in ("7z", "zip", "tar"):
                fmt = "7z"
            out_raw = input(T("ask_out")).strip().strip('"')
            outp = Path(out_raw) if out_raw else auto_output(srcs, fmt)
            cpwd = read_password(T("ask_cpwd")).strip() or None
            vol = input(T("ask_vol")).strip().lower() or None
            da = ask_yes_no(T("ask_del"))
            run_compress(srcs, outp, fmt=fmt, password=cpwd, volume=vol, del_after=da)
            _summary()
        elif c == "4":
            raw = input(T("ask_target"))
            tg = [x.strip().strip('"') for x in split_paths(raw)]
            tg = [x for x in tg if Path(x).exists()]
            if not tg:
                print(T("bad_target") + raw); continue
            try:
                cmd_unlock(tg)
            except KeyboardInterrupt:
                print("\n已中断，未完成的包原样保留")
        else:
            continue
        input(T("press_enter"))

def _summary():
    print("-" * 40)
    print(T("done"))
    print(T("success_n") + str(success_count))
    print(T("pwd_fail_n") + str(password_fail_count))
    print(T("other_fail_n") + str(other_fail_count))
    print("-" * 40)


EXIT_OK, EXIT_PARAM, EXIT_RUN, EXIT_CANCEL = 0, 2, 3, 130


def read_pwd_stdin():
    """B3：密码只走 stdin，不落命令行历史"""
    try:
        line = sys.stdin.readline()
    except Exception:
        return None
    line = (line or "").rstrip("\r\n")
    return line or None


def _add_common(p):
    p.add_argument("--lang", default="zh", choices=["zh", "en"])
    p.add_argument("--json", action="store_true", help="机器可读 JSON 输出")


def cli(argv):
    """B1/B2/B3/B4/B5：子命令 + 固定退出码 + JSON + stdin 密码 + 预估"""
    global DELETE_AFTER, LANG, QUIET, JSON_MODE
    ap = argparse.ArgumentParser(        prog="do压缩包",
        description="do Archive Toolkit for Windows — 解压 / 压缩 / 检测 / 嵌套树 / 压缩率对比")
    ap.add_argument("--version", action="version", version=f"do压缩包 {APP_VERSION}")
    sub = ap.add_subparsers(dest="cmd", required=True)

    px = sub.add_parser("x", help="解压（支持分卷、嵌套）")
    px.add_argument("targets", nargs="+")
    px.add_argument("--pwd", default=None, help="[不推荐] 明文密码，会留在命令历史")
    px.add_argument("--pwd-stdin", action="store_true", help="从标准输入读密码（推荐）")
    px.add_argument("--delete", "--del", dest="delete", action="store_true", help="成功后删除原包")
    px.add_argument("--dry-run", action="store_true", help="只预估，不写盘")
    _add_common(px)

    pc = sub.add_parser("c", help="压缩（原子写入，不覆盖同名文件）")
    pc.add_argument("targets", nargs="+")
    pc.add_argument("-o", "--out", default=None)
    pc.add_argument("-f", "--fmt", default="7z", choices=["7z", "zip", "tar"])
    pc.add_argument("--pwd", default=None)
    pc.add_argument("--pwd-stdin", action="store_true")
    pc.add_argument("-v", "--volume", default=None, help="分卷大小，如 100m")
    pc.add_argument("--target-size", default=None, help="按目标体积分片，如 500M")
    pc.add_argument("--delete", "--del", dest="delete", action="store_true")
    pc.add_argument("--dry-run", action="store_true")
    _add_common(pc)

    pi = sub.add_parser("inspect", help="包检测：真实格式 / 是否改过后缀 / 加密 / 分卷缺片")
    pi.add_argument("targets", nargs="+")
    _add_common(pi)

    pt = sub.add_parser("tree", help="嵌套树：钻了几层、断在哪层")
    pt.add_argument("target")
    pt.add_argument("--depth", type=int, default=8)
    _add_common(pt)

    pb = sub.add_parser("bench", help="压缩率对比：同一批文件各格式压一遍")
    pb.add_argument("targets", nargs="+")
    pb.add_argument("--formats", default="zip,7z,tar")
    _add_common(pb)

    pplan = sub.add_parser("plan", help="只预估不写盘（等价 inspect）")
    pplan.add_argument("targets", nargs="+")
    _add_common(pplan)

    pu = sub.add_parser("unlock", help="批量去密码：解密包→无密码重打包→放回原位")
    pu.add_argument("targets", nargs="+")
    pu.add_argument("--pwd", default=None, help="[不推荐] 明文密码，会留在命令历史")
    pu.add_argument("--pwd-stdin", action="store_true", help="从标准输入读密码（推荐）")
    _add_common(pu)

    a = ap.parse_args(argv)
    LANG = getattr(a, "lang", "zh")
    if getattr(a, "json", False):
        QUIET = True
        JSON_MODE = True

    try:
        if a.cmd == "x":
            pwd = read_pwd_stdin() if a.pwd_stdin else a.pwd
            if a.pwd:
                print("警告：--pwd 明文密码会留在命令历史和进程列表，建议改用 --pwd-stdin",
                      file=sys.stderr)
            if a.dry_run:
                ok = cmd_inspect(a.targets, as_json=JSON_MODE)
                return EXIT_OK if ok else EXIT_RUN
            DELETE_AFTER = a.delete
            # 参数校验：路径不存在就是参数错（退出码 2），不能静默当成"0 个任务"返回成功
            missing = [t for t in a.targets if not Path(t).exists()]
            if missing:
                print("错误：路径不存在：" + "、".join(missing), file=sys.stderr)
                if len(missing) == len(a.targets):
                    return EXIT_PARAM
            run_extract([t for t in a.targets if Path(t).exists()], init_pwd=pwd)
            failed = password_fail_count + other_fail_count
            if JSON_MODE:
                print(json.dumps({"ok": failed == 0, "success": success_count,
                                  "password_failed": password_fail_count,
                                  "failed": other_fail_count}, ensure_ascii=False))
            else:
                _summary()
            return EXIT_OK if failed == 0 else EXIT_RUN

        if a.cmd == "c":
            pwd = read_pwd_stdin() if a.pwd_stdin else a.pwd
            if a.pwd:
                print("警告：--pwd 明文密码会留在命令历史，建议改用 --pwd-stdin", file=sys.stderr)
            srcs = [Path(t) for t in a.targets if Path(t).exists()]
            if not srcs:
                print("错误：没有找到可压缩的源路径", file=sys.stderr)
                return EXIT_PARAM
            outp = Path(a.out) if a.out else auto_output(srcs, a.fmt)
            ok = run_compress(srcs, outp, fmt=a.fmt, password=pwd, volume=a.volume,
                              del_after=a.delete, dry_run=a.dry_run,
                              target_size=a.target_size)
            if JSON_MODE:
                print(json.dumps({"ok": ok, "output": str(outp), "format": a.fmt},
                                 ensure_ascii=False))
            return EXIT_OK if ok else EXIT_RUN

        if a.cmd in ("inspect", "plan"):
            ok = cmd_inspect(a.targets, as_json=JSON_MODE)
            return EXIT_OK if ok else EXIT_RUN

        if a.cmd == "tree":
            ok = cmd_tree(a.target, max_depth=a.depth, as_json=JSON_MODE)
            return EXIT_OK if ok else EXIT_RUN

        if a.cmd == "bench":
            fmts = tuple(x.strip() for x in a.formats.split(",") if x.strip())
            ok = cmd_bench(a.targets, formats=fmts, as_json=JSON_MODE)
            return EXIT_OK if ok else EXIT_RUN

        if a.cmd == "unlock":
            pwd = read_pwd_stdin() if a.pwd_stdin else a.pwd
            if a.pwd:
                print("警告：--pwd 明文密码会留在命令历史，建议改用 --pwd-stdin", file=sys.stderr)
            st = cmd_unlock(a.targets, preset_pwd=pwd, as_json=JSON_MODE)
            if st is None:
                return EXIT_PARAM
            return EXIT_OK if (st["done"] + st["skip"]) == sum(st.values()) else EXIT_RUN

        print("未知子命令", file=sys.stderr)
        return EXIT_PARAM
    except KeyboardInterrupt:
        print("\n已取消", file=sys.stderr)
        return EXIT_CANCEL
    except Exception as e:
        print(f"运行错误：{e}", file=sys.stderr)
        return EXIT_RUN


def main():
    global DELETE_AFTER, LANG
    try:
        open(LOG_FILE, "w", encoding="utf-8").write(f"do archive V{APP_VERSION} log\n")
    except Exception:
        pass

    if not SEVEN_ZIP:
        print(T("no_7z"))
        return EXIT_RUN
    if not LZ4_EXE:
        print(T("no_lz4"))

    argv = sys.argv[1:]
    if argv and (argv[0] in ("x", "c", "inspect", "tree", "bench", "plan", "unlock")
                 or argv[0] in ("-h", "--help", "--version")):
        return cli(argv)

    # 拖拽：bat 把 %* 传进来，首参数不是子命令时视为解压目标
    if argv:
        targets = [t for t in argv if Path(t).exists()]
        if targets:
            run_extract(targets)
            _summary()
            try:
                input(T("press_enter"))
            except Exception:
                pass
            return EXIT_OK if (password_fail_count + other_fail_count) == 0 else EXIT_RUN

    interactive()
    return EXIT_OK


if __name__ == "__main__":
    sys.exit(main() or 0)
