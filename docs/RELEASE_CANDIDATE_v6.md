# Release Candidate 发布准备报告（v5.2.0 / 第六轮）

> 状态：**只准备，不发布。** 未创建 Tag、未创建 Release、未上传任何发行包。

## 一、候选基线

| 项 | 值 |
| --- | --- |
| 分支 | `main` |
| main HEAD | 见文末「交付记录」（本节随最后一次提交更新） |
| 版本号 | `VERSION`: windows=5.2.0 / android=5.2.0（本轮不改版本号） |
| Repository | https://github.com/xiaoyao12740/do-archive-toolkit |
| 工作区 | 干净（`git status --porcelain` 为空） |

## 二、已完成的功能

- **Windows**：解压 zip/7z/rar/tar/gz/bz2/xz/lz4，压缩 7z/zip/tar（含加密、分卷、按目标体积），递归嵌套解压、包检测、密码池、批量去密码、分卷整组识别、成功后删除原包（默认关）。
- **Android**：批量解压/压缩，ZIP AES-256（密码框 + 五态校验）、加密 7z、ZIP 分卷（流式拼接 + 缺片检测）、RAR4（junrar）、嵌套解压（深度 10）、包检测、密码本（解密本/加密本，SQLite）、12 主题、并发档位、日志导出。
- **Web / WASM**：纯前端解 zip（fflate）与 7z/rar（7zz.wasm），按 magic 识别、不落盘。

## 三、安全审计结论（第六轮）

| 级别 | 数量 | 说明 |
| --- | --- | --- |
| 严重（可导致越界写 / 误报成功带来数据风险） | 0 | 四端均无写入目标目录之外的路径 |
| 中（失败残留、结构异常误报成功、分卷 OOM/缺片误判） | 3 | F1/F2/F3 已修复并有真机/JVM 证据 |
| 低（依赖重复声明、文档错误承诺） | 3 | F4/F5/F6 已修复 |

存量已验证能力：tar 符号链接/穿越拒绝、7z 每字节一块的极端结构快速失败、ZIP 加密三态与五态密码校验、读到 EOF 才判正确、Windows 分卷"只列目录不算验证"（`7z l` 通过而 `7z t` 失败的反例已固化为测试）。

## 四、测试与构建

| 平台 | 单测 | 构建 | 真机/实测 |
| --- | --- | --- | --- |
| Windows | 20 用例 PASS（tar 12 + 分卷 8） | PyInstaller 打包脚本就绪（本轮未出包） | 真实文件系统实测 PASS |
| Android | 7 用例 PASS（本地 + CI） | Debug：本地 PASS，CI PASS；Release：本地 PASS（未上传） | Android 16 真机 9 例 PASS |
| Web | 6 用例 PASS | 静态文件，无构建 | 第五轮浏览器验收 |
| WASM | 5 用例 PASS | `build.py --check` 通过 | 第五轮浏览器验收 |

CI 实际运行：`CI` run 49575146316（commit `70e9183`）与 run 49576368097（commit `fa9ad6d`）四作业全绿；`Verify Interop` 同 commit 全绿。详见 `docs/TEST_AND_CI.md`。

**干净环境复现（已做，不是计划）**：从 GitHub clone 到 `D:\_do_test\clean_v6`（HEAD `fa9ad6d`，与远端 main 一致）→ `tools/run_tests.py` 5/5 通过 → WASM vendor 自检通过 → `gradle :app:testDebugUnitTest :app:assembleDebug` BUILD SUCCESSFUL（7 tests / 0 failures，APK 18,487,449 B）→ PyInstaller 出 `doArchive.exe` 8,336,010 B → 用该 exe 实解一个 zip 成功。细节见 `docs/TEST_AND_CI.md` 第三节。

## 五、合规

- `LICENSE`：自定义非商业开源条款（本轮未改）。
- `NOTICE`：10 项第三方组件（本轮新增 fflate，修正 junrar 的 RAR4 限定）。
- 许可证全文缺口 G1/G2（LZ4 BSD-2、fflate MIT、LGPL-2.1 全文）**如实登记**在 `docs/THIRD_PARTY_LICENSES.md`，不伪造合规。

## 六、已知问题（发布说明必须写入）

