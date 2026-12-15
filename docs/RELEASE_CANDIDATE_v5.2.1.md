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

## 4. 第七轮 CI 运行记录

> 只写远端真实结果；运行 ID 在推送后回填。

| 工作流 | Run ID | 提交 | 结论 |
| --- | --- | --- | --- |
| （推送后填写） | | | |

## 5. 本轮构建与干净环境复现

| 步骤 | 命令 / 环境 | 结果 |
| --- | --- | --- |
| Android 单测（ASCII 副本） | `gradle :app:testDebugUnitTest` | 17 例全 PASS |
| Android Debug 构建 | `gradle :app:assembleDebug` | `BUILD SUCCESSFUL`，`app-debug.apk` 18,502,589 B |
| 真机安装 | `adb install -r app-debug.apk`（RMX5200 / A16） | Success，`versionName=5.2.0`（该包在版本号提升前构建） |
| 干净 clone 构建 | 见第 4 节回填后的记录 | |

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

## 8. 最终 main SHA

见第 4 节回填记录与 GitHub 提交列表；本文随最终合并提交一同更新。
