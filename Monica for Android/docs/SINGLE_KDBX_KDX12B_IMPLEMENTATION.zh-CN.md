# 单 KDBX：KDX-12-B 临时预览存储、FileProvider 只读授权与生命周期粉碎清理

状态：**KDX-12-B 已实现并通过 33 个 `kdx12b` JVM 用例、`keepass` 全量 JVM 回归与 Debug 构建验证；KDX-12 父任务改为 `待验证`，等待收口评审**。T13–T14 仅取得本切片的 JVM 落盘探针子集证据；尚未做设备、Release/R8、真实用户 KDBX、真实第三方查看器与完整 T14 存储/诊断审计。G1 仍不可判定通过。

日期：2026-10-24。分支：`no-bitwarden`。基线：`27cc6af0`。开始前 `git status --short` 无与本任务无关的改动。本切片未执行设备或 Release/R8 验证。

## 1. 范围与边界

### 1.1 本切片做什么

- 将附件预览的明文临时文件收敛到专属隔离目录 `cacheDir/vault_transient_previews/`；
- 预览只能在“活动库会话存活 + 附件租约存活”时生成，写入过程中按块复查，撤销即中断并粉碎半成品；
- FileProvider 只暴露该目录，外部分发仅使用 `FLAG_GRANT_READ_URI_PERMISSION`，不授予写权限；
- 记录所有已分发 URI，在主动锁定、锁屏（`ACTION_SCREEN_OFF`）、切后台超时、换库、主任务滑除、进程重启、提交后源修订变化时：
  - 调用 `Context.revokeUriPermission(..., FLAG_GRANT_READ_URI_PERMISSION)` 撤销授权；
  - 覆盖写入后删除全部临时预览文件；
- 进程重启时清理上一进程遗留的预览文件和旧版 `attachment_preview` 目录；
- 用落盘探针扫描 `cacheDir`/`filesDir`，证明预览后锁定零明文残留。

### 1.2 明确不做什么

- 不修改附件预览 UI、主 Activity/导航或其他屏幕；UI 接线留给后续表现层切片。本切片提供 `ActiveVaultAttachmentPreviewBridge` 供 UI 调用。
- 不修改 Room schema/版本、历史迁移、共享 DAO、`FeatureFlags`、Manifest、Gradle。
- 不重新引入 CEK、设备主密码、内部密钥文件副本或任何可独立恢复内容的持久化机制。
- 不声称外部第三方应用已读取的字节可撤回，也不以此为由在 Monica 沙盒内保留明文。
- 不承诺闪存上的物理擦除；覆盖写入是尽力而为的粉碎，不是安全擦除硬件保证。

## 2. 关键设计决策

### 2.1 租约/会话绑定的临时存储

新增 `TransientPreviewStore`（纯 JVM，无 Android 依赖）：

- 目录由调用方指定，生产为 `cacheDir/vault_transient_previews/`；
- 文件名是随机 UUID + 清洗后的扩展名，不包含原始文件名或条目信息；
- `materialize` 要求调用方提供 `guard: () -> Boolean`，在首字节前、每个复制块之间、发布前各检查一次；
- 先写 `<uuid>.<ext>.part`，`fsync` 后原子改名；任何失败或撤销都会覆盖并删除 part/final 文件；
- 内部维护撤销 epoch：`shredAll`/`invalidate` 递增 epoch，并发中的 `materialize` 在发布前发现 epoch 变化即失败并粉碎，避免“清理已完成但文件随后被注册”的竞态；
- 删除采用零字节覆盖 + `fsync` + unlink；启动清理会处理所有遗留文件（包括 `.part`）。

活动库预览的 guard 同时检查：

1. 租约未过期；
2. `ActiveVaultAccessAuthority.isLeaseLiveWithoutSourceProbe(lease)`：会话、锁世代、租约身份、用途、修订和截止时间均一致（不做额外的源文件读，避免每块重读磁盘）；
3. 实际字节流本身仍按 KDX-12-A 契约每块校验锁/会话并每 64 KiB 探测源修订。

