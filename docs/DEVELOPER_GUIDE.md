# 开发者部署与使用指南

面向"没参与过这个项目、但想 clone 下来跑起来"的人。所有命令都在仓库根目录执行。

## 1. 环境要求

| 用途 | 需要 | 本仓库验证过的版本 |
| --- | --- | --- |
| Windows 端运行 | Python 3.10+（仅标准库） | Python 3.13 |
| Windows 端打包 | PyInstaller | 6.x |
| 测试 | Python 3.10+、Node 18+ | Python 3.13 / Node 22 |
| Android 构建 | JDK 17、Android SDK（compileSdk 34）、Gradle 8.10.2 | JDK 17.0.20 / Gradle 8.10.2 |
| 网页版 | 任意现代浏览器 | — |

## 2. 获取与首次自检

```bash
git clone https://github.com/xiaoyao12740/do-archive-toolkit.git
cd do-archive-toolkit
python tools/run_tests.py            # Windows(Python) + Web(JS) + 完整性，约 10 秒
```

期望输出 `汇总：5/5 通过`。

## 3. 运行 Windows 端

```bash
cd windows
python do_extract.py                 # 交互模式
python do_extract.py x 包.zip        # 解压（默认解到包同级目录，层级扁平化）
python do_extract.py x 包.zip --dry-run    # 只预估，不写盘
python do_extract.py x 包.zip --delete     # 成功后删原包
python do_extract.py inspect 包.zip        # 包检测（只读）
python do_extract.py tree 目录             # 嵌套树
```

> `x` 子命令没有 `-o`：解压位置固定为压缩包同级目录（这是产品设计，避免多一层嵌套）。

打包单文件 exe：

```bash
cd windows
pyinstaller --onefile --console --name "doArchive" do_extract.py
```

> 分卷 / tar.gz 等仍依赖 `windows/tools/7-Zip/7z.exe`，打包时要把 `tools/` 一起带上。

## 4. 构建 Android

```bash
cd android/source
# 1) 指向本机 SDK
echo "sdk.dir=/path/to/android-sdk" > local.properties
# 2) 单测（纯 JVM，不需要真机）
gradle :app:testDebugUnitTest
# 3) Debug 包
gradle :app:assembleDebug
```

### 4.1 路径含中文时（Windows）必须用脚本跑单测

仓库放在中文路径（例如 `D:\桌面\工作\...`）时，`gradle :app:testDebugUnitTest` 会报

```
java.lang.ClassNotFoundException: com.example.extractor.engine.ResourceLimitsTest
```

而 class 文件其实已经在 `app/build/tmp/kotlin-classes/debugUnitTest/` 下。这是
Gradle 8.10.2 在 Windows 上 fork test worker 时对非 ASCII 工作路径的类路径处理缺陷，
**不是编码配置问题**——daemon 与 worker 都加上 `-Dfile.encoding=UTF-8` 也依然复现
（第七轮已实测排除）。

可靠的解决方式是把源码复制到 ASCII 路径再跑，已在脚本里固化：

```powershell
pwsh -File tools/run_android_tests.ps1              # :app:testDebugUnitTest
pwsh -File tools/run_android_tests.ps1 -Task assembleDebug
pwsh -File tools/run_android_tests.ps1 -Keep        # 保留临时目录
pwsh -File tools/run_android_tests.ps1 -Jdk D:\AndroidDev\jdk17\jdk-17.0.20.1+1 `
                                       -Sdk D:\AndroidDev\android-sdk `
                                       -Gradle D:\AndroidDev\gradle\gradle-8.10.2\bin\gradle.bat
```

脚本行为：仓库 → `%TEMP%\do_at_ascii`（排除 `build/.gradle/.idea`）→ 写 `local.properties`
→ 跑任务 → 打印 `test-results` 汇总 → 清理。CI 本身在 ASCII 路径，不受影响。


Release 包必须签名，缺配置会**直接报错**而不是产出无名包：

```properties
# android/source/keystore.properties（已被 .gitignore 排除，明文存放，不要提交）
storeFile=D:/AndroidDev/your-release.jks
storePassword=******
keyAlias=youralias
keyPassword=******
```

也可以用环境变量：`DO_STORE_FILE / DO_STORE_PASS / DO_KEY_ALIAS / DO_KEY_PASS`。

真要轮换密钥库口令时用 `android/source/rotate-keystore-password.ps1`（会先做 Git 隔离检查、备份比对、临时文件回读，任一步失败不动密钥库）。

## 5. 构建网页版

```bash
cd web-wasm
npm install            # 只装打包工具，vendor 已入库
node build.py --check  # 校验 vendor 完整性
node make_samples.js   # 生成测试样本
node test_wasm.js      # 引擎自检
```

## 6. 测试地图

| 命令 | 覆盖 |
| --- | --- |
| `python tools/run_tests.py` | 统一入口（推荐，4 套件） |
| `python -m unittest discover -s windows/tests -t . -v` | TAR 安全 12 + 分卷 8 |
| `python -m unittest discover -s tools/tests -t . -v` | SHA256SUMS 11 + RAR4 样本 6 |
| `node web/test_core.js` | Web 核心 6 + 上限 5 |
| `node web-wasm/test_probe.js` | WASM 探针 5 |
| `pwsh -File tools/run_android_tests.ps1` | Android 引擎安全 7 + 资源上限 10 |
| `python tools/sha256sums.py verify --strict` | 仓库完整性 |

## 7. 完整性校验

```bash
python tools/sha256sums.py verify --strict   # 逐文件比对，多文件/少文件都算失败
python tools/sha256sums.py generate          # 改完代码后重新生成清单
```

- 文本文件按 LF 归一化后哈希，**Windows 与 Linux 结果一致**。
- 清单不会把自己算进去。
- 它证明"文件没被动过"，**不证明来源可信**（要和发布签名配合看）。

## 8. 常见问题

| 现象 | 原因 / 处理 |
| --- | --- |
| `gradle :app:testDebugUnitTest` 报 `ClassNotFoundException` | 仓库路径含中文，Gradle 8.10.2 对非 ASCII 工作路径的类路径处理缺陷（与编码配置无关）；用 `pwsh -File tools/run_android_tests.ps1`（见 4.1） |
| 分卷测试被 SKIP | 找不到 `windows/tools/7-Zip/7z.exe`；确认 `tools/` 完整 |
| Release 构建报"缺少 Release 签名配置" | 没写 `keystore.properties` 也没设 `DO_*` 环境变量 |
| 网页版提示"这个包加密了" | 网页版不处理密码，请用客户端 |
| 网页版提示"这是 rar/7z 包（后缀可能被改过）" | 正常行为：按文件头识别，不看后缀 |

## 9. 贡献前

1. 跑 `python tools/run_tests.py`，全绿再提 PR。
2. 改了解压路径相关代码，务必补 `windows/tests` 或 Android JVM 单测。
3. 不要提交 `keystore.properties`、`.jks`、`_release/`、`windows/build/`（都已在 `.gitignore`）。
4. 提交信息用 `fix(...)` / `test(...)` / `ci(...)` / `docs(...)` 前缀，方便回溯。
