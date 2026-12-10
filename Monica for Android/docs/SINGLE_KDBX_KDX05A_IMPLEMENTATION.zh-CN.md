# 单 KDBX：KDX-05-A 全内容数据源与最小读模型/索引

状态：**KDX-05-A 已完成（模块级读模型/索引与目标单测）**。未接入生产运行时、UI、Repository 或写入路径；KDX-05 父任务保持 `进行中`，KDX-05-B 未开始。G1 的“活动内容不经原持久化投影泄露”取得模块级证据，但仍**不可判定通过**。

日期：2026-10-22。基线：`no-bitwarden` / `c219c3f9`。开始与结束时 `git status --short` 均无输出（提交前仅有本次新增文件）。设备：本切片未做设备运行时验收，原因见 §5。

## 1. 数据源决策记录

### 1.1 唯一活动内容读取来源

| 项目 | 决策 |
| --- | --- |
| 活动内容来源 | 已打开的活动 KDBX 在 **`ActiveVaultAccessAuthority` 会话内解码出的内存条目**。读取链为 `ActiveVaultContentReader → ActiveVaultAccessAuthority.list/detail/leaseStatus`。 |
| 开库输入 | 显式复合凭据（密码 / 密钥文件 / 组合）由 `ActiveVaultAccessAuthority.open` 本次使用；不使用 `encryptedPassword`、内部密钥文件副本、pending transition、设备兼容密钥或 developer bypass。 |
| 文件定位 | `ActiveVaultRegisteredDatabases` 可从 Room 的 `LocalKeePassDatabase` **登记行**取得本地文件路径/URI。登记只用于定位源文件，不提供条目内容，也不等同于授权。 |
| 禁止来源 | Room 密码/安全条目明文行、旧本地分类、旧 `keepassDatabaseId` 投影、其他已登记库、缓存/备用明文文件。 |
| 不写入 | 本切片只有读取 API；没有新增、修改、删除、导入、自动保存或任何持久化写入入口。 |

结论：**活动内容只从当前活动 KDBX 读取**；Room 可继续承担数据库登记、URI/权限与应用元数据，但在本读模型中不参与条目内容。

### 1.2 活动库范围

- 一次只允许一个活动会话；索引绑定 `sessionId + leaseId + databaseId + sourceId + sourceRevision + lockGeneration`。
- 不允许把多个登记库聚合为一个列表；换库、重新开库、锁定、超时、进程重启或源修订变化都会使旧索引不可用。
- 索引快照与租约同时使用：只持有快照而没有当前有效租约时，`list/detail` 返回失败，不会从快照恢复秘密。
- `snapshot()` 只接受 `ActiveVaultAccessAuthority.list` 返回的当前会话条目，并再次校验源修订。

### 1.3 原生 UUID 与界面身份映射

| 概念 | 规则 |
| --- | --- |
| 原生身份 | KDBX `Entry.uuid`，规范化为小写 UUID 字符串；这是新读路径唯一的内容主键。 |
| 数据库范围 | 身份必须同时包含活动 `databaseId`，避免不同库中的同名/同 UUID 条目混用。 |
| 界面 key | `kdbx:<databaseId>:<nativeUuid>`；子项预留 `#<hex(subKey)>`。该 key 可重算、不可持久化为新 Room 主键。 |
| 子项 | `subKey` 为嵌入式内容（如内嵌卡包字段）预留；KDX-05-A **不投影**子项，详情请求返回 `EntryNotFound`，不会回退父条目或旧行。 |
| 旧身份拒绝 | 数字 Room id（如 `42`）、`room:`/`local:` 别名、非 UUID 字符串都无法解析为原生身份，统一拒绝。 |
| 重复 UUID | 同一活动库内出现重复原生 UUID 时整个索引构建失败（`CorruptedSource`），不做静默去重。 |
| 跨库 key | key 的 `databaseId` 与当前索引/租约不一致时返回 `CrossVaultRejected`。 |

### 1.4 旧 Room 投影隔离与拒绝路径

| 场景 | 行为 |
| --- | --- |
| 旧 Room 行 id / `room:` alias | `ActiveVaultContentId.parse` 拒绝 → `EntryNotFound`。 |
| 其他活动库的 key | `CrossVaultRejected`。 |
| 锁定后的旧快照/旧租约 | `Locked`。 |
| 重新开库后的旧快照 | 旧租约 `Locked`；旧快照配新租约 `SourceChanged`。 |
| 源文件修订变化 | `SourceChanged`，不返回旧快照内容。 |
| 嵌入式子项 key | `EntryNotFound`，不回退父条目。 |
| Room 内容依赖 | `ActiveVaultContentReadModel.kt` 不导入 Room/DAO、`Context`、`SharedPreferences`、`DataStore`、文件写入或附件 API；仅依赖 `ActiveVaultAccessAuthority`。 |

