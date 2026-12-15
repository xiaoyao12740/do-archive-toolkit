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

---

# 第二轮整改（用户复核后）

- 提交：`962fe8e`
- 复核提出的 6 类缺口逐项处理如下，结论口径仍为 PASS / FAIL / BLOCKED / NOT TESTED。

## 一、签名口令轮换

| 子项 | 结论 | 证据 |
| --- | --- | --- |
| 项目目录外备份 | PASS | `D:\AndroidDev\keystore_backup_20261215_210839\xiaoyao12740-release.jks`（2772 字节） |
| 密钥库格式确认 | PASS | 文件头 `30 82 0A D0`（DER SEQUENCE）→ **PKCS12**，不是 JKS |
| 选择与格式匹配的轮换方式 | PASS（方案已定） | PKCS12 不支持 store/key 口令分离，轮换只用 `keytool -storepasswd`，**不执行** `-keypasswd`（对 PKCS12 会报 "Different store and key passwords not supported"） |
| 交互式口令输入、不出现在聊天/日志/报告 | PASS（脚本就绪） | `android/source/rotate-keystore-password.ps1`：`Read-Host -AsSecureString` 读取，经 `-storepass:env` / `-new:env` 传给 keytool，脚本仅输出指纹与路径 |
| 实际执行轮换 | **BLOCKED** | 口令必须由本人在终端输入，Agent 不代为设定。脚本尚未运行 |
| 指纹一致性复验 | **BLOCKED** | 依赖上一步。轮换前基准为 `Signer #1 certificate SHA-256 digest: 380c20c6469cb65f967fdebfb5c6ca6ee39d2bdff0bcc80ef8857f1494b56f77` |
| 覆盖安装复验 | **BLOCKED** | 同上 |
| 上传凭据 / 改历史 / 强推 | PASS（未执行） | 本轮无任何 JKS、口令文件入库，无 `push --force`，无历史重写 |

## 二、Android GZIP 恶意文件名（原 NOT TESTED → 已补）

样本用 zlib 手工构造，GZIP 头 FNAME 字段可控：

- `evil.gz`：FNAME = `../../evil.txt`
- `good.gz`：FNAME = `hello.txt`

| 用例 | 结论 | 证据（真机 R11s / Android 11） |
| --- | --- | --- |
| 恶意 GZIP 被拒绝 | PASS | 界面：`完成：成功 0 / 失败 1`，日志 `✘ 失败: evil.gz – 包内记录的文件名不安全，已中止解…` |
| 目录之外无任何写入 | PASS | `ls /sdcard/Download/evil.txt` → `No such file or directory`；`sec_test` 下未生成 `evil` 目录；上一级 `Download` 仅原有 4 项 |
| 正常 GZIP 文件名恢复 | PASS | 解出 `sec_test/good/hello.txt`，内容 `normal gzip content`，与头部 FNAME 一致 |

## 三、预检失败关闭与禁止回退

| 子项 | 结论 | 实现 |
| --- | --- | --- |
| tarPrecheck 失败关闭 | PASS | 原 `firstUnsafeTarMember()` 在 catch 中 `return null`（把扫描失败当安全）已删除；新 `tarPrecheck()` 异常时返回 `Result(false, "压缩包结构预检失败，已中止解压且未写入任何文件：…")` |
| 加密 7z 的 SecurityException 不回退 | PASS | 新增 `UNSAFE_PATH_PREFIX` 常量；`extractSevenz()` 在 `reason.startsWith(UNSAFE_PATH_PREFIX)` 时直接返回，不再调用 `extractNative()` |
| ZIP 加密分支不回退 | PASS | 单独的 `catch (e: SecurityException)` 分支直接返回失败，不进入 libarchive 回退 |
| 其他后端失败行为 | PASS | `extract7zPlain`、TAR、GZIP 的 catch 均为 `Result(false)`，本身无回退路径 |
| junrar 预检 | 代码已加，实测 **NOT TESTED** | `rarPrecheck()` 用 `junrar.Archive.fileHeaders` 逐条校验，异常即拒绝；未构造恶意 RAR 样本 |

## 四、Windows 分卷：改用 7z t 全量数据校验

新增 `verify_archive_full()`（`7z t` 真正读一遍数据），`verify_volume_set()` 与普通压缩的产物校验均改用它；`7z l` 仅保留条目列举用途。

