# do-archive-toolkit 第六轮集中安全与交付审计报告

- 版本基线：v5.2.0（不改版本号，本轮不发布）
- 审计日期：2026-12-15
- 审计对象：`main` 分支（第五轮 `dcbbd2a` 之后）
- 设备：realme RMX5200 / Android 16 / SDK 36（真机 `3B15AE0158K00000`）
- 工具链：JDK 17.0.20、Gradle 8.10.2、Android SDK（compileSdk 34）、Python 3.13、Node 22、7-Zip 26.02（仓库内置）

## 0. 结论摘要

| 项 | 结论 |
| --- | --- |
| 新发现并修复的安全缺陷 | 4 项（F1–F4），另有 2 项文档级错误声明（F5–F6）已修正 |
| 新增自动化测试 | 37 个用例（Windows 20 / 工具 17），Android JVM 单测 7 个 |
| 真机验证 | RAR4 异常样本 5 例 + 回归 2 例，全部按预期 |
| 分卷完整性 | 8 个用例覆盖正常/缺中间/缺末尾/截断/中间损坏/删源保留 |
| CI | 新增 `.github/workflows/ci.yml` 四作业；本次运行结果见《自动化测试与 CI 报告》 |
| 签名口令轮换 | 仍 **BLOCKED**（必须用户本机终端交互执行，本轮未执行） |
| 未闭环项 | 见《已知问题与技术债清单》，均标注 BLOCKED / NOT TESTED 及原因 |

一句话：**能在 PC + 单台真机上闭环的，本轮全部落地并跑过；需要第二台设备、需要用户本人口令、需要系统级备份验证的，保持未完成状态，不冒充通过。**

## 1. 八个工作包执行情况

| 工作包 | 状态 | 实际做了什么 | 证据 |
| --- | --- | --- | --- |
| P1 格式安全专项审计 | PASS（范围内） | Windows/Android/Web/WASM 四端代码级审计；修复 F1–F4；新增 JVM 单测 7 例 | `ad2f697`、`android/source/app/src/test/kotlin/.../ArchiveEngineSecurityTest.kt` |
| P2 RAR4 恶意样本 | PASS（PC + 真机） | 纯标准库构造 8 个 RAR4 样本；真机逐例执行；建立可复现生成器与结构校验测试 | `tools/make_rar4_samples.py`、`tools/tests/test_rar4_samples.py` |
| P3 Windows 分卷 | PASS | 用 7-Zip 现场切分真实分卷，固化 8 个用例 | `windows/tests/test_volumes.py`、`ad54df7` |
| P4 备份规则 | 部分 PASS / 系统级 NOT TESTED | 核查 `backup_rules.xml`、`data_extraction_rules.xml`、`allowBackup=false`；系统级 `bmgr` 实测未做 | 见第 6 节 |
| P5 Android 12+ D2D | 配置级 PASS / 行为 NOT TESTED | 规则文件已显式排除 cloud-backup 与 device-transfer 全部分域；缺第二台设备，未做实际迁移 | 见第 6 节 |
| P6 CI 与自动化 | PASS（本地 + 远端见 CI 报告） | 新增 `ci.yml` 四作业、`tools/run_tests.py` 统一入口 | `e9e71e0` |
| P7 SHA256SUMS | PASS | 生成/校验工具、换行归一、自排除、严格模式、11 个用例 | `a560e8d`、`SHA256SUMS.txt` |
| P8 开源合规 | 部分 PASS | 依赖清单、许可证缺口登记、README/NOTICE 错误声明修正 | 本轮 docs 提交 |

## 2. 新发现的安全问题与修复

### F1 解压失败后留下半截产物（Android，严重度中）

- **现象**：真机实测 `rar4_truncated.rar`、`rar4_badcrc.rar`、`rar4_hugesize.rar` 报失败，但目标目录里留下了 `cut.bin`(16 B)、`badcrc.txt`(25 B)、`huge.bin`(64 B)。
- **原因**：`ExtractService.processOne()` 失败分支只在「目录为空」时删目录，非空时整个留在地上。
- **修复**：失败时清空本次专属目录（`uniqueDestDir` 保证要么新建、要么原本是空目录），并删除空壳。
- **验证**：修复后同样三个样本重跑，全部「无残留目录」。复测见第 5 节。

### F2 结构性空 RAR 被报成功（Android，严重度中）

- **现象**：只有 7 字节 marker 的 `rar4_marker_only.rar` 被报告 `✔ 成功（未解出任何文件）`，用户会以为包是好的。
- **原因**：junrar 对无文件块的包不抛异常，`extractRar4` 只看「有没有异常」。
- **修复**：`rarPrecheck()` 读到文件表后若条目为 0，直接判失败并说明「结构异常或空包」。
- **验证**：真机复测提示「包内没有任何文件条目（结构异常或空包）」，无目录残留。

### F3 分卷拼接整卷读入内存 + 缺片不报（Android，严重度中）