本切片**不删除、不清空、不迁移**任何旧 Room 行、旧密钥或旧投影；旧数据隔离和写入身份属于 KDX-05-B。

### 1.5 内容类型与分类

索引支持 `PASSWORD`、`TOTP`、`NOTE`、`BANK_CARD`、`DOCUMENT`、`BILLING_ADDRESS`、`PAYMENT_ACCOUNT`、`PASSKEY`、`UNKNOWN`。

- 优先读取 `MonicaItemType`；`PASSWORD`/空标记走回退规则。
- 回退顺序：passkey 字段 → 有密码或 URL → 有 OTP 材料 → 有用户名 → `UNKNOWN`。
- `TOTP` 与带 OTP sidecar 的密码条目提供 `otpAvailable` 元数据；HOTP 不标记可用。
- 索引行只含标题、次要标题、分组路径、类型、收藏位、字段名与 `otpAvailable`；**不含密码、笔记正文、OTP secret、卡号/CVV 等值**。
- 搜索只匹配索引元数据；笔记正文等内容不在索引中，不能从保留的元数据快照中搜出。
- 嵌入式卡包/地址子项、附件、Passkey 密钥材料、Steam 内容不在 A 切片投影范围；其中嵌入式子项的后续投影归 KDX-08，关系与写入身份归 KDX-05-B。

## 2. 最小实现

新增生产文件：

- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadModel.kt`
  - `ActiveVaultContentKind`：内容类型。
  - `ActiveVaultContentId`：原生 UUID + 数据库范围 + 可选子项 key 的编解码与拒绝规则。
  - `ActiveVaultContentIndexRow`：无秘密的索引行与元数据搜索。
  - `ActiveVaultContentIndex`：绑定会话/租约/修订/锁世代的不可变快照。
  - `ActiveVaultContentIndexBuilder`：分类、去重失败、跨库拒绝、稳定排序。
  - `ActiveVaultContentReader`：`snapshot/list/detail`；每次读取都经过 authority 校验，索引本身不是 bearer token。

未修改：Room schema/版本、共享 DAO、`FeatureFlags`、锁定/租约/授权语义、Manifest、Gradle、既有测试断言、既有 UI/Repository/运行时接线。

## 3. 目标测试与证据

新增测试：

- `app/src/test/java/takagi/ru/monica/keepass/kdx05a/Kdx05aFixture.kt`：运行时生成的虚构 KDBX（密码、独立笔记、TOTP、另一个库）；不使用真实用户秘密或提交二进制 KDBX。
- `app/src/test/java/takagi/ru/monica/keepass/kdx05a/ActiveVaultContentReadModelTest.kt`：7 个用例。
- `app/src/test/java/takagi/ru/monica/keepass/kdx05a/ActiveVaultContentProjectionIsolationTest.kt`：2 个用例（落盘/投影探针与源码依赖守卫）。

覆盖：

1. 密码、独立笔记、TOTP 只来自活动 KDBX；元数据不含密码、笔记正文或 OTP seed；详情在有效租约下返回正确内容。
2. 锁库后旧快照的 `snapshot/list/detail` 全部失败关闭（`Locked`）。
3. 重新开库后旧快照与旧租约 `Locked`；旧快照配新租约 `SourceChanged`；新快照可用。
4. 旧快照不能用于另一个活动库（`CrossVaultRejected`）。
5. 数字/`room:`/`local:`/非 UUID/嵌入子项身份被拒绝；UUID 大小写规范化。
6. 重复原生 UUID、非法 UUID、跨库条目使索引构建失败关闭。
7. 源修订变化使快照与详情 `SourceChanged`。
8. 落盘探针：临时目录内预置旧 Room 风格明文文件与 SharedPreferences 风格文件；读取前后文件集合与 SHA-256 完全一致；磁盘与索引元数据中未出现密码、用户名、备注、笔记正文或 OTP seed；旧 Room/偏好哨兵未进入索引。
9. 源码守卫：生产读模型不含 Room/DAO/`Context`/偏好/DataStore/文件写入/`ContentResolver` 依赖，只依赖 `ActiveVaultAccessAuthority`。

验证命令与结果：

```bash
./gradlew :app:compileDebugKotlin :app:compileDebugUnitTestKotlin --console=plain
# BUILD SUCCESSFUL in 33s；退出 0

