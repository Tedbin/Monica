# KDBX 写入影响面基线

本清单在 KDBX 写入性能改动前建立。所有列出的路径最终都会进入
`KeePassKdbxService.mutateDatabase()`，并触发一次完整的 Kotpass
`KeePassDatabase.encode()`、原子文件替换，以及远端库的同步分支（如适用）。

## 共同写入通道

- `KeePassKdbxService.executeWriteSession()` / `mutateDatabase()`：按 database id 串行化读-改-写；session 绑定 base revision，变更计划最多生成一个 encoded artifact。
- `writeDatabase()` / `writeRawDatabaseBytes()`：KDBX 全量序列化、KDF、临时文件、`.bak` 回滚、远端 working copy；网络上传不再位于本地 replacement 临界区。
- `KeePassWriteRecoveryRepository`：在 Room v79 中持久化 transaction/base/candidate revision、writer-owned projection 状态与 revision-keyed remote outbox。
- `KeePassChangeSetApplier`：字段、结构、历史、回收站、二进制和图标变更的统一应用器。
- `KeePassWorkspaceRepository` / `KeePassCompatibilityBridge`：业务 ViewModel、导入导出、自动填充和后台任务的门面。

## 业务条目写入

| 类别 | 受影响操作 |
| --- | --- |
| 密码 | 新建、更新、批量 upsert、永久删除、移入回收站、从回收站恢复、跨库移动 |
| 安全条目 | 银行卡、证件、笔记、TOTP/验证码、SSH/GPG/Wi-Fi/二维码/API 等安全条目的新建、更新、批量 upsert、删除、回收站和跨库移动 |
| Passkey | Passkey 新建、更新、批量同步、删除；密码条目的 `MonicaPasskeyBindings` 字段绑定、解绑、换绑 |
| Steam | Steam maFile 新建/更新；maFile 附件替换、旧附件清理；批量账号迁移到 KeePass |
| 附件 | 原生条目附件添加（字节/URI/批量 URI）、删除、重命名；安全条目照片附件同步和清理 |

## 原生 KDBX 管理写入

- 原生条目字段与展示属性替换、创建、复制、模板保存/实例化/删除。
- 原生条目移动、批量移动、删除（回收站/永久删除）。
- 原生分组创建、重命名、属性更新、移动/批量移动、删除。
- 原生条目历史恢复和历史删除。
- 自定义图标池更新。
- 数据库元数据、回收站策略、格式/密码学设置更新。
- 主密码、密钥文件和凭据切换。
- 原生 KDBX 合并、冲突中心解决、恢复副本还原、维护/修复。

## 迁移、同步与批处理写入

- KDBX 导入、导出恢复、去重合并、目标库迁移和跨库条目/分组移动。
- OneDrive、Google Drive、WebDAV working copy 写入及远端冲突重放。
- 后台 `KeePassRemoteUploadWorker`、远端重试、待处理 ChangeSet 刷盘。
- 自动填充、Credential Exchange、Passkey 创建 Activity、Steam 登录导入等后台/短生命周期入口。

## 当前性能结论

1. 已有数据库缓存、按库互斥、单线程 decode、原子 `.tmp/.bak` 写入和编码缓冲容量预估。
2. 每个独立 mutation 仍会重新执行 Kotpass 的全库 `encode()`；KDBX Argon2/AES-KDF 会在每次保存重新派生密钥，因此缓存解锁树不能消除单次保存的 KDF 成本。
3. 连续操作（典型是 Passkey 换绑的旧条目+新条目，以及批量 Steam 账号写入）必须在同一 session 内演进；当前 Passkey 同库绑定/解绑通过组合密码投影与 KeePass passkey 记录的入口，Steam KeePass 批量迁移继续使用 `upsertPasswordEntriesWithAttachments`，均只进入一次 mutation。
4. session 现在在 encode 前和替换前检查源 revision；内部 `.tmp/.bak` 失败时保留可恢复副本，不再回退到截断唯一有效文件。SAF 仍依赖 provider 的 revision 检查、恢复副本和写后校验，存在 provider TOCTOU 风险。
5. encode 完成后、replacement 前会写入 durable intent。恢复时当前 revision 等于 base 则取消，等于 candidate 则幂等完成 writer-owned Room projection 与 outbox，其他 revision 标记冲突且不盲目重放。
6. 远端 revision outbox 复用现有 pending ChangeSet、重放/冲突、远端写后验证和 WorkManager drain；同一 candidate 的重复 enqueue 被 idempotency key 抑制，远端已等于 candidate 时不重复上传。
7. K2PA/KeePassDX 可借鉴的是单活动数据库、FIFO 操作队列、后台保存和原子临时文件；它们并没有对标准 KDBX 做增量加密写入。降低 KDF 参数或删除全量加密会破坏安全性/互操作性，不作为本次修复方案。

