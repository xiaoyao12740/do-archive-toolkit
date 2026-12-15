# do压缩包 · 网页版（WASM 真解）

浏览器里直接解 **zip / 7z / rar / tar / gz / tgz / xz / bz2 / cab / iso**，文件不上传、不出本机。

和 `web/`（只能解 zip/tar/gz、7z 和 rar 只做识别）的区别：

| | `web/`（旧版） | `web-wasm/`（本目录） |
|---|---|---|
| 引擎 | fflate（JS） | **7-Zip 24.09 编译成 WebAssembly** |
| zip / tar / gz | ✅ | ✅ |
| 7z | ❌ 只识别 | ✅ 真解（含 `-mhe=on` 加密文件名） |
| rar / rar5 | ❌ 只识别 | ✅ 真解（含分卷） |
| 分卷 | ❌ | ✅ part1/part2、z01+zip、001/002 |
| 密码 | ❌ | ✅ **密码池**：一行一个，逐层挨个试 |
| 嵌套 | ❌ | ✅ 最多钻 5 层，只在"解出来全是压缩包"时继续 |
| 包体上限 | ~ | 单包 600 MB / 解压后 768 MB，超限在选择时或解压前直接拦下 |

## 能解多大的包（不是因为抠，是因为 WASM）

浏览器里的 7-Zip 是 **32 位 WASM**，堆上限约 2 GB，而解压时"包体 + 解出来的内容 + 回传拷贝"
会同时驻留内存，所以不能按硬盘的思维放开。实测定下的线：

| 指标 | 上限 | 超了怎么办 |
|---|---|---|
| 单包（含分卷合计） | **600 MB** | 选文件时就拦下，**不读文件**，提示换客户端 |
| 解压后总量 | **768 MB** | 解压前用 `7z l -slt` 只读探测算出，超了就停，不白解一遍 |
| 舒适区 | 包 ≤ 200 MB 且解压后 ≤ 300 MB | 超出会提示"会慢、也吃内存"，仍允许继续 |

超限提示里直接给客户端下载入口 —— Windows / 安卓那边是**流式写盘**，几个 GB 也不占内存。
探测走的是 7-Zip 的列表模式（`l -slt`），加密包会自动用密码池前 5 个密码去读目录，
所以"带密码的大包"也能在解压前算清体积。

## 为什么能真解