./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx05a.*' --console=plain
# BUILD SUCCESSFUL in 11s；退出 0
# XML：ActiveVaultContentReadModelTest tests=7；ActiveVaultContentProjectionIsolationTest tests=2
# failures=0 errors=0 skipped=0

./gradlew :app:assembleDebug --console=plain
# BUILD SUCCESSFUL in 36s；退出 0
```

证据路径：

- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx05a.ActiveVaultContentReadModelTest.xml`
- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx05a.ActiveVaultContentProjectionIsolationTest.xml`
- `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102212-08.APK`
  - SHA-256 `3bc783f247d68e8bd0c29414d767a16c0e955c8ab39b68eaf9295eb411247b8c`

首次运行有 1 个用例失败：仅含用户名与 OTP 材料的条目被回退规则判为 `PASSWORD`。修正回退优先级（密码/URL 优先于 OTP，OTP 优先于仅用户名）后重跑通过；未放宽任何断言。

## 4. 与既有实现的边界

- 复用 KDX-04 `ActiveVaultAccessAuthority` 的开库、会话、租约、锁定与源修订校验；未修改其语义。
- 复用 kotpass 解码与 `ActiveVaultEntry` 的内存条目；未引入新的密码学依赖，未修改 KDBX 内容格式。
- 未接入 `ActiveVaultRuntime`、`ActiveVaultReaderService`、IME、Autofill、Passkey、Repository 或 UI；本切片没有新的运行时行为，因此不产生新的设备流程。
- Room 仍可作为 KDBX 登记与 URI/权限来源；本切片不读取其条目内容，也不向其写入活动内容。

## 5. 设备验证状态

本切片**不涉及运行时接线**，没有可驱动的新页面、服务或 IPC 入口。按任务书“设备验证（如实现涉及运行时接线）”条件，本切片不执行安装/驱动/截图/uiautomator；没有把编译或 JVM 测试表述为设备通过。`assembleDebug` 仅证明 Debug 产物可构建，不构成设备行为验收。

## 6. G1 条件证据状态

G1 条件“活动内容不经原持久化投影泄露”：

- **已取得模块级证据**：活动内容只经 `ActiveVaultAccessAuthority` 内存解码读取；索引元数据不含秘密；旧 Room 身份被拒绝；锁库/换库/换会话/修订变化后快照不可用；临时目录落盘探针与源码依赖守卫通过。
- **仍不足以判定通过**：证据使用虚构夹具，未覆盖真实应用进程中的 Room/WAL/SHM、偏好、日志、缓存、附件与临时文件；未覆盖全部内容类型（嵌入式卡包、附件、Passkey、Steam 等）；未接入生产运行时；KDX-05-B 的写入身份与旧状态隔离未开始；KDX-16 的正式提交/恢复与凭据变更未接入。
- 因此 **G1 仍不可判定通过**，不得以本切片结果标记 G1 或 KDX-05 整体完成。

## 7. 剩余风险与下一检查点

- 索引快照仍持有标题、用户名、分组与字段名等元数据；锁库后通过 reader 的读取会失败，但调用方若已持有内存对象，JVM 无法强制回收。未声称物理擦除。
- 内容分类是字段启发式；与现有原生浏览器的少数边界（例如仅用户名条目）可能不同，需在 KDX-06/08 接入时复核。
- 嵌入式卡包/地址子项、附件、Passkey、Steam 与自定义特殊字段未纳入 A 切片。
- 未在真实 KDBX、真实应用数据库和 Release/R8 下验证；未做设备落盘审计。
- 下一步仅可由用户另行授权 **KDX-05-B**（写入身份、关系映射、旧状态识别/阻断/迁移预览）。不得自动开始 KDX-05-B、KDX-06 或任何正式 UI/业务接入。

## 8. 工作区与提交

- 新增：上述 1 个生产文件、2 个测试文件、1 个测试夹具文件、本文件。
- 修改：`docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md`。
- 未修改：Room schema/版本、共享 DAO、`FeatureFlags`、锁定/租约/授权语义、Manifest、Gradle、既有测试断言或应用数据。
- 未使用真实用户密码、密钥文件、私钥、token 或真实 KDBX 内容。
