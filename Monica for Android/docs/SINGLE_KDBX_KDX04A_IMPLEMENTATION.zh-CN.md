# 单 KDBX 直接解锁：KDX-04-A 正式授权最小纵向切片

状态：KDX-04-A `已完成`（模块级）；KDX-04 父任务仍为 `进行中`（04-B 未开始）。
日期：2026-10-21。
任务基线：`8bf596de461ae3f12fc27d6a79460d35c010d582`；执行时 HEAD 为 `eb927368d284a5157137d9dc1abe321bcb46fd2d`。两者不是父子提交关系，`git diff --stat 8bf596de HEAD` 仅为 3 份 KDX-03 文档（tracker 与 KDX-03-A/B 记录）；代码内容等价，本检查点未回滚、未覆盖这些文档变化。
执行前工作区：干净（`git status --short` 无输出）。

依据：[规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)、[KDX-01 基线](SINGLE_KDBX_KDX01_BASELINE.zh-CN.md)、[KDX-02-A 原型](SINGLE_KDBX_KDX02A_PROTOTYPE.zh-CN.md)、[KDX-02-B 原型](SINGLE_KDBX_KDX02B_PROTOTYPE.zh-CN.md)、[KDX-03-A](SINGLE_KDBX_KDX03A_PROTOTYPE.zh-CN.md)/[KDX-03-B](SINGLE_KDBX_KDX03B_PROTOTYPE.zh-CN.md)。

## 1. 检查点范围

本次只实现统一活动库授权的**最小正式纵向切片**：

- 显式复合凭据开库（密码、仅密钥文件、密码+密钥文件）。
- 一个活动库会话的发布与拒绝。
- 主会话租约与临时请求租约的分离。
- 锁世代、旧会话/旧租约拒绝。
- 读取/发布前二次授权。
- 旧认证旁路隔离契约与回归探针。

明确不做：KDX-04-B 的完整锁屏、后台超时、任务移除接线、跨进程撤销；正式 UI、Compose、导航；workspace/Repository/SessionManager 接入；KDBX 写入提交；数据源选型。

## 2. 生产代码

新增两个文件，均位于 `app/src/main/java/takagi/ru/monica/keepass/`：

### `ActiveVaultAccess.kt`

- `ActiveVaultCredential`：`Password`、`KeyFileOnly`、`PasswordAndKeyFile`、`Cancelled`。没有“已保存密码”“内部密钥文件副本”“pending transition”“设备兼容密钥”“developer bypass”分支。
- `ActiveVaultKeyFile`：一次性返回密钥文件字节；`null` 表示密钥文件来源不可用。
- `ActiveVaultSource`：绑定 `databaseId`、`sourceId`、`readOnly`、字节读取器和可选的源修订探针。未提供探针时使用源字节的 SHA-256，保证“源变化即旧内容失效”。
- `ActiveVaultCaller`、`ActiveVaultPurpose`、`ActiveVaultLeaseKind`、`ActiveVaultSession`、`ActiveVaultLease`。
- `ActiveVaultEntry`、`ActiveVaultMutation`、结果类型与 `ActiveVaultFailure`。
- `ActiveVaultFailure` 覆盖：`Locked`、`InvalidCredential`、`CredentialSourceUnavailable`、`SourceUnavailable`、`CorruptedSource`、`Cancelled`、`ReadOnly`、`WriteUnavailable`、`SourceChanged`、`Expired`、`CrossVaultRejected`、`WrongPurpose`、`CallerRejected`、`UnknownLease`、`RequestCompleted`、`RequestCancelled`、`RequestIdReused`、`InvalidRequest`、`EntryNotFound`。

### `ActiveVaultAccessAuthority.kt`

状态机规则：