| 场景 | t（新口径） | l（旧口径） | 结论 |
| --- | --- | --- | --- |
| 正常 21 片 | True「21 片连续，1 个文件数据校验通过」 | True | PASS |
| 缺中间第 10 片 | False「分卷编号不连续：[1…9,11…21]」 | — | PASS |
| 截断末尾片 | False「分卷缺失或数据不完整」 | False | PASS |
| 中间片数据损坏（目录仍可读） | **False**「数据校验失败（退出码 2）」 | **True「2 个条目」** | PASS（正是复核指出的漏洞：l 通过而数据已坏） |
| 损坏后复原 | True | — | PASS |
| 校验失败 + del_after | 返回 False，源目录仍在，残留分卷已清理 | — | PASS |

## 五、Android 备份规则

| 子项 | 结论 | 证据 |
| --- | --- | --- |
| 云备份 | PASS | `data_extraction_rules.xml` 的 `<cloud-backup>` 排除 database / sharedpref / file / external |
| Android 12+ D2D 设备迁移 | PASS | 同一文件的 `<device-transfer>` 四类域同样全部排除 |
| Android 11 及以下 | PASS | `backup_rules.xml`（`fullBackupContent`）四类域全部排除 |
| 双保险关系 | PASS | `allowBackup=false` 保持关闭；rules 作为显式意图声明，即使系统忽略 allowBackup 也仍然排除数据 |
| 规则生效的运行期验证 | **NOT TESTED** | 未做 `bmgr backup now` / 迁移实测；结论基于清单与规则文件，未宣称各设备迁移路径都被实测阻断 |

## 六、AES 加密 ZIP

| 子项 | 结论 | 证据 |
| --- | --- | --- |
| 加密识别（bit0 + 0x9901） | PASS | `probeZip()` 已同时判断 `generalPurposeBit.usesEncryption()` 与 `0x9901` 扩展；真机「包检测」输出：`加密: AES（zip4j 可解）`、`建议：需要密码…` |
| 从真实应用入口解压 | PASS | `am start-foreground-service … ExtractService --es root … --es pwds "1"` → 解出 `enc_only/enc/note.txt`，内容 `secret content`（走 app 内 zip4j 逐条解出路径） |
| 解压时是否弹密码框 | **FAIL（既有设计缺口）** | 解压流程的密码来源只有「解密本」与 intent 扩展，界面无交互式密码输入。检测与解压本身正常，缺的是输入入口 |
| 修复方案 | 待定 | A：在「开始解压」前置检测，加密则弹密码框，经已有 `pwds` extra 传入（约 30 行，需真机回归）；B：不改流程，仅在界面提示"先去解密本添加密码" |

> 复核要求「选择 AES ZIP → 识别加密 → 弹密码框 → 输入 → 解压正确」。其中检测与解压已实测通过；弹框属新增交互，涉及主界面主流程，按"不修改无关业务功能"的约束未擅自改动，等待在 A / B 之间确认。

## 七、RAR 真实安全状态

- 发布 APK 内**无 `lib/` 目录**：`UnrarBridge`（unrar JNI）与 `libarchive` 在真机上均 `loadLibrary` 失败，`isAvailable` 为 false。
- 因此 RAR 实际走 `extractRar4()` → `junrar`。本次已在其前面加 `rarPrecheck()`（fail-closed）。
- **恶意 RAR 样本未构造成功**（需要 rar 命令行或手工改写 rar 块头文件名），故 junrar 路径的安全结论仍为 **NOT TESTED**。
- 未验证前不建议对外宣称"RAR 解压已加固"。

## 八、本轮 Git 记录

```
962fe8e fix(security): 预检改为失败关闭 + 禁用安全失败后的后端回退 + 分卷改用 7z t 全量校验 + 备份规则
d6c8aff fix(security): 解压路径穿越防护 + 签名凭据外置 + 分卷校验 + 发布工程整改
daac73f docs(security): 补齐 v5.2.0 安全整改验收报告（逐项 PASS/FAIL/BLOCKED）
```

未发布新 Release，未创建 tag，`main` 分支持续使用。

## 九、仍未完成（不标 PASS）

1. 签名口令轮换的实际执行与指纹/覆盖安装复验（等终端输入）。
2. 恶意 RAR 样本与 junrar 实测。
3. Android 备份规则的系统级实测（`bmgr` / 迁移）。
4. AES ZIP 解压弹框（方案待选）。
5. P2 剩余：Android CI、TAR 测试入 CI、LZ4 等 LICENSE/NOTICE、README Source-available 措辞、SHA256SUMS 自动生成。

