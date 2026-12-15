# 第三方依赖与许可证清单

- 基线：v5.2.0 · main（第六轮）
- 说明：本清单列**实际随包分发或运行时调用**的第三方组件。项目自身授权见 `LICENSE`，`NOTICE` 为面向用户的通知汇总。

## 1. 随包分发的二进制

| 组件 | 位置 | 授权 | 许可证全文是否内置 | 备注 |
| --- | --- | --- | --- | --- |
| 7-Zip（7z.exe / 7z.dll） | `windows/tools/7-Zip/` | LGPL-2.1+（含 unRAR 限制） | ✅ `windows/tools/7-Zip/License.txt`（7-Zip 官方 license 页全文，非 LGPL 全文） | 仅作独立可执行程序调用，未静态链接 |
| LZ4 CLI（lz4.exe） | `windows/tools/lz4/` | BSD-2-Clause | ⛔ 未内置全文（见缺口 G1） | 独立程序调用 |
| 7-Zip WASM（7zz.wasm / 7zz.umd.js） | `web-wasm/vendor/` | LGPL-2.1+ + unRAR 限制 | ✅ `7-Zip-License.txt`、`unRar-License.txt` | 浏览器内 WASM |
| fflate（_fflate.js） | `web/`、`web-wasm/vendor/` | MIT | ⛔ 未内置全文（缺口 G1） | 纯 JS zip 库 |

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

## 3. 运行时不随包分发的第三方

| 组件 | 授权 | 说明 |
| --- | --- | --- |
| WinRAR / Rar.exe | 商业软件 | Windows 端「批量去密码」遇到 rar 层时调用**用户本机已安装**的 WinRAR；仓库不包含任何 RAR 代码或工具 |

## 4. 许可证缺口（如实登记）

| 编号 | 缺口 | 影响 | 建议处理 |
| --- | --- | --- | --- |
| G1 | LZ4（BSD-2）与 fflate（MIT）的许可证**全文**未随仓库提供，只在 `NOTICE` 里声明了名称与授权类型 | BSD-2 / MIT 均要求分发时保留版权声明与许可文本；当前仅声明未附全文，严格讲不满足 | 在 `third_party/licenses/` 放入两份全文（各约 1 KB），并在 NOTICE 指向该目录 |
| G2 | LGPL-2.1 全文未内置（仅有 7-Zip 官方 license 摘要） | 7-Zip 以独立可执行文件分发、未链接，通常可接受；但完整合规应附 LGPL 全文 | 同上，补充 `LGPL-2.1.txt` |
| G3 | 无 `SPDX-License-Identifier` 头 | 工具链识别困难 | 可选，非阻塞 |

本轮选择**如实登记而不是凭记忆粘贴长许可证文本**（避免出现"文本被改错"的假合规）。补齐全文属于纯文件补充，可在下一轮 10 分钟内完成。

## 5. 一致性检查结论

- `LICENSE`（非商业开源）与 `NOTICE`（第三方授权）**不冲突**：NOTICE 明确"第三方组件授权独立于本项目授权"。
- `NOTICE` 第 6 条原文称 junrar 支持「rar / rar5」，与事实不符（junrar 仅 RAR4），本轮已修正。
- `README` 中"Android 安装包内不含原生库"与 APK 实际内容一致（1058 条目无 `lib/`）。
- 未发现"使用第三方代码但未声明"的情况（四套实现的解压后端均可在依赖或 vendor 目录溯源）。