1. `open(request)` 开始时先递增锁世代并撤销旧会话/旧租约。无论随后成功或失败，旧内容都不能继续被读取。
2. 显式材料是唯一凭据来源。取消、源缺失、密钥文件缺失、错误凭据、损坏源分别映射到不同失败；解码前后比较源修订，开库期间源变化返回 `SourceChanged`。
3. 只有解码成功且 `beforePublish` 之后世代仍一致时才发布会话；迟到开库结果返回 `Locked`。
4. 会话绑定 `sessionId`、`databaseId`、`sourceId`、源修订、只读、锁世代和过期时间。
5. `requestMainLease` 产生 `MAIN` 租约：用途固定 `HOME`，无 `requestId`。
6. `requestScopedLease` 产生 `SCOPED_REQUEST` 租约：请求 ID 非空且不可在同会话复用，用途不得为 `HOME`，调用者必填，可校验预期源修订。
7. `list`/`search`/`detail` 在构建结果前后各校验一次租约。期间发生锁定、换库、源修订变化或过期时，旧结果不发布。
8. `completeRequest`/`cancelRequest` 只接受请求租约；完成后旧租约分别返回 `RequestCompleted`/`RequestCancelled`，并保留终止结果。
9. `lock`、`onMainTaskRemoved`、`onProcessRestart` 递增世代并撤销所有会话与租约；这三个入口只提供模块级契约，系统生命周期接线留给 KDX-04-B。
10. `write` 对只读库返回 `ReadOnly`，对可写库返回 `WriteUnavailable`；本检查点不伪造提交。
11. 租约通过后仍会校验来源当前修订。外部修订变化会将会话标记为失效，后续读取和新租约返回 `SourceChanged`。
12. 全状态操作在同一把锁下完成；解码与源 IO 在锁外执行，发布时重新检查世代。

旧认证旁路隔离：

- API 不接受仅 `databaseId` 的开库；没有 `SecurityManager`、`SessionManager`、`SecondarySessionManager`、`DeveloperVerificationPolicy` 参数或调用。
- 不接受持久化旧凭据、内部密钥文件副本、pending transition、设备兼容密钥或 developer bypass。
- 测试用 `Kdx04LegacyDecoyProbe` 放入正确密码/密钥文件等诱饵并设置默认放行与 developer bypass 标志，错误显式材料仍然失败，探针读取与默认放行调用计数保持 0。

## 3. 测试与夹具

- JVM：`app/src/test/java/takagi/ru/monica/keepass/kdx04/Kdx04TestSupport.kt`、`ActiveVaultAccessAuthorityTest.kt`。
- 设备：`app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/ActiveVaultAccessAuthorityDeviceTest.kt`。
- 夹具：复用 KDX-02 的虚构 KDBX/密钥文件，复制到 `app/src/test/resources/kdx04/` 与 `app/src/androidTest/assets/kdx04/`，SHA-256 与源文件一致：
  - `password.kdbx` `e768cf62073af3616e97f641b0dfc0cee1e40e5d2f346a4df665e964f5c080a7`
  - `keyfile-only.kdbx` `85a9efd28a628c2c6d47a2f5cb0628d681e6fa66cbe50f05c803c8bbcf00848e`
  - `combined.kdbx` `cf8f4010fb6bd3689941527ce9f234786ba669fd02c46600093617de61053f78`
  - `other-registered.kdbx` `feb1c8ed2554e10bc9984f6c152d5a6d1a47fef9877aee3ed1157497b2e7b386`
  - `corrupted.kdbx` `3cde5882939458437bd28fe877f98cb4bdea0880f6b04dff18df29c2ebe6eeb7`
  - `kdx02-keyfile.xml` `c94accb2c20365e97d0277b4623833ff0bf98cf38901733de80cd27c5a6cd8b3`
  - `kdx02-wrong-keyfile.xml` `2510efcd79cbdca757b9252206d4bfeba0dc25dac8a01f955d489cf13fcb6b1a`
- 未新增 provider，未修改 `app/src/androidTest/AndroidManifest.xml`。跨进程撤销与真实进程死亡按任务允许标记为待验证（KDX-04-B）。

JVM 覆盖（19 个用例）：

- 三类显式凭据开库、列表/搜索/详情。
- 错误密码、错误密钥文件、空密码、组合凭据缺项。
- 取消、源缺失、密钥文件缺失、损坏源。
- 失败开库不发布会话并撤销旧会话。
- 旧凭据诱饵不参与授权。
- 主租约与请求租约分离；请求完成/取消/ID 复用。
- 租约与会话超时。
- 外部源修订变化、开库期间源修订变化。
- 显式锁定、主任务移除钩子、进程重启钩子的世代拒绝。
- 换库撤销旧会话且不混合内容。
- 锁定后迟到开库/读取拒绝；读取发布前源变化拒绝。
- 伪造库、来源、用途、调用者、世代、会话、租约 ID 的拒绝。
- 只读库读取成功且全部变更拒绝；可写库不伪造提交。
- 存储探针：文件集合与哈希不变，虚构明文标记不落盘。

