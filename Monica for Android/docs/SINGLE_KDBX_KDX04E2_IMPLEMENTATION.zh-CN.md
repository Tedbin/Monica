# 单 KDBX 直接解锁：KDX-04-E-2 实现记录（AUTHENTICATORS / DOCUMENTS 租约迁移）

状态：已实现并通过 Debug 编译、KDX-04 合计 65 个 JVM 用例、真实 IME 面板设备用例 4 个与 E-1 回归设备用例通过；KDX-04-E 的 OTP 与卡包面板已完成迁移，主进程死亡端到端、真实生物识别、Release/R8 仍未覆盖；KDX-04 父任务保持 `进行中`；G1 不能判定通过。

日期：2026-10-21。
前置：[KDX-04-E IME 迁移设计](SINGLE_KDBX_KDX04E_IME_MIGRATION_DESIGN.zh-CN.md)、[KDX-04-E-1 实现记录](SINGLE_KDBX_KDX04E1_UNLOCK_BROKER_IMPLEMENTATION.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)。

---

## 1. 交付范围

E-2 把 IME 的 AUTHENTICATORS（OTP）与 DOCUMENTS（卡包）面板从 `:ime` 进程内 Room/旧会话读取迁移到主进程租约读取，与 E-1 已迁移的 PASSWORDS 使用同一套 grant + 租约模型。

| 面板 | 迁移前 | 迁移后 |
| --- | --- | --- |
| PASSWORDS | E-1 已迁移 | 不变（`list`/`search`/`detail`，`panel = PASSWORDS`） |
| AUTHENTICATORS | `:ime` 直读 Room + 旧会话 | `listPanel` 只返回元数据；OTP 仅在显式点击时由 `panelOtpCode` 在主进程生成 |
| DOCUMENTS | `:ime` 直读 Room + 旧会话 | `listPanel` 只返回标签与计数；字段值仅在显式选择时由 `panelFillFields` 返回 |

## 2. 生产代码变更

### 2.1 契约与投影

- `ActiveVaultAccess.kt`：新增 `ActiveVaultPanel`（`PASSWORDS`/`AUTHENTICATORS`/`DOCUMENTS`）、`ActiveVaultPanelEntry`、`ActiveVaultPanelOtp`、`ActiveVaultPanelFieldValue`，并给租约增加 `panel` 归属。
- `ActiveVaultPanelProjection.kt`（新增）：只读、最小化秘密的投影。
  - 列表只含标题、副标题、类型标签、收藏、分组路径、字段标签、OTP 可用性与周期；不包含 OTP 秘密、卡号、CVV 或证件号。
  - `otp(...)` 在请求时才用 `TotpGenerator` 生成当前码；HOTP 标记为不可用。
  - `fields(...)` 只返回用户选中的标签，或快速填充时的有界字段集合。
  - 上限：列表 50 行、字段 24 个、字段标签 24 个。
- `ActiveVaultAccessAuthority.kt`：
  - `list`/`search`/`detail` 对非 PASSWORDS 面板租约返回 `WrongPanel`。
  - 新增 `panelList`/`panelOtp`/`panelFields`，面板与租约归属不一致时返回 `WrongPanel`；找不到条目返回 `EntryNotFound`；HOTP 或无效秘密返回 `OtpUnavailable`。
  - 新增 `leaseStatus`，供 IME 空闲时探测租约存活。
- `ActiveVaultRuntime.kt`：转发上述读取面，`requestScopedLease` 接受 `panel`。
- `ActiveVaultIpcProtocol.kt`：`INTERFACE_VERSION` 升为 2；新增 `CODE_WRONG_PANEL`(21)、`CODE_OTP_UNAVAILABLE`(22)、`KEY_PANEL` 与面板载荷键；新增面板载荷上限（字段 2 KiB、总计 32 KiB、panelId 256 字符）。

### 2.2 IPC

