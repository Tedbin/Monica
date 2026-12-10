# 单 KDBX：KDX-16-A 全内容提交与恢复协议实现记录

- **任务 ID**：`KDX-16-A`（单 KDBX 全内容写入提交与恢复协议）
- **日期**：2026-10-24
- **分支**：`no-bitwarden`
- **基线**：`13503fc3`
- **状态**：实现完成，JVM 行为测试与 KeePass 全量回归通过；父任务 `KDX-16` 保持 `进行中`，**风险关卡 G1 仍不可判定通过**。
- **授权范围**：`app/src/main/java/takagi/ru/monica/keepass/`（写入恢复协议、事务协调与恢复执行器）、`app/src/test/java/takagi/ru/monica/keepass/kdx16/`、本文件与 tracker 的 KDX-16 进度记录。
- **未开始**：KDX-16-B 凭据变更与故障注入；未修改 Room schema/DAO/版本、共享 DAO、FeatureFlags、Bitwarden/MDBX/附近设备同步，未执行 git commit。

---

## 1. 目标与边界

KDX-16-A 将以下业务内容接入 KDX-03 已验证的提交与恢复协议：

| 类别 | 内容类型 |
| --- | --- |
| 通用业务内容 | 密码、OTP、笔记、卡包（银行卡/证件/账单地址/支付账户） |
| 特殊绑定 | Passkey、附件、Steam maFile |

本次不实现凭据（主密码/密钥文件）变更、外部修订冲突的交互式解决或故障注入矩阵；这些属于 KDX-16-B。

---

## 2. 核心设计

### 2.1 内容身份只来自 KDBX 原生 UUID

新增 `KdbxContentCommitDescriptor`，其身份类型固定为 `ActiveVaultContentId`：

- 只接受 `databaseId > 0` 与合法 KDBX 原生 UUID；
- `"42"`、`"room:42"`、`"local:42"` 等 Room/旧本地别名在构造时即被拒绝（`identity-native-uuid`）；
- 草稿不携带 Room 自增 ID；创建计划允许先产生 KDBX 条目 UUID，但提交后仍由现有写入端从磁盘重读并核对同一原生 UUID；
- `subKey` 保留给嵌入式内容，投影键包含子键，避免与父条目冲突。

### 2.2 内容分类（`KdbxContentCommitClassifier`）

分类器比较 baseline 与候选 KDBX 的实际内容差异，并按优先级识别：

`STEAM > PASSKEY > ATTACHMENT > CARD_WALLET > NOTE > OTP > PASSWORD`

- Steam：`Monica.Type = steam_mafile_v1` / `steam_mafile_pending_v1`；
- Passkey：`KPEX_PASSKEY_*`、`MonicaPasskey*` 字段（只读字段名，不解密私钥）；
- 附件：条目二进制引用集合发生变化；
- 卡包/笔记/OTP：`MonicaItemType` 与规范字段名；
- 密码：其余带标准字段的条目。

分类只读取字段名、明文值、附件引用与非秘密标记；除 WebAuthn 公钥凭据 ID（非秘密）外**不读取加密字段值**；密码/OTP/Passkey/Steam 的仅密文变更通过写入端返回的原生 UUID 提示识别，或由写入桥显式提供描述符。

### 2.3 提交门禁与不变量

`KdbxWriteTransaction` 在 encode 前执行 `KdbxContentCommitProtocol.coordinate`：

1. 分类实际 KDBX 内容差异；
2. 校验调用方描述符与分类结果：
   - 类型不一致 → `content-kind-mismatch`；
   - 原生 UUID 不一致 → `content-identity-mismatch`；
   - 对已存在 UUID 声明 `CREATE` → `content-already-exists`；
   - 操作类型不匹配 → `content-operation-mismatch`；
3. 合并绑定信息（Passkey 公钥凭据 ID、附件 ID、Steam maFile 附件 ID）；
4. 将非秘密的 `WriteRecoveryDescriptor.ContentCommit` 持久化到既有 `keepass_write_intents.recovery_payload_json`。

违反协议时返回 `NotCommitted(CONTENT_PROTOCOL)`，**不编码、不写 intent、不替换源文件**。

### 2.4 投影失败即 `DurableNeedsRecovery`

原实现中投影失败返回 `Committed(projectionPending = true)`。本次修正为：

