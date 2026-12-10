# KDX-10 输入法独立进程接入活动库实现记录

日期：2026-10-24。分支：`no-bitwarden`。基线：`8597487f`（KDX-09 feat+docs 已提交）。工作区在开始时已有上一会话未提交的 KDX-10-A 改动（IME 租约客户端、请求范围连接、IME 填充策略、通话方校验、KDX-10 JVM/设备用例），本次在其上完成审查、补全、构建与设备验证，未回退已有改动。

设备：`emulator-5554`（`sdk_gphone16k_x86_64`、Android 17 / API 37、x86_64 + arm64 native bridge）。`emulator-5556` 未连接，按任务允许回退 5554。所有设备操作只使用虚构测试主密码与测试 KDBX 夹具；未使用真实密码、密钥或用户库。设备结论仅代表模拟器 Debug，不代表真机、Release/R8 或真实用户库通过。

## 1. 范围与结论

本切片把现有 IME IPC 原型正式接入活动 KDBX：

- PASSWORDS、AUTHENTICATORS、DOCUMENTS 三个面板的候选列表只来自主进程签发的请求范围租约（`ActiveVaultPurpose.IME`），列表仅含标题、用户名提示、类型、字段标签与可用性；密码、OTP、卡号、CVV、地址明细只在用户显式选择后按需读取。
- 面板切换、输入目标世代、请求结束、租约到期、主应用锁定、换库、源修订变化和进程重启都会使旧请求失效；迟到结果丢弃并失败关闭。
- IME 不再读取 `SessionManager`/`SecondarySessionManager`、开发者绕过或任何 Room 业务条目作为授权或内容来源；没有全局 secondary 宽限授权。
- 请求结束区分用户可见的“完成”与取消/切换：完成走 `IActiveVaultReader.complete`，取消走 `cancel`，均在本地先清空授权再通知主进程，最后解绑。
- IME 没有写入路径；只读来源仍可读取，所有变更在端口前被拒绝（JVM 覆盖）。

结论：KDX-10-A 的实现与模块级验证完成，模拟器 Debug 验收覆盖真实 `:ime` 进程的解锁、按需填充、面板结束、主应用锁定失效和进程重启；KDX-10 在跟踪表中置为 `进行中`，不宣称 T05/T09–T11 或 G1 通过。

## 2. 核心决策

### 2.1 请求范围租约与按需读取

`ImeVaultLeaseClient` 是 `:ime` 侧唯一的内容入口：

1. 绑定 `ActiveVaultUnlockBrokerService`，以 `purpose = IME` 请求用户在场授权；主进程解锁后通过一次性 grant 回调返回。
2. 绑定 `ActiveVaultReaderService`，以该 grant 兑换面板级租约；租约绑定调用方 UID/PID/进程名、面板、数据库与源修订。
3. `list`/`listPanel` 只发布元数据；`detail`、`panelOtpCode`、`panelFillFields` 仅在用户点击后调用。
4. 每次请求创建独立的 `ServiceConnection`，旧请求的异步 `complete/cancel` 与解绑不会影响新请求的连接。
5. `ImeVaultLeaseState` 以世代号发布快照；新请求、取消、完成、本地 TTL 到期都会递增世代，旧结果无法重新发布。

### 2.2 请求结束、到期与失败关闭

- `MonicaInputMethodService` 的 KEYBOARD/GENERATOR 面板结束、IME 视图关闭（500ms 宽限）和显式完成走 `complete()`；面板切换、换库、请求替换走 `release()`（取消）。
- 本地租约到期时，轮询不再只是跳过：`expireIfNeeded()` 检测“已发布的 leaseId 仍在但快照已过期”，调用既有 `loseLease()` 清空元数据并通知服务；避免 TTL 后仍显示旧列表。
- 主进程锁定、换库、源修订变化由 reader 的 `leaseStatus`/读取失败映射为终止错误，客户端立即 `loseLease()`；绑定死亡与主进程死亡同样失败关闭。
- 迟到回调、旧 grant、旧 lease 与旧请求世代全部拒绝；进程重启后新进程没有快照或 token。

### 2.3 输入目标世代与填充策略

新增 `ImeVaultFillPolicy`，每次填充前复核：

- 期望面板 == 当前面板，且该面板仍被当前租约授权；
- IME 视图可见、输入目标世代未变、输入连接未变（顺序填充只豁免连接身份）；
- 行仍属于当前租约（条目 UUID / 面板 ID）；
- 不在搜索编辑状态。

