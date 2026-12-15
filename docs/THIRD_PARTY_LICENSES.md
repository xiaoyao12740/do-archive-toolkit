# 第三方依赖与许可证清单

- 基线：v5.2.1 · 第七轮（安全收尾）
- 说明：本清单列**实际随包分发或运行时调用**的第三方组件。项目自身授权见 `LICENSE`（非商业，本轮未改动，定位分析见 `docs/LICENSE_POSITIONING_v7.md`），`NOTICE` 为面向用户的通知汇总。

## 1. 随包分发的二进制

| 组件 | 位置 | 授权 | 许可证全文是否内置 | 备注 |
| --- | --- | --- | --- | --- |
| 7-Zip（7z.exe / 7z.dll） | `windows/tools/7-Zip/` | LGPL-2.1+（含 unRAR 限制） | ✅ `windows/tools/7-Zip/License.txt` + ✅ `third_party/licenses/LGPL-2.1.txt` | 仅作独立可执行程序调用，未静态链接 |
| LZ4 CLI（lz4.exe） | `windows/tools/lz4/` | BSD-2-Clause | ✅ `third_party/licenses/LZ4-BSD-2-Clause.txt`（第七轮补齐） | 独立程序调用 |
| 7-Zip WASM（7zz.wasm / 7zz.umd.js） | `web-wasm/vendor/` | LGPL-2.1+ + unRAR 限制 | ✅ `7-Zip-License.txt`、`unRar-License.txt`、`third_party/licenses/LGPL-2.1.txt` | 浏览器内 WASM |
| fflate（_fflate.js） | `web/`、`web-wasm/vendor/` | MIT | ✅ `third_party/licenses/fflate-MIT.txt`（第七轮补齐） | 纯 JS zip 库 |

三份全文均为 **2026-12-15 从上游官方地址直接下载**（未手抄、未改写），来源：

| 文件 | 上游 URL | 大小 | 校验 |
| --- | --- | --- | --- |
| `LZ4-BSD-2-Clause.txt` | `https://raw.githubusercontent.com/lz4/lz4/dev/lib/LICENSE` | 1311 B | 含 "BSD 2-Clause License" 标题与 "Copyright (c) 2011-2020, Yann Collet" |
| `fflate-MIT.txt` | `https://raw.githubusercontent.com/101arrowz/fflate/master/LICENSE` | 1069 B | 含 "MIT License" 与 "Copyright (c) 2026 Arjun Barrett"（上游原文年份如此） |
| `LGPL-2.1.txt` | `https://www.gnu.org/licenses/old-licenses/lgpl-2.1.txt` | 26419 B | 501 行，末行为 "That's all there is to it!" |

## 2. Android 依赖（Gradle）

| 依赖 | 版本 | 授权 | 用途 |
| --- | --- | --- | --- |
| org.apache.commons:commons-compress | 1.28.0 | Apache-2.0 | zip/7z/tar/bz2/xz |
| com.github.junrar:junrar | 7.5.5 | UnRAR License（仅解压） | RAR4 |
| net.lingala.zip4j:zip4j | 2.11.5 | Apache-2.0 | AES ZIP |
| org.lz4:lz4-java | 1.8.0 | Apache-2.0 | LZ4 帧 |
| org.tukaani:xz | 1.9 | Public Domain | xz |
| androidx.appcompat / material / constraintlayout | 1.7.0 / 1.12.0 / 2.1.4 | Apache-2.0 | UI |
| kotlinx-coroutines-android | 1.8.1 | Apache-2.0 | 并发 |
| junit（仅测试） | 4.13.2 | EPL-1.0 | JVM 单测，不打进 APK |

Apache-2.0 组件的完整文本随各 AAR/JAR 的 `META-INF` 分发，仓库不重复内嵌；这是 Apache-2.0 §4(a) 允许的方式（随分发物提供）。

## 3. 运行时不随包分发的第三方

| 组件 | 授权 | 说明 |
| --- | --- | --- |
| WinRAR / Rar.exe | 商业软件 | Windows 端「批量去密码」遇到 rar 层时调用**用户本机已安装**的 WinRAR；仓库不包含任何 RAR 代码或工具 |

## 4. 许可证缺口（第七轮结论）

| 编号 | 缺口 | 状态 |
| --- | --- | --- |
| G1 | LZ4（BSD-2）与 fflate（MIT）的许可证全文未随仓库提供 | **已修复**：`third_party/licenses/` 补齐两份官方原文，NOTICE 增加指向 |
| G2 | LGPL-2.1 全文未内置（仅有 7-Zip 官方 license 摘要） | **已修复**：`third_party/licenses/LGPL-2.1.txt`（GNU 官方原文），NOTICE 指向 |
| G3 | 无 `SPDX-License-Identifier` 头 | 仍然存在，非阻塞（本项目非 OSI 许可证，无官方 SPDX ID，加自造 ID 反而误导） |

## 5. 一致性检查结论

- `LICENSE`（非商业）与 `NOTICE`（第三方授权）**不冲突**：NOTICE 明确"第三方组件授权独立于本项目授权"。
- **`LICENSE` 第四节存在与事实不符的表述**（第七轮核实）：
  - 原文："Android 端使用的 libarchive、unrar 等原生库遵循其各自开源许可"。
  - 实测：`app-debug.apk` 共 1057 条目，`lib/*` 条目 **0**、`*.so` 条目 **0**（`System.IO.Compression` 逐条枚举，2026-12-15）。APK 不含任何原生库；RAR 由纯 JVM 的 junrar 实现（仅 RAR4），`LibArchiveBridge` 在真机必然 `dlopen` 失败。
  - 原文"本软件仅以命令行方式调用以下独立软件"对 Android 端也不成立（Android 是进程内 JVM 库调用）。
  - 修正文本已起草在 `docs/LICENSE_POSITIONING_v7.md` 第 4 节，**等用户批准后随 LICENSE 一并提交**（用户明确要求本轮不得直接改正式 LICENSE）。
- README 中"Android 安装包内不含原生库"与实测一致。
- 未发现"使用第三方代码但未声明"的情况（四套实现的解压后端均可在依赖或 vendor 目录溯源）。