---

---

# 第三轮：签名脚本修正 + AES ZIP 密码框（方案 A）

- 提交：`24c2ede`（签名脚本与配置工具）、`f9d9784`（AES ZIP 密码询问）
- 本轮未执行真实口令轮换，未创建 Release/Tag，未上传 APK，未改写 Git 历史。
- 设备状态：测试机被其他项目占用，本轮**未做真机验证**，相关用例记为 BLOCKED，不作 PASS。

## 一、签名轮换脚本修正（逐项对照复核意见）

| 复核要求 | 处理 | 结果 |
| --- | --- | --- |
| 路径反斜杠被 Properties 当转义 | `storeFile` 改为 `D:/AndroidDev/xiaoyao12740-release.jks`，由 PropsTool 原样写入该行；写入前校验不含反斜杠与换行 | PASS |
| 口令特殊字符变形 | 改为 `Properties.store(OutputStream)` 写入、`load(InputStream)` 回读，与 Gradle 侧 `f.withInputStream { props.load(it) }` 完全一致 | PASS（见下方实验） |
| 实测写入、读取、逐项比对，且不输出口令 | `java PropsTool.java write/verify`，输出仅字段名 + 长度 | PASS |
| 明确口令明文落地 | 脚本头部与运行结束提示均写明：`keystore.properties` 是本地明文文件，仅靠 `.gitignore` 隔离，未加密；并给出改用环境变量注入的替代方案 | PASS |
| 轮换前检查工具与文件存在 | 检查 keytool、apksigner、java、PropsTool、密钥库、原 Release APK、配置目录 | PASS（静态） |
| 备份与原库 SHA-256 一致 | `Get-FileHash` 双向比对，不一致即中止且不改库 | PASS（静态） |
| 校验 alias 与 PrivateKeyEntry | `keytool -list -alias xiaoyao12740`，要求退出码 0 且输出含 `PrivateKeyEntry` | PASS（静态） |
| 读不到轮换前指纹必须中止 | `apksigner verify --print-certs` 取 `SHA-256 digest`，空值直接 `Stop-Clean` | PASS（静态） |
| 轮换后校验新口令与条目 | `-list` 全库 + `-list -alias`，任一失败给出恢复命令 | PASS（静态） |
| 配置回读逐项比对 | PropsTool verify 四字段比对，不一致则提示"请勿构建，先人工核对" | PASS |
| 未被 Git 跟踪 + .gitignore 生效 | `git ls-files --error-unmatch` + `git check-ignore -v` 双向确认 | PASS（实测：未跟踪；规则 `.gitignore:20` 命中） |
| 异常时说明库状态与恢复方法 | 每个失败分支都打印"库已改/未改"与 `Copy-Item <备份> <原库>` 恢复命令 | PASS（静态） |
| 保持 PKCS12 方案 | 只调用 `-storepasswd`，不调用 `-keypasswd`，不生成新密钥对 | PASS |
| 实际执行轮换 | 需用户本人在终端输入口令 | **BLOCKED** |

### Properties 转义实验（真实执行，可复现）

1. 手写 `storeFile=D:\AndroidDev\xiaoyao12740-release.jks`，用 `Properties.load(InputStream)` 读：

```
FAIL storeFile len=36
```

期望长度 38，实际 36 —— 两个反斜杠被当作转义符吃掉，**复核指出的问题是真实的**。

2. 用 PropsTool 写入同一路径（正斜杠）＋含特殊字符的口令 `P@ss\w0rd:测试=x y#!z`（含反斜杠、冒号、等号、空格、`#`、`!`、中文），再回读：

```
PASS storeFile len=38
PASS storePassword len=19
PASS keyAlias len=12
PASS keyPassword len=19
VERIFY ALL MATCH
```

生成文件中的实际行：

```
storeFile=D:/AndroidDev/xiaoyao12740-release.jks
keyAlias=xiaoyao12740
storePassword=<已按 Properties 规则转义>
keyPassword=<已按 Properties 规则转义>
```

注意：第一版工具用 `Writer` 写出，中文口令回读长度会从 19 变成 23（UTF-8 字节被按 ISO-8859-1 读），本次已改为字节流，与 Gradle 读取路径完全一致。

## 二、AES ZIP 密码框（方案 A）

