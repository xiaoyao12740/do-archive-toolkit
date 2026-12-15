# 项目验收矩阵 / 跨平台兼容性矩阵

- 基线：v5.2.0 · main（第六轮整合后）
- 图例：✅ 有实现且有证据 · 🟡 有实现但证据不足 · ⛔ 明确不支持 · ⬜ 未实现
- 「自动化」= 有可重复运行的测试；「真机」= Android 实机执行过；「实测」= Windows 端真实文件系统实测

## 一、功能验收矩阵

| 功能 | Windows | 自动化 | 实测 | 真机 | Android | Web/WASM | 已知限制 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| ZIP 普通解压 | ✅ | ✅ 单测+CI | ✅ | ✅ | ✅ | ✅（fflate） | — |
| ZIP 分卷（.z01/.zip.001） | ✅ | ✅ `test_volumes` | ✅ | 🟡 仅代码级 | ✅ 流式拼接+缺片检查 | ⛔ | Android 未做真机分卷包 |
| ZIP AES-256 加密 | ✅（7z） | 🟡 | ✅ | ✅ 第四轮 5 例 | ✅ zip4j+五态校验 | ⛔ 明确提示用客户端 | — |
| ZIP 混合加密（首条明文） | ✅ | — | — | ✅ 第五轮 | ✅ 取首个加密条目 | ⛔ | — |
| ZIP64（>4 GiB / >65535 条目） | ✅ | ⬜ | NOT TESTED | NOT TESTED | ✅（commons-compress） | 🟡 内存受限 | 未做 >4 GiB 端到端 |
| RAR4 解压 | ✅（7z） | ✅ `test_rar4_samples` + 真机 | ✅ | ✅ 9 例 | ✅ junrar | ⛔ 明确报错 | — |
| RAR5 解压 | ✅（7z） | ⬜ | ✅（7z 侧） | ⛔ 不可用 | ⛔ 需 libarchive，包内无 .so | ⛔ | 见 F5 |
| 加密 RAR | ✅（7z） | ⬜ | NOT TESTED | NOT TESTED | ⛔ 无原生库 | ⛔ | 无样本可合法构造 |
| 7z 普通 | ✅ | ✅ interop CI | ✅ | ✅ | ✅ commons-compress | ✅ 7zz.wasm | — |
| 7z 加密 | ✅ | ⬜ | ✅ | 🟡 | ✅ SevenZFile(AES) | ✅（第四/五轮） | — |
| 7z 极端结构（每字节一块） | ✅ | ⬜ | ✅ | ✅ 快速失败提示 | ✅ `sevenzGuard` | ✅ 25000 条目用例 | — |
| TAR / TAR.GZ | ✅ | ✅ 12 例 | ✅ | ✅ | ✅ | 🟡 自研极简解析 | Web 端不处理 GNU 长名以外的扩展 |
| GZIP 单文件 | ✅ | ✅ | ✅ | ✅（XZ/GBK 等） | ✅ 头部文件名不可信 | ✅ | — |
| BZIP2 / XZ / LZ4 | ✅ | ⬜ | ✅ | ✅ | ✅ | ✅（xz 走 7zz） | — |
| 压缩（7z/zip/tar，含加密、分卷、按目标体积） | ✅ | ✅ interop CI | ✅ | ✅ | ✅ | ⛔ | Web 端只解不压 |
| 嵌套解压（多格式多层） | ✅ | ⬜ | ✅ | ✅ 深度 10 | ✅ | ✅ 单层上限 | Android 无总量硬上限 |
| 密码本（解密本/加密本） | ✅ | ⬜ | ✅ | ✅ | ✅ SQLite | ⛔ | — |
| 包检测 / 嵌套树 | ✅ | ⬜ | ✅ | ✅ | ✅ | ✅ | — |
| 批量去密码 | ✅ | ⬜ | ✅ | ✅ | ✅ | ⛔ | Windows 的 rar 层依赖本机 WinRAR |
| 分卷识别（part1.rar / z01 / .001） | ✅ | ✅ | ✅ | 🟡 | ✅ | 🟡 | RAR 分卷未实测 |
| 备份与恢复（密码本） | ✅ | ⬜ | ✅ | ✅ | ✅ | ⛔ | 端到端 SHA-256 对账未自动化 |
| 文件完整性校验（SHA256SUMS） | ✅ | ✅ 11 例 | ✅ | N/A | N/A | N/A | 只证明完整性，不证明来源 |
| Android 存储访问（MANAGE_EXTERNAL_STORAGE） | N/A | ⬜ | — | ✅ | ✅ | N/A | SAF 树 Uri → 路径转换在本机实测可用 |
| Android 12+ D2D 迁移 | N/A | ⬜ | — | NOT TESTED | 规则已排除全部分域 | N/A | 需第二台设备 |
| Windows 文件处理（长路径/中文名/只读） | ✅ | 🟡 | ✅ | N/A | N/A | N/A | 长路径 >260 未专项测试 |

