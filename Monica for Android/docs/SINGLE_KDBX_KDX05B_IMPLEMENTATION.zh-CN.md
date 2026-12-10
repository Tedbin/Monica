# 单 KDBX：KDX-05-B 写入身份、关系映射与旧状态隔离最小切片

状态：**KDX-05-B 已完成模块级实现与目标单测（21 个 JVM 用例）**。未接入生产运行时、Repository、UI 或真实 Room/偏好/恢复适配器；KDX-05 父任务暂保持 `待验证`，G1 仍**不可判定通过**。

日期：2026-10-22。分支：`no-bitwarden`。基线：`66e2dd2f`（KDX-05-A 已完成并提交）。开始与结束时 `git status --short` 均无输出（提交前仅有本次新增文件）。设备：本切片没有运行时接线，未安装、未驱动、未截图、未抓取 logcat；`emulator-5556` 可用不代表本切片有设备行为证据。

## 1. 范围

本切片只完成 KDX-05 的 B 部分：

- 为活动 KDBX 的新建内容建立写入身份规则与发布门闩；
- 确定父条目、子项与嵌入式内容的确定性身份关系；
- 识别旧 Room 行/旧密文/旧本地条目/pending transition/未完成恢复，并提供预览或阻断路径；
- 复用 KDX-05-A 的 `ActiveVaultContentReader`/`ActiveVaultContentIndex` 与 KDX-04 的 `ActiveVaultAccessAuthority`。

明确不在本切片内：密码列表、详情、编辑等 KDX-06 UI/CRUD；正式 UI/Repository 接线；Room schema/版本、共享 DAO、`FeatureFlags`、锁定/租约/授权语义；Bitwarden/MDBX/附近同步/KeePass 远程同步；旧数据删除、清空、自动迁移或密钥覆盖；新的密码学依赖或 KDBX 内容格式。新增写入只覆盖普通密码与独立笔记两类根条目；子项写入、附件、TOTP sidecar、Passkey、Steam 与卡包投影仍归 KDX-08/12/13。

## 2. 决策记录

### 2.1 写入身份规则

| 项目 | 决策 |
| --- | --- |
| 权威身份 | 活动 KDBX 条目的原生 `Entry.uuid`，规范化为小写 UUID 字符串；界面 key 为 `kdbx:<databaseId>:<nativeUuid>`。 |
| 调用方输入 | `ActiveVaultCreateDraft` **没有** id、Room 主键、原生 UUID 或子项 key 字段。调用方不能指定或预分配身份。 |
| 提交端口 | `ActiveVaultKdbxCreatePort` 只能在活动 KDBX 源上提交，并在提交后返回 `databaseId`、从已提交产物读回的 `nativeUuid` 与新的 `sourceRevision`。 |
| 发布时机 | 只有端口返回 `Committed`，且数据库一致、UUID 可解析、无 `subKey`、不与提交前索引重复、修订非空且不同于提交前修订、提交后租约未被锁定/过期/替换时，才返回 `Published`。 |
| 发布后 | 旧租约因源修订变化而 `SourceChanged`；调用方必须重新开库才能读取新内容。服务不把旧索引当作新身份。 |
| 不写 Room | 本模块没有 Room/DAO/Context/偏好/文件写入依赖；失败和成功都不会创建本地业务行。 |
| 跨库 | 端口返回的 `databaseId` 与租约不一致、或关系 key 属于其他库，返回 `CrossVaultRejected`。 |
| 重复/歧义 | 返回的 UUID 已存在于提交前索引 → `DuplicateIdentity`；源内重复 UUID/非法 UUID 使索引构建失败 → `AmbiguousIdentity`；提交后租约被锁定/过期/替换 → `Locked` 且不发布。 |

### 2.2 父条目/子项/嵌入式内容关系映射