| 交互边界 | 实现 |
| --- | --- |
| 点「开始解压」先确认加密状态 | `startExtract()` 在拿到存储权限后、启动 Service 前判断：`one.isFile && 后缀 .zip && ArchiveProbe.isEncryptedZip(one)` |
| 弹密码框、遮蔽输入 | `AlertDialog` + `EditText`，`TYPE_TEXT_VARIATION_PASSWORD`（与现有去密码弹窗同款） |
| 复用 pwds 通道 | 校验通过后调用既有 `startExtract(p)`，走 `putExtra("pwd", p)`，未新建传递架构 |
| 取消即取消解压 | 负按钮只写一行日志"已取消解压（未创建任何文件）"，不启动 Service |
| 密码错误允许重输 | 先用 `verifyZipPassword`（zip4j 实读首个条目，AES 读完做 MAC 校验，上限 64 MiB）在后台线程校验；失败重弹并带 `密码不正确` 错误提示 |
| 不写入解密本 | 密码只作为本次 intent extra，未调用 `PasswordDatabase` 任何写接口 |
| 未加密 ZIP 不弹窗 | 检测为 false 直接走原流程 |
| 其它格式不受影响 | 仅当后缀为 `.zip` 时才检测；7z/rar/tar 等完全不进入该分支 |
| 不记录密码 | 新增代码无日志输出；`startExtract` 原有 `Log.d` 只打印路径与 testDel 标记 |
| 目录批量不打断 | `one.isFile` 为假（选中的是目录）时不检测，仍按解密本逐个尝试 |

已知边界：ZIP 内若只有目录条目、没有文件条目，`isEncryptedZip` 返回 false，不会弹框；此类包本身不含可解数据，属可接受范围。

## 三、构建结果

| 任务 | 结果 |
| --- | --- |
| `assembleDebug` | BUILD SUCCESSFUL |
| `assembleRelease` | BUILD SUCCESSFUL |
| 警告 | 仅 `ExtractService.kt:688` 使用 `Notification.Builder(Context)` 的既有弃用提示，非本轮引入 |

## 四、AES ZIP 真机用例状态

测试设备被其他项目占用，本轮未连接真机，以下 5 项全部 **BLOCKED**，不标 PASS：

| 用例 | 状态 |
| --- | --- |
| 正常 AES ZIP：弹框 → 输入正确密码 → 解压成功 | BLOCKED |
| 错误密码：提示失败并允许重新输入 | BLOCKED |
| 取消输入：不执行解压、无残留文件 | BLOCKED |
| 普通未加密 ZIP：不弹框、原流程正常 | BLOCKED |
| 解压产物文件名/目录结构/内容正确 | BLOCKED |

设备可用后的复现步骤：
1. 安装 `app-release.apk`，进入主界面 → 选择压缩包 → 选 `sec_test/enc.zip`（AES-256，密码 `1`）
2. 点「开始解压」→ 应弹「此压缩包已加密」→ 输错密码 → 应提示"密码不正确"并重新弹窗
3. 输入正确密码 → 应解出 `enc/note.txt`，内容 `secret content`
4. 点「取消」→ 检查 `/sdcard/Download/sec_test` 下未新增目录与文件
5. 改选 `normal.zip` → 应直接解压、不弹框

## 五、签名指纹与覆盖安装

| 项 | 状态 | 说明 |
| --- | --- | --- |
| 轮换前指纹基准 | PASS | 报告已记录 `380c20c6…94b56f77`；重建后的 APK 仍用旧口令签名，指纹未变 |
| 轮换后指纹对比 | **BLOCKED** | 待用户亲自执行轮换 |
| 旧版覆盖安装验证 | **BLOCKED** | 同上 |

## 六、继续保持未完成状态（不标 PASS）

1. junrar 恶意 RAR 样本与真机验证：NOT TESTED。
2. Android 备份规则的系统级验证（`bmgr` / 迁移）：NOT TESTED。
3. Android 12+ D2D 设备迁移行为：NOT TESTED（R11s 为 Android 11，其结果不能替代）。
4. TAR / RAR 安全测试纳入 CI：待办。
5. AES ZIP 真机五用例：BLOCKED（设备占用）。
6. Android CI、LZ4 等 LICENSE/NOTICE、README Source-available 措辞、SHA256SUMS 自动生成：待办。

---

---

# 第四轮：Android 16 真机验证（AES ZIP 密码框五用例）

