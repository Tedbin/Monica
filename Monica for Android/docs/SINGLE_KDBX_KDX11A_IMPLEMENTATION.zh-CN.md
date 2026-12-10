# KDX-11-A 实现记录：Passkey 发现、创建/绑定与活动 KDBX 读取

任务/检查点：KDX-11 / A
状态：进行中（仅 11-A 切片；KDX-11-B 未开始，父任务未收口）
基线：Git SHA `cebb8066`；本次开始时 `git status --short` 为空。
日期：2026-10-24

## 1. 本次交付

KDX-11-A 只处理可迁移凭据的发现、创建/绑定、读取和新模式密钥来源；签名、RP/origin/UV、请求结束撤销、只读无统计写入和最终系统结果发布仍属 KDX-11-B。

新增：

- `app/src/main/java/takagi/ru/monica/passkey/ActiveVaultPasskey.kt`
  - `ActiveVaultPasskeyDraft`：无 Room id、无 native UUID 的创建草稿；`toString()` 不输出私钥。
  - `ActiveVaultPasskeyFields`：KeePassDX `KPEX_PASSKEY_*` + `MonicaPasskeyData` 字段构造、解码与提交后校验。私钥只写入 KDBX 加密字段。
  - `ActiveVaultPasskeyReader`：绑定 lease 的发现与显式读取。发现结果只含 `uiKey/credentialId/rpId/rpName/userName/userDisplayName/isDiscoverable/algorithm`；私钥、user handle 与计数器不进入列表。
  - `ActiveVaultPasskeyWriteService`：authority 预检（锁定/过期/只读/源修订）、旧状态阻断、单次 KDBX 提交、读回校验、提交后 lease 复验与 rebase。
  - `ActiveVaultPasskeyMaterialPolicy`：只有可解码的 KDBX PKCS#8 私钥视为新模式可用；`monica-passkey-key-ref-v1:` 引用、AndroidKeyStore alias 或损坏材料统一判为 `DEVICE_BOUND` 并隔离。
- `app/src/main/java/takagi/ru/monica/passkey/ActiveVaultPasskeyBridge.kt`
  - 生产桥复用 `ActiveVaultRuntime` / `KeePassKdbxService.executeWriteSession`；无明文库、无全局解锁布尔值、无设备密钥回退。
  - 创建前必须有活动会话；写入使用当前会话凭据与 lease 源修订；提交后重新开库校验并 rebase。
  - 当至少一个 KDBX 已登记时，passkey 进入单库模式：锁定状态下发现返回失败/空，不回退旧 Room passkey。

接入：

- `MonicaCredentialProviderService.kt`
  - 单库模式的发现只调用 `ActiveVaultPasskeyBridge.discover`；候选项带 `EXTRA_ACTIVE_VAULT_UI_KEY`，不携带 Room record id。
  - 旧 Room/设备密钥发现路径仅在未登记任何 KDBX 时保留。
- `PasskeyCreateActivity.kt`
  - 单库模式隐藏旧存储目标与密码绑定入口，创建直接走活动 KDBX 写入；不调用 `PasskeyPrivateKeyStore.protectForStorage`，不写 Room，不创建旧恢复事务。
  - 创建失败只返回系统错误，不产生 Room-only 成功。
- `PasskeyAuthActivity.kt`
  - 对活动库候选项提前失败关闭：KDX-11-A 不做签名，KDX-11-B 负责签名/UV/发布；绝不按相同 credential id 回查旧 Room 行。
- `app/src/test/java/takagi/ru/monica/passkey/kdx11a/`
  - 纯 JVM 行为与隔离守卫。
- `app/src/androidTest/java/takagi/ru/monica/passkey/kdx11a/Kdx11aDeviceTest.kt`
  - 真实生产桥 + `KeePassKdbxService` + 文件重开验收。

未修改：Room schema/版本、共享密码/安全条目 DAO、FeatureFlags、KDBX 格式、密码学依赖、Bitwarden/MDBX/附近同步/KeePass 远程同步。

## 2. 行为结果

- 新建 passkey 以独立 KDBX 条目写入活动库：`MonicaItemType=PASSKEY`、KeePassDX `KPEX_PASSKEY_*` 加密字段、`MonicaPasskeyData` 加密载荷；私钥为可迁移 PKCS#8，不写入受设备保护缓存。
- 重新开库后可通过 lease 读取同一凭据；测试用私钥完成一次 ECDSA 签名并验证公钥，证明材料完整可用（仅测试行为，不是生产签名实现）。
- 发现列表只返回元数据；设备绑定引用凭据不出现、也不可读。
- 只读来源在 write port 之前返回 `ReadOnly`，源文件 SHA-256 不变，port 调用次数为 0。
- 锁定、源修订变化后的旧 lease 对发现与读取均失败关闭。
- 提交后源修订未推进、读回字段不匹配、port 异常或拒绝均不发布 identity。
- 重复 credential id 的发现返回 `CorruptedSource`，不任意选择一条。
- 活动库 passkey 源码不引用 Room passkey DAO、使用统计写入、审计日志或生产签名入口（静态守卫 + 行为测试）。

