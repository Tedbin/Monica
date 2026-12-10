# TASK-04F KDBX 存储审计、默认策略与 Issue 04 收口报告

日期：2026-09-28
提交：`fa24598016536e63fdaa53701f4f3b2cbd0b44b9`
分支：`no-bitwarden`
状态：**CLOSED**

## 1. 验证环境与构建证据

TASK-04E 的物理证据继续作为 Android 外部互操作基线：serial
`R52N80SAVVT`，Samsung `SM-X810` / `gts9pwifi`，`arm64-v8a`，Android 16 / API
36，`ro.kernel.qemu=0`。该单台设备只代表实体 ARM64 参考，不代表跨设备性能保证。

本次工作区构建产物：

| 项目 | 结果 |
| --- | --- |
| `:kotpass:test` | PASS |
| `testDebugUnitTest --tests takagi.ru.monica.keepass.KeePassDatabaseRetuningTest --tests takagi.ru.monica.keepass.KeePassTransactionContractTest` | PASS |
| `compileDebugKotlin` | PASS；仅已有 Compose 弃用 warning |
| `assembleDebug` | PASS |
| 完整 `testDebugUnitTest` | FAIL：1948 tests，56 failed，2 skipped；见第 7 节 |
| 新 TASK-04F instrumentation | 未执行；当前 WSL `adb` 无法启动 smartsocket（`Operation not permitted`），没有新的设备通过声明 |

APK 和 test APK：

| 文件 | SHA-256 |
| --- | --- |
| `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.314-26092812-01.APK` | `7a6426a183df9bb1ad8a2b387dc6cbab51cc4cbef278d124e0258b7244c8219f` |
| `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | `aec17c398ad0717e3457c74e7b7710730e838129130cf7d4fa7b54ad488019d5` |

命令输出保存在 `raw/`；ADB 失败原文保存在 `raw/adb-status.txt`，不是应用崩溃。

## 2. 当前正式存储入口审计

`LocalKeePassDatabase.kt` 的 `KeePassDatabaseSourceType` 明确包含
`LOCAL_INTERNAL`、`LOCAL_DOCUMENT_URI`、`REMOTE_WEBDAV`、`REMOTE_ONEDRIVE` 和
`REMOTE_GOOGLE_DRIVE`（约第 14-19 行）；`isRemoteSource()` 只把后三项识别为
KeePass remote source（约第 269-276 行）。这条路径与禁用的 Bitwarden/MDBX 完全
分离。

| 路径 | 当前 release 结论 | 代码/证据 | TASK-04F 处理 |
| --- | --- | --- | --- |
| app-private/internal KDBX | 正式入口 | `LocalKeePassScreen.kt:235-236` 创建/打开；`LocalKeePassViewModel.kt:1694-1743` 写入 `filesDir/keepass`；`KeePassKdbxService.kt:8774-8795` 内部 staged promotion | 已由 TASK-03/04B/04D 物理闭环验证 |
| SAF `content://` KDBX | 正式入口 | `LocalKeePassScreen.kt:140-147` `OpenDocument`，`180-200` `CreateDocument`；`LocalKeePassViewModel.kt:1340-1343,1903-1970` 注册 URI；`KeePassKdbxService.kt:9766-9833` read/recovery/write-back/verify/rollback | 适用；provider live instrumentation 延期，见第 5 节 |
| WebDAV KeePass | 可选兼容性入口 | `KeePassManagementPages.kt:35-58` 入口；`LocalKeePassScreen.kt:232-239,330-334` attach/create；`KeePassKdbxService.kt:8935-8966` write/verify/mark synchronized | 代码路径与 contract 保留；无真实账号/endpoint，不属于本次 mandatory gate |
| OneDrive KeePass | 可选兼容性入口 | `KeePassManagementPages.kt:35-58`；`LocalKeePassScreen.kt:232-239,337-342`；`KeePassKdbxService.kt:8968-9021` write/verify/conflict | 代码路径与 contract 保留；无账号/token，不属于本次 mandatory gate |
| Google Drive KeePass | **当前 release 未暴露正式入口**：`GOOGLE_DRIVE_ENTRY_ENABLED=false`；source enum/service 代码保留，但创建、打开和 attach UI 不可达 | `LocalKeePassScreen.kt:73,239,263-280,345-350`；service dormant branch `9023-9057` | deferred/not applicable；不伪造 remote success |
| 其他 KeePass remote source | 未发现正式入口 | `KeePassDatabaseSourceType` 只有上述三种 remote 枚举；未把备份 ZIP 或 MDBX transport 误计为 KeePass source | not applicable |
| Bitwarden/MDBX | 不是 KeePass remote source | `FeatureFlags.ENABLE_BITWARDEN=false`、`ENABLE_MDBX=false`（`FeatureFlags.kt:17,27`）；本次未修改 DAO `0=1`、Worker、JNI 或 UI guard | 保持禁用；不纳入 KDBX 验收 |

