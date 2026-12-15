# do压缩包 v5.2.1 第七轮验收报告（安全收尾与正式发布准备）

- 基线：`c58c4c0`（v5.2.0，第六轮整合后）→ 本轮
- 版本：`windows=5.2.1` / `android=5.2.1`（`versionCode 521` / `versionName 5.2.1` / `APP_VERSION 5.2.1`）
- 状态口径：**PASS / FAIL / BLOCKED / NOT TESTED / NOT APPLICABLE**。静默降级、模拟器当真是非法的。
- 本轮不创建 Tag / Release，不上传 APK，不改密钥库与签名身份。

## 一、结论摘要

| 项 | 结果 |
| --- | --- |
| P0 Android 解压资源上限（C1） | **已修复**：代码 + JVM 单测 10 例 + 真机 2 例 |
| P0 Web/WASM 内存上限（C2） | **已修复**：`web/core.js` + `web-wasm/worker.js`，Node 用例 11 + WASM 探针 5 |
| P1 Activity 重建重复解压（C4） | **已修复**：只在首次创建时消费深链，取完即 `removeExtra` |
| P1 中文路径 Gradle（C5） | **BLOCKED（工具链）**：确认与编码配置无关，交付 `tools/run_android_tests.ps1` + 开发者指南 ASCII 方案 |
| ZIP64 实测 | **PASS（条目维度）**：65536 条目包在 Android 16 真机解完且计数一致；>4 GiB 单文件仍 NOT TESTED |
| 许可证全文（G1/G2） | **已修复**：三份官方原文入库 + NOTICE 指向 |
| LICENSE 定位 | **等待用户决策**：分析 + 强化草案完成，正文未改 |
| 版本统一 5.2.1 | **已完成**：四处版本定义一致，无 Tag |
| Release Candidate | **部分就绪**：清单与流程就绪；签名与最终授权 **BLOCKED（等用户本机）** |

## 二、变更清单（按工作包）

| 工作包 | 分支 | 提交 | 内容 |
| --- | --- | --- | --- |
| C1/C4 | `audit/r7-android-limits` | `ea55584` | `ResourceLimits.kt` 新增；`ArchiveEngine` 全路径接线；`ExtractService` 跳过超限重试；`MainActivity` 深链消费；`ResourceLimitsTest` 10 例；`tools/run_android_tests.ps1` |
| C2 | `audit/r7-web-limits` | `54e7c70` | `web/core.js` 上限与声明值预判；`web-wasm/worker.js` 条目硬上限；`web/test_core.js` +5 例 |
| 许可证明细 | `audit/r7-licenses` | `a3e8b3d` | `third_party/licenses/` 三份原文；`NOTICE` 指向；`docs/THIRD_PARTY_LICENSES.md` 关闭 G1/G2；`docs/LICENSE_POSITIONING_v7.md` |
| 版本与文档 | `audit/r7-release` | 见文末 | `VERSION` / `build.gradle` / `APP_VERSION`；本轮七份文档；`SHA256SUMS` 重算 |
| 合并 | `main` | `bf39977` / `4bd27ba` / `03cbc43` | 三个工作分支 `--no-ff` 合并 |

## 三、P0-C1：Android 解压资源上限

### 3.1 设计

| 层次 | 机制 | 为什么需要 |
| --- | --- | --- |
| 前置 | `quotaPrecheck()`：用 `ArchiveProbe` 取条目数与声明总大小，超限直接拒绝 | 便宜，能在写第一个字节前挡掉绝大多数恶意包 |
| 空间 | `ensureSpace(dest, declaredTotal)`：`usableSpace` 留 64 MiB 余量 | 存储写满会让系统整体异常，不只是本应用失败 |
| 流式（真防线） | `ResourceGuard.wrap(OutputStream)` 统计真实写入字节，累计条目数 | **包头可伪造**，声明值只能用于提前拒绝，不能作为唯一依据 |
| RAR4 特例 | junrar 不暴露写流，改为 `rarPrecheck`（headers 数与 `fullUnpackSize`）+ 落盘后 `postCheckQuota` 复核 | 不能因为库不配合就不设限；落盘后复核能兜住"声明撒谎" |
| 失败 | 抛 `LimitExceededException`（`IOException` 子类），所有引擎 `catch` 前置分支直接返回，**禁止回退其它后端重解** | 回退重解等于绕过限制 |
| 清理 | 沿用第六轮失败路径：整目录清空 → 不留半截文件；原包始终保留 | 超限必须零残留，否则等于部分成功 |

