# 单 KDBX：KDX-06-B 密码写入、只读拒绝、失败结果与重试

状态：**KDX-06-B 已实现并完成 JVM 与模拟器验证，等待 KDX-06 父任务收口评审**。KDX-06 仍为 `进行中`；T03、T05、T13–T16 未被本切片完整覆盖，不能据此宣称通过；G1 仍**不可判定通过**。

日期：2026-10-22。分支：`no-bitwarden`。基线：`843254e2`（开始与结束前 `git status --short` 均无输出，提交前仅有本次新增/修改文件）。设备：`emulator-5556`（`sdk_gphone16k_x86_64`、API 37、Android 17、x86_64）。所有设备结论仅代表模拟器验证，不代表真机通过。

## 1. 范围与决策

### 1.1 本切片做什么

- 在 KDX-06-A 只读纵向切片之上，为密码条目接入**新增、编辑、删除、保存**：
  - 新增/编辑复用 KDX-05-B `ActiveVaultWriteIdentityService`、`ActiveVaultCreateDraft` 与提交后身份规则；
  - 生产绑定通过既有 `KeePassKdbxService.executeWriteSession`/`KdbxWriteTransaction` 写入活动 KDBX，不新建并行写入器；
  - 成功只来自 KDBX 已提交且重新解码读回一致，调用方只拿到已提交条目的界面身份。
- 只读来源显式拒绝：`ActiveVaultWriteIdentityFailure.ReadOnly`，在端口调用前返回，不静默丢弃、不循环重试。
- 失败结果分类与重试：可重试（`WriteFailed`、`SourceChanged`、`Locked`）与不可重试（`ReadOnly`、`CrossVaultRejected`、`Denied`、`InvalidRequest`、`EntryNotFound`、`AmbiguousIdentity`、`DuplicateIdentity`、`LegacyStateBlocked`、`DurableNeedsRecovery`、`VerificationFailed`）。界面只为提交前的 `WriteFailed` 提供会话内重试；重试重新申请租约、重建索引，不重用草稿中的旧身份。
- 编辑只合并标准字段（Title/UserName/Password/URL/Notes），其余自定义字段原样保留并在读回时逐项校验，因此旧 `boundNoteId` 不会被清空；本切片不读取、不展示、不迁移旧关联笔记。
- 锁定、过期、进程重启、换库、源修订变化、只读、旧状态阻断均失败关闭并清空编辑/详情内容，不发布部分结果或可用身份。
- 列表仍只消费元数据；密码、备注正文、OTP seed、钱包值不进入列表、日志、SavedState 或持久化草稿。编辑草稿只存在 ViewModel 内存，退出/锁定/成功/失败清理时丢弃。
- 旧 Room 身份（正数 id、`room:`、`local:`）、跨库身份、子项身份、缺失/歧义原生 UUID 一律拒绝；旧 Room 行、密文、密钥不删除、不清空、不迁移、不覆盖。
- 运行时只复用 KDX-04 既有显式凭据开库/解锁与租约链路；没有默认放行、设备密钥 fallback 或已解锁布尔旁路。

### 1.2 明确不做什么

- KDX-07 的首次启动、开库/创建、导航、单库首页重做与换库 UI。
- KDX-08 的 OTP、独立笔记、卡包、证件、Passkey、Steam、附件、历史、嵌入式子项等非密码内容类型。
- Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`、Bitwarden/MDBX/附近同步/KeePass 远程同步。
- 新的密码学依赖或 KDBX 内容格式变化。
- Release/R8 与真机验收；本切片只做 Debug。

### 1.3 两个实现决策

1. **提交后最小 rebase，而不是保留旧租约**：写入提交后，`ActiveVaultAccessAuthority` 以“精确匹配当前有效租约 + 磁盘修订等于已提交修订”为前提替换活动会话，并使所有旧租约失效；列表/详情必须重新申请租约。这样保存后列表/详情能刷新，又不把旧租约继续当有效授权。
2. **只写应用内自有的 KDBX**：`ActiveVaultRegisteredSource` 仅对应用自有来源设 `readOnly = false`；外部 `content://`/`file://` 来源保持只读，并在端口调用前显式拒绝。

这两个决策分别触及租约生命周期与可写范围，均按要求在实现记录中单列；KDX-06 收口评审应重点复核。

## 2. 数据流与身份

