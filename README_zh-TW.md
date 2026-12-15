# 📦 do壓縮包 · do Archive Toolkit（繁體中文）

**Windows 與 Android 雙端的批次解壓 / 壓縮工具**
**為個人學習與非商業用途而寫，原始碼公開、無廣告、不聯網。**

[![License: Non-Commercial](https://img.shields.io/badge/License-Non--Commercial-red)](./LICENSE)
[![Platform](https://img.shields.io/badge/Windows%2010%2F11%20%2B%20Android%2014--17-6200EE)](./)

> ⚠️ **僅供個人學習與非商業用途。** 請勿販售、付費分發或用於商業代解壓服務。完整條款見 [`LICENSE`](./LICENSE)。
> 本專案只呼叫 **7-Zip / LZ4 / WinRAR** 的公開命令列，不包含它們的專有原始碼。

---

## ⬇️ 直接下載

到 **[📦 Releases](../../releases/latest)** 依裝置挑選即可：

| 裝置 | 建議下載 | 說明 |
|---|---|---|
| 🖥️ Windows（最省事） | **doArchive-Windows-portable.zip** | 免安裝整包，已含 7-Zip / lz4，解壓即用 |
| 🖥️ Windows（單檔） | **doArchive.exe** | 單一執行檔，放任意目錄執行 |
| 📱 Android 14–17 | **doArchive-Android-*.apk** | 允許「未知來源」後直接安裝；升級請覆蓋安裝，密碼與設定會保留 |

---

## ✨ 主要功能

**解壓**
- 支援 zip / 7z / tar / tar.gz / tar.bz2 / tar.xz / lz4 / rar（含 rar5）
- **分卷自動識別**：`.001`、`.part1.rar`、`.part01.rar`、`.z01` 等命名，缺片會直接告訴你缺哪幾片
- **多層套娃**：自動逐層下鑽，並在每一層保留結果，不會為了「看起來乾淨」而刪掉你的檔案
- **完整性檢查**：刪除原壓縮包前，先用封包頭宣告的檔案數與位元組數核對實際解出的內容，不一致就不刪

**壓縮**
- 可輸出 zip / 7z / tar，支援密碼（zip 走 AES-256）
- **原子寫入**：先寫 `.tmp` → 校驗 → 改名，中途取消不會留下半包
- **不覆蓋**：同名檔案自動變成 `-1` / `-2`，不會默默蓋掉你原本的檔案
- 可按目標體積分片（`--target-size`）

**工具**
- 🔍 **封包體檢**：真實格式 / 是否改過副檔名 / 加密方式 / 分卷缺片 / 膨脹包提醒
- 🌲 **巢狀結構樹**：套了幾層、斷在第幾層
- 🔓 **批次去密碼**：依「原格式 · 原層數 · 原檔名」逐層剝掉密碼再逐層套回，每層留痕
- 📊 壓縮率對比：同一批檔案各格式壓一遍出表

---

## 🧭 已知限制（先講清楚，避免踩坑）

| 項目 | 狀況 |
|---|---|
| Android 產生加密 7z | ❌ 不支援（`SevenZOutputFile` 只能寫不加密） |
| Android 產生 rar | ❌ 不支援（rar 為專有格式） |
| brotli / `.br` | ❌ 兩端都不支援（7-Zip 官方也不支援） |
| Android 解壓權限 | 需要「所有檔案存取」權限（目前走 File API，未來計劃改為 SAF 目錄授權） |
| 7z 極端膨脹樣本 | Android 可能記憶體不足，會提示改用電腦端 7-Zip |

完整對照表見 [`docs/兼容性矩阵.md`](./docs/兼容性矩阵.md)（簡體中文）。

---

## 🤝 參與貢獻

請先讀 [`CONTRIBUTING.md`](./CONTRIBUTING.md)。最容易上手的貢獻：

- 補語言（繁中 / 日 / 韓 / 俄）文件
- 提供能重現問題的測試封包（記得去識別化）
- 補一種我們沒覆蓋的分卷命名規則
- 在特定系統或工具上實測某格式，回報結果

授權前提：本專案**不是** MIT / Apache，提交 PR 即表示同意以相同的非商業條款授權。

---

## 📚 更多文件

| 文件 | 內容 |
|---|---|
| [README.md](./README.md) | 簡體中文主文件（最完整） |
| [README_EN.md](./README_EN.md) | English |
| [README_ja.md](./README_ja.md) | 日本語 |
| [docs/兼容性矩阵.md](./docs/兼容性矩阵.md) | 格式 × 引擎 × 能力對照，含踩坑原因 |
| [docs/分卷命名规则表.md](./docs/分卷命名规则表.md) | 分卷命名與巢狀判定規則 |
| [docs/实测报告.md](./docs/实测报告.md) | 實測環境與用例結果 |
| [CHANGELOG.md](./CHANGELOG.md) | 版本演進史 |

> 本繁體版本為重點摘要，細節與最新改動以簡體中文 `README.md` 與 `docs/` 為準。
