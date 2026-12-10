# 单 KDBX：KDX-12-A 活动库附件存储、元数据与读写契约

状态：**KDX-12-A 已实现并通过 JVM 行为测试与 Debug 构建验证；KDX-12 父任务保持 `进行中`**。本切片仅覆盖活动库附件的核心存储、元数据索引、租约读取与唯一写入器契约；不包含 UI 接线、预览 FileProvider/外部流与会话外的异常清理。T05、T13、T15 只取得本切片子集证据，**不得宣称整体通过；G1 仍不可判定通过**。

日期：2026-10-24。分支：`no-bitwarden`。基线：`27cc6af0`。开始与结束前 `git status --short` 均无与本任务无关的改动；本次新增/修改文件见 §8。本切片未执行设备、Release/R8 或真实用户库验证。

## 1. 范围与边界

### 1.1 本切片做什么

- KDBX `Entry.binaries` 与二进制池接入活动库会话：
  - 条目详情与附件列表只暴露非秘密元数据：文件名、MIME、明文字节数、附件引用 ID；
  - 附件内容只能通过持有有效租约的流式读取获得；
  - 上传、替换、删除经过活动库唯一写入器（既有 `KeePassKdbxService.executeWriteSession` / kotpass）提交并重新校验；
  - 只读外部库在写入端口前显式拒绝；
  - 锁定、换库、租约过期、源修订变化后读取、流和写入立即失败关闭；
  - 上传与读取全程不生成应用侧持久明文副本。

### 1.2 明确不做什么

- KDX-12-B 的预览 UI、FileProvider 暴露、外部 `ACTION_VIEW` 流、已消费内容边界说明与异常退出清理。
- Room schema/版本、历史迁移、共享密码/安全条目 DAO、`FeatureFlags`、Bitwarden/MDBX/远程同步/附近同步。
- MainActivity 导航、非附件 UI 屏幕、附件配额/UI 提示。
- 新密码学依赖、KDBX 格式变化或对旧 Room 附件行/CEK/本地密文缓存的改造。
- Release/R8、真机与真实用户 KDBX 验收。

## 2. 关键设计决策

### 2.1 元数据索引来自当前活动会话

`ActiveVaultAccessAuthority` 的会话记录新增当前已解码 KDBX 的二进制池引用；`ActiveVaultEntryMapper.flatten` 在构建条目的同时投影 `ActiveVaultEntry.attachments`：

| 字段 | 来源 | 说明 |
| --- | --- | --- |
| `attachmentId` | `BinaryReference.hash` + name，编码为 `v1:<hash>:<urlencoded name>` | 与旧 Room `keepass_binary_ref` 语法一致；不含内容 |
| `fileName` | `BinaryReference.name` | KDBX 原始附件名 |
| `mimeType` | 文件名扩展名推导 | KDBX 不持久化 MIME；未知扩展名回退 `application/octet-stream` |
| `sizeBytes` | 解压后字节数 | 压缩附件以流式计数，不额外保留一份明文 |
| `protected` | `BinaryData.memoryProtection` | 仅元数据 |

索引不写入 Room、偏好或文件。条目详情通过既有 `ActiveVaultReadResult<ActiveVaultEntry>` 返回该元数据；列表/索引行仍不携带附件内容。

### 2.2 租约绑定流式读取

- `ActiveVaultAccessAuthority.attachmentList` / `attachmentContent` 复用既有租约校验（会话、锁世代、用途、调用方、过期、源修订）。
- `attachmentContent` 返回 `ActiveVaultAttachmentContent`；每次 `openStream()` 都重新完整校验租约，返回的流在**每个读取块**检查锁世代/会话/租约/过期，并每 64 KiB 重新探测源修订。
- 锁定、过期、换库、提交后 rebase 会主动关闭所有已打开流；已持有流的下一次读取抛出 `ActiveVaultAttachmentRevokedException`，携带 `Locked` / `Expired` / `SourceChanged`。
- 内容读取允许 `ActiveVaultPurpose.ATTACHMENT` 请求租约与 HOME 主租约；IME 面板租约（`panel != null`）被拒绝。
- `ActiveVaultAttachmentReader.copyTo` 只向调用方提供的 `OutputStream` 流式复制，不创建应用侧文件，也不经过 `AttachmentPreviewCache`。

### 2.3 唯一写入器与提交后校验

新增 `ActiveVaultAttachmentWriteService`：

1. 先经 `authority.verifyWritableAttachmentLease` 校验锁、过期、源修订与只读位；只读在端口调用前返回 `ReadOnly`。
2. 从活动会话元数据解析条目与附件身份；数字 Room id、`room:`/`local:` 别名、跨库/子项身份被拒绝。
3. 调用 `ActiveVaultAttachmentMutationPort`。生产端口 `KeePassKdbxActiveVaultAttachmentPort` 使用既有 `KeePassKdbxService.executeWriteSession`（`expectedRevisionToken = lease.sourceRevision`）与 `KeePassNativeManagement.addAttachment/deleteAttachment`，不另起写入器。
4. 提交后失效进程缓存，从磁盘重新解码源文件，要求修订与提交修订一致，并在重新解码的条目上校验：
   - 上传：目标引用存在，二进制池包含对应 hash；
   - 替换：旧引用消失，新引用存在；
   - 删除：引用消失。