| 项目 | 决策 |
| --- | --- |
| 根条目 | 拥有自己的 KDBX `Entry.uuid`，身份为 `kdbx:<databaseId>:<nativeUuid>`。 |
| 子项/嵌入式内容 | 没有独立 KDBX 条目 UUID；身份为父条目身份 + `#hex("<namespace>:<localKey>")`。 |
| 当前命名空间 | `embedded-note`（字段 `monica.content.wallet.note`）与 `embedded-wallet`（字段 `monica.content.wallet.<kind>`）。 |
| 当前 local key | `note`、`bank_card`、`document`、`address`；必须匹配 `[a-z0-9][a-z0-9._-]{0,63}`。 |
| 父条目要求 | 解析子项时父条目必须存在于活动索引中；子项 key 不得嵌套（父 key 不能自带 `subKey`）。 |
| 缺失子项 | 父条目字段中没有对应嵌入式槽位时返回 `EntryNotFound`，**不回退**到父条目或旧 Room 行。 |
| 旧身份 | 数字 Room id、`room:`/`local:` 别名、非 UUID 字符串、未知命名空间、缺少分隔符、空 local key、空格/大写 local key 全部拒绝。 |
| 重复关系 | 同一父条目的同一嵌入式槽位只有一个确定性 key；源内重复父 UUID 使索引失败关闭，不静默去重。 |
| 持久化 | 不新增关系表。身份每次从 KDBX 原值重算；关系不写入 Room。 |
| 其他子项 | 附件、TOTP sidecar、Passkey 等保留各自 KDX 所有者，本切片不猜测其 key。 |
| 子项写入 | 本切片只创建根条目；嵌入式子项写入属于 KDX-08，不在本切片伪装为已支持。 |

### 2.3 旧状态识别与拒绝/预览路径

`ActiveVaultLegacyStateSnapshot` 只含元数据计数/布尔量，不含行内容、密文、凭据或恢复载荷。

| 旧状态 | 处理 | 行为 |
| --- | --- | --- |
| 旧 Room 业务行 | `PREVIEW_ONLY` | 只提供类型/数量预览入口信号；新写入路径不读取、不修改、不删除。 |
| 旧 Room 密文行 | `PREVIEW_ONLY` | 明确识别但不解密、不迁移、不覆盖。 |
| 旧本地条目 | `PREVIEW_ONLY` | 不作为可编辑本地库；保留给受限导出/迁移入口。 |
| 旧登记凭据 | `IGNORED` | 新路径不使用 `encryptedPassword`/内部密钥文件副本；登记行本身保留。 |
| pending credential transition | `BLOCKING` | 阻断新写入，直到显式解决；不读取、不清除、不重放。 |
| 未完成写入恢复 | `BLOCKING` | 阻断新写入；不自动回放、不删除恢复材料。 |
| 快照不可读/数据库不匹配 | `BLOCKING` | 失败关闭，返回 `LegacyStateBlocked`。 |

旧状态源是只读接口 `ActiveVaultLegacyStateSource`；本切片没有删除、清空、迁移或密钥写入方法。生产 Room/偏好/恢复适配器尚未接线：本切片用注入的只读快照验证合同，真实适配器必须在 KDX-06/17 接线前单独评审，以免在未确认旧表/旧键语义时读写旧数据。

### 2.4 失败与回滚语义

| 场景 | KDBX 源 | 已发布身份 | 旧状态/本地业务行 |
| --- | --- | --- | --- |
| 锁定、过期、进程重启、主任务移除（提交前） | 不变 | 无 | 不变 |
| 外部源修订冲突 | 不变 | 无 | 不变 |
| 端口拒绝提交或抛出异常 | 按端口合同不变 | 无 | 不变 |
| 端口返回 `DurableNeedsRecovery` | 可能已变 | **无**（需恢复/重读） | 不变 |
| 提交成功后发生锁定/重启/任务移除 | 可能已变 | **无** | 不变 |
| 重复/歧义/跨库身份 | 按端口合同 | 无 | 不变 |
| 干净提交 | 已变 | 发布原生 UUID 身份 | 不变 |

提交前的失败不触碰源；提交后的失败不承诺撤回已持久化源，但**绝不**在失败或恢复未完成时发布可寻址身份。服务不删除候选文件、不重放恢复、不覆盖旧密钥；恢复与凭据变更仍归 KDX-16。

## 3. 最小实现

新增生产文件：

- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultWriteIdentity.kt`
  - `ActiveVaultChildKind` / `ActiveVaultRelation` / `ActiveVaultRelationMapping`：根/子项确定性映射与拒绝规则。
  - `ActiveVaultRelationResolver`：经 `ActiveVaultAccessAuthority.list` + KDX-05-A 索引构建器解析根/子项；缺失子项不回退父条目。
  - `ActiveVaultLegacyStateKind` / `Handling` / `Snapshot` / `Source` / `Report` / `Inspector`：只读旧状态识别、预览与阻断。
  - `ActiveVaultWritableKind` / `ActiveVaultCreateDraft` / `ActiveVaultCreateCommit` / `ActiveVaultKdbxCreatePort`：无调用方身份的写入合同。
  - `ActiveVaultWriteIdentityService`：授权预检 → 旧状态门闩 → KDX-05-A 索引 → KDBX 提交 → 提交后租约复查 → 身份发布。

未修改：`ActiveVaultAccessAuthority.kt`、`ActiveVaultContentReadModel.kt`、锁定/租约/授权语义、Room schema/版本、共享 DAO、`FeatureFlags`、Manifest、Gradle、生产 UI/Repository、既有测试断言。未新增密码学依赖，未改变 KDBX 内容格式。

## 4. 目标测试与证据

新增测试：

- `app/src/test/java/takagi/ru/monica/keepass/kdx05b/Kdx05bFixture.kt`
  - 复用 KDX-05-A 的运行时虚构 KDBX（密码、独立笔记、TOTP）。
  - 测试专用 KDBX 创建端口使用真实 kotpass 编解码与 fsync + 原子替换；不触碰 Room/偏好/旧文件。
  - 测试专用只读旧状态源，没有变更方法。
- `app/src/test/java/takagi/ru/monica/keepass/kdx05b/ActiveVaultWriteIdentityTest.kt`：18 个用例。
- `app/src/test/java/takagi/ru/monica/keepass/kdx05b/ActiveVaultWriteProjectionIsolationTest.kt`：3 个用例。

覆盖：

1. 普通密码创建：发布 `kdbx:<db>:<uuid>`，重开 KDBX 后同一 key 仍可读取密码/用户名/URL；身份来自提交产物 UUID，不来自 Room id。
2. 独立笔记创建：发布身份，重开后类型为 `NOTE`，正文可读；身份与原生 UUID 一致。
3. 锁定、进程重启：提交前被拒，端口零调用，源不变。
4. 外部源修订冲突：提交前被拒，端口零调用，源不再被修改。
5. 端口拒绝/异常：不发布身份，源与旧状态不变，零提交。
6. `DurableNeedsRecovery`：源可能已变，调用方无身份；旧租约 `SourceChanged`；重开后可按 UUID 找回条目，但这不是已发布成功。
7. 提交后锁定/进程重启/主任务移除：KDBX 提交已发生，但身份不发布。
8. 重复 UUID、源内重复 UUID 导致的歧义、跨库返回：分别拒绝，不发布。
9. pending transition 与未完成恢复：`LegacyStateBlocked`，端口零调用，旧状态快照不变。
10. 旧 Room 行/旧密文/旧本地条目：预览可用但不阻断 KDBX 写入；旧状态快照保持不变。
11. 旧状态不可读/数据库不匹配：失败关闭，不提交。
12. 关系映射：根/子项确定性、重复计算一致；旧 id、未知命名空间、嵌套/空/大写/空格 local key 被拒；缺失子项不回退父条目；跨库子项 `CrossVaultRejected`。
13. 落盘/投影探针：临时目录预置旧 Room 风格明文文件、SharedPreferences 风格文件与旧投影 JSON；两次成功写入后文件集合不变、旧文件哈希不变、所有文件不含新密码/用户名/备注/笔记正文明文。
14. 失败/未完成写入探针：不新增文件、旧 Room 文件不变、无已发布身份；`DurableNeedsRecovery` 只允许活动 KDBX 自身变化。
15. 源码守卫：`ActiveVaultWriteIdentity.kt` 不依赖 Room/DAO/`PasswordEntry`/`SecureItem`/`LocalKeePassDatabase`/偏好/DataStore/文件写入/`ContentResolver`/删除/清空；只依赖授权、读模型与写入端口。

验证命令与结果：

```bash
./gradlew :app:compileDebugUnitTestKotlin --console=plain
# BUILD SUCCESSFUL in 9s；退出 0

./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx05b.*' --console=plain
# BUILD SUCCESSFUL in 12s；退出 0
# ActiveVaultWriteIdentityTest tests=17；ActiveVaultWriteProjectionIsolationTest tests=3
# failures=0 errors=0 skipped=0

./gradlew :app:testDebugUnitTest \
  --tests 'takagi.ru.monica.keepass.kdx05a.*' \
  --tests 'takagi.ru.monica.keepass.kdx05b.*' --console=plain
# BUILD SUCCESSFUL in 10s；退出 0
# KDX-05-A 9 + KDX-05-B 21 = 30 个用例；failures=0 errors=0 skipped=0