- **现象（代码级）**：`mergeZipVolumes()` 用 `readBytes()` 逐卷读入、`appendBytes()` 逐卷追加，几 GB 分卷会 OOM，且拷贝量随片数近似平方增长；缺 `.002` 时仍会把已有片拼成残包，最后报含糊的 CRC 错。
- **修复**：改为 1 MiB 缓冲流式拼接；新增 `zipVolumeGap()`，编号不连续时直接报「缺第 N 片」，不再拼接。
- **验证**：JVM 单测 `zip 分卷缺片时报缺片而不是残包错误` 通过。

### F4 commons-compress 重复声明（Android 构建，严重度低）

- `app/build.gradle` 同时声明 `commons-compress:1.27.1` 与 `1.28.0`，实际生效取高版本但声明冗余、易误判。已合并为单条 `1.28.0`，并补 `junit:4.13.2` 供 JVM 单测。

### F5 文档错误声明：Android 端「rar / rar5 解压」（已修正）

- `NOTICE` 第 6 条称 junrar 负责「rar / rar5 解压」。事实：junrar 是 RAR4 实现，RAR5 只能走 `LibArchiveBridge` 原生库，而当前 APK 内**不含任何 `.so`**（1058 条目无 `lib/`），即 RAR5 在现有安装包上不可用。
- 处理：NOTICE 改为「junrar 仅支持 RAR4；RAR5 依赖 libarchive 原生库，当前分发包未包含」。

### F6 README 支持范围表述（已修正）

- README 第 81/94 行「解压 rar」未区分 RAR4/RAR5。已注明 RAR4 可用、RAR5 需原生库。

## 3. 四套实现审计矩阵

| 检查项 | Windows（Python + 7z） | Android（Kotlin） | Web（纯 JS） | WASM（7zz） |
| --- | --- | --- | --- | --- |
| Zip Slip | 由 7-Zip 规范化，实测穿越名落在目标目录内（PASS） | `safeResolveStrict` 拒绝 `..`/绝对/盘符/UNC/NUL（PASS，单测） | 只在内存里建映射，不落盘（N/A） | 解到 MEMFS 内部，宿主无写入面（N/A） |
| 绝对路径 / 盘符 | 同上（PASS） | 拒绝（PASS，真机 `C:\Windows\evil_abs.txt`） | N/A | N/A |
| 符号链接逃逸 | tar 预扫拒绝（PASS） | tar 跳过 link/符号链接条目（PASS，单测） | 不识别 link 类型（N/A） | 由 7zz 处理，输出在 MEMFS |
| 未知格式误判 | `detect_header` 按 magic，不看后缀（PASS） | magic 检测，未知即拒（PASS） | `sniff` magic + 明确「没认出」（PASS） | `7zz l` 失败即报错（PASS） |
| 加密标志与数据一致性 | 交由 7z（PASS） | 三态 `NONE/ENCRYPTED/UNKNOWN`，UNKNOWN 不静默放行（PASS） | 抛「加密了，请用客户端」（PASS） | 由 7zz 判定 |
| 错密码误判 | `7z t` + `is_password_error`（PASS） | 五态 `VERIFIED/WRONG/INCOMPLETE/NOT_ENCRYPTED/ERROR`，必须读到 EOF（PASS） | N/A | N/A |
| 未读完就报成功 | `7z t` 全量测试（PASS） | 已移除 64 MiB 早退（PASS，第四轮对照实验） | N/A | N/A |
| 失败留残留 | 解压到临时目录再落位，失败即清（PASS） | 本次修复 F1（PASS，真机） | 内存对象，无需清理 | MEMFS |
| RAR4 恶意成员 | 7z 消化（PASS，实测穿越名被规范化） | `rarPrecheck` 失败关闭（PASS，真机 5 例） | 不支持（明确报错） | 不支持（明确报错） |
| 解压总量 / 条目上限 | 空间预检 + 压缩率提示（部分） | 仅嵌套深度 10，无总量硬上限（**缺口**） | 仅内存限制（缺口，浏览器单文件） | 有单层上限逻辑（部分） |

## 4. 自动化测试统计

| 套件 | 位置 | 用例数 | 本轮结果 |
| --- | --- | --- | --- |
| Windows TAR 安全 | `windows/tests/test_tar_safety.py` | 12 | 12 PASS |
| Windows 分卷完整性 | `windows/tests/test_volumes.py` | 8 | 8 PASS |
| SHA256SUMS 工具 | `tools/tests/test_sha256sums.py` | 11 | 11 PASS |
| RAR4 样本结构 | `tools/tests/test_rar4_samples.py` | 6 | 6 PASS |
| Android 解压引擎安全 | `android/source/app/src/test/kotlin/...` | 7 | 7 PASS |
| Web 核心逻辑 | `web/test_core.js` | 6 | 6 PASS |
| Web-WASM 探针 | `web-wasm/test_probe.js` | 5 | 5 PASS |

合计 **55 个用例**，本地全绿；远端 CI 结果见《自动化测试与 CI 报告》。