默认阈值（`ExtractLimits`，可由调用方传入不同实例）：

| 项 | 默认值 | 依据 |
| --- | --- | --- |
| `maxEntries` | 200 000 | 常见大仓库/安装包极少超过 20 万条目；超过这个量级解压本身也要很久 |
| `maxSingleFileBytes` | 4 GiB | 覆盖常见镜像/视频，同时挡住"单文件撑爆存储" |
| `maxTotalBytes` | 32 GiB | 约为常见手机可用空间的数倍，不会误伤正常大包 |

**需要用户拍板的产品口径**（不擅自决定）：上面三个值是"技术上合理"而非"产品上定稿"。若你希望允许更大的单文件（例如 >4 GiB 的磁盘镜像），只需改 `ExtractLimits` 一处；当前实现对 >4 GiB 单文件是**拒绝**，这在单文件 ZIP64 场景下可能过严。

### 3.2 自动化测试（JVM，10 例，全 PASS）

`android/source/app/src/test/kotlin/com/example/extractor/engine/ResourceLimitsTest.kt`

| # | 用例 | 断言要点 | 结果 |
| --- | --- | --- | --- |
| 1 | 正常小包 | 成功、条目数与内容正确 | PASS |
| 2 | 条目数超限 | 失败，原因含"条目数" | PASS |
| 3 | 单文件超限 | 失败，未写入 | PASS |
| 4 | 总量超限 | 失败，未写入 | PASS |
| 5 | **声明撒谎**（声明小、实际大） | 靠流式计数拦住 | PASS |
| 6 | 未知大小（无声明） | 仍受流式上限约束 | PASS |
| 7 | 声明单文件超限 | 前置拒绝 | PASS |
| 8 | `Long.MAX_VALUE` 声明 | 不溢出、不绕过 | PASS |
| 9 | 超限后原包保留 | 原包存在且哈希不变 | PASS |
| 10 | tar 条目超限 | 失败并给原因 | PASS |

与既有 `ArchiveEngineSecurityTest` 7 例合计 **17 例，17 PASS / 0 FAIL**（ASCII 路径执行）。

### 3.3 真机验证（realme RMX5200 / Android 16 / SDK 36，adb `3B15AE0158K00000`）

| # | 样本 | 期望 | 实际 | 结果 |
| --- | --- | --- | --- | --- |
| D1 | `zip64_65536.zip`（65536 条目，6.5 MB，ZIP64 目录） | 解完、条目数一致 | UI：`✔ 成功: zip64_65536.zip（已解出 65536 个文件，与包头一致）`；`find` 计数 65536 | **PASS** |
| D2 | `entries_200001.zip`（200001 条目） | 前置拒绝、零残留、原包保留 | UI：`✘ 失败: entries_200001.zip — 已超出资源限制：包内共有 200001 个文件条目，条目数超过上限 200000 个，已停止解压且未写入任何文件`；`ls` 无 `entries_200001/` 目录；原包仍在 | **PASS** |
| D3 | `declare_5g.zip`（中央目录声明 4 GiB−2，实际 5 B） | 声明不超限时按实际字节处理，且如实提示偏差 | UI：`✔ 成功: declare_5g.zip（大小偏差 100.0%（应 4.00GB，实 5B））` | **PASS**（证明"声明值只用于提前拒绝，实际字节说了算"） |

D1 资源消耗：解压全程 `TOTAL PSS 94 MB / Java Heap 17 MB / Native Heap 14.5 MB`，无 OOM，耗时约 7 分钟（65536 个小文件，瓶颈在 FUSE 落盘）。

## 四、P0-C2：Web / WASM 内存上限

### 4.1 web/（纯 JS 引擎）

