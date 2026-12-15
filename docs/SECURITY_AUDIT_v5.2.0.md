# do压缩包 v5.2.0 安全与工程整改验收报告

- 仓库：`xiaoyao12740/do-archive-toolkit`，分支 `main`
- 基线：`3fe1b7f`（v5.2.0 + 网页版）
- 本轮提交：`d6c8aff`（2026-12-15）
- 验证环境：Windows 11 + PowerShell 7（脚本侧）、OPPO R11s / LineageOS / Android 11 (SDK 30)（Android 侧）、JDK 17 + zip4j 2.11.5（库行为验证）
- 结论标记：PASS / FAIL / BLOCKED / NOT TESTED。未实际执行的项不标 PASS。

## 一、逐项结论

### P0-1 签名凭据泄露

| 子项 | 结论 | 证据 |
| --- | --- | --- |
| 源码移除明文口令与本机绝对路径 | PASS | `app/build.gradle` 改为读 `keystore.properties`（已 gitignore）或 `DO_STORE_FILE/DO_STORE_PASS/DO_KEY_ALIAS/DO_KEY_PASS`；`git grep extractor2026` 在源码中零命中 |
| 提供无真实凭据的模板 | PASS | 新增 `android/source/keystore.properties.example` |
| 缺配置时 Release 明确失败 | PASS | 临时移除配置后 `assembleRelease` 失败，报「缺少 Release 签名配置…」；Debug 不受影响 |
| 有配置时仍能正常签名 | PASS | 构建成功，`apksigner` 证书 SHA-256 `380c20c6…4b56f77`，与原 APK 同证书（可覆盖安装） |
| 仓库内是否有 JKS/密钥被跟踪 | PASS | `git ls-files` 无 `.jks` / `.keystore` / `keystore.properties` |
| Git 历史中的口令残留 | **BLOCKED** | `a557eb5`（首次提交）与 `d6c8aff`（本次删除）两个提交涉及该口令，历史仍可见。清理需重写历史，属破坏性操作，未执行，等待授权 |
| 轮换密钥库口令 | **BLOCKED** | 口令已随历史公开。轮换需改动本机 JKS 口令，属不可逆操作，未擅自执行。方案见第四节 |

### P0-2 Windows TAR 路径穿越

| 子项 | 结论 | 证据 |
| --- | --- | --- |
| 禁止未过滤 `extractall` | PASS | `u_extract()` 改为「先全量校验成员 → 全部通过才落地」，`_tar_member_unsafe_reason()` 逐条检查 |
| 绝对路径 / `..` / 反斜杠 / 盘符 / UNC | PASS | 回归测试 `test_parent_traversal`、`test_windows_backslash_traversal`、`test_absolute_posix_path`、`test_absolute_windows_path`、`test_unc_path` 全 PASS |
| 符号链接 / 硬链接 / 设备 / FIFO | PASS | `test_symlink`、`test_hardlink` PASS，一律拒绝创建 |
| 重复文件名 | PASS | `test_duplicate_names` PASS（允许，但均落在目标目录内） |
| 校验失败不得部分写入 | PASS | `test_no_partial_write`：安全成员在前、恶意成员在后，仍零写入 |
| 失败不得移动/删除原包 | PASS | 校验失败直接返回，未触碰原压缩包 |
| 自动化回归 | PASS | `windows/tests/test_tar_safety.py`，12 项全部 OK（`python -m unittest discover -s windows/tests -t windows`） |

### P0-3 Android 纯 GZIP 文件名穿越

| 子项 | 结论 | 证据 |
| --- | --- | --- |
| GZIP 头文件名走安全解析 | PASS | `extractTar()` 改为 `safeResolveStrict(dest, innerName)`，不可信即拒 |
| 拒绝而非静默改名 | PASS | 原 `safeResolve`（越界改名为 `extracted_xxx`）已移除，改为直接失败并报原因 |
| 正常 GZIP 文件名恢复 | PASS | 空名/无头时仍回落到「包名去 .gz」，行为保留 |
| 恶意 GZIP 头自动化测试 | **NOT TESTED** | 未构造带 `../` 头文件名的 gz 做自动化用例（Android 侧无单元测试工程）。等价逻辑已由 TAR 真机用例与 Windows 用例覆盖同一 `safeResolveStrict` 规则 |

### P0-4 Android 其它解压后端审计

