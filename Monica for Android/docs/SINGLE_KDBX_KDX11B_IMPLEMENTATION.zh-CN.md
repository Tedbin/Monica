# KDX-11-B 实现记录：活动 KDBX Passkey 签名闭环

任务/检查点：KDX-11 / B
状态：KDX-11-B 已实现并完成 JVM 与模拟器 Debug 验证；KDX-11 保持 `进行中`，父任务未收口
基线：Git SHA `d76321d3`（`no-bitwarden`）；开始时 `git status --short` 为空
日期：2026-10-24
工作区：`/home/zyj/ClaudeProject/Monica/Monica for Android`
设备：`emulator-5554`（`sdk_gphone16k_x86_64`、Android 17 / API 37），独占 flock
数据：仅虚构口令 `kdx02-password-fixture`、运行期生成 EC 密钥与新建 KDBX 副本；未使用真实用户库、真实密钥或真实秘密

## 1. 本次交付

KDX-11-B 只补齐“活动 KDBX 中已有可迁移 Passkey 的签名闭环”：

- 合法活动会话内使用 KDBX 中可导出的 PKCS#8 私钥签名；签名结果可用对应公钥验证。
- RP ID、origin 与 user verification 按请求与凭据要求校验；库已解锁不能替代这些检查。
- 只读来源允许签名；不迁移私钥、不写 Room `useCount`/`lastUsedAt`/`signCount`、不写使用统计或最近使用时间；WebAuthn 零签名计数保持 0。
- 锁定、切库、进程重启、请求完成、取消、超时、源修订变化后旧 lease 与迟到签名失败关闭。
- 最终 `GetCredentialResponse` 发布前再次复验 lease、活动库、凭据身份与源修订；复验失败不发布。
- 签名路径不写 Room、偏好、文件、通知、SavedState 或日志中的秘密。

新增：

- `app/src/main/java/takagi/ru/monica/passkey/ActiveVaultPasskeySigning.kt`
  - `ActiveVaultPasskeySignPolicy`：RP/origin/UV 校验。origin 必须可解析为 https 且 host 属于 RP（或 `android:` 原生来源）；同时校验 request origin、calling origin 与 resolved origin；required/per-credential UV 未完成即拒绝。
  - `ActiveVaultPasskeySigner`：构造 `authenticatorData`（rpIdHash + UP/UV/BE/BS flags + 零计数器）与 `clientDataJSON`；browser 流程使用平台提供的 `clientDataHash` 且不注入 `androidPackageName`；native 流程自行构 JSON 并 SHA-256；用 KDBX 私钥签名；存储公钥可解析时做自校验。
  - `ActiveVaultPasskeySigningService`：只接受 `PASSKEY` + `SCOPED_REQUEST` lease；签名前后复验 authority；`revalidateBeforePublish` 与 `publish` 门禁。
- `app/src/test/java/takagi/ru/monica/passkey/kdx11b/`：10 个 JVM 行为/隔离用例。
- `app/src/androidTest/java/takagi/ru/monica/passkey/kdx11b/Kdx11bDeviceTest.kt`：5 个生产桥设备用例。
- `docs/verification/kdx11b-device/`：环境、JVM/设备结果与冷启动日志证据。

修改：

- `ActiveVaultPasskey.kt`
  - 新增 `ActiveVaultPasskeyDescriptor` 与 lease 绑定的 `describe()`，确认页只读元数据；提取 `resolveEntry()` 供 describe/material 共用。
- `ActiveVaultPasskeyBridge.kt`
  - 新增 `beginSigning()`：申请 `PASSKEY` 请求范围 lease、读取元数据；失败立即取消 lease。
  - 新增 `sign()`、`revalidateBeforePublish()`、`publish()`、`completeSigning()`、`cancelSigning()`。
  - 不新增全局已解锁标志、设备密钥回退、共享明文库或持久开库凭据。
- `PasskeyAuthActivity.kt`
  - 活动库候选不再 fail-closed；改为按系统选项解析请求、建立 PASSKEY lease、展示元数据、生物识别或主密码完成 UV，然后签名。
  - 最终结果在主线程紧邻发布门禁执行；发布前复验失败只返回系统异常，不调用 `GetCredentialResponse`。
  - 取消、返回、超时、销毁均结束 lease；活动库路径不调用 Room audit、使用统计、`PasskeyPrivateKeyStore.protectPasskey` 或诊断偏好写入。
  - 确认页复用统一显示模型；活动库不显示使用次数。
