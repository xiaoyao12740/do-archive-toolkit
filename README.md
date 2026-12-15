<div align="center">

# do压缩包 · do Archive Toolkit

**Windows 与 Android 双平台批量解压 / 压缩工具，界面支持中文与英文**
**A bilingual (Chinese / English) batch extractor & archiver for Windows and Android**

[![License: Non-Commercial](https://img.shields.io/badge/License-Non--Commercial-red)](#%E5%8D%8F%E8%AE%AE--license)
[![Platform: Windows](https://img.shields.io/badge/Windows-10%20%2F%2011-0078D4?logo=windows&logoColor=white)](./windows)
[![Platform: Android](https://img.shields.io/badge/Android-9%20--%2017-3DDC84?logo=android&logoColor=white)](./android)
[![Languages](https://img.shields.io/badge/i18n-%E4%B8%AD%E6%96%87%20%2F%20English%20%2F%20%E7%B9%81%E4%B8%AD%20%2F%20%E6%97%A5%E6%9C%AC%E8%AA%9E-6200EE)]()
[![Web WASM](https://img.shields.io/badge/Web%20WASM-7z%20%2F%20rar-6B2FD6)](https://do-archive-web.pages.dev/)

</div>

> 语言 / Languages：[简体中文](README.md) · [English](README_EN.md) · [繁體中文](README_zh-TW.md) · [日本語](README_ja.md)
>
> **本软件仅供个人学习与非商业用途。** 禁止出售、付费分发或用于商业代解压服务，完整条款见 [`LICENSE`](./LICENSE)。
> 本仓库仅调用 7-Zip / LZ4 / WinRAR 的公开命令行接口，不包含上述软件的专有源码。

---

## 下载

| 设备 | 文件 | 说明 |
|---|---|---|
| Windows 10 / 11 | [doArchive-Windows-portable.zip](../../releases/latest/download/doArchive-Windows-portable.zip) | 免安装整包，已内置 7-Zip 与 lz4 |
| Windows 10 / 11 | [doArchive.exe](../../releases/latest/download/doArchive.exe) | 单文件可执行程序，可放置于任意目录 |
| Android 9 – 17 | [doArchive-Android-v5.2.0.apk](../../releases/latest/download/doArchive-Android-v5.2.0.apk) | 安装包；需允许「安装未知来源应用」 |
| 浏览器（免安装） | [网页版 · WASM](https://do-archive-web.pages.dev/) | 7-Zip 运行于浏览器内，支持 7z / rar / 分卷 / 密码池 / 嵌套 |

- Windows：解压整包后双击 `解压.bat` / `压缩.bat`，或直接运行 `doArchive.exe`；也可将压缩包拖到 `.bat` 上。
- Android：首次运行授予文件访问权限；升级请覆盖安装，已保存的密码与设置会保留。
- Windows 端未做付费代码签名，SmartScreen 提示时选择「仍要运行」即可。

---

## 可靠性与安全边界

以下为本项目的实际行为，可在源码与日志中逐条核对：

**全程本地处理**
- 两端均不发起任何网络请求：Windows 端仅调用本地 7-Zip / lz4 命令行；Android 端为纯本地 Kotlin 实现；网页版的解压由浏览器内的 7-Zip WASM 完成，文件不会上传。
- 无账号体系、无统计上报、无广告 SDK。

**写入策略**
- 解压：内容先在临时工作目录生成，完成后移入目标目录；同名文件自动追加 `-1`、`-2` 等序号，不覆盖已有文件。
- 压缩：产物先写 `.tmp`，校验非空后改名到目标路径；失败或取消时清理临时文件。
- 解压失败（密码错误 / 包体损坏 / 预检拒绝）时清理已创建的空目录，原压缩包不做任何改动。

**删除原包的前置条件**
- 「解压成功后删除原压缩包」默认关闭，需手动开启。
- 开启后，仍须通过完整性校验：产出的文件条目数与包内声明一致、解压后总字节与声明值的偏差在阈值内，才会删除原包；校验不过则保留原包并在日志中说明原因。
- 压缩端同理，删除源文件亦需显式开启。

**格式判定**
- 以文件头魔数判定真实格式，不依赖扩展名，因此后缀被改动的压缩包（例如 `.jpg` 实为 zip）可被正确识别。
- 无法识别或算法不支持时，明确报告原因，不做静默降级。

**权限**
- Android 端仅申请文件访问与前台服务所需权限；Android 11 及以上在需要全盘访问时使用系统提供的「所有文件访问」授权，不申请无关权限。

---

## 界面预览

<p align="center">
  <img src="./assets/windows-terminal.png" alt="Windows 端运行界面" width="720">
</p>

| Android 主界面 | 设置页（主题 / 调度 / 双语） |
|:---:|:---:|
| <img src="./assets/android-main.png" width="260"> | <img src="./assets/android-settings.png" width="260"> |

---

## 功能

### Windows 端（`windows/`）

- 解压 zip / 7z / rar4 / tar / gz / bz2 / xz / lz4；压缩 7z / zip / tar，支持加密与分卷（rar 走 7-Zip 后端，RAR5 同样可解）
- 支持单个压缩包或整个目录作为输入
- 递归解压：解出的内容若仍是压缩包，继续处理，直至无嵌套
- 分卷识别：`part1.rar`、`z01`、`zip.001`、`7z.001` 整组处理
- 密码池：多个压缩包共用密码时自动复用；密码输入不回显明文
- 结果扁平化：解开的内容输出到压缩包同级目录，避免层层嵌套
- 可选的「成功后删除原包」，默认关闭
- 中英文界面切换
- 三种运行形态：单文件 `.exe`（无需 Python）、`.bat + .py`（可读源码）、`.ps1`
- 内置 7-Zip 与 lz4，无需额外安装

### Android 端（`android/`）

- 批量解压与压缩；支持加密 zip（AES-256）与加密 7z、分卷、嵌套解压
- 格式范围：zip / zip64 / 7z / tar / tar.gz / gz / bz2 / xz / lz4 / **RAR4**（RAR5 需 libarchive 原生库，当前安装包未内置，会明确报错而不是假成功）
- 密码本分为解密本与加密本，支持备份与导入
- 12 种主题，全页面联动，可自定义背景图与字体色
- 并发档位：低 / 中 / 高 / 自动 / 自定义
- 详细日志与简略日志可导出
- 包检测：对目录内文件先输出清单（识别真实格式与后缀是否被改动），再逐个详检
- 测试范围：Android 14 / 16 / 17 真机（骁龙、天玑平台）；模拟器不作为发布验证依据

---

## 快速开始

### Windows

1. 进入 [`windows/`](./windows)
2. 解压：将文件或文件夹拖到 `解压.bat`，或双击 `do压缩包.exe` 后选择 1
3. 压缩：双击 `压缩.bat`（或 `.exe` 选择 2），按提示选择格式、密码与分卷

详细步骤与环境说明见 [`docs/WINDOWS_使用教程.md`](./docs/WINDOWS_使用教程.md)。

### Android

1. 将 [`android/do压缩包_v5.2.0.apk`](./android/do压缩包_v5.2.0.apk) 传输到手机，允许「安装未知来源应用」后安装
2. 覆盖安装会保留已保存的密码与设置
3. 权限说明与图文步骤见 [`docs/ANDROID_使用教程.md`](./docs/ANDROID_使用教程.md)

---

## 仓库结构

```
V5/
├─ README.md / README_EN.md     双语说明
├─ LICENSE                      非商业开源协议
├─ windows/                     Windows 端
│  ├─ do压缩包.exe               单文件可执行（无需 Python）
│  ├─ do_extract.py             核心源码（解压 + 压缩 + 双语）
│  ├─ 解压.bat / 压缩.bat        启动器
│  ├─ do.ps1                    PowerShell 版
│  └─ tools/                    内置 7-Zip 与 lz4
├─ android/                     Android 端
│  ├─ do压缩包_v5.2.0.apk         安装包
│  └─ source/                   Android Studio 工程源码
├─ web-wasm/                    网页版（7-Zip WASM）
├─ docs/                        教程 / 原理 / 兼容性矩阵 / 实测报告
└─ assets/                      README 配图
```

---

## 实现方式

- **Windows**：Python 3 标准库，调用 7-Zip 与 lz4 的命令行接口；以文件头魔数识别真实格式；`.exe` 由 PyInstaller 打包。
- **Android**：Kotlin 实现，解压全部在 JVM 侧完成（commons-compress / junrar / zip4j / xz / lz4），安装包内不含原生库，不区分 32 / 64 位 ABI；密码库使用 SQLite；批量任务运行于前台 Service。
- **网页版**：7-Zip 24.09 编译为 WebAssembly，运行在 Web Worker 中；解压在浏览器内存内完成。

详见 [`docs/实现原理.md`](./docs/实现原理.md)。

---

## 第三方工具

本仓库不包含下列工具的专有代码：

| 工具 | 官网 | 用途 |
|---|---|---|
| 7-Zip | https://www.7-zip.org | 解压 / 压缩（LGPL + unRAR 限制） |
| LZ4 | https://lz4.github.io/lz4/ | .lz4 解压 |
| WinRAR | https://www.win-rar.com | 创建与处理 rar（共享软件） |

授权细节见 [`NOTICE`](./NOTICE)。

---

## 反馈与路线

### 问题反馈

反馈时请附日志与复现步骤，以便定位：

- 推荐在 [Issues](../../issues) 发帖，注明平台（Windows / Android）、系统版本、压缩包格式（zip / 7z / rar）、是否加密或分卷
- 邮件：**xiaoyaotongxue8@gmail.com**

日志位置：Windows 为程序目录下的 `do_extract_log.txt`；Android 在主界面「解压进度与日志」处可导出详细 / 简略日志。

### 路线

- [ ] Windows 图形界面（GUI）
- [ ] 更多格式（如 zstd）与更多分卷命名规则
- [ ] Windows / Android 密码本互通（加密导出 / 导入）
- [ ] 更细的并发与内存档位、失败重试
- [ ] 更多界面语言

优先级以 Issues 反馈为准。

### 参与贡献

- 欢迎提交 Issue 与 Pull Request（建议先开 Issue 讨论方案）；提交即表示同意以本项目的非商业协议开源该改动。
- 欢迎文档与翻译补充、更多机型与 Android 版本的兼容性测试。
- 非商业的开源协作可邮件联系：**xiaoyaotongxue8@gmail.com**；商业打包、转售、代解压合作不在接受范围内。

---

## 协议与免责

非商业开源，详见 [`LICENSE`](./LICENSE)，禁止商用。
本工具会修改文件系统，涉及不可逆操作时请先行备份；作者不对数据丢失承担责任。
