# 贡献指南 / Contributing

先说清楚这个项目是什么：一个**非商用**的双端解压/压缩小工具，Windows 端是 Python 单文件 + 命令行/菜单，Android 端是 Kotlin 原生 App。作者把踩过的坑写成文档，也欢迎别人把坑填上。

## 一、授权前提（重要）

本项目**不是** MIT/Apache 那类可自由商用的协议，具体条款见 [LICENSE](LICENSE)。提交 PR 即表示你同意：你的贡献以同样的非商用条款授权给本项目使用与分发。

如果你所在的公司/项目需要商用授权，请先开 Issue 说明用途，不要直接拿代码去用。

## 二、能贡献什么（按上手难度排序）

| 难度 | 类型 | 例子 |
| --- | --- | --- |
| ⭐ | 文档与翻译 | 补繁体中文 / 日文 / 韩文 README；把"能力缺口"写得更清楚 |
| ⭐ | 测试样本 | 提供一个能复现某类问题的压缩包（注意脱敏，不要放私人文件） |
| ⭐⭐ | 分卷命名规则 | 补一种我们没覆盖的分卷命名（附真实文件名样例） |
| ⭐⭐ | 兼容性矩阵 | 在某个具体工具/系统上实测某格式，回报结果 |
| ⭐⭐⭐ | Bug 修复 | 按 Issue 描述定位并修复，附复现步骤 |
| ⭐⭐⭐ | 新功能 | 先开 Issue 讨论，避免做完才发现方向不对 |

标了 `good first issue` 的 Issue 都是可以独立完成的小任务，不需要读懂整个工程。

## 三、开发环境

### Windows 端

```powershell
# 直接跑脚本，不需要安装依赖（只用标准库 + 随包 7-Zip）
python .\windows\do_extract.py --help

# 打包成单文件 exe
pip install pyinstaller
pyinstaller --onefile --console --name "do压缩包" .\windows\do_extract.py
```

依赖的外部工具都在 `windows\tools\`：`7-Zip\7z.exe`、`lz4\lz4.exe`。代码里优先用随包工具，其次才找系统安装的。

### Android 端

```powershell
# 需要 JDK 17 + Android SDK（compileSdk 34）
$env:JAVA_HOME='<你的 JDK17 路径>'
$env:ANDROID_HOME='<你的 Android SDK 路径>'
gradle -p .\android\source assembleDebug
```

> 如果仓库放在中文路径下，`android\source\gradle.properties` 已开 `android.overridePathCheck=true`，否则 Gradle 会直接拒绝构建。

### 网页版（WASM）

```bash
cd web-wasm
node make_samples.js     # 现场生成测试样本（用仓库自带的 7zz.wasm，不用装 7-Zip）
node test_wasm.js        # 引擎：11 项
node test_probe.js       # 体积探测：5 项
```

- `vendor/` 已入库，改 `index.html` / `app.js` / `worker.js` 不需要 `npm i`；只有换 7-Zip 版本时才 `npm i 7z-wasm@1.2.0 && python build.py`。
- 样本默认在 `./samples`，也可 `DO_SAMPLES=<目录>` 指向自己的；**缺样本只 SKIP、退出码仍 0**，所以新 clone 直接跑不会一片红。
- rar 分卷用例需要自备样本（7-Zip 只读不写 rar），用 `DO_RAR_SAMPLES=<目录>` 指定后才会跑。
- 改了引擎行为要 `node test_wasm.js` 与 `node test_probe.js` 都绿，并贴上输出。

## 四、提交前必须做到的几件事

1. **双端同改**：涉及解压/压缩核心逻辑的改动，Windows 与 Android 两端要一起改；只在单端改的要在 PR 描述里写明原因。
2. **实测过再说"修好了"**：Windows 端本机跑一遍，Android 端至少装到模拟器或真机跑一遍。截图/日志贴在 PR 里。
3. **不覆盖用户文件**：任何写盘逻辑必须是"写临时文件 → 校验 → 改名"，禁止直接覆盖已有文件。
4. **删原始数据前必须校验**：涉及"解压成功后删除原包"的路径，必须拿包头声明的条目数/字节数对照实际产出，不一致就不许删。
5. **诚实标注能力限制**：做不到的功能就在界面上说做不到，不要静默降级（例如把 7z 悄悄写成 tar）。

## 五、代码风格

- Python：标准库优先，函数级中文注释说明"为什么这么写"，命令行输出对用户友好。
- Kotlin：`engine/` 下是纯逻辑（可单测），`service/` 是后台流程，`MainActivity` 只做 UI 与编排。
- 日志：面向用户的行用中文，面向排查的行带层级前缀。

## 六、Issue 怎么写

一个好的 Issue 包含：

- 设备与系统版本（Windows 11 24H2 / Android 14 + 机型）
- 包的信息：格式、是否加密、是否分卷、大约多大、多少文件
- 复现步骤 + 期望结果 + 实际结果
- 日志（App 内"导出详细"或命令行 `--json` 输出）

**不要**在 Issue 里贴含隐私的文件或完整路径。

## 七、发布节奏

作者手动发布，节奏大致是"功能成组 + 双端实测通过"才发一版。版本号规则：

- Windows：`5.x`（`--version` 可查）
- Android：`1.x.x`（`versionName`，`versionCode` 递增）

每次 Release 附 `SHA256SUMS.txt`，下载后可自行校验。