## TASK-04 KDF policy 影响面

- **现有库普通保存**：必须保留完整 KDF work profile，包括算法、Argon2
  version、memory、iterations、parallelism、secret/associated data，或
  AES-KDF rounds。Kotpass 每次 encode 轮换 salt/seed、master seed、IV 和
  inner-stream key 属于正常重加密，不属于隐式 KDF 调优。
- **TASK-04A 已修复**：原生数据库设置页的普通 Save 只提交 metadata 和
  compression；`KeePassDatabaseSettingsEditor.applyMetadata()` 不再接收或
  重建 cipher/KDF。KDF work profile 由 Kotpass 统一表示并包含算法/variant
  UUID、Argon2 version、memory、iterations、parallelism、secret、associated
  data 或 AES-KDF rounds；比较时忽略正常轮换的 salt/seed/vector。cipher/KDF
  控件已从普通设置 apply 路径移除。TASK-04B 现已提供独立、认证后的
  retuning transaction；当前 UI 无法安全取得完整 composite credential，因而
  apply 入口继续隐藏。
- **TASK-04A 测试矩阵**：已覆盖 Argon2d v1.0/v1.3、Argon2id v1.3、非空
  secret/associated data、AES-KDF rounds、salt/seed 忽略比较、普通 encode
  熵轮换，以及 generic update 无 cipher/KDF 字段。
- **新建库**：选择“固定安全下限 + 显式用户调优”。设备 benchmark 只生成
  建议，不能自动套用；现有库不自动升级或降级。TASK-04 只提出候选下限，
  在低/中/高端真实 ARM64 与 KeePass/KeePassXC/KeePassDX round-trip 完成前，
  不修改现有生产默认值。
- **fallback**：JNI 当前只加速 Argon2d v1.0/v1.3。Argon2id 或 JNI 不可用时
  必须使用完全相同参数的 fallback，或在资源不安全时显式失败；不得切换
  variant/version、改用 AES-KDF 或减少 memory/iterations。
- **性能验收**：分别记录 KDF-only、encode、完整内部写、SAF 写和远端
  working-copy 本地提交/异步上传。两秒只可描述命名设备、fixture、存储和
  thermal cell 的 representative internal-write p95，不能作为降低 KDF 的理由。

TASK-03B 没有解决 SAF provider TOCTOU、跨进程文件锁、页面层兼容投影统一、实体设备性能验收或 Issue 04 KDF policy。TASK-02 translated-emulator 数据不得作为实体设备结论。

TASK-04 已明确 policy 和验收矩阵。2026-09-27 的 TASK-04C 在实体
`SM-X810`/arm64-v8a/Android 16 上完成了 AES-KDF、Argon2d v1.0/v1.3、
Argon2id v1.3 fallback、非空 secret/associated data、三种 cipher、单次 encode
retuning、故障注入和进程重启恢复验证。K2PA 1.15-r3 与 KeePassDX 4.5.5 均可
打开主要兼容 profile，并各自完成一份保存后由 Monica 重新打开；但两者都无法
打开非空 Argon2 secret/associated-data + Twofish fixture。完整证据见
`.scratch/kdbx-write-latency/evidence/task-04c/REPORT.md`。因此没有批准默认参数
变更，Issue 04 保持 open；低/中/高设备矩阵、SAF/remote phase、凭据模式、
KDBX3、provider TOCTOU 和跨进程文件锁缺口继续保留。

## 回归核对

性能改动后至少验证：密码/安全条目各一条新建和更新、TOTP、Passkey 绑定/解绑/换绑、Steam maFile 写入、附件增删改、原生条目/分组操作、回收站、跨库移动、数据库设置/凭据、导入导出和远端同步。所有操作都必须保留 KeePass 数据完整性、Room 投影一致性及远端冲突保护。