- 设备：realme RMX5200，Android 16（SDK 36），1080×2352，density 480
- 应用：v5.2.0 Release（含第三轮改动），覆盖安装
- 样本：`/sdcard/Download/sec_test/enc.zip`（AES-256，密码 `1`）、`normal.zip`（16 文件，无加密）
- 全程无崩溃、无 `ForegroundServiceStartNotAllowed`，进程正常驻留

## 一、五个用例结果（全部 PASS）

| 用例 | 结论 | 证据 |
| --- | --- | --- |
| ① 正常 AES ZIP：弹框 → 正确密码 → 解压成功 | **PASS** | 弹窗标题「🔒 此压缩包已加密」、正文「「enc.zip」需要密码才能解压…」，输入框遮蔽显示；提交后进度区 `完成：成功 1 / 失败 0（总进度 100%）`，日志 `✔ 成功: enc.zip（已解出 1 个文件，与包头一致）`，产物 `sec_test/enc/note.txt` 内容 `secret content` |
| ② 错误密码：提示失败并允许重输 | **PASS** | 输入 `wrongpwd` 提交后弹窗重新出现（未启动解压、未产生目录），主界面日志区出现「密码不正确，请重新输入（尚未开始解压，未写入任何文件）」，输入框带 `密码不正确` 错误提示 |
| ③ 取消输入：不执行解压、无残留 | **PASS** | 点「取消」后日志「已取消解压（未创建任何文件）」；`ls sec_test` 仅 `enc.zip`、`normal.zip`；`test -d sec_test/enc` → 不存在 |
| ④ 未加密 ZIP：不弹框、原流程正常 | **PASS** | 选中 `normal.zip` 点开始解压，`uiautomator` 全量文本中无「此压缩包已加密」，进度 `完成：成功 1 / 失败 0` |
| ⑤ 产物文件名/目录结构/内容正确 | **PASS** | 真机 `two/file1.txt` = `two-1`（源包为 `'two-1\r\n'`）；`three/file2.txt` = `three-2`（源包 `'three-2\r\n'`）；文件数 16 = 源包 16 个文件条目；目录 4 个（`normal/` 及 `one` `three` `two`） |

## 二、Android 16 兼容性观察

| 观察点 | 结果 |
| --- | --- |
| 主界面渲染 | 正常，无 edge-to-edge 穿模，状态栏/导航栏与主题一致 |
| `MANAGE_EXTERNAL_STORAGE` 授权 | 已授予（`appops get` → `allow`），跳转设置页正常 |
| 内置浏览（PathPickerActivity） | 正常，可在 `/storage/emulated/0` 根目录逐级进入 `Download/sec_test` |
| 系统文件选择器（SAF 分支） | 正常，可作为另一条入口选择文件 |
| 加密 ZIP 检测 | 正常识别 AES（`isEncryptedZip` 走 java.util.zip 的 bit0 判断） |
| zip4j 解出路径 | 正常，AES 条目逐条解出并做 MAC 校验 |
| 前台服务 | 解压全程无 `ForegroundServiceStartNotAllowed`，`dataSync` 类型声明有效 |
| 运行期异常 | `logcat` 最近 800 行无 FATAL / AndroidRuntime / 本应用 E 级日志 |

## 三、与 Android 11 设备（R11s）的对照

| 项 | Android 11（R11s） | Android 16（RMX5200） |
| --- | --- | --- |
| 恶意 TAR / GZIP 拒绝 | PASS | 未复测（本轮聚焦 AES 用例） |
| AES ZIP 密码框 | 未测（当时无输入入口） | **PASS（五用例）** |
| 内置浏览 | PASS | PASS |
| 界面与主题 | PASS | PASS |
| 备份规则 / D2D 迁移 | **NOT TESTED** | **NOT TESTED** |

说明：Android 11 的机器（R11s）结果是历史记录；本轮 R11s 未连接，两机结果不互相替代。

## 四、过程中遇到的两个非缺陷现象

1. **菜单点击落点偏移**：同一界面在多次截图之间，`adb input tap` 的落点与截图坐标存在 30～160 px 偏移（系统渲染与截图时序差），导致两次误入 `Documents`、`realme 互传`。改用 `uiautomator dump` 取实时 `bounds` 后点击准确。这不是应用缺陷。
2. **首次误判"内置浏览变成了系统选择器"**：实际是点了「选择方式」菜单的第 1/2 项（系统单文件/目录选择）。第 3 项「用内置浏览选择」进入的确实是应用自带的 PathPickerActivity，功能正常。

## 五、一个使用行为记录