## 5. 真机验证记录（Android 16 / RMX5200）

用 `am start -n com.example.extractor/.MainActivity --es root <path>` 走完整应用路径（Activity → 前台 Service → 引擎），不是单独跑库。

| # | 样本 | 期望 | 实际 | 判定 |
| --- | --- | --- | --- | --- |
| 1 | `rar4_normal.rar` | 正常解出 | `✔ 成功（1 个文件）`，`rar4_normal/hello.txt` 11 B | PASS |
| 2 | `rar4_traversal.rar` | 拒绝且零残留 | `✘ 包内存在不安全的成员路径：../../evil_traversal.txt`，无目录 | PASS |
| 3 | `rar4_abs.rar` | 拒绝且零残留 | `✘ ... C:\Windows\evil_abs.txt`，无目录 | PASS |
| 4 | `rar4_truncated.rar` | 失败且不残留 | `✘ rar4 解压失败`，无目录（修复 F1 后） | PASS |
| 5 | `rar4_badcrc.rar` | 失败且不残留 | `✘ rar4 解压失败`，无目录（修复 F1 后） | PASS |
| 6 | `rar4_marker_only.rar` | 不得报成功 | `✘ 包内没有任何文件条目`（修复 F2 后） | PASS |
| 7 | `rar4_hugesize.rar` | 失败且不残留 | `✘ rar4 解压失败`，无目录 | PASS |
| 8 | `normal.zip` 回归 | 正常 | `✔ 成功（16 个文件，与包头一致）` | PASS |
| 9 | `enc.zip` + 密码 1 回归 | 正常 | `✔ 成功（1 个文件，与包头一致）` | PASS |

修复前基线（用于说明 F1/F2 是真的）：样本 4/5/7 报失败但目标目录残留文件；样本 6 报成功（空包）。

越界检查：`/sdcard/Download/evil_traversal.txt`、`/sdcard/Download/sec6/evil_traversal.txt`、`/sdcard/evil_traversal.txt` 均不存在。

## 6. P4 / P5 核查结果

**配置层（已核对）**

- `AndroidManifest.xml`：`android:allowBackup="false"`、`fullBackupContent="@xml/backup_rules"`、`dataExtractionRules="@xml/data_extraction_rules"`。
- `data_extraction_rules.xml`：`cloud-backup` 与 `device-transfer` 均对 `database / sharedpref / file / external` 四个 domain 做 `exclude path="."`，即 Android 12+ 云备份与 D2D 迁移都被显式排除。
- 理由（文件中已写明）：密码库密文依赖本机 Keystore 密钥，迁移到新设备无法解密，迁过去只是不可用数据。

**行为层（未验证，保持 NOT TESTED）**

- `bmgr backup now` / `bmgr restore` 实测未做（需要设备端 backup 传输组件配合，当前设备上没有可用的 transport）。
- D2D 实际迁移需要第二台设备并触发系统迁移向导，本轮只有一台设备 → **NOT TESTED**，且**不拿 Android 11 的结果代替**。

## 7. 未闭环项（明确状态）

| 项 | 状态 | 原因 / 需要的条件 |
| --- | --- | --- |
| 签名口令轮换 | BLOCKED | 必须用户本机交互输入口令，本轮按指令不执行 |
| 轮换后指纹一致性 | BLOCKED | 依赖上一条 |
| 旧版本覆盖安装复验 | BLOCKED | 依赖上一条（且需旧版 APK） |
| RAR5 实际解压 | NOT TESTED | 需要 RAR5 样本 + libarchive 原生库；当前包内无 `.so` |
| 加密 RAR / RAR 分卷 | NOT TESTED | 无 rar.exe，无法合法生成样本（不伪造） |
| 备份规则系统级验证 | NOT TESTED | 无可用 backup transport |
| D2D 迁移 | NOT TESTED | 缺第二台设备 |
| 解压总量/条目硬上限（Android） | 未实现 | 属 P1-1 剩余项，需产品口径（拒绝阈值）后实现 |
| 大文件 ZIP64（>4 GiB） | NOT TESTED | 真机剩余空间与样本构造成本；代码走 commons-compress 支持 |

## 8. Git 提交记录

| SHA | 分支 | 内容 |
| --- | --- | --- |
| `ad2f697` | `audit/p1p2-android-hardening` | 引擎修复 F1–F4 + JVM 单测 + RAR4 样本生成器 |
| `ad54df7` | `audit/p3-windows-volumes` | 分卷自动化测试 |
| `a560e8d` | `audit/p7-sha256sums` | SHA256SUMS 工具与单测 |
| `e9e71e0` | `audit/p6-ci` | 统一 CI + 测试入口 |
| `cad4ae1` / `f936e40` / `2e8fe9e` | `main` | 三个工作分支的合并提交 |
| 本轮 docs 提交 | `audit/p8-docs` | 本报告及配套 6 份文档 |

main 整合后的 HEAD 与远端一致性，记录在《Release Candidate 发布准备报告》。