设备覆盖（7 个用例）：在上述 Android 运行时上复测显式复合开库、失败分类、锁定/迟到读取、请求生命周期、源修订/换库、只读与不伪造提交、夹具不被修改且无侧车文件。

## 4. 验证结果

| 命令 | 退出状态 | 结果 |
| --- | --- | --- |
| `./gradlew compileDebugKotlin --console=plain` | 0 | `BUILD SUCCESSFUL`（9s；仅既有 AGP/弃用警告） |
| `./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' --console=plain` | 0 | `BUILD SUCCESSFUL`（17s）；结果 XML：`tests="19" skipped="0" failures="0" errors="0"` |
| `./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac --console=plain` | 0 | `BUILD SUCCESSFUL`（11s） |
| `./gradlew assembleDebugAndroidTest --console=plain` | 0 | `BUILD SUCCESSFUL`（15s） |
| `./gradlew assembleDebug --console=plain` | 0 | `BUILD SUCCESSFUL`（42s） |
| `adb -s emulator-5554 install -r <主 APK>` / `<androidTest APK>` | 0 | 两者均 `Success` |
| `adb -s emulator-5554 shell am instrument -w -r -e class takagi.ru.monica.keepass.kdx04.ActiveVaultAccessAuthorityDeviceTest takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner` | 0 | `OK (7 tests)`，`INSTRUMENTATION_CODE: -1`，`numtests=7` |

设备信息：`emulator-5554`，型号 `PHY110`，Android API 35，ABI `x86_64`。主 APK：`app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102112-01.APK`；测试 APK：`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`。设备测试运行于 instrumentation 进程，不涉及独立 provider 进程。

## 5. 验收映射

| 编号 | 本次结果 | 边界 |
| --- | --- | --- |
| T01 | 通过（模块级）：密码、仅密钥文件、密码+密钥文件均以显式材料建立会话 | 未接正式 UI/系统文件选择器 |
| T02 | 通过（模块级）：错误材料/取消/缺失/损坏可区分；失败不发布会话、不显示旧内容、不换库；旧凭据诱饵不参与授权 | 未验证正式页面呈现 |
| T07 | 部分通过（模块级）：锁定、任务移除钩子、进程重启钩子、换库、租约/会话过期递增或拒绝旧授权 | 锁屏、后台超时策略、真实任务移除接线属 KDX-04-B |
| T09 | 仅子集：锁定/源变化发生在开库或读取发布前时拒绝迟到结果 | 完整构建期锁定/迟到任务契约未覆盖 |
| T10 | 通过（模块级）：主租约与请求租约分离；调用者、用途、库、来源、世代绑定 | 真实 Autofill/IME 请求接入未覆盖 |
| T11 | 通过（模块级）：完成、取消、超时、锁定、换库后旧请求不能读取或发布；请求 ID 不可复用 | 真实跨进程请求撤销属 KDX-04-B |

G1 未通过，本检查点不改变该结论。

## 6. 未覆盖与遗留风险

- 跨进程撤销、真实进程死亡、独立 IME/Autofill 进程：待验证，归 KDX-04-B。
- 锁屏、系统后台超时、真实主任务移除回调接线：未实现。
- 会话/租约的持久化与恢复：未实现；当前状态仅在内存中。
- 正式数据源（SAF、ContentResolver、文件路径、密钥文件 URI）与修订探针实现：未选型。
- KDBX 写入提交、恢复、附件、Passkey、Steam、备份：未接入；可写库明确返回 `WriteUnavailable`。
- 生物识别快捷开库、内部密钥文件副本、旧状态迁移、自动备份：按首版约束未实现。
- 安全边界：`ActiveVaultSource` 的读取器和修订探针由调用方提供；正式接入时必须保证读取与修订判断来自同一受信来源，不能接受 UI 传入的“已解锁”布尔值。
- `terminalLeaseOutcomes` 与请求 ID 集合有上限/会话内清理策略；正式跨进程请求量级下需复核容量与淘汰对错误分类的影响。
- 设备验证使用 ARM64 APK 安装在 x86_64 模拟器上成功执行；未做 Release/R8 验证。
- 数据源选型仍未决定；本检查点不代表批准任何存储方案。

## 7. 下一检查点建议

由用户另行授权 **KDX-04-B**：锁定屏/后台超时/真实任务移除/锁屏状态、迟到任务与跨进程撤销契约，并在独立进程设备测试中验证。不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入。