- 源文件已持久化但 intent 终态化或投影回放失败 → `DurableNeedsRecovery(revision, stage, cause)`；
- 投影阶段失败记录 `stage = ROOM_CALLBACK`；
- 调用方不得把该结果当作可重试的内容写入成功；恢复只回放投影，不重写源。

### 2.5 恢复执行器（`KdbxWriteRecoveryExecutor`）

恢复分类严格复用 `KeePassWriteRecoveryDecision`：

| 当前源修订 | 结果 | 副作用 |
| --- | --- | --- |
| `base` | `ABORTED` | 至多清理一次预提交材料并标记 aborted；不投影、不写源 |
| `candidate` | `PROJECTION_REPLAYED` / `DURABLE` / `ALREADY_APPLIED` | 只回放投影；不写源；投影失败保留 PENDING 供下次重试 |
| 其他 | `CONFLICT` | 不写源、不投影，保留材料 |

幂等性：

- 投影键稳定为 `kdbx:<db>:<uuid>#<kind>`（无秘密）；
- 同一事务从 intent 持久化到投影完成均按事务 + 候选修订判定；
- 已 `APPLIED` 的 intent 不再进入可恢复集合，重复恢复返回 `ALREADY_APPLIED` 且无副作用；
- 恢复不依赖进程内缓存，重启后从持久化 intent 重建内容描述符。

### 2.6 显式源恢复与写失败回滚

- `restoreSource` 是独立方法，**永不**由 `recover` 自动触发；
- 未授权 → `PermissionDenied`，锁定 → `Locked`，均不写源；
- 仅当源修订为 `base`（幂等返回 `AlreadyRestored`）或 `candidate`（使用已校验基线副本恢复）时执行；
- 未知外部修订 → `Conflict`，绝不覆盖；
- 恢复成功后标记 aborted；
- `rollbackPreCommit` 仅在源仍为 `base` 时清理；对 `candidate` 或未知修订返回 `ROLLBACK_REFUSED`，已提交修订绝不错误回滚。

### 2.7 生产接线

- `ActiveVaultPasswordWriteBridge` 的密码/OTP/笔记/卡包创建与更新计划显式携带内容描述符；
- `ActiveVaultAttachmentBridge` 的上传/替换/删除计划显式携带附件描述符；
- Passkey、Steam、附件及删除操作即使调用方未提供描述符，也由分类器从候选 KDBX 差异识别；
- `KeePassRecoveryLedger` 将既有 `KeePassWriteRecoveryRepository` 适配为恢复执行器端口，无需 Room schema/DAO 变更；
- 现有 `KeePassKdbxService` 的打开期恢复循环保持原样（本次授权范围不含 `utils/`）；新的恢复执行器为 KDX-16-B/UI 接线提供正式契约。

---

## 3. 修改文件

| 文件 | 变更 |
| --- | --- |
| `app/src/main/java/takagi/ru/monica/keepass/KdbxContentCommitProtocol.kt` | 新增：内容类型、原生身份、绑定、分类器、提交门禁、耐久恢复载荷 |
| `app/src/main/java/takagi/ru/monica/keepass/KdbxWriteRecoveryExecutor.kt` | 新增：恢复执行器、显式源恢复、预提交回滚、幂等投影回放、Ledger 适配器 |
| `app/src/main/java/takagi/ru/monica/keepass/KdbxWriteTransaction.kt` | 内容门禁阶段；投影失败分类为 `DurableNeedsRecovery`；计划字段 |
| `app/src/main/java/takagi/ru/monica/keepass/KeePassWriteRecovery.kt` | 新增 `WriteRecoveryDescriptor.ContentCommit` |
| `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWriteBridge.kt` | 密码/OTP/笔记/卡包提交携带内容描述符 |
| `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachmentBridge.kt` | 附件提交携带附件描述符 |
| `app/src/test/java/takagi/ru/monica/keepass/kdx16/` | 新增 3 个测试类与夹具，共 25 个用例 |
| `docs/SINGLE_KDBX_KDX16A_IMPLEMENTATION.zh-CN.md` | 本文件 |
| `docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md` | KDX-16 进度与接力记录 |

---

## 4. 验证结果

### 4.1 编译

```bash
./gradlew :app:compileDebugKotlin --console=plain
```

结果：`BUILD SUCCESSFUL in 7s`；仅既有 `SettingsScreen` 弃用警告。

### 4.2 KDX-16 专属测试

```bash
./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx16.*' --console=plain
```

