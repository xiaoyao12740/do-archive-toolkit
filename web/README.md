# 网页版（web/）

把压缩包拖进浏览器就能看内容、拿走文件。**不上传、不联网、不用装**。

- 线上地址：<https://xiaoyao12740.github.io/do-archive-toolkit/web/>
- 产物：`docs/web/index.html`（单文件，48 KB，含 fflate，无任何外部依赖）

## 目录

| 文件 | 作用 |
|---|---|
| `core.js` | 核心逻辑：按文件头识格式、解 zip / tar / tar.gz / gz、找内嵌包。浏览器和 Node 共用同一份 |
| `_app.html` | 页面模板（样式 + 交互），用 `/*__FFLATE__*/`、`/*__CORE__*/` 两个占位符 |
| `_fflate.js` | fflate 0.8.2 UMD（MIT），负责 zip/gzip 编解码 |
| `build.py` | 把上面三个拼成单文件 `index.html`，并做内联脚本语法自检；同时同步到 `docs/web/` |
| `test_core.js` | Node 单测，直接 `require('./core.js')`，测的是产品代码而不是副本 |
| `sample.zip` | 自测样本：3 个顶层文件夹 + 中文目录 + 空文件 + 内嵌 zip |

## 开发

```powershell
# 构建单文件页面（会把 fflate 与 core.js 内联进去）
python web/build.py

# 跑核心单测（6 项：真 zip / 嵌套 / 7z 改名 / rar 改名 / 损坏文件 / gzip 分流）
node web/test_core.js
```

`?selftest=1` 是开发钩子：页面会自动加载同目录 `sample.zip` 并解压，把结论写进 DOM 和 `document.title`，方便无头浏览器校验。

## 为什么不用 GitHub Pages 跑 WASM 版

WASM 解 7z / rar 需要 `SharedArrayBuffer`，浏览器要求响应头带

```
Cross-Origin-Opener-Policy: same-origin
Cross-Origin-Embedder-Policy: require-corp
```

GitHub Pages 不能自定义响应头，所以本站只做纯 JS 能覆盖的 zip / tar / gz。
要上 7z / rar，把托管换到 Cloudflare Pages 或 Netlify（两者免费且可设头），代码基本不用改，只换解码内核。

## 已知边界（不掩饰）

- 不支持 7z / rar / bzip2 / xz：会明确说"这是 7z，请用客户端"，而不是丢一句"打不开"
- 不支持加密包：提示"网页版不处理密码"
- 解压全在内存里做：**实用上限约 300–500 MB**，再大浏览器会吃满内存，请用客户端
- 不落盘、不缓存、不写 localStorage：刷新即清空