| 阶段 | 实现 |
| --- | --- |
| 写前授权 | `ActiveVaultRuntime.requestHomeLease()`；没有活动会话直接 `Locked`。 |
| 委托创建 | `ActiveVaultPasswordWriteService.create` → `ActiveVaultWriteIdentityService.createRoot`；身份只来自已提交 KDBX 的原生 UUID。 |
| 生产端口 | `KeePassKdbxActiveVaultWritePort` 使用 `executeWriteSession(databaseId, expectedRevisionToken = lease.sourceRevision)`；创建在根组写入加密 Password，更新只发送标准字段，删除为永久删除。 |
| 提交验证 | 每个操作后使进程缓存失效并从磁盘重新打开 KDBX，要求修订与提交修订一致；创建/更新校验字段与自定义字段一致，删除校验条目确实消失。 |
| 提交后会话 | `ActiveVaultRuntime.rebaseAfterCommittedWrite` 校验精确租约、锁世代、数据库、来源、面板/用途/调用方、只读位、过期与磁盘修订；仅接受 `SourceChanged` 失效，替换会话并记录全部旧租约为失效。 |
| 列表/详情刷新 | `ActiveVaultHomeReadBridge.afterCommittedWrite()` 丢弃旧读会话，立即 `sync()` 申请新租约与索引；失败则整体失败关闭。 |
| 失败结果 | 服务返回 `ActiveVaultPasswordWriteResult.Rejected(failure, retryable, cause, legacyState, detail)`，不返回身份。 |
| 界面身份 | 成功只返回 KDX-05-A `kdbx:<databaseId>:<uuid>` 派生的负数 handle；不是 Room 主键、不持久化。 |

## 3. 最小实现

新增生产文件：

- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWrite.kt`
  - 无 Android/Room/DAO/Context/持久化依赖的写契约：草稿、已提交快照、创建/更新/删除端口、结果与失败分类、写服务。
  - 写服务负责旧状态门禁、索引重建、条目类型校验、提交结果复核、提交后租约复查与 rebase 回调；rebase 失败绝不暴露身份。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWriteBridge.kt`
  - 生产端口：复用 `KeePassKdbxService`/`KdbxWriteTransaction`，提交后失效缓存并重新解码校验。
  - `ActiveVaultProductionLegacyStateSource`：只读登记行、凭据转换标记与可恢复写意图元数据；读取失败按阻断处理；不读取条目内容。
  - `ActiveVaultPasswordWriteBridge`：每次写入检查活动会话并申请新租约；成功后刷新读会话，失败后同步但不掩盖失败。

修改的生产文件：

- `ActiveVaultAccess.kt`：抽出 `ActiveVaultEntryMapper`，供授权层与提交后读回共用，避免映射分叉。
- `ActiveVaultAccessAuthority.kt`：新增 `rebaseAfterCommittedWrite`，严格限定提交后会话替换条件。
- `ActiveVaultRuntime.kt`：`@Volatile authority`、`applicationOrNull()`/`authorityOrNull()`、提交后 rebase 与失败映射。
- `ActiveVaultHomeRead.kt`：读会话租约可见；协调器新增 `currentLease()`、`afterCommittedWrite()`、`syncAfterWrite()`；桥接同步暴露。
- `ActiveVaultWriteIdentity.kt`：新增 `EntryNotFound`；集中定义 `retryable` 分类。
- `KeePassNativeManagement.kt`：`updateEntryFields` 只合并提供的标准字段，保留其他字段与历史。
- `ActiveVaultRegisteredSource.kt`：应用自有来源可写，外部来源只读。
- `ActiveVaultPasswordReadViewModel.kt`：内存写状态、草稿与代际保护；`bridgeLock` 串行化读校验与提交，避免 2 秒读复核撞上提交后会话替换而误锁。
- `ActiveVaultPasswordPane.kt`：新增/编辑/删除/确认/失败反馈界面；只读、锁定、源修订、旧状态、条目缺失、身份拒绝、写失败与恢复提示分别显示；密码默认掩码。
- `SimpleMainScreen.kt`、`PasswordTabPane.kt`、Debug 宿主 `Kdx06aHostActivity.kt`：接线新状态与回调。
- `KeePassCredentialTransitionStore.kt`：新增只查偏好键存在性的 `hasPending(databaseId)`，不解密。
- `values/strings.xml`、`values-zh-rCN/strings.xml`：中英文写界面与失败文案。