顺序填充在每一步前复核面板、授权、目标世代与租约；焦点移动或连接重建不会让旧值继续写入。

### 2.4 IPC 身份

`ActiveVaultIpcCallerPolicy` 由 unlock broker 与 reader 共用：只接受同 UID、非主进程 PID 且解析到本应用真实 `:ime` 进程名的 Binder 调用方；不信任任何客户端自报身份。测试用 JVM 用例覆盖异 UID、主进程、非 IME 进程名与未知进程四种拒绝。

### 2.5 移除的旧授权与读取路径

- 删除 `observeVaultLock()`（组合主/次会话状态）和 `updateUnlockState()`（`canAccessVaultNowStrict`/开发者绕过）。
- 删除密码、自定义字段、登录 OTP、卡包旧行在 `entryUuid`/`panelId` 为空时的 Room 回退；无租约身份时直接失败关闭。
- 保留旧的 Room 投影辅助函数以降低上游合并冲突，但生产运行路径不再调用它们；列表与填充只走租约快照与按需 IPC。
- 保留 `ImeUnlockActivity`/`ImeBiometricAuthActivity` 源码与 manifest 声明（未导出），但生产代码不再启动它们；IME 的授权只来自主进程 broker。

### 2.6 未改变的边界

- 未修改 Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`；Bitwarden、MDBX、KeePass 远程同步、附近同步、密码关联笔记保持禁用。
- 未删除、清空、迁移或覆盖旧 Room 行、密文或密钥；未引入新密码学依赖、KDBX 格式变更或网络同步。
- 未修改锁定/租约/授权语义；仅新增“本地 TTL 到期后主动通知 UI”的失败关闭路径。

## 3. 代码变更

修改：

- `app/src/main/java/takagi/ru/monica/ime/MonicaInputMethodService.kt`
  - 删除会话/开发者绕过授权与 Room 业务回退；PASSWORDS/AUTHENTICATORS/DOCUMENTS 只投影租约快照。
  - 所有显式填充改为租约 `detail`/`panelOtpCode`/`panelFillFields` + `ImeVaultFillPolicy` 复核。
  - 面板结束/视图关闭使用 `complete()`，切换/替换使用 `release()`。
  - `observeLeaseStatus()` 增加本地 TTL 到期失败关闭。
- `app/src/main/java/takagi/ru/monica/ime/ImeVaultLeaseClient.kt`
  - 每次请求独立的 broker/reader `ServiceConnection`，旧连接结束不误伤新请求。
  - `complete()`/`release()` 区分请求结束原因；本地先清空，再异步通知 reader，最后解绑。
  - 新增 `expireIfNeeded()`；所有迟到回调按请求世代丢弃。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultReaderService.kt`、`ActiveVaultUnlockBrokerService.kt`
  - 调用方校验收敛到 `ActiveVaultIpcCallerPolicy`。
- 新增 `app/src/main/java/takagi/ru/monica/ime/ImeVaultFillPolicy.kt`
- 新增 `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultIpcCallerPolicy.kt`
- 测试：
  - `app/src/test/java/takagi/ru/monica/keepass/kdx10/Kdx10ImeLeaseContractTest.kt`（10 个 JVM 用例）
  - `app/src/androidTest/java/takagi/ru/monica/ime/Kdx10RealImeMainLockDeviceTest.kt`（2 个真实 `:ime` 设备用例）
  - 同步更新 `MonicaImeRegressionGuardTest`、`MonicaImeVaultStateTest`、`DeveloperVerificationIntegrationGuardTest`。
  - `Kdx04e5ImeProcessDeathDeviceTest` 仅增强虚构口令输入/提交的模拟器抖动重试，不改变断言语义。

## 4. JVM 验证

新增 KDX-10 共 10 个用例，覆盖：

| 要求 | 用例 |
| --- | --- |
| 请求范围读取、密码与自定义字段按需读取 | `password panel lease exposes metadata and reads password and custom field on demand` |
| OTP 与卡包来源 | `otp and document panel leases serve on demand values only for their own panel` |
| 面板完成释放、迟到读取拒绝、请求 ID 复用 | `completed panel request rejects late reads and cannot be reused` |
| 取消握手不授权 | `cancelled handshake never authorizes a panel` |
| 锁定/换库/源修订/进程重启失效 | `lock vault switch source revision and restart invalidate panel leases` |
| 只读来源读取但写入拒绝、源文件不变 | `read only source fills but rejects writes before persistence` |
| IPC 身份 | `ipc caller policy accepts only the real ime process of this uid` |
| 输入目标世代与填充策略 | `fill policy revalidates target panel authorization and lease` |
| 迟到结果丢弃、请求结束与 TTL | `late lease results are discarded after request end and expiry` |
| 本地 TTL 到期清空元数据 | `locally expired lease is reported so stale metadata is dropped` |