`vendor/7zz.wasm` 是 [7z-wasm](https://github.com/use-strict/7z-wasm) 打包的 **7-Zip 24.09 官方源码**编译产物，
不是第三方逆向实现。7-Zip 自带 RAR 解码器，所以我们能解 rar 而不需要 RARLAB 的 SDK。

## 文件结构

```
index.html        界面
app.js            主线程：选文件 / 分卷分组 / 密码池 / 结果表 / 打包下载
worker.js         7zz 跑在 Web Worker 里，主线程不卡
probe.js          只认文件头的格式探测（跟客户端同一套判据）
vendor/7zz.umd.js 7z-wasm 胶水层
vendor/7zz.wasm   7-Zip 24.09（1.65 MB）
vendor/_fflate.js 仅用于"打包下载全部"生成 zip
_headers          Cloudflare Pages 自定义响应头（WASM MIME + 缓存）
build.py          从 node_modules 同步 vendor 并自检
make_samples.js   用 vendor 里的 7zz 现场生成自测样本（不依赖系统 7-Zip）
test_wasm.js      Node 侧引擎自检（11 项，缺样本只 SKIP）
test_probe.js     Node 侧"解压后总量"探测自检（5 项，缺样本只 SKIP）
samples/          make_samples.js 的产物，不进仓库（.gitignore）
```

## 本地跑 / 部署

本地：

```bash
python -m http.server 8765
# 打开 http://127.0.0.1:8765/
```

部署到 Cloudflare Pages（`_headers` 只有 Pages 认，GitHub Pages 不认）：

```bash
npx wrangler pages deploy . --project-name=do-archive-web
```

`build.py` 自检（`vendor/` 已随仓库提供，只有要换 7-Zip 版本时才需要重跑）：

```bash
npm i 7z-wasm@1.2.0
python build.py --check
```

## 跑自测 / 样本从哪来

引擎测试要几份真实压缩包。**不用找作者要**，仓库自带生成器（用 `vendor/7zz.wasm` 现场打包，不依赖系统装没装 7-Zip）：

```bash
node make_samples.js          # 生成到 ./samples
node test_wasm.js             # 引擎：11 项
node test_probe.js            # 体积探测：5 项
```

生成的样本：

| 文件 | 用来验什么 |
|---|---|
| `multidir.zip` | one(8)/two(5)/three(3) 共 16 文件、3 个顶层目录，扁平化别把目录搞丢 |
| `lvl2.7z` | `-pabc123 -mhe=on`，连文件名加密 → 不给密码解不开、给对了才解 |
| `lvl1.zip` / `lvl3.zip` | 套娃两层，给浏览器手测用 |
| `disguise.zip` | 真身 7z、后缀改成 `.zip` |
| `photo.jpg` | 真身 zip、后缀改成 `.jpg` |
| `extreme.7z` | 25000 个 1 字节条目（安卓端会拒，网页版必须能过） |
| `note.txt` | 明文，验"不是压缩包"的提示 |

**样本路径怎么配**（优先级从高到低）：

```bash
# 1) 命令行参数
node test_wasm.js <vendor目录> <样本目录> <rar分卷目录>

# 2) 环境变量
DO_SAMPLES=/path/to/samples node test_wasm.js
DO_RAR_SAMPLES=/path/to/rar分卷 node test_wasm.js

# 3) 默认：./vendor 与 ./samples
node test_wasm.js
```

**SKIP 不等于失败**：缺哪个样本就跳过哪一项，退出码仍是 0 —— 新 clone 的仓库、别人的 PR 都不会一跑就红。
只有断言真的不成立才是 `FAIL`（退出码 1）；`vendor/7zz.wasm` 缺失是 `2`（环境没准备好）。

**rar 分卷样本得自备**：7-Zip 只读不写 rar，所以 `rar5 三卷一起解` / `只给 part2 的缺卷提示`
这两项在没有 `DO_RAR_SAMPLES` 时会 SKIP。要跑它们，准备一组
`rar5_plain.part1.rar` / `part2` / `part3`（完整包应为 4 个文件）指过去即可。

CI 里就是这么跑的：`.github/workflows/verify-web.yml`（生成样本 → 引擎自检 → 探测自检）。

## 为什么不加 COOP / COEP

7zz 是**单线程** WASM，用不到 `SharedArrayBuffer`，所以 `_headers` 里刻意没开
`Cross-Origin-Opener-Policy` / `Cross-Origin-Embedder-Policy`——开了反而会拦跨域资源。
以后要上多线程 7z（pthread 构建）时，把 `_headers` 里注释掉的那两行打开即可。

## 关于密码

- 密码框支持多行，**一行一个密码**，构成密码池；不知道要换行的，点「＋ 加一个」即可追加一行。
- 每一层先试「不带密码」；失败且判定为密码问题时，再按池子顺序挨个试，命中即停。
- 界面会告诉你「用密码池里的第 N 个密码（a\*\*\*3）解开」，方便记住哪个密码对。
- 「👁 显示 / 隐藏」随时切换明文，方便检查是不是输错了。
- 密码只在本机内存里，不发网络请求，也不写 localStorage。

## 授权

- 7-Zip：LGPL + unRAR 限制，见 `vendor/7-Zip-License.txt`、`vendor/unRar-License.txt`。
- 本项目整体沿用仓库根目录的授权（非商用条款），见 `../NOTICE`、`../CONTRIBUTING.md`。
- **不要**把 `7zz.wasm` 用于开发 rar 压缩器（unRAR 限制条款明确禁止）。
