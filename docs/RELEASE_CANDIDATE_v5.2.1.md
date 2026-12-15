# Release Candidate 发布准备报告（v5.2.1 / 第七轮）

- 生成基线：`main` @ 第七轮合并后（最终 SHA 见第 8 节）
- **本文件不创建 Tag、不创建 Release、不上传 APK**（用户明确要求，等你批准）。

## 1. 版本一致性（四处定义已对齐）

| 位置 | 值 | 状态 |
| --- | --- | --- |
| `VERSION` | `windows=5.2.1` / `android=5.2.1` | ✅ |
| `windows/do_extract.py` → `APP_VERSION` | `5.2.1`（`python do_extract.py --version` 输出 `do压缩包 5.2.1`） | ✅ |
| `android/source/app/build.gradle` → `versionCode` | `521` | ✅ |
| `android/source/app/build.gradle` → `versionName` | `5.2.1` | ✅ |
| `CHANGELOG.md` | 顶部新增 `v5.2.1` 段 | ✅ |
| `README*.md` 下载文件名 | **仍指向 `v5.2.0` 的既有 Release 资产** | ⚠️ 见 1.1 |

### 1.1 README 下载链接的处理（不写死未来文件名）

README 里的下载链接是 `releases/latest/download/doArchive-Android-v5.2.0.apk`，指向**已存在**的 v5.2.0 资产。
若现在改成 `v5.2.1`，链接会 404 直到你批准发布。所以本轮不动链接，只在发布时按下面顺序改：

1. 你批准 → 创建 Tag `v5.2.1` → 上传 `doArchive-Android-v5.2.1.apk`、`doArchive-Windows-portable-v5.2.1.zip`
2. 再改 README 三处（第 29 行、第 117 行、第 136 行）的 `5.2.0` → `5.2.1`
3. 重算 `SHA256SUMS.txt` 并提交

这是**有意的顺序**，不是漏改。仓库内 `android/do压缩包_v5.2.0.apk` 是历史构建产物，保留不动（它就是你手里能装的旧版）。

## 2. 产物清单与构建命令

| 产物 | 命令 | 状态 |
| --- | --- | --- |
| `doArchive.exe`（Windows 单文件） | `cd windows && pyinstaller --onefile --console --name doArchive do_extract.py` | 本轮已构建（见第 5 节） |
| `doArchive-Windows-portable.zip` | 打包 `windows/`（含 `tools/7-Zip`、`tools/lz4`、`doArchive.exe`、`*.bat`、`do.ps1`） | 需你在发布时打（体积大，不进 git） |
| `doArchive-Android-v5.2.1.apk`（Release 签名） | `cd android/source && gradle :app:assembleRelease`（需 `keystore.properties`） | **BLOCKED：等你完成口令轮换并签名** |
| `app-debug.apk`（调试签名，仅供验收） | `gradle :app:assembleDebug` | 本轮已构建，用于真机验收（**不可作为升级包**） |
| 网页版（web/、web-wasm/） | 静态托管，无构建产物 | 仓库内直接可用 |

**签名红线**：Release APK 必须用既有密钥库（`D:\AndroidDev\xiaoyao12740-release.jks`，alias `xiaoyao12740`，证书 SHA-256 `380c20c6…4b56f77`）。不得新生成密钥库，不得用调试签名冒充升级包。

## 3. SHA256SUMS 覆盖范围

`SHA256SUMS.txt` 覆盖（仓库内文件全量，`--strict` 校验）：

| 类别 | 是否覆盖 |
| --- | --- |
| 源代码（`.py` / `.kt` / `.js` / `.gradle` / `.ps1` / `.bat`） | ✅ |
| `LICENSE` / `NOTICE` | ✅ |
| `third_party/licenses/*.txt`（本轮新增） | ✅ |
| `windows/tools/7-Zip/*`、`windows/tools/lz4/*`（随包二进制） | ✅ |
| `web-wasm/vendor/*`（7zz.wasm、7zz.umd.js、_fflate.js） | ✅ |
| 仓库内 `android/do压缩包_v5.2.0.apk`、`windows/do压缩包.exe` | ✅ |
| 正式发行包（`doArchive-Android-v5.2.1.apk`、`doArchive-Windows-portable-v5.2.1.zip`） | ❌ 尚未存在 → 发布时用 `--release-dir` 单独生成 |

发布时的配套清单命令（**必须在你签名之后执行**）：

```bash
python tools/sha256sums.py --release-dir _release generate --out _release/SHA256SUMS.txt
python tools/sha256sums.py --release-dir _release verify   --out _release/SHA256SUMS.txt
```

工具已支持 `--release-dir`（对目录内全部文件做清单、忽略默认排除规则），本轮验证过参数可用。

## 4. 第七轮 CI 运行记录（远端真实结果）