## 3. Internal writer/recovery 验收矩阵

以下结果复用 TASK-03、TASK-04B、TASK-04D 的物理 instrumentation 和本次 focused
tests；没有重复制造同一 KDF/恢复输入。

| 验收项 | 结果与证据 |
| --- | --- |
| 完整 composite credential 认证 | PASS。TASK-04E 覆盖 password-only 与 password + XML key-file；Kotpass composite credential 和 Monica `KeePassKeyFileStore` reopen 成功。key-file-only 按产品契约排除。 |
| base revision binding | PASS。`executeWriteSession`、`retuneNativeDatabase` 和 `KeePassRetuningTransactionContractTest` 要求当前 header/source revision；stale revision 由 TASK-04D failure-path instrumentation 拒绝。 |
| candidate 只编码一次 | PASS。TASK-04B contract test 与 physical retuning success；credential-change 路径保留已编码 artifact，不为验证重复 KDF。 |
| candidate reopen/语义验证 | PASS。candidate 用目标 composite credential reopen，比较 KDF work profile、cipher、内容、history、unknown/custom fields、meta custom data 和 binary。 |
| durable replacement | PASS。内部 `.tmp`/`.bak` staged fsync promotion；失败保留原文件或可验证恢复 copy。TASK-04D replacement-failure/recovery 通过。 |
| ledger 状态 | PASS。成功 `DURABLE/APPLIED/NONE`；base 保留时 `ABORTED/ABORTED/CANCELLED`；candidate 当前时 `DURABLE/APPLIED/PENDING`；未知 revision `CONFLICT/CONFLICT/CONFLICT`。 |
| projection 状态 | PASS。`applyWriteProjection` 在 Room transaction 中执行并调用 `markProjectionApplied`；process-death candidate recovery 重放且幂等。 |
| remote outbox 状态 | PASS（内部数据库的最终 remote state 为 `NONE`）。`KeePassWriteRecoveryTest` 覆盖 WAITING_COMMIT/PENDING/RETRY/CONFLICT/COMPLETED/SUPERSEDED/CANCELLED。 |
| success / wrong credential | PASS。wrong credential 在 candidate/intention 前失败；没有 durable false-success。 |
| stale revision / verification failure / replacement failure | PASS。TASK-04D failure paths 保持 base authoritative；candidate verification 在 `beginIntent` 前。 |
| cancellation / process death / recovery | PASS。TASK-04D recovery seed/verify 和 failure-path instrumentation；`KeePassWriteRecoveryTest` 覆盖 base/candidate/unknown 决策。 |
| HMAC/unlock failure | PASS。decode/reopen 失败作为错误返回；不更新 Room projection、ledger success 或 remote completion。 |

TASK-04E 的 Android corpus 还证明四个标准 KDBX4 profiles 的跨客户端 save/reopen
语义保留：AES-KDF 600,000、Argon2d v1.0、Argon2d v1.3、Argon2id v1.3。

## 4. 默认策略最终审定

最终选择：**保留当前生产默认；候选 Argon2id floor/default 只记录为文档候选，延期独立任务；本任务不修改生产默认值。**

1. 现有数据库以 decoded KDBX header 的 KDF work profile 为权威；Room 缓存不覆盖 header。
2. ordinary save、merge、recovery、credential change、remote rebase 均保留 algorithm UUID、Argon2 version、memory、iterations、parallelism、secret、associated data 和 AES-KDF rounds。
3. 不降低 Argon2 或 AES-KDF 参数；不按延迟、fallback、设备性能或第三方能力自动调参；不绕过完整 composite credential。
4. 不重新引入 metadata API 的隐式 cipher/KDF 参数。KDF 改动只能走已认证、绑定 base revision、candidate reopen/verify 的 retuning transaction。
5. 当前生产创建默认仍为 KDBX4 + AES + Argon2d v1.3 + 32 MiB + 8 iterations + p=2；remote compatibility profile 仍为 AES-KDF 600,000 rounds。两者均未在 TASK-04F 改动。
6. Argon2id v1.3 / 64 MiB / t=3 / p=4 仍是候选，不是批准的生产 floor/default；单台 SM-X810 结果不构成跨设备性能保证。
7. 非空 Argon2 secret/associated data + Twofish 维持 **advanced/non-portable**。K2PA 的 `Unsupported configuration: non-null pbSecretKey` 和 KeePassDX 的 `HeaderHmacMismatchException` 完整保留；不清空、删除或改写 K/A 以迁就客户端。

