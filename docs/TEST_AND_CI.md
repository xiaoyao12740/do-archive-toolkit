# 自动化测试与 CI 报告

- 基线：v5.2.1 · 第七轮（安全收尾）
- 本报告只记录**实际跑过**的结果；没跑的写 NOT TESTED。

## 一、本地测试（Windows 11 / Python 3.13 / Node 22 / JDK 17）

| 套件 | 命令 | 用例 | 结果 |
| --- | --- | --- | --- |
| Windows TAR 安全 | `python -m unittest discover -s windows/tests -t .` | 12 | PASS |
| Windows 分卷完整性 | 同上（`test_volumes.py`） | 8 | PASS |
| SHA256SUMS 工具 | `python -m unittest discover -s tools/tests -t .` | 11 | PASS |
| RAR4 样本结构 | 同上（`test_rar4_samples.py`） | 6 | PASS |
| Web 核心（含 v7 新增 5 例上限） | `node web/test_core.js` | 11 | **PASS 11 / FAIL 0** |
| Web-WASM 探针 | `node web-wasm/test_probe.js` | 5 | **PASS 5 / FAIL 0 / SKIP 0** |
| 统一入口 | `python tools/run_tests.py --skip-integrity` | 4 套件 | **4/4 通过** |
| Android 引擎 + 资源上限（JVM） | `pwsh -File tools/run_android_tests.ps1` | 17 | **17 PASS / 0 FAIL** |
| 仓库完整性 | `python tools/sha256sums.py verify --strict` | 见第二节 | 见第二节 |

合计自动化用例：**70 例**（Windows 37 + Android 17 + Web 16）。

### 1.1 Android 单测：为什么必须用脚本跑

仓库路径含中文时，`gradle :app:testDebugUnitTest` 会报
`ClassNotFoundException`（class 文件其实在 `build/tmp/kotlin-classes/...` 下）。
本轮已确认这与 `file.encoding` 无关（daemon 与 worker 都带 UTF-8 仍然复现），属
Gradle 8.10.2 在 Windows 上对非 ASCII 工作路径的类路径处理缺陷。

因此推荐统一用：

```powershell
pwsh -File tools/run_android_tests.ps1            # 默认 :app:testDebugUnitTest
pwsh -File tools/run_android_tests.ps1 -Task assembleDebug
pwsh -File tools/run_android_tests.ps1 -Keep      # 保留临时目录排查
```

脚本会把 `android/source` 复制到 `%TEMP%\do_at_ascii`、写 `local.properties`、跑指定任务、
打印 `test-results` 汇总，最后清理（`-Keep` 除外）。CI 在 ASCII 路径下，不受影响。

## 二、仓库完整性（SHA256SUMS）

| 项 | 结果 |
| --- | --- |
| `python tools/sha256sums.py generate` | 已按 v5.2.1 工作区重算（含 `third_party/licenses/` 三份原文与新文档） |
| `python tools/sha256sums.py verify --strict` | PASS（条目数与结果见提交信息与 CI 日志） |
| 覆盖范围 | 源代码、`NOTICE`、`LICENSE`、`third_party/licenses/*`、`windows/tools/*`、`web-wasm/vendor/*`、仓库内的 APK / exe |
| 归一化 | 文本按 LF 归一化后哈希，Windows 与 Linux 结果一致 |

## 三、远端 CI（GitHub Actions）

> 本节只写**远端真实运行**的结果。运行 ID 与结论在推送后回填，未跑不写 PASS。

### 3.1 工作流清单

| 工作流 | 文件 | 触发 | 覆盖 |
| --- | --- | --- | --- |
| CI | `.github/workflows/ci.yml` | push/PR main、手动 | 四作业：Windows 单测、Web 单测、Android 单测+Debug 构建、完整性 |
| Verify Interop | `.github/workflows/verify-interop.yml` | push/PR | 7-Zip interop + CLI 退出码契约 |
| Verify Web | `.github/workflows/verify-web.yml` | push/PR | vendor 校验 + 样本生成 + `test_wasm.js` + `test_probe.js` |
| Build Windows | `.github/workflows/build-windows.yml` | tag / 手动 | PyInstaller 打包（本轮未触发，未发布） |

### 3.2 第七轮运行记录

见 `docs/RELEASE_CANDIDATE_v5.2.1.md` 第 4 节（含 run ID 与链接），本节不重复。

## 四、干净环境独立复现

见 `docs/RELEASE_CANDIDATE_v5.2.1.md` 第 5 节。原则：**只认 clone 下来的结果**，不认开发机缓存。

## 五、覆盖边界（明确没覆盖什么）

| 未覆盖 | 原因 | 状态 |
| --- | --- | --- |
| RAR5 解压（Android） | 无原生库、无样本 | NOT TESTED（保持） |
| 加密 RAR / RAR 分卷 | 无 rar.exe 造样本 | NOT TESTED（保持） |
| 单文件 >4 GiB ZIP64 端到端 | 真机空间与构造成本 | NOT TESTED |
| Android 12+ D2D | 缺第二台设备 | NOT TESTED |
| 系统级备份（`bmgr`） | 无可用 transport | NOT TESTED |
| iOS / macOS | 项目不支持 | NOT APPLICABLE |
| 浏览器端真实点击流 | 本轮只跑 node 侧逻辑自检 | 见第五轮记录 |
| Android 11 真机 | **口径变更：不再作为发布阻塞** | 历史记录保留，不改写 |
