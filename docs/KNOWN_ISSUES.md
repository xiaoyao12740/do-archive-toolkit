# 已知问题与技术债清单

- 基线：v5.2.0 · main（第六轮整合后）
- 状态口径：**BLOCKED** 有明确外部阻塞；**NOT TESTED** 能测但本轮没测；**未实现** 功能本身不存在。

## 一、需要用户本机完成（BLOCKED）

| 编号 | 事项 | 为什么必须你做 | 前置 |
| --- | --- | --- | --- |
| U1 | 真实签名口令轮换 | 口令只能由你在本机终端交互输入，不得经过聊天/日志/CI | 脚本 `android/source/rotate-keystore-password.ps1` 已就绪（第五轮 `28a5dc0`） |
| U2 | 轮换后证书 SHA-256 一致性验证 | 依赖 U1 | 现指纹基准 `380c20c6…4b56f77` |
| U3 | 旧版本 APK 覆盖安装复验 | 依赖 U1，且需旧版安装包 | 旧版 APK + 新版同签名 |

## 二、需要额外设备/权限（NOT TESTED）

| 编号 | 事项 | 缺什么 |
| --- | --- | --- |
| N1 | Android 12+ D2D 设备迁移实测 | 第二台设备 + 系统迁移向导；规则文件已排除全部分域，但行为未验证 |
| N2 | 系统级备份验证（`bmgr backup now` / `restore`） | 设备上没有可用 backup transport |
| N3 | RAR5 实际解压 | APK 内无 libarchive `.so`；RAR5 样本 + 原生库都缺 |
| N4 | 加密 RAR / RAR 分卷 | 无 rar.exe，无法合法构造样本（拒绝伪造） |
| N5 | >4 GiB ZIP64 端到端 | 真机剩余空间与样本构造成本 |
| N6 | Android 端恶意 TAR / 恶意 GZIP 复测 | 只在 Android 11 跑过；Android 16 未重跑（代码路径已由 JVM 单测覆盖） |

## 三、代码层已知缺口（未实现）

| 编号 | 问题 | 影响 | 建议 |
| --- | --- | --- | --- |
| C1 | Android 端没有解压总量/条目数硬上限（仅嵌套深度 10） | 恶意包可写满用户存储；不会越权写到目录外 | 需要产品口径：设阈值则大包会被拒；建议做成"声明总量 > 剩余空间即拒绝" |
| C2 | Web 版 `untar` 无体积上限 | 超大 tar.gz 在浏览器里把内存吃满 | 加条目数/总字节上限提示 |
| C3 | Windows 端未限制解压总量 | 有意为之（桌面端交给用户与磁盘） | 保持，文档已写明 |
| C4 | `MainActivity` 的 `root` 深链在 Activity 重建时会再次触发 `startExtract` | 极端情况下同一包被解两次（`uniqueDestDir` 会分到 `-1` 目录，不丢数据） | 用 `savedInstanceState == null` 判断或消费掉 intent extra |
| C5 | 中文路径下 `gradle :app:testDebugUnitTest` 报 `ClassNotFoundException` | 本机中文路径的 JVM 类路径解码问题；CI（ASCII 路径）正常 | 换 ASCII 路径或等 CI；已在 `tools/run_tests.py` 提示 |

## 四、开源合规缺口

| 编号 | 事项 | 状态 |
| --- | --- | --- |
| L1 | LZ4（BSD-2）、fflate（MIT）、LGPL-2.1 全文未内置 | 待补（`docs/THIRD_PARTY_LICENSES.md` G1/G2） |
| L2 | SHA256SUMS 已自动化，但发布产物的清单仍靠人工触发 `--release-dir` | 待接入发布流程 |

## 五、技术债（本轮已清理）

| 项 | 处理 |
| --- | --- |
| `commons-compress` 重复声明（1.27.1 + 1.28.0） | 合并为 1.28.0 |
| 分卷拼接整卷读内存 | 改流式 |
| 失败残留半截文件 | 整目录清理 |
| 空 RAR 报成功 | 判失败 |
| NOTICE/README 的 RAR5 错误声明 | 已修正 |

## 六、验证方式说明

- 上述"已修复"项都有对应测试或真机记录，见 `docs/SECURITY_AUDIT_v6.0.0.md` 第 5 节与 `docs/ACCEPTANCE_MATRIX.md`。
- 本清单中的 NOT TESTED 项**没有**任何一条被写成 PASS；后续补测时请直接改状态并附证据。