未修改：Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`、主 Manifest 入口、Gradle、既有测试断言。新增的提交后 rebase 是本切片对授权层的最小扩展，未改变正常读/写前校验规则。

## 4. 目标测试与结果

### 4.1 JVM（虚构 KDBX 夹具）

```bash
./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx06b.*' --console=plain
# BUILD SUCCESSFUL；24 个用例，failures=0 errors=0 skipped=0
```

- `ActiveVaultPasswordWriteServiceTest`（20）：创建并 rebase 列表/详情；更新保留旧自定义字段（含 `boundNoteId` 夹具）并 rebase；删除后无可用身份；只读在端口前拒绝且源不变；锁定/过期/外部修订在端口前拒绝；凭据转换未完成与未完成恢复阻断；旧状态快照不一致失败关闭；旧/畸形/跨库/子项身份拒绝；缺失条目；歧义 UUID；陈旧提交修订；重复提交 UUID；已提交但不可读需要恢复；瞬时失败保留重试且不重用身份；提交后 rebase 失败不返回身份；删除未生效不报告成功；失败分类符合重试契约。
- `ActiveVaultPasswordWriteIsolationTest`（4）：旧 Room 风格文件、偏好与投影在成功/失败写入前后不变，虚构明文不落盘；失败写入不改变源；写服务源码无 Room/DAO/偏好/DataStore/文件写入依赖；生产桥接是唯一 Android 侧绑定。

回归：

```bash
./gradlew :app:testDebugUnitTest \
  --tests 'takagi.ru.monica.keepass.kdx04*' \
  --tests 'takagi.ru.monica.keepass.kdx05a.*' \
  --tests 'takagi.ru.monica.keepass.kdx05b.*' \
  --tests 'takagi.ru.monica.keepass.kdx06a.*' --console=plain
# BUILD SUCCESSFUL；125 个用例，failures=0 errors=0 skipped=0
```

构建：

```bash
./gradlew :app:compileDebugKotlin :app:assembleDebug :app:assembleDebugAndroidTest --console=plain
# BUILD SUCCESSFUL
```

### 4.2 模拟器（Debug-only 宿主）

```bash
adb -s emulator-5556 install -r -t app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102212-16.APK
adb -s emulator-5556 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5556 shell am instrument -w \
  -e class takagi.ru.monica.keepass.kdx06b.Kdx06bDeviceTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