旧预览门面 `AttachmentPreviewCache.materialize` 没有逐请求租约，因此新增 `TransientPreviewAuthorizationGate`：主进程 runtime 仅在活动库会话存活时发布 `sessionId/lockGeneration/sourceRevision`；没有活动库授权时直接拒绝落盘。该路径仍受锁定清理和目录粉碎覆盖。

### 2.2 FileProvider 最小权限与 URI 撤销

新增 `FileProviderTransientPreviewUriGateway`：

- `file_paths.xml` 删除旧 `attachment_preview/`，只保留 `vault_transient_previews/`；
- `grantReadOnly` 只使用 `FLAG_GRANT_READ_URI_PERMISSION`；
- `createReadOnlyViewIntent` 返回仅含 READ 标志的 `ACTION_VIEW`，解析目标包后显式 `grantUriPermission`，不解析目标时返回 null，不回退 `file://`；
- 所有生成的 URI 都会登记；`revokeAll` 对“已登记 URI + 目录内现有文件 URI”逐一调用 `Context.revokeUriPermission`；
- 旧版本 `attachment_preview/` 的历史 URI 使用 `content://<authority>/attachment_preview/<name>` 形状尽力撤销，然后粉碎并删除旧目录。

### 2.3 生命周期接线

- `ActiveVaultAccessAuthority` 新增 `ActiveVaultAuthorizationListener`，在以下路径触发清理：
  - `revokeAllLocked()`：主动锁定、锁屏、主任务滑除、进程重启、换库/重新开库；
  - `expireSessionLocked()`：会话超时与切后台超时；
  - 源修订变化：`validateSessionLocked`/`validateLeaseLocked` 检测到外部修改，或提交后 rebase 成功；
- `ActiveVaultLifecycleCoordinator` 新增后台截止时间监听；`ActiveVaultRuntime` 在截止时间安排一次完整撤销，前台恢复时取消；
- `ActiveVaultRuntime.initialize` 创建 store/gateway/service，注册撤销监听与后台截止时间监听，并执行进程启动清理；
- 预览服务的文件粉碎放在单线程后台执行器（测试注入直执行器），URI 撤销保持同步，避免主线程做大文件 IO。

### 2.4 外部消费边界

- Monica 能保证：自身沙盒内的临时文件在锁定/撤销时删除，FileProvider URI 授权被撤销；
- Monica 不能保证：第三方应用已经读入自身进程内存、转存到自己的目录、上传或截图的内容；
- 代码常量 `EXTERNAL_PREVIEW_BOUNDARY_NOTICE` 提供未来 UI 展示文案；本切片不修改 UI/字符串资源。

## 3. 数据流

| 阶段 | 入口 | 校验/动作 |
| --- | --- | --- |
| 准备预览 | `ActiveVaultAttachmentPreviewBridge.prepare` | 请求 `ATTACHMENT` 租约；无活动库返回失败 |
| 读取 | `ActiveVaultAttachmentReader.open` + lease-bound stream | 每块锁/会话/过期检查，每 64 KiB 源修订探测 |
| 落盘 | `TransientPreviewStore.materialize` | part 文件、guard 复查、原子发布、epoch 防竞态 |
| 分发 | `grantReadOnly` / `createReadOnlyViewIntent` | 仅 READ 标志；登记 URI |
| 丢弃 | `discard` | 先撤销 URI，再覆盖删除；完成租约 |
| 撤销 | authority 监听 → `revokeAll` | 同步失效 epoch、撤销全部 URI；后台粉碎全部文件 |

## 4. 修改文件

新增：

- `app/src/main/java/takagi/ru/monica/attachments/storage/TransientPreviewStore.kt`
  - 租约守卫的临时预览存储、原子落盘、epoch 竞态防护、覆盖粉碎、过期/启动清理、授权门闩。
