# 自动化测试与 CI 报告

- 基线：v5.2.0 · main
- 本报告只记录**实际跑过**的结果；没跑的写 NOT TESTED。

## 一、本地测试（Windows 11 / Python 3.13 / Node 22 / JDK 17）

| 套件 | 命令 | 结果 |
| --- | --- | --- |
| Windows TAR 安全 | `python -m unittest discover -s windows/tests -t .` | 12/12 PASS |
| Windows 分卷完整性 | 同上（`test_volumes.py`） | 8/8 PASS |
| SHA256SUMS 工具 | `python -m unittest discover -s tools/tests -t .` | 11/11 PASS |
| RAR4 样本结构 | 同上（`test_rar4_samples.py`） | 6/6 PASS |
| Web 核心 | `node web/test_core.js` | 6 PASS / 0 FAIL |
| Web-WASM 探针 | `node web-wasm/test_probe.js` | 5 PASS / 0 FAIL / 0 SKIP |
| 统一入口 | `python tools/run_tests.py --skip-integrity` | 4/4 套件通过 |
| 仓库完整性 | `python tools/sha256sums.py verify --strict` | 149/149 通过，清单外新增 0 |
| Android 引擎（JVM） | `gradle :app:testDebugUnitTest`（ASCII 路径副本） | 7/7 PASS |

合计 **55 个用例**。

> 本地 Android 单测必须在 ASCII 路径跑：仓库路径含中文时 Gradle test worker 会 `ClassNotFoundException`（见 `docs/KNOWN_ISSUES.md` C5）。CI 在 ASCII 路径，不受影响。

## 二、远端 CI（GitHub Actions）

### 2.1 工作流清单

| 工作流 | 文件 | 触发 | 用途 |
| --- | --- | --- | --- |
| CI | `.github/workflows/ci.yml` | push/PR main、手动 | 四作业：Windows 单测、Web 单测、Android 单测+Debug 构建、完整性 |
| Verify Interop | `.github/workflows/verify-interop.yml` | push/PR | Windows 装 7zip 跑 `verify_interop.py` + CLI 退出码契约 |
| Verify Web | `.github/workflows/verify-web.yml` | push/PR | WASM vendor 校验 + 样本生成 + `test_wasm.js` + `test_probe.js` |
| Build Windows | `.github/workflows/build-windows.yml` | tag / 手动 | PyInstaller 打包（本轮未触发，未发布） |

### 2.2 首次运行（失败，作为证据保留）

- Run **49574554026**，commit `fe087f3`，`CI`，push 触发，2026-12-15T15:20:35Z
- 结果：3 通过 / 1 失败
  - ✅ SHA256SUMS 完整性校验 7s
  - ✅ Windows 单元测试 18s
  - ✅ Web 核心逻辑自检 15s
  - ❌ Android：`android-actions/setup-android@v3` 报 `Failed to find package 'tools'`（Google 已下架 legacy `tools` 包，该 action 仍尝试安装），`sdkmanager` exit 1
- 处理：不降级、不跳过 —— 改为使用 runner 自带 SDK 并只在缺 `platforms;android-34` 时补齐（见 `fix(ci)` 提交）。**这不是环境问题，是 action 与当前 SDK 生态不兼容。**

### 2.3 修复后运行（全绿）

- Run **49575146316**，commit `70e9183`，`CI`，push 触发，2026-12-15T15:23:14Z
- 总时长约 3 分

| 作业 | 结果 | 耗时 | 关键证据 |
| --- | --- | --- | --- |
| Windows 单元测试（tar 安全 / 分卷 / SHA256SUMS） | ✅ success | 16s | 两套 unittest 全过 |
| Web 核心逻辑自检 | ✅ success | 7s | `node web/test_core.js` |
| Android 单元测试 + Debug 构建 | ✅ success | 2m40s | 日志含 `> Task :app:testDebugUnitTest` + `BUILD SUCCESSFUL in 1m 19s`；`assembleDebug` `BUILD SUCCESSFUL in 48s`；测试报告已上传为 artifact `android-unit-test-report` |
| SHA256SUMS 完整性校验 | ✅ success | 12s | `verify --strict` 149 条通过 |

- 同一 commit 的 `Verify Interop`：✅ success（15s）
- 同一 commit 的 `pages-build-deployment`：✅ success（45s）

### 2.4 已知告警（非失败）

| 告警 | 性质 | 处理 |
| --- | --- | --- |
| `Node.js 20 is deprecated … forced to run on Node.js 24` | 上游 action 运行时告警（checkout@v4 / setup-python@v5 / setup-node@v4 / upload-artifact@v4） | 不影响结果，等官方升 v5 再跟进 |
| `setup-java v4 is deprecated` | 同上 | 同上 |
| 首次运行 `No files were found with … reports/tests/testDebugUnitTest` | 那是失败运行里单测根本没跑，自然没有报告 | 修复后已正常上传 |

## 三、干净环境独立复现（排除本地缓存干扰）

目标：证明"别人 clone 下来能跑"，而不是只有开发机绿。

| 步骤 | 操作 | 结果 |
| --- | --- | --- |
| 1 | `git clone https://github.com/xiaoyao12740/do-archive-toolkit.git D:\_do_test\clean_v6` | HEAD = `fa9ad6d`，与远端 `origin/main` 一致，`git status` 干净 |
| 2 | `python tools/run_tests.py`（含完整性） | **5/5 套件通过**；`SHA256SUMS` 151 条全部通过，清单外新增 0 |
| 3 | `python web-wasm/build.py --check` | 自检通过（7zz.wasm 1,651,931 B、7zz.umd.js 83,122 B、_fflate.js 32,665 B，SHA-256 前缀一致） |
| 4 | `gradle :app:testDebugUnitTest :app:assembleDebug` | `BUILD SUCCESSFUL in 4m 17s`；测试报告 `tests=7 failures=0 errors=0 skipped=0`；产出 `app-debug.apk` 18,487,449 B |
| 5 | `pyinstaller --onefile --console --name doArchive do_extract.py` | 产出 `doArchive.exe` 8,336,010 B |
| 6 | 用该 exe 解一个真实 zip | 输出「成功解压: 1 / 其他失败: 0」，`a.txt` 19 B 落盘，内容正确 |

说明：
- 复现目录是纯 ASCII 路径，所以 Android 单测能直接跑（本地仓库路径含中文时不能，见 C5）。
- 第 3 步首次用 `node build.py` 跑错了（`build.py` 是 Python 脚本不是 JS），改 `python` 后通过 —— 记下来免得后人踩。
- Windows 端 `x` 子命令**没有 `-o/--to`**，解压到包同级目录；文档曾写错，已在 `docs/DEVELOPER_GUIDE.md` 修正。

## 四、覆盖边界（明确没覆盖什么）

| 未覆盖 | 原因 |
| --- | --- |
| RAR5 解压 | 无原生库、无样本 → NOT TESTED |
| 加密 RAR / RAR 分卷 | 无 rar.exe 造样本 → NOT TESTED |
| Android 12+ D2D | 缺第二台设备 → NOT TESTED |
| 系统级备份（`bmgr`） | 无可用 transport → NOT TESTED |
| iOS / macOS | 项目不支持 |
| 浏览器端到端（真浏览器点击） | 本轮只跑 node 侧逻辑自检；浏览器验收见第五轮记录 |