指定回归：KDX-04、KDX-05-A/B、KDX-06-A/B、KDX-07、KDX-08-A/B、KDX-09、`ime` 全部 JVM 用例、`MainAppStartupSettingsTest` 与 `DeveloperVerificationIntegrationGuardTest` 合计 **338 个用例，0 失败/0 错误/0 跳过**。

## 5. 构建

- `./gradlew compileDebugKotlin`：成功。
- `./gradlew assembleDebug`：成功；产物 `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102412-03.APK`。
- `./gradlew assembleDebugAndroidTest`：成功。
- 进程死亡用例使用 `-Pkdx04e5TargetProcesses=takagi.ru.monica:ime` 单独构建并通过；之后已重建普通测试 APK。

## 6. 模拟器 Debug 验收

证据目录：`docs/verification/kdx10-device/`。设备为 `emulator-5554`（5556 不可用）；Test PIN 未记录于证据。

| 验收项 | 结果 | 证据 |
| --- | --- | --- |
| 真实 `:ime` 请求与主进程解锁 | 通过（7/7 KDX-04-E 真实 IME 回归） | `instrumentation-kdx04e-realime.txt` |
| 选择/认证/密码与 OTP/卡包按需填充 | 通过（同上；OTP 点击后读取、卡号仅在选中字段填充） | `instrumentation-kdx04e-realime.txt`、`01-unlocked-list.png` |
| 面板结束释放 | 通过（2/2 KDX-10 设备用例） | `05-panel-end-after.png`、`instrumentation-kdx10.txt` |
| 主应用锁定后旧请求失效、列表清空 | 通过（截图显示列表消失与 “Vault locked. Unlock to continue.”；reader 租约计数归零） | `02-main-lock-cleared.png`、`instrumentation-kdx10.txt` |
| 面板结束后重新授权 | 通过（再次选择 PASSWORDS 启动解锁 Activity） | `06-fresh-grant.png`、`06-fresh-grant-device-test.png`、`fresh-grant.xml` |
| 进程重启/回收后旧租约与 grant 不恢复 | 通过（主进程 SIGKILL 与模拟回收，2/2） | `instrumentation-processdeath.txt` |
| 只读拒绝 | IME 无写入路径；只读来源读取与全部变更拒绝由 JVM 用例覆盖，设备未单独驱动 | 见第 4 节 |
| FATAL EXCEPTION | 最终干净回跑 0 个应用进程 FATAL、0 个总 FATAL | `fatal-check.txt` |

uiautomator XML：该模拟器的 `uiautomator dump` 只导出前台 Activity 窗口，不导出 IME 窗口；因此 IME 面板状态以截图为证据，解锁 Activity 与主应用窗口另有 `unlock-prompt.xml`、`fresh-grant.xml`、`unlocked-list-accessibility.xml`。`unlocked-list-accessibility.xml` 可能捕获到锁屏前一帧的列表快照，以截图 `02-main-lock-cleared.png` 为准。

## 7. 未完成与残余风险

- **Release/R8、真机、真实用户库未验证**；本次仅 Debug + 模拟器。
- **旧 Room 投影辅助函数仍保留**：生产路径不再调用，但静态代码仍存在；这是为降低上游合并冲突的刻意选择，后续 KDX-17 应确认无新增调用。
- **未导出的旧 IME 解锁 Activity 仍在源码/manifest**：生产路径不再启动它们，但仍保留 `markSecondaryVaultAuthenticated` 调用；应以路由守卫或后续清理确认不可达。
- **密码面板内联 TOTP 被禁用**：登录 OTP 仍可从 AUTHENTICATORS 面板按需填充；密码行不再显示/执行内联 TOTP。
- **设备无障碍服务在长时间连续运行后会丢失 IME 窗口**，导致部分旧设备用例偶发失败；重启模拟器或单独重跑后通过。本次最终结果均为重跑后的通过结果。
- **请求超时设备驱动未单独覆盖**：65 秒请求超时与本地 TTL 到期由 JVM 状态机覆盖，未在设备上等待完整 TTL。
- 未验证真实生物识别；测试使用主密码。