- `IActiveVaultReader.aidl`：新增 `listPanel`、`panelOtpCode`、`panelFillFields`、`leaseStatus` 四个显式事务；`IActiveVaultReader` 仍然没有 open/lock/grant。
- `ActiveVaultReaderService.kt`：
  - `requestLease` 要求 IME 用途必须携带面板，非 IME 用途不得携带面板；两者都不满足时返回 `INVALID_REQUEST`。
  - 四个新事务复用同一套调用者校验、租约校验、载荷上限与终端失败清理。

### 2.3 IME 侧

- `ImeVaultLeaseClient.kt`：租约按面板申请；新增 `fetchOtp(panelId)`、`fetchFields(panelId, labels)`、`remainingLeaseMillis()`；列表快照按面板解析，秘密不进入快照。
- `ImeVaultLeaseState.kt`：快照携带 `panel` 与 `panelEntries`，发布时校验面板与条目一致。
- `MonicaImeVaultState.kt`：以 `passwordVaultUnlocked`/`authenticatorVaultUnlocked`/`documentsVaultUnlocked` 区分面板授权。
- `MonicaInputMethodService.kt`：
  - 三个面板都经 broker 解锁与租约读取；切换面板先释放旧租约，因此 PASSWORDS 不能授权 AUTHENTICATORS/DOCUMENTS（反之亦然）。
  - 旧 `SessionManager`/`SecondarySessionManager` 标记不再授权任何面板。
  - OTP 只在用户点击条目时读取一次；卡包字段只在用户选择标签时读取；快速填充走有界字段集合。
  - 屏幕熄灭、租约到期、读取返回终端失败码时清空缓存并回到“需要解锁”。
- `MonicaInputMethodUi.kt` 与 `ime_improvements.xml`（中/英）：新增“点击获取验证码”“验证码不可用”状态。

## 3. 测试与夹具

| 文件 | 用途 |
| --- | --- |
| `Kdx04ePanelFixtureGeneratorTest.kt` | 生成 `panels.kdbx`：2 个 TOTP、1 个 HOTP、1 张银行卡、1 个证件、1 条仅备注条目；AES-KDF 100 轮 |
| `app/src/test/resources/kdx04/panels.kdbx`、`app/src/androidTest/assets/kdx04/panels.kdbx` | 同一夹具的 JVM 与设备副本 |
| `Kdx04ePanelProjectionTest.kt` | 投影层：元数据最小化、OTP 生成、HOTP 不可用、字段选择与上限 |
| `Kdx04ePanelLeaseFixtureTest.kt` | 经生产解码器与面板租约读取夹具，覆盖 WrongPanel/EntryNotFound/OtpUnavailable 与跨面板借用拒绝 |
| `Kdx04eRealImePanelDeviceTest.kt` | 真实 `MonicaInputMethodService`：AUTHENTICATORS 元数据列表 + 点击取码、DOCUMENTS 元数据 + 单字段填充、旧会话标记不授权、屏幕熄灭清空租约 |
| `Kdx04eImeLeaseStateTest.kt`、`ActiveVaultAccessAuthorityTest.kt` | 面板归属与状态机回归 |

本轮为使设备用例可在 API 37 模拟器上稳定运行，修正了测试驱动本身：

- `Kdx04eDeviceSupport.typeKeyText` 改为按 120 ms 节奏异步注入按键（逐字符等待在慢设备上会超过 broker 60 秒请求有效期）。
- `Kdx04eUnlockBrokerDeviceTest.clearFocusedField(expectedChars)` 改为 Ctrl+A + DEL，错误密码改用 9 字符常量；提交后等待上限从 6 秒放宽到 20 秒。
- `takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest`/`takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest.focusField` 等待上限提高到 90 秒（`:ime` 冷进程需初始化安全存储与 Room）。
- `takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest.fieldText` 识别 API 37 将空输入框的 hint 作为无障碍文本上报的行为，避免把 hint 当成已填值。
- 仅 Debug 的 `Kdx04cClientService` 在 IME 用途下补发 `panel = PASSWORDS`；非 IME 用途仍不发送面板。

## 4. 验证结果