- `app/src/main/java/takagi/ru/monica/attachments/util/TransientPreviewUriGateway.kt`
  - FileProvider URI 生成、只读授权、分发登记、`revokeUriPermission`、旧目录历史 URI 撤销。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachmentPreview.kt`
  - `ActiveVaultAttachmentPreviewService`、`ActiveVaultAttachmentPreviewBridge`、预览结果类型与外部消费边界常量。

修改：

- `app/src/main/java/takagi/ru/monica/attachments/storage/AttachmentPreviewCache.kt`
  - 改为使用 `TransientPreviewStore` 与活动库授权门闩；无会话拒绝落盘；新增 `revokeAll()`。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt`
  - 撤销监听、`liveSessionForPreview`、后台截止时间读取、轻量租约存活检查；锁定/过期/源修订变化通知清理。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultLifecycleCoordinator.kt`
  - 后台自动锁定截止时间监听。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt`
  - 预览 store/gateway/service 装配、授权门闩、撤销监听、后台截止时间撤销、进程启动清理。
- `app/src/main/res/xml/file_paths.xml`
  - 收紧为 `vault_transient_previews/`，移除旧 `attachment_preview/`。

新增测试：

- `app/src/test/java/takagi/ru/monica/keepass/kdx12b/Kdx12bHarness.kt`
- `TransientPreviewStoreTest.kt`
- `TransientPreviewLifecycleTest.kt`
- `TransientPreviewUriGatewayTest.kt`
- `TransientPreviewStorageProbeTest.kt`
- `TransientPreviewSourceGuardTest.kt`

未修改：Room schema/版本、历史迁移、共享 DAO、`FeatureFlags`、Manifest、Gradle、附件 UI/导航、非附件业务。

## 5. 验证结果

```bash
flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew :app:compileDebugKotlin --console=plain"
# BUILD SUCCESSFUL

flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx12b.*' --console=plain"
# BUILD SUCCESSFUL
# 33 tests, failures=0, errors=0, skipped=0

flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx12.*' --tests 'takagi.ru.monica.keepass.kdx12b.*' --console=plain"
# BUILD SUCCESSFUL

flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.*' --console=plain"
# BUILD SUCCESSFUL
# 116 suites / 726 tests（含本切片新增用例），failures=0, errors=0, skipped=0

flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew :app:assembleDebug --console=plain"
# BUILD SUCCESSFUL
```

### 5.1 测试覆盖

- `TransientPreviewStoreTest`（7）：临时目录/不透明文件名、写入中断粉碎、tracked/untracked 清理、租约过期、进程重启清理、清理与写入竞态、旧目录粉碎。
- `TransientPreviewLifecycleTest`（10）：主动锁定、锁屏协调器、后台超时、换库、提交后 rebase、显式丢弃、租约过期、锁定后授权拒绝、锁定后准备失败、只读 Intent 标志。
- `TransientPreviewUriGatewayTest`（5）：只读 Intent、`Context.revokeUriPermission` 触发、旧目录 URI 形状、无查看器时不授予权限、真实 FileProvider 路径白名单与目录外文件拒绝。
- `TransientPreviewStorageProbeTest`（6）：解锁期唯一明文位置、锁定后 `cacheDir`/`filesDir` 零文件、后台超时与重启清理、外部消费副本边界、旧门面无授权时失败关闭、旧门面随锁世代撤销。
- `TransientPreviewSourceGuardTest`（5）：FileProvider 白名单、无写权限/无 `file://` 回退、无旧 CEK/Room/文件写入依赖、authority 三个清理触发点、runtime 启动清理与后台撤销接线。

### 5.2 落盘探针

测试使用运行时生成的虚构 KDBX 与明文标记 `KDX12_TEXT_PLAINTEXT_MARKER_0192837465`：

- 预览后：`cacheDir` 下只有 `vault_transient_previews/` 中一个文件，`filesDir` 无文件；
- 锁定后：两个目录的文件集合都为空，标记搜索为阴性；
- 外部消费模拟：第三方把字节复制到 Monica 沙盒外的目录后，该副本在锁定后仍存在（边界事实），但 Monica 自身目录零残留；
- 清理竞态：清理发生在写入过程中时，不会发布最终文件。

