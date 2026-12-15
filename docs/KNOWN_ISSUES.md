# 已知问题与技术债清单

- 基线：v5.2.1 · 第七轮（安全收尾）
- 状态口径：**PASS / FAIL / BLOCKED / NOT TESTED / NOT APPLICABLE**。
  **BLOCKED** 有明确外部阻塞；**NOT TESTED** 能测但本轮没测；**未实现** 功能本身不存在。
- 本清单不含任何"标注通过但没证据"的条目；每条 PASS 都在 `docs/SECURITY_AUDIT_v7.md` 有对应证据。

## 一、需要用户本机完成（BLOCKED）

| 编号 | 事项 | 为什么必须你做 | 前置 |
| --- | --- | --- | --- |
| U1 | 真实签名口令轮换 | 口令只能由你在本机终端交互输入，不得经过聊天/日志/CI | 脚本 `android/source/rotate-keystore-password.ps1` 已就绪（第五轮 `28a5dc0`） |
| U2 | 轮换后证书 SHA-256 一致性验证 | 依赖 U1 | 现指纹基准 `380c20c6…4b56f77` |
| U3 | 旧版本 APK 覆盖安装复验 | 依赖 U1，且需旧版安装包 | 旧版 APK + 新版同签名 |
| U4 | 最终 Release 授权与 Tag 创建 | 用户明确要求：未经批准不建 Tag / Release、不上传 APK | 本文件"十、Release Candidate 待办" |

## 二、需要额外设备/权限（NOT TESTED）

| 编号 | 事项 | 缺什么 | 本轮变化 |
| --- | --- | --- | --- |
| N1 | Android 12+ D2D 设备迁移实测 | 第二台设备 + 系统迁移向导；规则文件已排除全部分域，但行为未验证 | 无变化 |
| N2 | 系统级备份验证（`bmgr backup now` / `restore`） | 设备上没有可用 backup transport | 无变化 |
| N3 | RAR5 实际解压 | APK 内无原生库（实测 `lib/*`=0、`*.so`=0），RAR5 在 Android 端**不支持**；保持明确报错 | 口径不变，仍是 NOT TESTED（不是 FAIL，也不是 PASS） |
| N4 | 加密 RAR / RAR 分卷 | 无 rar.exe，无法合法构造样本（拒绝伪造） | 无变化 |
| N5 | >4 GiB ZIP64 端到端解压 | 真机剩余空间与样本构造成本 | **部分覆盖**：65536 条目的 ZIP64 包已在 Android 16 真机解完（见 `SECURITY_AUDIT_v7.md` 第 4.2 节）；单文件 >4 GiB 的实际落盘仍未做 |
| N6 | Android 端恶意 TAR / 恶意 GZIP 复测 | 只在 Android 11 跑过 | **口径变更（用户决定）**：不再要求启动 Android 11 设备作为发布阻塞；A11 历史记录保留不改；需要复验的代码路径改在 Android 16 上重建样本 |

## 三、代码层缺口（第七轮结论）

| 编号 | 问题 | 第七轮状态 | 证据 |
| --- | --- | --- | --- |
| C1 | Android 端没有解压总量/条目数硬上限 | **已修复（PASS）**：`ResourceLimits.kt` + `ArchiveEngine` 全路径接线 + 流式计数，默认 200k 条目 / 4 GiB 单文件 / 32 GiB 总量；超限失败关闭、零残留、原包保留 | JVM 单测 10 例 + 真机 2 例 |
| C2 | Web 版 `untar` 无体积上限 | **已修复（PASS）**：`web/core.js` 加条目/单文件/累计上限与声明值预判；`web-wasm/worker.js` 加 20000 条目硬上限 | `node web/test_core.js` 11 PASS |
| C3 | Windows 端未限制解压总量 | **保持不变**（有意为之：桌面端交给用户与磁盘），文档已写明 | — |
| C4 | `root` 深链在 Activity 重建时再次触发 `startExtract` | **已修复（PASS）**：仅在 `savedInstanceState == null` 时消费，`consumeDeepLink()` 取完即 `removeExtra`，`onNewIntent()` 保留外部再调用 | 代码审查 + 真机深链复跑（同一 Intent 不再二次解压） |
| C5 | 中文路径下 `gradle :app:testDebugUnitTest` 报 `ClassNotFoundException` | **部分修复（BLOCKED-BY-TOOLCHAIN）**：已确认不是编码配置问题（daemon 与 worker 都带 `-Dfile.encoding=UTF-8` 仍复现）；改为提供 `tools/run_android_tests.ps1` 自动复制到 ASCII 临时目录跑，并在开发者指南写明 | 中文路径 2 例仍 fail；ASCII 路径 17/17 PASS |