5. 提交后重新 `leaseStatus`；仅接受预期的 `SourceChanged`，锁定/过期/换库拒绝发布。
6. 通过 `rebaseAfterCommittedWrite(..., attachments = snapshot)` 替换活动会话的条目与二进制池；rebase 失败返回 `VerificationFailed`，不返回可读身份。

成功只来自“KDBX 已提交且重新解码校验一致”。服务无 Room/DAO/文件写入路径，失败不会写入任何 Room 行或本地草稿。

### 2.4 只读与生命周期

- `ActiveVaultSource.readOnly` 仍由 `ActiveVaultRegisteredSource` 决定；外部 `content://`/`file://` 来源为只读。
- 只读拒绝发生在任何附件写端口调用之前；测试验证源文件 SHA-256 不变、端口调用次数为 0。
- 锁定、换库、过期、源修订变化后，元数据读取、内容打开、已打开流与写入均失败关闭。
- 非附件写入（KDX-06/08）提交后 rebase 未携带附件快照时，保留上一份二进制池；附件二进制不随密码字段编辑变化。任何附件写提交都会用重新解码的快照替换池。

## 3. 数据流

| 阶段 | 入口 | 校验 |
| --- | --- | --- |
| 打开/换库 | `ActiveVaultAccessAuthority.open` | 显式复合凭据；源修订前后一致；无 Room/旧 CEK 回退 |
| 元数据 | `detail` / `attachmentList` | 活租约、面板、条目原生 UUID |
| 内容 | `attachmentContent.openStream()` / `copyTo` | 活租约 + 每块锁检查 + 每 64 KiB 修订探测 |
| 写入 | `ActiveVaultAttachmentWriteService` | 租约、只读、身份；端口提交；磁盘重读校验；rebase |
| 撤销 | `lock` / `expireSession` / rebase / 换库 | 关闭全部流并使租约终态失效 |

## 4. 最小实现

新增生产文件：

- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachments.kt`
  - `ActiveVaultAttachmentMetadata`（无内容的元数据）；
  - `ActiveVaultAttachmentIndex`（索引、MIME 派生、明文字节数）；
  - `ActiveVaultAttachmentIds`（`v1:<hash>:<name>` 引用编解码）；
  - `ActiveVaultAttachmentContent` / `ActiveVaultAttachmentReader`（租约绑定流）；
  - `ActiveVaultAttachmentMutationPort` / `ActiveVaultAttachmentCommit`；
  - `ActiveVaultAttachmentWriteService` 与失败分类。
  - 无 Android、Room、DAO、偏好、DataStore、ContentResolver 或文件写入依赖。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachmentBridge.kt`
  - `KeePassKdbxActiveVaultAttachmentPort`：既有 KDBX 写入器的生产适配与提交后重读；
  - `ActiveVaultAttachmentBridge`：主进程请求范围 `ATTACHMENT` 租约、读取、上传/替换/删除与读面刷新。

修改的生产文件：

- `ActiveVaultAccess.kt`：`ActiveVaultEntry.attachments` 元数据；mapper 从当前解码库投影附件。
- `ActiveVaultAccessAuthority.kt`：会话二进制池、附件元数据/内容读取、只读写前校验、租约绑定流与撤销、带附件快照的提交后 rebase。
- `ActiveVaultRuntime.kt`：`requestAttachmentLease`、`attachmentReader`、`rebaseAfterCommittedAttachmentWrite`。

未修改：Room schema/版本、历史迁移、共享 DAO、`FeatureFlags`、Manifest、Gradle、主 Activity/导航、非附件 UI。

## 5. 目标测试与证据

新增测试（全部为运行时生成的虚构 KDBX 与虚构标记，无真实秘密/二进制样本）：

- `app/src/test/java/takagi/ru/monica/keepass/kdx12/Kdx12Fixture.kt`
  - 带文本与 PNG 附件的 KDBX 夹具；原子写源文件；可注入正常/无写入提交/陈旧修订/拒绝行为的测试端口。
- `Kdx12AttachmentReadTest`（7）：元数据字段、列表与详情、流式读取、只读读取、锁定后列表/打开/已开流失败、源修订变化、换库、租约过期。
- `Kdx12AttachmentWriteTest`（10）：上传/替换/删除提交后读回；只读三操作端口前拒绝且源 SHA 不变；锁/换库/源修订端口前拒绝；无写入却报告提交、陈旧修订、端口拒绝均不发布成功。
- `Kdx12AttachmentIsolationTest`（3）：上传与读取前后文件集合完全一致、缓存目录为空、所有文件不含明文标记；元数据类无 byte/content 字段；核心契约无 Room/附件缓存/明文写文件依赖。

验证命令与结果：