| 工作流 | Run ID | 提交 | 结论 | 说明 |
| --- | --- | --- | --- | --- |
| **CI** | [49602496309](https://github.com/xiaoyao12740/do-archive-toolkit/actions/runs/49602496309) | `3bf830b` | ✅ 4/4 作业成功（1m43s） | Android 单测+Debug 构建 1m40s / Web 自检 9s / Windows 单测 22s / 完整性 5s |
| **Verify Interop** | [49602496402](https://github.com/xiaoyao12740/do-archive-toolkit/actions/runs/49602496402) | `3bf830b` | ✅ 成功（17s） | 7-Zip interop + CLI 退出码契约 |
| **Verify Web (WASM)** | [49603143244](https://github.com/xiaoyao12740/do-archive-toolkit/actions/runs/49603143244) | `3bf830b` | ✅ 成功（12s） | 该工作流按路径过滤，`3bf830b` 只改了 `web/`，故手动 dispatch 补跑 |
| **CI（失败，保留为证据）** | [49601190622](https://github.com/xiaoyao12740/do-archive-toolkit/actions/runs/49601190622) | `0f73e6f` | ❌ Web 自检 1 例假失败 | 见 4.1 |

### 4.1 那次失败是什么（不掩盖）

- 现象：`FAIL tar 声明单个文件 8 GiB 时在分配前就拒绝 → The value of "size" is out of range ... Received 8589934592`
- 原因：**测试自己**的 `makeTar()` 在造样本时 `Buffer.alloc(8 GiB)`，CI 的 Node 直接抛错；本地 Node 22 侥幸通过。
- 处理：给 `makeTar` 加 `noData` 选项，只写 512 字节头、不写数据块（正好对应"只看头声明就必须拒绝"的被测行为），提交 `9920e66`。
- 结论：**本地绿 ≠ 远端绿**。修复后 CI 全绿，未删用例、未放宽断言。

### 4.2 已知告警（非失败）

| 告警 | 性质 |
| --- | --- |
| `Node.js 20 is deprecated … forced to run on Node.js 24` | 上游 action 运行时告警（checkout@v4 / setup-node@v4 / setup-java@v4 / upload-artifact@v4 / setup-gradle@v4），不影响结果 |
| `setup-java v4 is deprecated` | 同上，等官方升 v5 再跟进 |

## 5. 本轮构建与干净环境复现

| 步骤 | 命令 / 环境 | 结果 |
| --- | --- | --- |
| Android 单测（ASCII 副本） | `gradle :app:testDebugUnitTest` | 17 例全 PASS（7 引擎安全 + 10 资源上限） |
| Android Debug 构建 | `gradle :app:assembleDebug` | `BUILD SUCCESSFUL`，`app-debug.apk` 18,502,589 B |
| 真机安装 | `adb install -r app-debug.apk`（RMX5200 / A16） | Success，`versionName=5.2.1` |
| Windows exe 构建 | `pyinstaller --onefile --console --name do压缩包 do_extract.py` | 8,334,346 B，`--version` 输出 `do压缩包 5.2.1`，实解 zip 成功（`a.txt` 8 B、`b.txt` 1000 B） |
| 干净 clone（`D:\_do_test\clean_v7`） | `git clone` → HEAD `3bf830b`，`git status` 干净 | 与 `origin/main` 一致 |
| clone 后统一测试 | `python tools/run_tests.py` | **5/5 套件通过**；`SHA256SUMS` 160 条全通过、清单外新增 0 |
| clone 后 WASM 自检 | `python web-wasm/build.py --check` | 通过（`7zz.wasm` 1,651,931 B / `_fflate.js` 32,665 B，SHA-256 前缀一致） |
| clone 后 Android | `gradle :app:testDebugUnitTest :app:assembleDebug` | `BUILD SUCCESSFUL in 3m 27s`；17 例 0 失败；`app-debug.apk` 18,502,593 B |
| clone 后 exe | `pyinstaller …` | 8,335,367 B（与仓库内 8,334,346 B **不完全一致**，见下） |

**关于 exe 字节差异**：PyInstaller 单文件包会嵌入构建时间戳等非确定性信息，同一份源码两次打包体积/哈希不同。这是打包工具特性，**不是源码不一致**；判断产物真伪请看 `SHA256SUMS.txt` 与发布签名，不要拿"能否复现同一哈希"当标准。

## 6. 发布步骤（等你批准后执行，勿提前）

1. 你本机完成密钥库口令轮换（`android/source/rotate-keystore-password.ps1`），并复核证书指纹仍为 `380c20c6…4b56f77`。
2. 你本机 `gradle :app:assembleRelease` 产出签名 APK，验证 `apksigner verify --print-certs` 指纹一致。
3. 旧版覆盖安装复验（`adb install -r`，确认 `versionName` 升级且数据保留）。
4. 打包 Windows portable zip（含 `tools/`）。
5. 生成 `_release/SHA256SUMS.txt`（`--release-dir`）。
6. `git tag -a v5.2.1 -m "..."` + `git push --tags`（**只有你能批准这一步**）。
7. 创建 GitHub Release，上传三个产物 + `_release/SHA256SUMS.txt`。
8. 最后才改 README 的下载文件名。

## 7. 用户仍需亲自完成

| 编号 | 事项 | 状态 |
| --- | --- | --- |
| U1 | 密钥库口令轮换 | BLOCKED（等你本机） |
| U2 | 证书 SHA-256 指纹复核 | BLOCKED（依赖 U1） |
| U3 | 旧版 APK 覆盖安装 | BLOCKED（依赖 U1） |
| U4 | 最终 Release 授权 / Tag | BLOCKED（等你批准） |

## 8. 提交与 SHA

| 环节 | SHA |
| --- | --- |
| 起点（第六轮 main） | `c58c4c0` |
| C1/C4 工作包 | `ea55584`（分支 `audit/r7-android-limits`） |
| C2 工作包 | `54e7c70`（分支 `audit/r7-web-limits`） |
| 许可证明细 | `a3e8b3d`（分支 `audit/r7-licenses`） |
| 三分支合并进 main | `bf39977` / `4bd27ba` / `03cbc43` |
| 版本 5.2.1 + 七份文档 | `d5d5656` / `b1a2a22`（分支 `audit/r7-release`），合并 `0f73e6f` |
| Web 用例修正 + 清单同步 | `9920e66` / `3bf830b` |
| **代码最终 SHA（CI 全绿）** | **`3bf830bd7a5af88e7d48c6469b54b1a6f2483473`** |
| 本文档自身更新 | 见 GitHub `main` 最新提交（只改文档，不改代码） |