结果：`BUILD SUCCESSFUL`；3 个套件、25 个用例、0 失败、0 错误：

- `Kdx16ContentCommitProtocolTest` 11 用例：7 类内容分类、特殊绑定、删除分类、Room ID 拒绝、描述符丰富与 JSON 往返、类型/身份/重复创建拒绝、重复 Steam 绑定拒绝、加密 Passkey 公钥凭据重复拒绝、元数据计划不介入、重启后 intent 解码。
- `Kdx16RecoveryExecutorTest` 8 用例：durable 幂等回放、投影失败重试同键、aborted 单次清理、conflict 不覆盖、预提交回滚拒绝 durable/unknown、显式恢复权限/锁定/幂等、未知修订拒绝、7 类内容恢复与稳定投影键。
- `Kdx16TransactionRecoveryIntegrationTest` 6 用例：密码创建持久化原生身份、Passkey/Steam/附件自动分类、内容协议门禁前置拒绝、重复创建拒绝、删除从基线分类、投影失败 → `DurableNeedsRecovery` → 幂等恢复且源替换次数保持 1。

### 4.3 KeePass 全量回归

```bash
./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.*' --console=plain
```

结果：`BUILD SUCCESSFUL in 27s`；119 个套件、751 个用例、0 失败、0 错误、0 跳过。

---

## 5. 规格映射与结论

| 规格 | 本次结果 |
| --- | --- |
| T15 | **限定通过**：通用内容与特殊绑定的身份只来自 KDBX 原生 UUID；内容门禁在编码前拒绝 Room ID、类型/身份不匹配与重复创建；无 Room-only 成功路径 |
| T16 | **限定通过**：aborted/durable/conflict 分类可区分；aborted/conflict 不改源；durable 只回放投影；重复恢复幂等；投影失败进入 `DurableNeedsRecovery` |
| T17 | **限定通过**：投影回放不写源；显式源恢复需授权且区分锁定；写失败回滚仅限 base，durable/unknown 明确拒绝 |
| T18 | **限定通过（协议层）**：未知源修订分类为 conflict，不覆盖外部修订 |
| T20 | **未改变旧状态**：未修改 Room schema/DAO/FeatureFlags；恢复执行器不删除旧数据或历史备份；未做全系统旧状态审计 |
| G1 | **仍不可判定通过**：真实设备/进程死亡/SAF/Release/R8 与全系统落盘审计未覆盖 |

---

## 6. 残余风险

1. **生产恢复循环未替换**：`KeePassKdbxService` 的打开期恢复循环仍是既有实现；新执行器尚未接入该调用点（本次授权不含 `utils/`）。既有循环已具备相同的三类决策与幂等标记，但显式源恢复/回滚协议尚未由生产 UI 调用。
2. **显式源恢复端口未绑定生产恢复副本**：`KdbxExplicitSourceRestorePort` 由测试实现；生产 `KeePassRecoveryStore`/`restoreRecoveryCopy` 接线需 KDX-16-B 或收口评审授权。
3. **分类器边界**：仅密文更新依赖写入端返回 UUID 或显式描述符；若未来新增不返回 UUID 的写入路径，需要在计划中显式携带内容描述符。
4. **重复导入边界**：原生 UUID 重复创建会被拒绝；新建 Passkey（按公钥凭据 ID）与 Steam（按 maFile 附件 ID）在基线已有相同绑定时也会被拒绝。不同 UUID 但语义相同的密码/OTP/笔记/卡包仍允许用户主动创建重复条目；附件重复上传的幂等语义需在 UI 层确认。
5. **投影实现契约**：执行器要求投影按 `projectionKey` upsert；测试使用内存投影验证幂等，真实 Room 投影需在接线时复核。
6. **未验证**：真实进程死亡、系统低内存杀进程、SAF 提供方、异常断电、WAL/SHM、Release/R8、真机行为。
7. **G1**：维持不可判定通过。

---

## 7. 下一检查点

1. 由用户另行授权 `KDX-16-B`：凭据变更、外部修订冲突与阶段化故障注入，验证不新增持久备用开库材料、历史副本边界提示。
2. KDX-16 全量退出（T16–T20）前，需要把恢复执行器接入生产打开期/恢复 UI，并提供设备级进程死亡与 Release/R8 证据。
3. 未获授权不得开始 KDX-16 收口、KDX-17/18 或其他业务模块改造。