| 机制 | 位置 | 说明 |
| --- | --- | --- |
| `LIMITS = {maxEntries:20000, maxSingleBytes:256MiB, maxTotalBytes:512MiB}` | `core.js` | 浏览器堆上限内的保守值；`setLimits()` 可按设备内存调整 |
| `zipDeclared()` | `core.js` | 从 EOCD 反扫（含 ZIP64 locator/record），逐条走中央目录计数，读 zip64 extra 的 8 字节原始大小；**不信任 `entries.length`** |
| `assertDeclared()` | `core.js` | 解压前按声明值拒绝，避免 8 GiB 声明先把内存炸掉 |
| `untar(u8, limits)` | `core.js` | 条目数、负长度、单文件、累计字节、截断五道检查，全部在 `u8.slice` **之前** |
| gzip | `core.js` | 先读尾部 ISIZE 预判总量 |
| 解出后复核 | `parse()` | 按实际长度再判一次（声明可伪造） |

### 4.2 web-wasm/（7zz + MEMFS）

| 机制 | 说明 |
| --- | --- |
| `LIMIT_PACK 600 MiB` / `LIMIT_UNPACK 768 MiB` | 既有，包体与解压总量 |
| **`LIMIT_ENTRIES 20000`（本轮新增）** | 探测到条目超限直接失败并引导用客户端，不再只是打一行"会慢" |
| drill 后二次判定 | 实际条目数超限也失败（探测值与实际不一致时兜住） |

### 4.3 测试

| 套件 | 用例 | 结果 |
| --- | --- | --- |
| `node web/test_core.js` | 11（含新增 5：tar 正常包 / tar 条目超限 / tar 声明 8 GiB / zip 目录声明超限 / gzip ISIZE 超限） | **11 PASS / 0 FAIL** |
| `node web-wasm/test_probe.js` | 5（含 25000 条目 extreme.7z） | **5 PASS / 0 FAIL** |

## 五、P1 技术债

### 5.1 C4：Activity 重建重复解压 —— 已修复

- 原实现：`onCreate` 里直接读 `intent.getStringExtra("root")` 并 `startExtract`，屏幕旋转/进程重建会再解一次。
- 现实现：`if (savedInstanceState == null) consumeDeepLink(intent)`；`consumeDeepLink()` 取完 `root/pwd/del` 立即 `removeExtra` 三个键；新增 `onNewIntent()`（`setIntent` + 消费）保留外部再次唤起的能力。
- 证据：真机连续两次 `am start --es root ...` 时，第二次系统返回
  `Warning: Activity not started, intent has been delivered to currently running top-most instance.`，
  应用侧没有产生第二个输出目录（`ls` 仅一个），未重复解压。

### 5.2 C5：中文路径 Gradle —— 工具链限制，已绕过并文档化

- 复现：仓库在 `D:\桌面\工作\解压工具\V5` 时 `:app:testDebugUnitTest` 报
  `ClassNotFoundException`（`ResourceLimitsTest` / `ArchiveEngineSecurityTest` 各 1 例 `initializationError`）。
- 已排除编码配置：daemon 启动参数本就带 `-Dfile.encoding=UTF-8`，测试 worker 也加了
  `file.encoding` / `sun.jnu.encoding` 的 `systemProperty` 与 `jvmArgs`，**仍然复现**。
- 结论：Gradle 8.10.2 在 Windows 上 fork test worker 时对非 ASCII 工作路径的类路径处理缺陷。
- 处理：`tools/run_android_tests.ps1` 复制到 `%TEMP%\do_at_ascii` 再跑，跑完清理并打印
  `test-results` 汇总；`docs/DEVELOPER_GUIDE.md` 把这条写成首选方式。
- 该修复**不是**把问题藏起来：`KNOWN_ISSUES.md` C5 状态为 BLOCKED-BY-TOOLCHAIN 并记录了完整定位过程。

### 5.3 ZIP64 实测

| 维度 | 结果 |
| --- | --- |
| 中央目录解析（EOCD → ZIP64 locator → ZIP64 EOCD） | PASS（65536 条目包成功解压） |
| 条目数 | PASS（65536，与包一致） |
| 文件名与内容 | PASS（`dNN/fNNNNN.txt`，抽查内容 `x` 正确） |
| 完成状态 | PASS（UI 100%，成功 1 / 失败 0） |
| 资源消耗 | PASS（PSS 94 MB，无 OOM） |
| 单文件 >4 GiB 落盘 | **NOT TESTED**（N5：受真机空间与样本构造成本限制） |

## 六、同时修复的其他事项