### C5 的定位结论（诚实记录）

- 现象：仓库在 `D:\桌面\工作\解压工具\V5` 时，`:app:testDebugUnitTest` 报
  `java.lang.ClassNotFoundException: com.example.extractor.engine.ResourceLimitsTest`，
  而 class 文件确实在 `build/tmp/kotlin-classes/debugUnitTest/...` 下。
- 已排除：`file.encoding` / `sun.jnu.encoding`（daemon 启动参数里已有 `-Dfile.encoding=UTF-8`，
  测试 worker 也加了 `jvmArgs`，仍复现）；源码编码（源文件 UTF-8、编译产物正常）。
- 判断：**Gradle 8.10.2 在 Windows 上 fork test worker 时对非 ASCII 工作路径的类路径处理缺陷**，
  属于工具链限制，不是本项目代码问题。
- 处理：不隐藏问题。`tools/run_android_tests.ps1`（`pwsh -File tools/run_android_tests.ps1`）
  把 `android/source` 复制到 `%TEMP%\do_at_ascii` 再跑，跑完自动清理；CI 在 ASCII 路径下本来就正常。

## 四、开源合规

| 编号 | 事项 | 第七轮状态 |
| --- | --- | --- |
| L1 | LZ4（BSD-2）、fflate（MIT）、LGPL-2.1 全文未内置 | **已修复**：`third_party/licenses/` 三份官方原文 + NOTICE 指向 + `docs/THIRD_PARTY_LICENSES.md` G1/G2 关闭 |
| L2 | `SHA256SUMS` 的发布产物清单仍靠人工触发 `--release-dir` | 仍是人工步骤；已在 `docs/RELEASE_CANDIDATE_v5.2.1.md` 写成命令清单 |
| L3 | `LICENSE` 第四节称"Android 端使用 libarchive、unrar 等原生库" | **与事实不符（实测 APK 无 `.so`）**；修正稿已起草在 `docs/LICENSE_POSITIONING_v7.md` 第 4 节，**等用户批准后随 LICENSE 一并提交** |
| L4 | 项目自称 "Open Source" 但条款禁止商业使用 | **事实性不准确**（与 OSI 定义冲突）；分析见 `docs/LICENSE_POSITIONING_v7.md` 第 1-2 节；术语纠正等用户决策 |
| L5 | 非商业授权强化条款（禁广告、禁付费墙、禁改名换皮等） | **草案完成，未执行**：14 项逐项对照 + v2 全文草案 + 中英文一致性检查（英文摘要现覆盖 9/16，需补 7 处） |

## 五、技术债（第七轮已清理）

| 项 | 处理 |
| --- | --- |
| `ResourceLimits` 与引擎重复的阈值常量 | 收敛到 `ExtractLimits` 单一出口，`ResourceGuard` 只读它 |
| 7-Zip / LZ4 / fflate / LGPL 许可证全文缺失 | 补齐官方原文并纳入 `SHA256SUMS` |
| `tools/run_android_tests.ps1` 缺失导致"中文路径跑不了单测"只能靠口头说明 | 固化为可执行入口 |
| 版本号 5.2.0 | 升 5.2.1（`VERSION` / `versionCode 521` / `versionName` / `APP_VERSION` 四处对齐） |

## 六、验证方式说明

- 上述"已修复"项都有对应测试或真机记录，见 `docs/SECURITY_AUDIT_v7.md` 第 3-4 节与 `docs/ACCEPTANCE_MATRIX.md`。
- 本清单中的 NOT TESTED 项**没有**任何一条被写成 PASS；RAR5、加密 RAR、RAR 分卷仍明确为未测试/不支持。