设备上「解压成功后删除原压缩包」处于开启状态，因此 `enc.zip` 第一次解压成功后被自动删除。复测取消用例前已重新推送该样本。这属既有设置项行为，符合"仅在产出条目数与包头一致时执行"的文案。

## 六、仍未完成（不标 PASS）

1. junrar 恶意 RAR 样本与真机验证：NOT TESTED。
2. Android 备份规则系统级验证（`bmgr` / 迁移）：NOT TESTED。
3. Android 12+ D2D 设备迁移行为：NOT TESTED（本轮设备为 Android 16，但未做迁移实测）。
4. 签名口令轮换与指纹/覆盖安装复验：BLOCKED（等用户终端输入）。
5. P2 六项（Android CI、TAR 测试入 CI、LZ4 等 LICENSE/NOTICE、README 措辞、SHA256SUMS 自动生成）：待办。

## 七、截图证据

`D:\_do_test\rmx\` 下：`a1.png`（主界面）、`c1.png`（密码弹窗）、`a5~b3`（选择器与内置浏览路径）、`c4.png`（取消后状态）、`c5.png`（未加密包解压结果）。

---

---

# 第五轮：边界补充整改（2026-12-15）

本轮为小范围补充，直接针对第四轮之后复核指出的三个边界问题。不新增功能、不改界面设计、不改密码库机制、不影响其它压缩格式。
提交：`28a5dc0`（脚本）、`caeebf3`（AES 校验）。真实口令轮换仍未执行，指纹复验与覆盖安装复验仍为 BLOCKED。

## 一、签名轮换脚本：Git 隔离检查前移 + 配置原子写入

### 1. 顺序问题已修正

原脚本第 9 步才检查 `keystore.properties` 是否被 Git 跟踪、`.gitignore` 是否命中，而第 8 步已经把新口令写入该文件。现在改为：

| 步骤 | 内容 | 失败后果 |
| --- | --- | --- |
| 0 | 依赖齐全检查（keytool / apksigner / java / PropsTool / 密钥库 / APK / 配置目录） | 中止，密钥库未动 |
| **0.5** | **Git 隔离检查：`git ls-files --error-unmatch` 与 `git check-ignore -q`** | **中止，密钥库未动** |
| 1 | 备份 + 备份与原库 SHA-256 比对 | 中止，密钥库未动 |
| 2 | 读取轮换前 APK 证书 SHA-256（读不到即中止，不留空基准） | 中止，密钥库未动 |
| 3–5 | 当前口令、alias 为 PrivateKeyEntry、新口令两次一致 | 中止，密钥库未动 |
| 6 | `keytool -storepasswd`（PKCS12 只此一条命令，不执行 -keypasswd） | 报告"不确定是否已改写"+ 恢复命令 |
| 7 | 新口令读库、alias 仍为 PrivateKeyEntry | 报告部分完成 + 恢复命令 |
| 8 | **写临时文件 → 回读比对 → 替换正式文件 → 再回读** | 正式配置保持原样或明确报错 |
| 9 | **Git 隔离复查** | 报"部分完成"，**不打印成功** |

Git 检查函数对 `git` 不可用也按失败关闭处理（计入问题清单），不会因为命令异常而放行。

脚本不会自动执行 `git rm --cached`、不删历史文件、不改写历史；检测到被跟踪时只打印三条处理建议（取消跟踪 / 按泄露处置 / 补 `.gitignore`）。

### 2. 配置改为临时文件 + 回读后替换

写入流程：`keystore.properties.tmp<PID>` → `PropsTool write` → `PropsTool verify`（逐项比对，只输出字段名与长度）→ 校验通过才 `Move-Item -Force` 覆盖正式文件 → 正式文件再 `verify` 一次。任一步失败都删除临时文件，正式配置保持原状，不会留下半截文件。

### 3. 静态与函数级验证结果

| 项目 | 结果 | 证据 |
| --- | --- | --- |
| PowerShell 语法解析 | PASS | `Parser::ParseFile` 错误数 0（214 → 254 行） |
| UTF-8 BOM | PASS | 文件头 `EF BB BF`，中文提示不乱码 |
| Git 检查：未跟踪 + 已忽略 | PASS | 返回问题数 0 |
| Git 检查：已跟踪文件（`app/build.gradle`） | PASS | 返回 2 条问题（"已被跟踪" + "忽略未命中"），符合预期 |
| 临时文件 + 回读比对（PropsTool 自测，含 `\ : = 空格 # !` 与中文） | PASS | 四项长度与预期完全一致 |
| 真实口令轮换 | **BLOCKED** | 需你在本机终端交互输入，本轮未执行 |