## 5. SAF 条件验证

SAF 是正式入口，故适用性不是 `not applicable`。代码审计和现有 unit/contract
证据确认：source read 后可生成私有 candidate/recovery copy；write-back 前检查
source revision/hash；写后重新读取并比较 candidate revision；失败时尝试恢复原
revision，恢复失败保留 recovery copy。`KeePassUriBindingPreservationTest`、
`KeePassWriteRecoveryTest`、`KeePassWriteSessionContractTest` 覆盖 URI binding、
recovery decision、ledger/projection/outbox 边界。

本次没有伪造 provider-level live pass：ADB daemon 在当前 WSL 以
`Operation not permitted` 失败，且没有可复现的 SAF provider fixture/device session。
因此 content-provider read/candidate copy/write-back/post-write reopen、取消和进程终止
的实体 provider 测量标记为 **deferred with evidence**, 而不是 PASS。已知限制仍为：
provider TOCTOU、没有 provider-level CAS、writer lock 仅 process-local；TASK-04F 不
扩大范围实现跨进程锁或 provider CAS。

### SAF 后续任务边界

后续 SAF-only 任务可以独立启动。KeePass Remote（WebDAV、OneDrive、Google Drive）
不是 SAF 验收的依赖、验收项、阻塞条件或失败条件；TASK-04G 也不是依赖、验收项、
阻塞条件或失败条件；TASK-04H 也不是依赖、验收项或阻塞条件。缺少 remote 账号、服务、token、桌面客户端或兼容性 fixture，
不得暂停或扩大 SAF 任务范围，也不得重新打开已关闭的 Issue 04。SAF 后续任务的
PASS、DEFERRED 或 BLOCKED 只能由 SAF provider、write-back、recovery、revision/hash、
cancellation 或 process-death 证据决定。

## 6. Optional KeePass remote compatibility

WebDAV 和 OneDrive 的代码路径、条件写入、revision-keyed outbox/rebase 和
状态分离仍保留，但本报告将它们归类为可选兼容性能力，而不是当前 release 的
强制验收面。Google Drive 实现仍保留但 UI flag 为 false，因此当前 release 不可达。
本次没有真实账号、token、服务 endpoint 或可运行的 external remote fixture，故不
声明 live remote success，也不把该缺口视为 Issue 04 blocker：

| Source | 本地/代码证据 | live 结论 |
| --- | --- | --- |
| WebDAV | `WebDavConditionalWriterTest` 验证 `If-None-Match`、精确 `If-Match`、412 conflict；`KeePassRemoteRebaseTest` 和 `KeePassWriteRecoveryTest` 验证 revision-keyed rebase/outbox；service 写后 reopen/verify 并 mark synchronized | 可选 live compatibility follow-up；无账号/endpoint，不属于 Issue 04 gate |
| OneDrive | service 分支使用 expected version token/etag，写后 reopen/verify，冲突转 `KeePassSourceChangedException`；`OneDriveKeePassFileSource` 路径存在 | 可选 live compatibility follow-up；无账号/token，不属于 Issue 04 gate |
| Google Drive | service 分支使用 `KeePassRemoteVersionPolicy.preferred`，但 `GOOGLE_DRIVE_ENTRY_ENABLED=false` 使创建/打开/attach 不可达 | **not applicable to current release; deferred**，不执行 live remote gate |

实现上的状态分离已由代码和 Room contract 证实：candidate durable 后才 enqueue
revision-keyed outbox；本地成功是 `PENDING_UPLOAD`/outbox pending，只有 remote
write + post-write reopen/verify 后才 mark synchronized；retry 和 version conflict
分别进入 retry/conflict。没有把“locally saved, upload pending”报告成 remote
completed。若未来将 WebDAV/OneDrive 作为产品承诺，应另立 TASK-04H，提供受控
账号/fixture 并执行 authentication、conditional write、rebase/retry、process death、
outbox 去重、远端 reopen/verify 和 UI 状态验收；该任务不得重新打开 Issue 04。