1. Android 端 **RAR5 不可用**（包内无 libarchive），遇到会明确报错。
2. Android 端无解压总量硬上限（仅嵌套深度限制）。
3. 网页版不处理密码；加密包会提示改用客户端。
4. Android 12+ D2D 迁移与系统级备份**未验证**（配置已显式排除全部分域）。
5. 签名口令轮换与旧版覆盖安装**未执行**（等用户本机）。

## 七、发行文件清单（拟，未生成）

| 文件 | 来源 | 说明 |
| --- | --- | --- |
| `doArchive-Windows-portable.zip` | `windows/`（含 `tools/7-Zip`、`tools/lz4`） | 便携版 |
| `doArchive.exe` | PyInstaller onefile | 单文件版 |
| `doArchive-Android-v5.2.0.apk` | `gradle :app:assembleRelease`（需用户本机口令） | **BLOCKED：等用户完成口令轮换并签名** |
| `SHA256SUMS.txt` | `tools/sha256sums.py generate --release-dir` | 发布产物清单 |
| `NOTICE` / `LICENSE` | 仓库根 | 必须随包 |

## 八、发布前必须由用户完成

1. 本机执行 `rotate-keystore-password.ps1`（口令不得经聊天传递）。
2. 轮换后核对证书 SHA-256 仍为 `380c20c6…4b56f77`；变了说明密钥库被换，必须停。
3. 用旧版 APK 做覆盖安装复验。
4. 明确批准后再创建 Tag / Release 并上传产物。

## 九、版本更新说明草案（v5.2.0 · 第六轮）

```
安全
- 修复 Android 解压失败后残留半截文件的问题
- 修复结构性异常 RAR（无文件条目）被误报成功的问题
- ZIP 分卷改为流式拼接，并在缺片时直接报「缺第 N 片」
- 依赖去重（commons-compress 统一 1.28.0）

测试与工程
- 新增 Android 解压引擎 JVM 单测 7 例、Windows 分卷 8 例、SHA256SUMS 11 例、RAR4 样本 6 例
- 新增统一测试入口 tools/run_tests.py 与 GitHub Actions CI（四作业）
- SHA256SUMS 支持生成/严格校验，文本按 LF 归一，跨 Windows/Linux 一致

文档
- 修正 NOTICE/README 关于 RAR4/RAR5 的错误承诺，补充 fflate 授权
- 新增第六轮安全审计报告、验收矩阵、许可证清单、已知问题、开发者指南
```

## 十、交付记录

| 提交 | 分支 | 内容 |
| --- | --- | --- |
| `ad2f697` | `audit/p1p2-android-hardening` | P1/P2：引擎修复 F1–F4、JVM 单测 7 例、RAR4 样本生成器与 6 例结构测试 |
| `ad54df7` | `audit/p3-windows-volumes` | P3：Windows 分卷 8 例 |
| `a560e8d` | `audit/p7-sha256sums` | P7：清单工具 + 11 例 |
| `e9e71e0` | `audit/p6-ci` | P6：`ci.yml` + `tools/run_tests.py` |
| `fc76294` | `audit/p6-ci` | CI 修复：去掉下架的 `setup-android@v3` |
| `adf16ba` | `audit/p8-docs` | P8：审计报告、验收矩阵、许可证、已知问题、开发者指南 + NOTICE/README 修正 |
| `2e8fe9e` `ad59361` `3a320c3` `d5904d3` | `main` | 四个工作分支的合并提交 |
| `fe087f3` | `main` | 完整性清单首次重建（149 条） |
| `70e9183` | `main` | CI 修复后清单同步（对应全绿 run 49575146316） |

远端状态：以上提交**全部已推送**到 `origin`；五个工作分支（`audit/p1p2-android-hardening`、`audit/p3-windows-volumes`、`audit/p7-sha256sums`、`audit/p6-ci`、`audit/p8-docs`）均存在于远端。

远端 CI 证据：`CI` run **49575146316**（commit `70e9183`）四作业全绿；`Verify Interop` run 49575146311 全绿。

main 最终 HEAD：为本文档之后的清单收尾提交（`chore(integrity)`），其 SHA 见交付消息与 GitHub `main` 分支顶端；`git rev-parse HEAD` 可复核，且 `git status --porcelain` 为空。