- `PasskeyGetRequestPolicy.kt`
  - 新增 `allowsCredential(credentialId, credentialRpId)`，供活动库确认页在不构造 Room 行的情况下复用同一 allow-list/RP 规则。
- `PasskeyPrivateKeySupport.kt`
  - 抽出签名算法选择并新增 `createVerifier()`，供可选公钥自校验复用既有算法映射。
- `MonicaCredentialProviderService.kt`
  - 活动库候选项的 PendingIntent action 改用完整 `uiKey`；避免两个候选在 32 位 hashCode 碰撞时互相覆盖 extras，导致签名错误凭据。
- `app/src/test/.../kdx11a/ActiveVaultPasskeyActiveVaultTest.kt`、`PasskeyRemarkAndNavigationGuardTest.kt`
  - 同步静态守卫与显示模型断言。

未修改：Room schema/版本、共享密码/安全条目 DAO、FeatureFlags、KDBX 格式、密码学依赖、Bitwarden/MDBX/附近同步/KeePass 远程同步、明文导出、自动备份。

## 2. 行为与验收映射

| 验收项 | 结果 | 证据 |
| --- | --- | --- |
| 活动 KDBX 已有 Passkey 在合法会话内完成签名，结果可被对应公钥验证 | 通过（JVM + 设备） | ECDSA 断言以凭据公钥验证；rpIdHash、UP+UV flags、零计数器检查 |
| RP/origin/UV 不满足时明确失败，不以库已解锁替代 | 通过（JVM） | RP 不等价、origin host 越界、http origin、calling origin 不匹配、`userVerified=false` 均返回对应拒绝 |
| 只读来源签名可用，源文件 SHA-256 与使用统计不变，无 Room 统计写入 | 通过（JVM + 设备） | 源字节相等；Room passkey 行数不变且无该凭据行；signCount 保持 0 |
| 锁定/切库/完成/取消/超时/源修订变化后旧 lease 与迟到结果失败关闭 | 通过（JVM；设备覆盖锁定/切库/完成/取消） | 对应 `Locked`/`RequestCompleted`/`RequestCancelled`/`Expired`/`SourceChanged`；发布回调未执行 |
| 最终系统结果发布前复验失败则不发布 | 通过（JVM + 设备） | `publish()` 先复验后交付；锁定/完成/身份不匹配时 `delivered=false` |
| 无“签名或读取仍写 Room 统计”旁路；无签名私钥持久化副本 | 通过（静态守卫 + 设备 Room 计数） | 新签名/桥接文件无 Room/DAO/统计/诊断/文件写入引用；活动库认证方法段无 `protectPasskey`/`updateUsage`/`logAudit` |
| 进程重启 | 机制覆盖（JVM/架构） | authority 仅在内存；重启后无 session/lease；未做设备进程重启端到端 |
| 请求超时 | JVM + Activity 计时机制 | lease TTL 到期返回 `Expired`；Activity 10 分钟计时器结束请求 |

不宣称 T06、T09–T11、T13 或 G1 整体通过，也不将父任务 KDX-11 标为完成。

## 3. 关键决策

1. **复用既有 `ActiveVaultPurpose.PASSKEY` 与 `SCOPED_REQUEST` lease**：没有新增 lease purpose，也没有改变全局授权语义；签名服务额外要求 lease 为 PASSKEY 请求范围，因此完成/取消可以真正结束该请求。
2. **确认页先读元数据，UV 后才读私钥**：`describe()` 不返回私钥、user handle 或计数器；私钥只在 `sign()` 时按需读取并留在内存。
3. **发布门禁与系统结果同主线程紧邻执行**：签名在后台线程完成；最终复验与 `PendingIntentHandler.setGetCredentialResponse` 在主线程连续执行，随后 `setResult/finish`。锁定/切库广播若已在主线程排队，会在发布之后处理；仍存在“复验返回后、系统真正消费结果前”的不可消除窗口，已在残余风险记录。
4. **只读签名不触碰写端口**：签名本身不是业务变更；KDBX 源、Room 统计与私钥副本均不写。需要持久化的操作仍由 KDX-06-B 写服务拒绝只读来源。
5. **零签名计数**：沿用既有 WebAuthn 行为，`authenticatorData` 的 signCount 固定为 0，不递增、不持久化。
6. **原生调用方关联边界**：沿用系统 `CallingAppInfo`、浏览器 delegated origin 与请求 origin；本切片未新增 Digital Asset Links 校验，也不以库已解锁替代 RP/origin。

## 4. 验证

### 4.1 JVM