```bash
flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew :app:compileDebugKotlin --console=plain"
# BUILD SUCCESSFUL（既有警告不变）

flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx12.*' --console=plain"
# BUILD SUCCESSFUL
# Kdx12AttachmentReadTest tests=7 failures=0 errors=0
# Kdx12AttachmentWriteTest tests=10 failures=0 errors=0
# Kdx12AttachmentIsolationTest tests=3 failures=0 errors=0

flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.*' --tests 'takagi.ru.monica.passkey.kdx11a.*' --tests 'takagi.ru.monica.passkey.kdx11b.*' --console=plain"
# BUILD SUCCESSFUL；113 个套件 713 用例，failures=0 errors=0 skipped=0

flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew :app:assembleDebug --console=plain"
# BUILD SUCCESSFUL
```

证据路径：

- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx12.Kdx12AttachmentReadTest.xml`
- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx12.Kdx12AttachmentWriteTest.xml`
- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx12.Kdx12AttachmentIsolationTest.xml`
- `app/build/outputs/apk/debug/`（本次 `assembleDebug` 产物）

### 5.1 落盘探针

测试在临时目录内创建活动 KDBX 与空缓存目录，记录操作前文件集合，执行一次真实附件上传与一次流式读取，然后：

- 文件集合与操作前完全一致；
- 缓存目录文件数为 0；
- 逐一扫描所有文件，明文标记 `KDX12_PERSISTENT_PROBE_MARKER_778899` 不出现；
- 返回的元数据对象字符串不含该标记；
- 源码守卫确认不引用 `AttachmentStorage`、`AttachmentKeyVault`、`AttachmentPreviewCache`、`AttachmentRepository`、`AttachmentDao`、`FileOutputStream`、`cacheDir`、`filesDir`、偏好存储等。

## 6. 规格覆盖状态

| 规格 | 本切片证据 | 状态 |
| --- | --- | --- |
| T05 子集 | 只读来源上传/替换/删除在端口前返回 `ReadOnly`，端口调用 0，源文件 SHA-256 不变；只读读取可用 | **子集通过**；未覆盖全部 UI 入口、导入、自动保存与源恢复 |
| T13 子集 | 上传/读取不创建持久文件，缓存目录为空，文件不含明文标记，核心路径不引用旧 CEK/本地密文缓存 | **子集通过**；未覆盖 Steam、Passkey、日志/WAL/偏好与设备恢复探针 |
| T15 子集 | 成功仅在 KDBX 提交且重新解码校验一致后返回；无写入提交/陈旧修订/端口拒绝均不发布成功；无 Room-only 成功路径 | **子集通过**；未覆盖进程死亡、恢复分类与故障注入 |

因此 **KDX-12 保持 `进行中`**；本文不得被引用为 T05、T13–T14、T15、KDX-12 父任务或 G1 整体通过。

## 7. 剩余风险

- **KDX-12-B 未实现**：预览 UI、FileProvider 暴露、外部消费流与 `ACTION_VIEW` 生命周期未接入。现有 `AttachmentPreviewCache` 与 `KeePassAttachmentExecutor` 的本地 GCM 缓存仍服务于非活动库/旧路径；在 B 切片完成前，活动库附件不得走该路径。
- **内存保留**：活动会话保留解码后的二进制池以支持租约内流式读取；锁定/换库后引用释放，但 JVM 无法保证物理擦除。未声称内存擦除。
- **源修订探测窗口**：已打开的小于 64 KiB 的流在外部修改源后，最多一个块窗口内才重新探测；打开新流/新读取会立即失败关闭。锁定/换库由内存世代检查即时生效。
- **附件历史**：KDBX 历史快照可能继续引用旧二进制，删除附件不保证池内立即物理释放；这是既有 KDBX/kotpass 语义，不属于 Room 残留。
- **运行时接线**：`ActiveVaultRuntime.requestAttachmentLease` / `ActiveVaultAttachmentBridge` 已编译但未被 UI 调用；未做设备、Release/R8、真实用户 KDBX 或外部应用消费验证。
- **非附件写入后的池**：密码/OTP/笔记写入 rebase 未携带新快照时保留上一份二进制池；附件二进制不随这些字段变化，但池对象不是从最新修订重新解码。附件写入始终使用新鲜快照。

## 8. 工作区与提交

- 新增：`ActiveVaultAttachments.kt`、`ActiveVaultAttachmentBridge.kt`；`app/src/test/java/takagi/ru/monica/keepass/kdx12/`（4 个文件）；本文件。
- 修改：`ActiveVaultAccess.kt`、`ActiveVaultAccessAuthority.kt`、`ActiveVaultRuntime.kt`、`docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md`。
- 未修改：Room schema/版本、历史迁移、共享 DAO、`FeatureFlags`、Manifest、Gradle、主 Activity/导航、非附件 UI、既有测试断言。
- 未使用真实用户密码、密钥文件、私钥、token、真实 KDBX 内容或设备秘密。
- 本地提交：`feat(attachments): ...` 与 `docs(keepass): ...`；未推送。
