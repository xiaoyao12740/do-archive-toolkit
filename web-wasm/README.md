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
| 包体上限 | ~ | 400 MB（解压后总量，防浏览器 OOM） |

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
test_wasm.js      Node 侧引擎自检（11 项）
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

`build.py` 自检：

```bash
npm i 7z-wasm@1.2.0
python build.py --check
node test_wasm.js
```

## 为什么不加 COOP / COEP

7zz 是**单线程** WASM，用不到 `SharedArrayBuffer`，所以 `_headers` 里刻意没开
`Cross-Origin-Opener-Policy` / `Cross-Origin-Embedder-Policy`——开了反而会拦跨域资源。
以后要上多线程 7z（pthread 构建）时，把 `_headers` 里注释掉的那两行打开即可。

## 关于密码

- 密码框支持多行，**一行一个密码**，构成密码池。
- 每一层先试「不带密码」；失败且判定为密码问题时，再按池子顺序挨个试，命中即停。
- 界面会告诉你「用密码池里的第 N 个密码（a\*\*\*3）解开」，方便记住哪个密码对。
- 密码只在本机内存里，不发网络请求，也不写 localStorage。

## 授权

- 7-Zip：LGPL + unRAR 限制，见 `vendor/7-Zip-License.txt`、`vendor/unRar-License.txt`。
- 本项目整体沿用仓库根目录的授权（非商用条款），见 `../NOTICE`、`../CONTRIBUTING.md`。
- **不要**把 `7zz.wasm` 用于开发 rar 压缩器（unRAR 限制条款明确禁止）。