**口径更正**：`keystore.properties` 是本地**明文**文件，仅靠 `.gitignore` 隔离，**没有加密**。上一版脚本"不写入任何文件"的说法已删除，脚本首屏与结尾都明确写了这一点。

## 二、AES ZIP 密码校验：三处边界修正

### 1. 校验对象从"第一个文件"改为"第一个加密文件"

原实现取 `fileHeaders.firstOrNull { !it.isDirectory }`。ZIP 常把未加密的说明文件放在最前，拿它验证等于用空密码通过，错误密码会被判成正确。

现在取 `firstOrNull { !it.isDirectory && it.isEncrypted }`；一个加密条目都没有时返回 `NOT_ENCRYPTED`，不再回答"密码正确"。

### 2. 必须读到流末尾才算验证成功

去掉了 64 MiB 提前退出的逻辑。AES 条目只有读到 EOF 才做 MAC 校验，提前退出等于没验证。现在流式读完（64 KiB 缓冲，不整包进内存），只有正常读到 `-1` 才返回 `VERIFIED`。

返回值从 `Boolean` 改为五态：

| 结论 | 含义 | 界面行为 |
| --- | --- | --- |
| `VERIFIED` | 完整读完加密条目，MAC 通过 | 开始解压 |
| `WRONG` | 抛 `Wrong Password` / `MAC check failed` | 重弹密码框，提示"密码不正确" |
| `INCOMPLETE` | 读取中途异常（数据损坏等），未读到末尾 | **停止**，提示"未能完整读取加密数据，无法确认密码" |
| `NOT_ENCRYPTED` | 包内无加密条目 | 直接按原流程解压 |
| `ERROR` | 元数据读取失败或包结构异常 | **停止**，提示"校验失败：压缩包结构异常或已损坏" |

`INCOMPLETE` 与 `ERROR` 都不重弹输入框，避免用户在坏包上无限重试。

### 3. 加密判定改为三态，失败关闭

`zipEncryption()` 返回 `NONE / ENCRYPTED / UNKNOWN`：

- 判定条件三重：通用标志 bit 0（`usesEncryption`）、压缩方法 99、extra field 的 0x9901 AES 头。任一成立即视为加密，不再单靠一个标志。
- 遍历全部条目而非只看首个，混合包也能识别。
- 读不出 central directory（截断、损坏）时返回 `UNKNOWN`。界面提示"无法读取该压缩包的结构，不能判断是否需要密码……（本次未开始解压，未写入任何文件）"，**不再静默当作未加密包放行**。

密码依旧不落盘、不打日志、不写解密本。

### 4. 新旧逻辑对照实验（JDK，zip4j 2.11.5）

| 样本 | 密码 | 旧逻辑 | 新逻辑 | 说明 |
| --- | --- | --- | --- | --- |
| mixed.zip（首条普通 + 次条 AES-256） | 正确 | true | VERIFIED | 均通过 |
| mixed.zip | 错误 | **true（误判）** | **WRONG** | 旧逻辑读未加密的首条即返回成功 |
| big_aes.zip（单条 70 MiB） | 正确 | true | VERIFIED | 1611 ms 读完 70 MiB |
| big_aes.zip | 错误 | false | WRONG | AES 口令校验位在流首即失败 |
| enc.zip | 正确 / 错误 | true / false | VERIFIED / WRONG | 无回归 |
| normal.zip | — | true | NOT_ENCRYPTED | 未加密包不进入密码流程 |
| **big_aes_tampered.zip（68 MiB 处改坏 1 字节，密码正确）** | 正确 | **true（截断放行）** | **INCOMPLETE** | 直接证明"读满 64 MiB 就报成功"会放过损坏数据 |

`big_aes_tampered.zip` 是关键证据：旧逻辑读到 64 MiB 就停，返回成功；新逻辑读到 68 MiB 撞上损坏，拒绝放行。

## 三、Android 16 真机验证（realme RMX5200 / SDK 36）

APK：Release 16,008,624 字节，`install -r` 覆盖安装成功，`versionName 5.2.0`。