| 项 | 处理 |
| --- | --- |
| 超限后重试放大风险 | `ExtractService` 重试循环遇 `LIMIT_PREFIX` 立即停止（否则重试会重复触发同样的超限扫描） |
| 超限被其它后端"救回" | 所有引擎 `catch` 前置 `LimitExceededException` 分支直接返回，不回退重解 |
| 版本号不一致 | `VERSION` / `versionCode` / `versionName` / `APP_VERSION` 四处统一到 5.2.1 |
| 许可证全文缺失 | `third_party/licenses/` 三份官方原文 + NOTICE 指向 + 清单关闭 G1/G2 |
| LICENSE 事实错误 | 已核实（APK 无 `.so`）并起草修正，**等用户批准**后提交 |

## 七、未解决 / 待用户

| 编号 | 事项 | 状态 |
| --- | --- | --- |
| U1 | 签名口令轮换 | **BLOCKED**（只能你本机交互输入） |
| U2 | 轮换后证书 SHA-256 一致性 | **BLOCKED**（依赖 U1） |
| U3 | 旧版 APK 覆盖安装复验 | **BLOCKED**（依赖 U1） |
| U4 | 最终 Release 授权 / 建 Tag / 上传 APK | **BLOCKED**（等你批准） |
| L3 | LICENSE 第四节事实修正（libarchive/unrar 原生库） | 草案就绪，**待批准** |
| L4 | "Open Source" 术语与 OSI 冲突 | 分析就绪，**待决策**（方案 A / B） |
| L5 | 非商业强化条款（禁广告/付费墙/改名换皮） | 草案 14 项对照 + v2 全文就绪，**待批准** |
| N3/N4 | RAR5、加密 RAR、RAR 分卷 | 保持 NOT TESTED（不改 PASS） |
| N5 | 单文件 >4 GiB ZIP64 端到端 | NOT TESTED |

## 九、远端交付与独立验收（GitHub）

| 项 | 结果 |
| --- | --- |
| 工作分支推送 | `audit/r7-android-limits`(`ea55584`)、`audit/r7-web-limits`(`54e7c70`)、`audit/r7-licenses`(`a3e8b3d`)、`audit/r7-release`(`b1a2a22`) 均已推送远端 |
| 合并进 main | `bf39977` / `4bd27ba` / `03cbc43` / `0f73e6f`（`--no-ff`） |
| 最终代码 SHA | `3bf830bd7a5af88e7d48c6469b54b1a6f2483473` |
| CI | Run [49602496309](https://github.com/xiaoyao12740/do-archive-toolkit/actions/runs/49602496309) ✅ 4/4 作业成功 |
| Verify Interop | Run [49602496402](https://github.com/xiaoyao12740/do-archive-toolkit/actions/runs/49602496402) ✅ |
| Verify Web (WASM) | Run [49603143244](https://github.com/xiaoyao12740/do-archive-toolkit/actions/runs/49603143244) ✅（路径过滤导致未随 push 触发，手动 dispatch 补跑） |
| 一次真实失败（保留） | Run [49601190622](https://github.com/xiaoyao12740/do-archive-toolkit/actions/runs/49601190622) ❌：测试自己的 `Buffer.alloc(8 GiB)` 在 CI 的 Node 上抛错；已修 `makeTar` 加 `noData`，未删用例未放宽断言 |
| 干净 clone | `D:\_do_test\clean_v7`，HEAD `3bf830b`，`git status` 干净；`run_tests.py` 5/5、`SHA256SUMS` 160 条通过、WASM 自检通过、`gradle test+assembleDebug` 17 例 0 失败、`pyinstaller` 打包成功 |
| 产物可复现性 | **exe 字节不保证一致**（PyInstaller 嵌入时间戳）：仓库内 8,334,346 B vs clone 后 8,335,367 B。属工具特性，已在 RC 文档写明，不作为缺陷隐瞒 |

## 十、阈值决策请求（集中列出，不擅自定稿）

1. **Android 单文件上限 4 GiB** 是否太小？（>4 GiB 的镜像/视频会被拒）
2. **Android 总量上限 32 GiB** 是否过大？（低端设备可能先写满存储；`ensureSpace` 会按剩余空间提前拒）
3. **Android 条目上限 20 万** 是否符合你的使用场景？
4. **Web 端 20 000 条目 / 256 MiB 单文件 / 512 MiB 总量** 是否需要按设备内存动态调整（`setLimits()` 已留接口）？