```text
flock /tmp/monica-gradle.lock ./gradlew compileDebugKotlin --console=plain
BUILD SUCCESSFUL

flock /tmp/monica-gradle.lock ./gradlew testDebugUnitTest \
  --tests "takagi.ru.monica.passkey.*" \
  --tests "takagi.ru.monica.keepass.kdx06b.*" \
  --tests "takagi.ru.monica.keepass.kdx08a.*" \
  --tests "takagi.ru.monica.keepass.kdx08b.*" \
  --tests "takagi.ru.monica.keepass.kdx10.*" \
  --tests "takagi.ru.monica.autofill_ng.kdx09.*" --console=plain
BUILD SUCCESSFUL
32 suites / 216 tests / 0 failures / 0 errors / 0 skipped

KDX-11-B：10 tests / 0 failures
KDX-11-A 回归：10 tests / 0 failures
passkey 套件：101 tests / 0 failures
```

### 4.2 构建

```text
flock /tmp/monica-gradle.lock ./gradlew assembleDebug assembleDebugAndroidTest --console=plain
BUILD SUCCESSFUL
产物：app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102412-09.APK
SHA-256：4210fc23b5451cec076d859b09897272d04230790f0066a549aa9ac2838a4e93
```

### 4.3 设备（`emulator-5554`，独占 flock）

```text
adb -s emulator-5554 install -r -t <debug-apk>
adb -s emulator-5554 install -r -t <androidTest-apk>
adb -s emulator-5554 shell am instrument -w \
  -e class takagi.ru.monica.passkey.kdx11b.Kdx11bDeviceTest,takagi.ru.monica.passkey.kdx11a.Kdx11aDeviceTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
OK (7 tests)

冷启动：进程存活，当前焦点 takagi.ru.monica/takagi.ru.monica.ModernVisibleLauncherAlias
AndroidRuntime FATAL EXCEPTION：0
```

设备用例覆盖：

1. 活动 KDBX 签名 → 公钥验签 → 发布 → 完成后迟到签名/发布拒绝。
2. 锁定后签名与发布失败关闭。
3. 取消后签名失败关闭。
4. 切换库后旧 lease 签名与发布失败关闭。
5. 只读活动库签名成功，源文件字节不变，Room passkey 行数不变且无该凭据行。
6. KDX-11-A 发现/创建/读取/锁定回归 2 个。

证据目录：`docs/verification/kdx11b-device/`。

## 5. 残余风险与明确未覆盖

1. **未通过真实第三方应用驱动系统 Credential Provider 端到端**：设备用例直接调用同一生产桥；系统选择的完整链路、浏览器 delegated origin 与第三方原生应用的 `GetCredential` 发布仍需真实调用方验证。
2. **生物识别/主密码成功路径未在设备驱动**：设备用例通过 `userVerified=true` 调用生产桥；模拟器无法注入指纹，活动库视觉确认页与 UV 对话框未做设备截图验收。
3. **进程重启与超时未做设备端到端**：由内存 authority 语义、lease TTL 与 JVM 用例覆盖；Activity 超时计时器未在设备等待 10 分钟验证。
4. **原生调用方与 RP 关联**：沿用系统 `CallingAppInfo`/请求 origin，不新增 Digital Asset Links；恶意原生调用方伪造显式 `rpId` 且提供匹配 https origin 的边界不在本切片新增校验范围内。
5. **发布窗口**：最终复验与 `setGetCredentialResponse` 在主线程紧邻执行，但无法消除复验返回后系统消费结果前的并发锁事件窗口；未承诺撤回已交付结果。
6. **公钥自校验格式**：KeePassDX 条目可能无私钥对应公钥；导入 payload 可能使用非 X.509 编码。可解析公钥不匹配时拒绝签名；不可解析时跳过自校验，由 RP 最终验证。
7. **未做 Release/R8、真机、真实用户库**；未验证旧设备绑定凭据、跨库真实组合矩阵与多账号同 RP 的系统 UI。
8. **未新增** KDX-12/13、Room schema/版本、共享 DAO、FeatureFlags、KDBX 格式或新密码学依赖。

## 6. 下一检查点

- 父任务 KDX-11 收口评审需复核：PASSKEY 请求范围 lease 的使用、Activity 活动库确认页与 UV 流程、只读签名无统计写入、发布门禁与系统链路。
- 下一授权可考虑真实第三方应用驱动 Credential Provider、设备端进程重启/超时、生物识别成功路径、Release/R8 与真机验收。
- 不得自动开始 KDX-12/13、Room schema/共享 DAO/FeatureFlags 修改，不得推送或宣称 T06/T09–T11/T13 或 G1 通过。