## 6. 规格覆盖状态

| 规格 | 本切片证据 | 状态 |
| --- | --- | --- |
| T13 子集 | 预览只落到 `cache/vault_transient_previews`，文件名随机，无 CEK/Room/设备密钥副本；旧门面无活动库会话时拒绝落盘 | **JVM 子集通过**；未覆盖真实设备、完整 cache/files/日志/偏好扫描与设备密钥恢复探针 |
| T14 子集 | 锁定/锁屏/后台超时/换库/rebase/进程重启均触发 URI 撤销与目录粉碎；探针确认零明文残留 | **JVM 子集通过**；未做真实系统广播、LMK、真实第三方查看器与 Release/R8 |
| 权限撤销 | Robolectric `ContextWrapper` 记录到生产网关调用 `Context.revokeUriPermission`，标志恒为 READ | **通过**（模块级） |
| 外部消费边界 | 常量文案 + 外部副本保留测试；Monica 沙盒清理不因外部不可撤回而放松 | **通过**（说明与行为） |

因此 **KDX-12 改为 `待验证`，等待父任务收口评审**；本文不得被引用为 T13–T14、KDX-12 或 G1 整体通过。

## 7. 残余风险

- **预览 UI 未接线**：本切片只提供 `ActiveVaultAttachmentPreviewBridge`；现有附件详情页仍使用旧 `AttachmentFacade.openForPreview`。旧门面已改为活动库授权门闩 + 短目录，但没有逐请求 `ATTACHMENT` 租约；后续 UI 切片应切换到新桥接。
- **旧门面回退**：`AttachmentFacade` 在 FileProvider 失败时仍保留 `Uri.fromFile(file)` 回退（本切片无权修改）。该文件会在锁定/撤销时被粉碎，但 `file://` URI 无法通过系统授权撤销。
- **闪存物理擦除**：覆盖 + fsync + unlink 是尽力而为；闪存磨损均衡/文件系统快照可能保留旧块。未声称硬件级安全擦除。
- **进程被强杀**：进程死亡时无法执行回调；依赖下次启动的 `purgeStaleOnStartup` 与历史 URI 撤销。系统 URI 授权在进程死亡后可能仍然存在，启动清理会按历史 URI 形状尝试撤销。
- **后台定时器**：Android 可能冻结后台进程，截止时间撤销是尽力而为；前台恢复、下次访问或进程重启都会执行同一清理。
- **URI 撤销粒度**：使用 `Context.revokeUriPermission(uri, READ)` 撤销该 URI 的所有临时授权；没有逐包记录（生产网关对显式目标包也会撤销整 URI）。
- **大文件**：预览会把整个附件明文写入临时目录直到锁定/过期；未新增大小上限或流式外部提供（SAF）路径。
- **设备/Release 未验证**：未在设备上驱动 `ACTION_SCREEN_OFF`、最近任务滑除、LMK、真实图片/PDF 查看器；未做 Release/R8、mapping、真机或真实用户 KDBX。
- **T14 全量审计未完成**：本切片只扫描了 `cacheDir`/`filesDir` 的附件标记；日志、偏好、Room/WAL、恢复文件和设备密钥恢复探针仍属 KDX-17/父任务范围。

## 8. 工作区与提交

- 新增：`TransientPreviewStore.kt`、`TransientPreviewUriGateway.kt`、`ActiveVaultAttachmentPreview.kt`、`kdx12b/`（6 个测试/夹具文件）、本文件。
- 修改：`AttachmentPreviewCache.kt`、`ActiveVaultAccessAuthority.kt`、`ActiveVaultLifecycleCoordinator.kt`、`ActiveVaultRuntime.kt`、`file_paths.xml`、tracker。
- 未修改：Room schema/版本、历史迁移、共享 DAO、`FeatureFlags`、Manifest、Gradle、主 Activity/导航、附件 UI。
- 未使用真实用户密码、密钥文件、token、真实 KDBX 内容或设备秘密。
- 本地提交：`feat(attachments): ...` 与 `docs(keepass): ...`；未推送。