设备：`emulator-5556`（`sdk_gphone16k_x86_64`、Android API 37、x86_64 + arm64 翻译、应用 UID 10239）。测试 APK 经 `adb install -r -t` 安装后以 `am instrument -w` 直接运行；Gradle 的 `:app:connectedDebugAndroidTest` 因 UTP split 安装器报 “List of APKs is empty” 无法使用，属工具链问题，不影响下述结果。

| 项目 | 结果 |
| --- | --- |
| `./gradlew compileDebugKotlin --console=plain` | 成功（38 秒） |
| `./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*'` | 成功，10 个套件 65 个用例，failures=0 |
| `takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest` | `OK (4 tests)`，59.8 秒 |
| `takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest`（E-1 回归） | `OK (3 tests)`，56 秒 |
| `Kdx04eUnlockBrokerDeviceTest`（E-1 回归） | `OK (7 tests)`，245 秒 |
| `ActiveVaultAccessAuthorityDeviceTest` + `Kdx04bLifecycleAndIpcDeviceTest` | `OK (12 tests)` |
| `Kdx04cRuntimeAndIpcDeviceTest` | `OK (5 tests)` |
| `Kdx04RealLifecycleDeviceTest` | 整类运行 2 个失败（以 KDX-04-E-3 复现的 `Tests run: 5, Failures: 2` 为准；E-2 表格原写 3 个，已修正），详见 §4.1 |

### 4.1 `Kdx04RealLifecycleDeviceTest` 失败分析

> **状态：本节原根因已被 KDX-04-E-3 推翻。** 以下保留 E-2 当时的记录，仅用于追溯；当前结论以 [KDX-04-E-3 实现记录](SINGLE_KDBX_KDX04E3_IMPLEMENTATION.zh-CN.md) §2–§3 为准。

- 数量修正：E-3 §2.2 的复现结果为 `Tests run: 5, Failures: 2`，因此本检查点应以 **2 个失败**为准；E-2 表格曾写“3 个在整类运行失败”，该表述错误，已在本轮修正。
- 现象：`backgroundZero...` 断言 `0-minute timeout did not revoke when the last activity stopped`；`backgroundOneMinute...` 断言 `expected:<1> but was:<5>`（发生在 `setAutoLock` 的共享流回放检查处）。
- 原（已被推翻的）原因定位：E-2 曾认为 `MainActivity` 启动时 `settingsFlow.first()` 读取失败会回退 `AppSettings()` 默认 5 分钟。E-3 的单跑日志显示 `STARTED ... timeout=0`，没有 DataStore/`startup_load_error` 记录；8 秒后的 `Auto-lock timeout updated to 5 minutes` 与 `TestRunner: failed` 同一毫秒，是 `tearDown` 恢复动作。真实根因是 E-1 在 `timeout == 0` 时对任意活跃 IME 租约推迟撤销、共享 `settingsFlow` 回放旧值，以及残留 `MainActivity.onDestroy` 竞态。
- 来源说明：`Kdx04RealLifecycleDeviceTest` 的 5 个设备用例由提交 `71421276`（`test(keepass): 完成 KDX-04-E 真实生命周期设备验收`）引入，E-2 之前没有独立检查点记录；E-3 修复后首次形成 5/5 的设备验收证据。E-2 原文所称“该用例在 E-1 记录中通过于另一台设备”在 E-1 文档中没有对应记录，该说法无出处，已删除。
- 处理：E-2 未修改生产自动锁定逻辑，也未放宽断言；E-3 已在不放宽断言的前提下修正根因并通过 5/5。

## 5. 未覆盖与后续

- 主进程死亡而 `:ime` 存活的端到端验收（instrumentation 位于主进程）。
- 真实生物识别解锁（模拟器未登记指纹）。
- 真实最近任务滑除在 API 37 模拟器上不可用。
- `CharArray` 清零、LMK 直接触发、Release/R8 与真机 Release 验收。
- 数据源选型仍未决定；G1 不能判定通过。

下一检查点：由用户另行授权 KDX-04-E 剩余未覆盖项或 KDX-05；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入。