| # | 用例 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1 | 混合 ZIP（首条普通、次条 AES）正确密码 | PASS | 弹出"🔒 此压缩包已加密"；输入后"✔ 成功: mixed.zip（已解出 2 个文件，与包头一致）"；`a_plain.txt` 11 B、`b_aes.txt` 12 B |
| 2 | 同一混合 ZIP 输入错误密码 | PASS | 弹窗重开（未启动解压）；`logcat` 无 `startExtract`；产物时间戳未变、未被覆盖 |
| 3 | 70 MiB AES 条目正确密码 | PASS | 校验通过后解压出 `big.bin` 73,400,320 B；真机 MD5 `4c875989c8ce3cc269294bde842de221` 与本机独立解出一致 |
| 4 | 70 MiB 包 68 MiB 处损坏、密码正确 | PASS | 提示"未能完整读取加密数据，无法确认密码是否正确……（本次未开始解压，未写入任何文件）"；无 `startExtract`；未创建产物目录 |
| 5 | 截断 EOCD 的损坏 ZIP | PASS | 不弹密码框，提示"无法读取该压缩包的结构，不能判断是否需要密码……"；未启动解压服务 |
| 6 | 普通未加密 ZIP | PASS | 不弹框，直接"✔ 成功: normal.zip（已解出 16 个文件）"；`two/file1.txt`=`two-1`、`three/file2.txt`=`three-2` |
| 7 | 原 AES ZIP 回归（第四轮用例） | PASS | 弹框 → 密码 → "✔ 成功: enc.zip"；`enc/note.txt` = `secret content` |

构建：`assembleDebug` 与 `assembleRelease` 均 BUILD SUCCESSFUL，仅既有弃用告警（`Notification.Builder(Context)`、`updateConfiguration`、`SystemUiVisibility`）。

补充说明两处测试过程中的操作事实，避免误读截图：

- 测试中误触把「内存占用/并发档位」从"自动"改成"高"，已在本轮结束前改回"自动"，状态为"档位：自动 ｜ 成功即删原包：关"。
- 主界面进度行会保留上一次的结果，因此截图里可能同时出现"完成：成功 1 / 失败 0"（上一轮）与本轮的新提示文本；判定以日志区新文本与 `logcat` 为准。

## 四、本轮 PASS / FAIL / BLOCKED / NOT TESTED

| 事项 | 状态 |
| --- | --- |
| 轮换脚本 Git 检查前移（改库之前） | PASS（静态 + 函数级验证） |
| 轮换脚本配置临时文件 + 回读后替换 | PASS（静态检查；真实写入待你运行） |
| 脚本 PowerShell 语法 | PASS（0 错误） |
| 真实签名口令轮换 | BLOCKED（等你本机终端执行） |
| 轮换后证书 SHA-256 一致性复验 | BLOCKED（依赖上一项） |
| 旧版 APK 覆盖升级复验 | BLOCKED（依赖上一项） |
| 密码校验改取首个加密条目 | PASS（JDK 对照 + 真机用例 1/2） |
| 读到 EOF 才判成功 | PASS（JDK 对照 + 真机用例 3/4） |
| ZIP 加密三态 + 失败关闭 | PASS（真机用例 5） |
| 普通 ZIP 不弹框、原流程不变 | PASS（真机用例 6） |
| 原 AES ZIP 五用例保持 | PASS（真机用例 7 + 1/2 覆盖弹框与重输） |
| junrar RAR4 恶意样本真机验证 | NOT TESTED |
| Android 备份规则系统级验证（`bmgr`） | NOT TESTED |
| Android 12+ D2D 设备迁移行为 | NOT TESTED |
| Android GitHub Actions CI | NOT TESTED（按你的要求延后） |
| Windows TAR 安全测试接入 CI | NOT TESTED（延后） |
| 第三方 LICENSE / NOTICE 全文 | NOT TESTED（延后） |
| README 的 Source-available / Non-commercial 措辞 | NOT TESTED（延后） |
| SHA256SUMS 自动生成流程 | NOT TESTED（延后） |
| Windows 分卷五场景固化为自动化用例 | NOT TESTED（当前为手工实测） |

## 五、边界声明

- 本轮未执行真实口令轮换，未索取、未记录任何口令；`keystore.properties` 仍指向原口令。
- 未创建 Release / Tag，未上传 APK，未修改 Git 历史，未强制推送。
- 未改动与这三个边界问题无关的业务功能：其他压缩格式、目录批量、嵌套解压、解密本机制均未触碰。
- 真机样本与本机复现程序位于 `D:\_do_test\sec5\`（`MakeSamples.java`、`CompareVerify.java`、`ExtractOne.java`），可重跑复现。