| 后端 | 结论 | 说明 |
| --- | --- | --- |
| ZIP 普通（commons-compress） | PASS | 解压前 `entries.forEach { requireSafeMember(...) }` 整体预校验；真机 `normal.zip` 解出 16 文件 / 4 目录，与样本一致 |
| ZIP 加密（zip4j） | PASS | 由 `extractAll` 改为「预校验 + 逐条 `getInputStream(h)` 自行写盘」；JDK17 + zip4j 2.11.5 实测 AES-256 包可解出 `note.txt`（16 B，内容正确）；`SecurityException` 不回退其它后端 |
| 7z 加密 / 7z 普通（SevenZFile） | PASS（代码）/ NOT TESTED（恶意样本） | 两处均改为 `requireSafeMember`，逐条校验；未构造恶意 7z 实测 |
| TAR / TAR.GZ | PASS | 预扫 `firstUnsafeTarMember()` 后才落地；特殊成员跳过；真机恶意 tar 零写入 |
| BZ2 / XZ / LZ4 | PASS（代码） | 内层名由包名派生（`removeSuffix`），不含包内可控路径；无独立恶意样本实测 |
| 分卷合并 | PASS（代码） | 合并产物路径由自身命名规则生成，不依赖包内字段 |
| libarchive JNI | **N/A** | 仓库无 C/C++ 源码，APK 内无 `lib/` 目录（1058 个条目中无 .so），`System.loadLibrary("archive")` 运行时失败，该分支在发布包中不生效，不构成实际写入风险 |
| junrar（rar4） | **NOT TESTED** | 依赖库自带路径校验，但未用恶意 rar 独立验证。按审计要求「不得仅凭库文档认定安全」，列待验证 |

> 附带发现（既有缺陷，非本轮引入）：AES 加密的 zip 在真机上未触发密码询问，直接走普通分支并报 `Unsupported feature: encryption`。根因在加密检测层（`ArchiveInfo`）未识别 WinZip AES 标志。修法已用 zip4j 验证可行，尚未落地。

### P1-1 资源耗尽防护

| 子项 | 结论 | 说明 |
| --- | --- | --- |
| 递归深度 | PASS | Android `maxDepth=10`、Windows `MAX_DEPTH=10`、`cmd_tree max_depth=8`，均为既有实现并保留 |
| 磁盘空间不足安全退出（Windows） | PASS | 新增 `estimate_unpacked()` + `preflight_space()`：解压前估算解出量与余量，不足则先停并提示，不写半截。实测：正常包放行且解压成功；模拟仅剩 1 MB 时返回 False 并给出具体数字 |
| 异常压缩率监测（Windows） | PASS | 压缩率 > 200 倍且解出 > 2 GB 时提示（只提示不阻断）。实测小包不误报 |
| 最大解压总量 / 文件数（双端） | **NOT TESTED** | 未设硬上限，避免破坏大文件解压能力。网页版已有 600 MiB / 768 MiB 红线，桌面与安卓侧暂以空间预检为主 |

### P1-2 分卷压缩完整性验证

| 场景 | 结论 | 证据 |
| --- | --- | --- |
| 正常分卷 | PASS | 200 KB 随机数据切成 21 片，`verify_volume_set` 返回「21 片连续，2 个条目」 |
| 缺卷 | PASS | 移走中间一片 → 返回「分卷编号不连续：[1…10,12…21]」 |
| 损坏分卷 | PASS | 截断末片 → 返回「分卷集合无法完整读取」 |
| 校验通过才删源 | PASS | `del_after` 仅在**普通压缩**与**分卷校验通过后**执行；失败路径清理分卷产物并保留源文件 |
| 自动化回归 | **NOT TESTED** | 上述为手工实测，未固化成测试用例 |

### P1-3 备份与密码库一致性

| 子项 | 结论 | 证据 |
| --- | --- | --- |
| 明确选择备份策略 | PASS | `allowBackup="false"`。密码库密钥在 Android Keystore，不随备份迁移，恢复后密文无法解开，故关闭系统备份 |
| 编译验证 | PASS | 改动后 `assembleRelease` 成功，装真机可正常启动 |
| README 隐私/备份表述同步 | **NOT TESTED** | 未逐条核对 README 中涉及备份的描述，待补 |

### P1-4 SHA256SUMS 一致性

| 子项 | 结论 | 证据 |
| --- | --- | --- |
| 按实际发布资产重算 | PASS | 从 Release 下载 3 个资产后本地重算，写入 `SHA256SUMS.txt`；已无 v1.5.0 条目 |
| 文件名与发布资产一致 | PASS | 仅含 `doArchive-Android-v5.2.0.apk`、`doArchive-Windows-portable.zip`、`doArchive.exe` |
| 发布流程自动生成校验 | **NOT TESTED** | 未改 Release 工作流 |