## 7. Full unit suite 失败分类

完整 suite 的 56 个失败来自基线提交，TASK-04F 没有生产代码改动。资源/版本/UI、
Bitwarden/MDBX 旧 guard 和安全环境失败独立于 KDBX acceptance。与 KeePass 名称相关
的失败也逐项核对：

- `KeePassDatabaseCredentialsTest`、`KeePassWriteCachePerformanceGuardTest`、
  `KeePassAttachmentExecutorRegressionGuardTest`、`KeePassNativeEntryEditorGuardTest`
  和 `MultiPasswordSaveRegressionGuardTest` 的相关用例是 source-text guard，期待
  TASK-03/04B 之前的代码片段；当前实现已改为 single-artifact/recovery/outbox 边界，
  其运行时语义由本报告第 3 节的 focused/physical evidence 覆盖。
- `KeePassOperationAvailabilityTest` 的 FAILED 状态断言落后于 commit
  `92072700` 的明确策略：FAILED 允许本地副本重试；这不是 KDBX crypto/HMAC 或
  durable writer false-success。
- `MultiPasswordSaveRegressionGuardTest` 的 remote source 断言同样是静态 guard；
  WebDAV/OneDrive live 验证属于尚未启动的 TASK-04H，没有用该失败伪造 remote pass。

因此没有未解释的 scoped KDBX crypto、credential、writer/recovery 或 SAF 运行时失败；
这些基线 guard 失败保留为独立 cleanup，不改变 Issue 04 的关闭结论。

## 8. KDBX3、reverse creator 与 TASK-04G 边界

TASK-04E reverse creator 的输入由 KeePassDX 4.5.5 创建，格式明确为 **KDBX 3.1**
（`ver=0x30001`，SHA-256
`81421931644671ac90ae265eab7bcee0610cd981531e33529fc24e7358902aa8`）。Monica 编辑
并保存后 KeePassDX reopen 成功（输出 SHA-256
`6ffa8b48e96b40a3e5ecb5722ae16ab4e5d8e402d963f4363240791fe6d5f674`）。这可以作为
双向兼容证据，但**不是 KDBX4 reverse creator 通过**。KDBX3、key-file-only、桌面
KeePass/KeePassXC、低/中/高设备矩阵都没有重新设为 Issue 04 mandatory gate。

TASK-04G 不自动启动。只有产品随后明确需要真正的 KDBX4 reverse creator、桌面客户端、
key-file-only 或更完整 KDBX3 promise 时，才另立兼容性任务。

## 9. 原始证据与最终状态

本报告使用的新增 raw 文件包括：首次受限 wrapper 失败的
`kotpass-test.txt`/`focused-unit-tests.txt`，以及获准使用现有缓存后成功的
`kotpass-test-escalated.txt`/`focused-unit-tests-escalated.txt`、
`compile-debug-kotlin.txt`、`assemble-debug.txt`、`full-unit-tests.txt`、
`build-artifacts.txt`、`adb-status.txt` 和 `inherited-evidence-manifest.txt`。TASK-04D/E 的 instrumentation、AndroidRuntime、
candidate/recovery、外部 KDBX 与 K2PA/KeePassDX 失败日志继续保存在相邻 evidence 目录；
被 `*.log` 忽略的失败日志已作为现有证据保留并纳入 manifest。

Issue 04 关闭理由：

- scoped Android KDBX4 interop 已由 TASK-04E 完成，advanced/non-portable 外部失败未被隐藏；
- internal 正式路径已通过 TASK-03/04B/04D；SAF 仍有明确的 provider deferred 边界，
  WebDAV/OneDrive 则作为可选兼容性路径完成代码/contract 审计，不把缺少账号/endpoint
  的 live upload 伪装成通过；Google Drive 因入口 flag 关闭被标记 dormant/not applicable；
- 默认策略已 ratify，生产默认代码未改；
- scoped focused tests、Kotpass、compile、assemble 和既有物理 recovery/interop 证据无未解释
  crypto/credential/writer/recovery 运行时失败；
- known SAF TOCTOU/provider CAS/process-local lock 限制已显式记录。

因此 Issue 04 最终状态为 **CLOSED**。

SAF-only 后续任务的固定非目标：WebDAV/OneDrive live compatibility、TASK-04G、
TASK-04H、KDBX3 breadth、key-file-only、桌面 KeePass/KeePassXC，以及任何生产
KDF 默认变更。