./gradlew :app:assembleDebug --console=plain
# BUILD SUCCESSFUL（首次 36s，最终增量 8s）；退出 0
```

首次测试编译失败是测试侧问题（抽象 `KeePassDatabase` 上调用 `copy`、一个 `runBlocking` 测试返回非 `Unit`、源码守卫把 `legacyRoom...` 标识符中的 "Room" 误判）。修正测试与守卫后通过；未放宽任何断言，也未修改生产授权/锁定语义。

证据路径：

- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx05b.ActiveVaultWriteIdentityTest.xml`
- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx05b.ActiveVaultWriteProjectionIsolationTest.xml`
- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx05a.ActiveVaultContentReadModelTest.xml`
- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx05a.ActiveVaultContentProjectionIsolationTest.xml`
- `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102212-10.APK`
  - SHA-256 `46234b69b3a8ba5aeb262419a7bb71f02c7e847e5c2976fe4076276644a3e808`

## 5. 落盘/投影探针

探测范围与结果：

- 临时目录内的旧 Room 风格 `monica.db`、`shared_prefs/monica_preferences.xml`、`legacy-room/projection.json` 在两次成功写入前后集合与 SHA-256 完全一致。
- 活动 KDBX 是唯一变化的文件；没有生成新的投影文件、恢复文件、明文缓存或事务日志。
- 新密码、用户名、备注、独立笔记正文在所有磁盘文件中都不以明文出现；KDBX 仍保持加密格式。
- 失败（端口拒绝）不改变任何文件；`DurableNeedsRecovery` 只改变活动 KDBX 自身，旧文件不变，且调用方没有身份。
- 生产写入身份模块的源码守卫确认没有 Room/DAO/偏好/DataStore/文件写入/删除/清空依赖。

该探针是模块级、虚构夹具证据；不能替代真实应用进程中的 Room/WAL/SHM、偏好、日志、缓存、附件与临时文件审计。

## 6. 设备验证状态

本切片**没有运行时接线**：`ActiveVaultWriteIdentityService` 未被 Activity、ViewModel、Repository、Worker、IME 或任何生产入口调用。按任务书“如实现涉及运行时接线”的条件，本切片不执行 emulator-5556 安装/启动/驱动/截图/uiautomator/logcat。

`emulator-5556` 当前可用，但本切片未使用；`assembleDebug` 成功只证明 Debug 产物可构建，不构成设备行为验收，也不表述为真机通过。

## 7. G1 条件证据状态

G1 条件“活动内容不经原持久化投影泄露”：

- **新增模块级证据**：新写入路径不依赖 Room/旧投影；成功与失败都不会创建本地业务行；身份只来自已提交 KDBX 的原生 UUID；旧文件与旧状态在探针中保持不变；锁定/重启/修订冲突/恢复未完成都不发布身份。
- **仍不足以判定通过**：没有接入真实应用运行时；未审计真实应用数据库/WAL/SHM、偏好、日志、缓存、附件与临时文件；未覆盖全部内容类型（子项写入、附件、Passkey、Steam）；KDX-16 的正式提交/恢复与凭据变更未接入；未做 Release/R8 与设备验收；旧状态生产适配器未接线。
- 因此 **G1 仍不可判定通过**。本切片结果不得用于把 G1、KDX-05 或 KDX-06 标记为通过。

## 8. 剩余风险

- 旧状态识别目前是只读合同 + 注入快照；真实 Room/偏好/恢复适配器尚未实现。在确认旧表/旧键/恢复语义前不应直接接线。
- 写入端口合同要求“只提交活动源、返回提交产物 UUID/修订、提交失败不改源”。服务能拒绝不合规结果，但无法撤回端口已经持久化的源；这属于 KDX-03/16 的恢复边界。
- 提交后租约复查把 `SourceChanged` 视为本次提交的预期结果；若端口在基修订检查与原子替换之间发生外部修改，需要 KDX-03/16 的提交协议处理。
- 子项写入、卡包/地址投影、附件、TOTP sidecar、Passkey、Steam 与全部内容类型未实现。
- JVM 字符串与内存条目不做物理擦除承诺。
- 未使用真实用户密码、密钥文件、私钥、token 或真实 KDBX 内容；全部为虚构夹具。

## 9. 下一检查点

本切片结束。下一步只能由用户另行授权：KDX-05 收口评审、KDX-05 旧状态生产适配器评审，或 KDX-06。不得自动开始 KDX-06、正式 UI/业务接入、Room schema/共享 DAO 修改或 FeatureFlags/安全边界调整。

## 10. 工作区与提交

- 新增：`ActiveVaultWriteIdentity.kt`；`kdx05b` 下 2 个测试文件与 1 个夹具；本文件。
- 修改：`docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md`。
- 未修改：`ActiveVaultAccessAuthority.kt`、`ActiveVaultContentReadModel.kt`、锁定/租约/授权语义、Room schema/版本、共享 DAO、`FeatureFlags`、Manifest、Gradle、生产 UI/Repository 或应用数据。
- 提交：`feat(keepass): ...` 与 `docs(keepass): ...` 本地提交；未推送。