## 二、跨平台行为一致性

| 行为 | Windows | Android | Web/WASM | 是否一致 |
| --- | --- | --- | --- | --- |
| 格式识别 | magic 优先，忽略后缀 | magic 优先 | magic 优先 | ✅ 一致 |
| 不支持格式 | 明确原因 + 退出码 | 明确原因（`Result.reason`） | 明确提示用客户端 | ✅ 一致（措辞不同） |
| 错误密码 | `7z t` 判错 + 提示重输 | 五态显式 `WRONG` | 不处理密码 | 🟡 Web 明确不支持 |
| 损坏数据 | 校验失败 + 保留原包 | `INCOMPLETE`/`ERROR`，不复用密码框 | 抛「结构异常」 | ✅ 一致（都不静默成功） |
| 解压路径规则 | 由 7z 规范化 + 落位避让 | `safeResolveStrict` 严格拒绝 | 只命名不落盘 | 🟡 策略不同（见下） |
| 重名处理 | 自动 `-1/-2`，不覆盖 | 目标目录唯一化，不覆盖 | 内存覆盖（后者胜） | 🟡 有差异，已文档化 |
| 失败清理 | 临时目录整体丢弃 | 整目录清空（本轮修复） | 无落盘 | ✅ 一致（零残留） |
| 大文件 | 节省内存的 `7z t` | 流式 + 无硬上限 | 受浏览器内存限制 | 🟡 各有约束 |
| 加密格式支持 | 最全（7z 能力） | ZIP AES / 7z AES / RAR4 | 仅 7z（含加密） | 🟡 已文档化 |

**路径策略差异说明**：Windows 侧依赖 7-Zip 自身的路径规范化（穿越名会被截断进目标目录），Android 侧选择「发现不安全成员立即整体拒绝」。两者都不允许写到目标目录之外，但 Android 更严格（宁可不给解）。这是有意为之的取舍，不是不一致缺陷。

## 三、测试与提交对应

| 测试文件 | 覆盖 | 提交 |
| --- | --- | --- |
| `windows/tests/test_tar_safety.py` | TAR 路径安全 12 例 | `daac73f`（历史）+ 本轮保持 |
| `windows/tests/test_volumes.py` | 分卷完整性 8 例 | `ad54df7` |
| `tools/tests/test_sha256sums.py` | 清单生成/校验 11 例 | `a560e8d` |
| `tools/tests/test_rar4_samples.py` | RAR4 样本结构 6 例 | `ad2f697` |
| `android/source/app/src/test/kotlin/.../ArchiveEngineSecurityTest.kt` | 引擎路径安全 7 例 | `ad2f697` |
| `web/test_core.js` | 格式识别 6 例 | 历史 |
| `web-wasm/test_probe.js` | WASM 探针 5 例 | 历史 |