## 3. 验证

已执行并通过（最终工作区，外来 IME 改动已从工作区消失）：

```text
flock /tmp/monica-gradle.lock ./gradlew compileDebugKotlin --console=plain
BUILD SUCCESSFUL

flock /tmp/monica-gradle.lock ./gradlew testDebugUnitTest --tests "takagi.ru.monica.passkey.kdx11a.*"
BUILD SUCCESSFUL；10 tests / 0 failures / 0 errors

flock /tmp/monica-gradle.lock ./gradlew testDebugUnitTest --tests "takagi.ru.monica.passkey.*"
BUILD SUCCESSFUL；17 suites / 91 tests / 0 failures / 0 errors

flock /tmp/monica-gradle.lock ./gradlew testDebugUnitTest \
  --tests "takagi.ru.monica.passkey.*" \
  --tests "takagi.ru.monica.keepass.kdx06b.*" \
  --tests "takagi.ru.monica.keepass.kdx08a.*" \
  --tests "takagi.ru.monica.keepass.kdx08b.*" \
  --tests "takagi.ru.monica.keepass.kdx10.*" \
  --tests "takagi.ru.monica.autofill_ng.kdx09.*"
BUILD SUCCESSFUL；31 suites / 206 tests / 0 failures / 0 errors

flock /tmp/monica-gradle.lock ./gradlew assembleDebug assembleDebugAndroidTest
BUILD SUCCESSFUL
产物：app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102412-05.APK
```

设备（`emulator-5554`，Android API 37，AndroidJUnitRunner，独占 flock）：

```text
adb -s emulator-5554 install -r -t <debug-apk>
adb -s emulator-5554 install -r -t <androidTest-apk>
adb -s emulator-5554 shell am instrument -w \
  -e class takagi.ru.monica.passkey.kdx11a.Kdx11aDeviceTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
OK (2 tests)
adb logcat -d -s AndroidRuntime:E  -> FATAL EXCEPTION 计数 0
```

覆盖：生产桥创建 → KDBX 字段/文件重开 → 元数据发现 → 私钥读取 → 锁定后失败关闭；外部只读库创建被拒绝且源文件字节不变。

未执行/环境说明：

- 会话期间曾检测到 4 个非本任务 IME 文件被并行修改并短暂导致模块编译失败；未回滚、未覆盖。随后这些改动从工作区消失，最终 `git status` 仅含本次 passkey/docs 文件，`compileDebugKotlin` 与上表回归重新通过。
- 未做 Release/R8、真机、真实用户库或完整落盘审计。
- 未通过真实第三方应用驱动 Credential Provider 端到端；设备测试直接调用同一生产桥/写入器。
- 未宣称 T06、T09–T11、T13 或 G1 通过。

## 4. 剩余风险与明确未覆盖

1. 签名、RP/origin/UV、请求结束撤销、只读无统计写入和系统结果发布竞争属于 KDX-11-B；当前活动库候选项点击后明确失败关闭。
2. 单库模式判定为“至少登记一个 KDBX”。已有 KDBX 的旧安装中，旧 Room passkey 不再出现在 Credential Provider；未删除、未迁移、未清空。该兼容取舍需父任务确认。
3. 活动库创建当前为独立 passkey 条目，未暴露“绑定到某个密码条目”的 UI；旧密码绑定协调器保持原样且不在新模式调用。
4. 发现会解码候选以验证私钥可导出，但不返回私钥；解码后的材料仅在调用栈内存中存在，未持久化。
5. 未验证 Android 系统进程在 Provider 服务冷启动时 `ActiveVaultRuntime` 的初始化时序；当前失败关闭（无会话即无候选）。
6. 重复 credential id、字段损坏与非导出材料均失败关闭；未做跨库/外部库的真实设备组合矩阵。

## 5. 下一检查点

- KDX-11-B：签名、RP/origin/UV、请求结束撤销、只读无统计写入与最终结果发布竞争。
- 父任务收口前需在外来 IME 改动清除/修复后重跑 `compileDebugKotlin`、KDX-11-A 测试与 tracker 指定回归，并复核 Provider 真实系统链路。
- 不得自动开始 KDX-12/13、Room schema、共享 DAO、FeatureFlags 或 Release/R8。