# 连续两次：OK (5 tests)
```

5 个用例：

1. `createEditDeleteRoundTripsThroughTheCommittedKdbx`：Compose 新增/编辑/删除，随后用真实编解码器重新打开源文件，校验新增字段、编辑字段、删除消失。
2. `readOnlyVaultShowsAnExplicitRejectionAndLeavesTheFileUnchanged`：外部只读 KDBX 新增时显示明确只读失败，源文件字节不变，条目不存在。
3. `sourceRevisionChangeRejectsTheWriteAndClearsTheSurface`：外部追加字节后直接经桥接创建被 `SourceChanged` 拒绝，界面锁定且不再显示旧列表。
4. `lockClearsTheEditorAndRejectsTheWriteBridge`：编辑中锁定后编辑器消失、草稿秘密不残留，桥接返回 `Locked`。
5. `pendingCredentialTransitionBlocksTheWrite`：凭据转换标记存在时写入被 `LegacyStateBlocked` 阻断，源文件无新条目。

设备证据（`/sdcard/Android/data/takagi.ru.monica/files/kdx06b/kdx06b/`，已拉取至 `/tmp/kdx06b-evidence/kdx06b/`）：

- `create-detail-semantics.txt` / `create-detail.png`、`edit-detail-semantics.txt` / `edit-detail.png`、`delete-list-semantics.txt` / `delete-list.png`
- `read-only-feedback-semantics.txt` / `read-only-feedback.png`
- `revision-locked-semantics.txt` / `revision-locked.png`、`lock-cleared-semantics.txt` / `lock-cleared.png`

证据检查：

- 列表语义与截图中没有密码/备注正文；详情仅显示标题、用户名、URL、备注与掩码密码。
- 读锁定、源修订锁定与显式锁定后的语义中不再出现旧标题或草稿秘密。
- `read-only-feedback.png` 显示“Save failed / This database is read-only. Nothing was written. / ReadOnly”。
- `logcat -s AndroidRuntime` 无 `FATAL EXCEPTION`。

APK：

- `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102212-16.APK`
- SHA-256 `99991209953f9ff09ba48af0cea696191a24bfbac9f866483215dcaf2e49827b`

## 5. 失败分类与重试语义

| 失败 | 可重试 | 界面行为 |
| --- | --- | --- |
| `WriteFailed` | 是（仅提交前） | 保留草稿并显示“重试”；重试重新申请租约、重建索引，不重用旧身份。 |
| `SourceChanged` | 是（重新开库后） | 清空编辑/详情并使会话失败关闭；不原地循环重试。 |
| `Locked` | 是（重新开库后） | 清空编辑/详情与列表，显示锁定页。 |
| `ReadOnly` | 否 | 明确显示只读失败，源文件不变。 |
| `LegacyStateBlocked` / `DurableNeedsRecovery` | 否 | 显示旧状态或恢复提示，不写源。 |
| `InvalidRequest` / `EntryNotFound` / `Denied` | 否 | 显示请求无效/条目缺失/无写入能力。 |
| `AmbiguousIdentity` / `DuplicateIdentity` / `CrossVaultRejected` | 否 | 显示身份拒绝，不发布任何身份。 |
| `VerificationFailed` | 否 | 提交后复核或 rebase 失败，显示恢复/校验失败，绝不返回地址。 |

## 6. 未覆盖项与剩余风险

- **租约语义扩展需评审**：`rebaseAfterCommittedWrite` 是授权层的新行为，虽限定精确租约、锁世代、只读位、磁盘修订与 `SourceChanged`，仍需在 KDX-06 收口中复核其不可被滥用为“提交后维持旧授权”的旁路。
- 可写范围目前仅应用自有来源；外部导入/URI 来源保持只读。正式换库与来源迁移属于 KDX-07。
- 未覆盖分类、收藏/归档等保留操作、自定义字段类型/保护位、历史、附件、嵌入式子项与非密码内容（KDX-08/11/12）。
- 编辑草稿只在 ViewModel 内存；未做进程内真实内存转储、WAL/SHM、偏好、日志、缓存与附件的完整落盘审计（KDX-17）。
- 未覆盖进程死亡/主任务移除发生在提交窗口内的真实故障注入；JVM 用例覆盖了 `DurableNeedsRecovery`、陈旧修订、重复/歧义 UUID 与提交后不可读，但真实 KDBX 原子替换与系统回收组合仍属 KDX-16。
- 未覆盖 Release/R8、签名、真实设备与真机生物识别；未使用真实用户密码、密钥文件、token 或真实 KDBX。
- 2 秒一次的读复核仍会重新校验源修订；本次仅以 `bridgeLock` 消除与提交窗口的竞态，未做前台节流或轻量修订探针。

## 7. 规格与 G1 状态

- T03（新增/编辑/删除/保存的成功来自 KDBX 且可重新打开验证）、T05（只读显式拒绝）在本切片有 JVM 与模拟器证据，但**未覆盖全部入口与内容类型**，不能宣称整体通过。
- T13–T16（历史、附件、恢复、凭据变更、完整故障注入）未在本切片覆盖。
- G1 条件“活动内容不经原持久化投影泄露”仍**不可判定通过**：本切片增加了写入路径的隔离探针与设备证据，但完整内容类型、旧状态生产适配器、真实应用数据库/日志/缓存审计、Release/R8 与真机仍缺失。
- 因此 KDX-06 保持 `进行中`；只有完成父任务收口评审后，才可由用户确认改为 `已完成`。

## 8. 工作区与提交

- 新增：`ActiveVaultPasswordWrite.kt`、`ActiveVaultPasswordWriteBridge.kt`；`app/src/test/java/takagi/ru/monica/keepass/kdx06b/`（3 个文件）、`app/src/androidTest/.../kdx06b/Kdx06bDeviceTest.kt`；本文件。
- 修改：`ActiveVaultAccess.kt`、`ActiveVaultAccessAuthority.kt`、`ActiveVaultRuntime.kt`、`ActiveVaultHomeRead.kt`、`ActiveVaultWriteIdentity.kt`、`KeePassNativeManagement.kt`、`ActiveVaultRegisteredSource.kt`、`ActiveVaultPasswordReadViewModel.kt`、`ActiveVaultPasswordPane.kt`、`SimpleMainScreen.kt`、`PasswordTabPane.kt`、Debug 宿主、`KeePassCredentialTransitionStore.kt`、中英文字符串、tracker。
- 未修改：Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`、主 Manifest 入口、Gradle、既有测试断言。
- 提交：`5107d9e0` `feat(keepass): 实现活动库密码写入、只读拒绝与失败重试`；本文件与 tracker 使用 `docs(keepass): ...` 本地提交；均未推送。
- 全部测试夹具为虚构 KDBX 与测试口令；设备证据不包含真实用户秘密。