### P1-5 构建中间产物清理

| 子项 | 结论 | 证据 |
| --- | --- | --- |
| 移出仓库索引 | PASS | `git rm -r --cached windows/build`，15 个文件 / 10.8 MB 不再跟踪 |
| 加入 .gitignore | PASS | 新增 `windows/build/` |
| 保留源码与运行时 | PASS | `windows/tools/` 与源码未动；本地目录文件保留 |

### P2 开源维护质量

| 子项 | 结论 |
| --- | --- |
| Android 源码 CI | NOT TESTED（未新增工作流） |
| Windows TAR 安全回归测试 | PASS（12 项，已入库） |
| Android 各后端单元测试 | NOT TESTED |
| LZ4 等第三方许可证全文 / NOTICE | NOT TESTED |
| 协议表述改为 Source-available / Non-commercial | NOT TESTED（LICENSE 与 README 措辞未改） |

## 二、修改文件清单

| 文件 | 修改原因 |
| --- | --- |
| `android/source/app/build.gradle` | 移除明文签名口令与本机路径；缺配置时 Release 失败 |
| `android/source/keystore.properties.example` | 新增模板（无真实凭据） |
| `.gitignore` | 忽略 `keystore.properties` 与 `windows/build/` |
| `android/source/app/src/main/AndroidManifest.xml` | `allowBackup=false` |
| `.../engine/ArchiveEngine.kt` | 新增 `safeResolveStrict` / `requireSafeMember` / `firstUnsafeTarMember` / `isSpecialEntry`；GZIP、TAR、ZIP、7z、zip4j 全部先校验后写入；zip4j 改逐条解出 |
| `windows/do_extract.py` | TAR 安全解压；`verify_volume_set` 分卷校验；`estimate_unpacked` / `preflight_space` 空间预检 |
| `windows/tests/test_tar_safety.py`、`windows/tests/__init__.py` | 新增 12 项 TAR 安全回归测试 |
| `SHA256SUMS.txt` | 按 v5.2.0 实际资产重算 |
| `windows/build/**`（15 个文件） | 移出索引 |

## 三、真机与构建验证记录

- 恶意 TAR `bad.tar`（含 `good.txt` 与 `../../evil.txt`）：
  - 首版实现（逐条校验）→ 解压失败，但 `good.txt` 已落地，属部分写入，**不满足要求**；
  - 改为「先全量预扫再落地」后复测 → 失败 1，`/sdcard/Download/evil.txt` 不存在，解压目录未创建（零写入）。
- 正常 ZIP `normal.zip` → 16 文件 / 4 目录，无回归。
- AES ZIP `enc.zip` → 未触发密码询问，报 `Unsupported feature: encryption`（见 P0-4 附带发现）。
- `assembleRelease` 多次成功，APK 15.26 MB，签名证书 SHA-256 未变。

## 四、待决策事项

1. **轮换密钥库口令**（建议执行）。保留密钥对与证书，仅改口令，证书 SHA-256 不变，旧版 APK 仍可覆盖安装：
   ```
   keytool -storepasswd -keystore xiaoyao12740-release.jks
   keytool -keypasswd -alias xiaoyao12740 -keystore xiaoyao12740-release.jks
   ```
   改完同步更新本机 `android/source/keystore.properties`。若 JKS 为 PKCS12 格式，store 与 key 口令必须一致。
2. **是否清理 Git 历史中的口令**（需重写历史 + 强制推送，会影响已有克隆与 star/星标关系，不建议直接做）。若不清理，视作口令已公开，务必执行第 1 项轮换。
3. **AES 加密 zip 未询问密码**：建议下一轮修 `ArchiveInfo` 加密检测（识别通用标志位 bit0 与 0x9901 AES 扩展），补恶意/加密样本用例。
4. **P2 剩余项**（Android CI、许可证 NOTICE、协议措辞）与 P1-3/P1-4 的文档与流程同步，建议单独一轮完成。

## 五、已知风险

- TAR 之外的恶意样本（7z、rar、分卷）尚无独立恶意用例，当前结论基于代码路径审查。
- Android 侧无单元测试工程，`safeResolveStrict` 的边界覆盖依赖真机用例，回归成本较高。
- 本轮未发布新 Release；上述改动仅在 `main` 分支与本地构建中。
