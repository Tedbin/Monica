# KDX-08-B 设备证据（emulator-5556）

- 日期：2026-10-23
- 设备：`emulator-5556`，`sdk_gphone16k_x86_64`，Android 17 / API 37，x86_64
- 构建：Debug，`Monica-Android-arm64-v8a-1.0.320-26102312-11.APK`（最终同源重建 `...-12.APK`，SHA-256 `f43ad3f7340bd3d340c2690f0b8830d44981f6e874f2c10af186df6f734a85d0`）
- 数据：仅虚构 KDBX。活动库 `kdx08b-demo`；外部只读副本 `kdx08b_ro.kdbx`（`Download/`）。虚构口令不写入仓库。
- 所有卡片号、CVV、证件号、地址、账户 ID、备注均为虚构值。

应用窗口启用安全窗口标志，`screencap` 为黑屏；**以 uiautomator 语义树（`.xml`）为权威证据**，`.png` 仅存档。

| 文件 | 内容 |
| --- | --- |
| `02-bank-card-detail-masked.*` | 银行卡详情；卡号/CVV 掩码并提供 `Show`；编辑/删除入口 |
| `03-bank-card-detail-after-edit.*` | 昵称编辑为 `Work 2` 后立即生效，库未锁定 |
| `04-created-bank-card-detail.*` | 新建银行卡保存后直接打开详情（修复读回投影后不再锁定） |
| `05-bank-card-list-metadata-only.*` | 列表仅标题 + 银行名，无卡号/CVV |
| `06-force-stop-locked-no-content.*` | force-stop 重启后停留在内容已清空的锁定页 |
| `07-document-detail-masked.*` | 证件详情；证件号掩码 |
| `08-address-detail-masked.*` | 账单地址详情（仅详情可读） |
| `09-payment-detail-masked.*` | 支付账户详情；账户 ID/账号掩码 |
| `10-readonly-external-list-no-write-actions.*` | 外部只读库：`Read-only`，无 `Add bank card` |
| `11-readonly-external-detail-no-edit-delete.*` | 只读详情仅有 `Back`/`Show`，无 `Edit`/`Delete` |
| `12-readonly-search-metadata-only.*` | 搜索卡号片段 `4111` 无结果；搜索标题 `Demo` 命中 |
| `13-reopen-list-after-create-edit-delete.*` | 重新开库后列表只剩 `Demo Card A`（新建后删除的卡未出现） |
| `14-reopen-detail-persisted-nickname.*` | 重新开库后昵称 `Work 2` 持久化，敏感值仍掩码 |

验收期间 `adb logcat -d` 中应用进程 `FATAL EXCEPTION` 计数为 0；设备日志中的 `F/DEBUG` 条目来自模拟器 `android.hardware.uwb-service` 原生 HAL 崩溃，与应用无关。
