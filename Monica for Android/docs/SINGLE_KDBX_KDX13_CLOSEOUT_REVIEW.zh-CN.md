# 单 KDBX：KDX-13 Steam 内容与网络操作会话适配父任务收口评审

- **任务 ID**：`KDX-13`（Steam 内容与网络操作的会话适配：活动库凭据绑定、maFile 租约读取与内存零化、唯一写入器与提交后复核、只读强拦截、250ms+1s 双重监视器锁定清理与迟到结果丢弃、API 重定向禁止、旧数据库隔离）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-13 满足全部退出条件，正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `b66ff5f0`。

---

## 1. 评审背景与交付物核查

KDX-13 负责单 KDBX 架构下 Steam 内容与网络操作的全面会话适配，彻底淘汰旧 `SteamDatabase` 本地缓存回退、设备兼容加密缓存以及无授权网络入口。

### 1.1 核心交付物核查表

| 交付物类别 | 具体文件 / 产物路径 | 核心职责与设计实现 | 状态 / 验证 |
| :--- | :--- | :--- | :--- |
| **会话访问控制与契约** | [`SteamVaultAccess.kt`](../app/src/main/java/takagi/ru/monica/steam/data/SteamVaultAccess.kt) | `SteamVaultSessionState` 不透明快照；`SteamVaultAccessPolicy` 严格前置策略（锁库/跨库/只读拦截）；`SteamVaultWriteCoordinator` 写端口前强拦截；`SteamVaultAccountLoader` 精确按大小读取 maFile 并在解析后立即 `fill(0)` 零化缓冲；`steamMaFileExpectedAttachmentId` 附件引用校验计算 | 已交付并通过审计 |
| **生产会话桥接与唯一写服务** | [`SteamActiveVaultBridge.kt`](../app/src/main/java/takagi/ru/monica/steam/data/SteamActiveVaultBridge.kt) | `snapshot()` 绑定单库内存会话；`loadAccounts()` 通过 HOME 租约流式读取附件；`upsert/delete` 接入唯一写入器（`KeePassKdbxService.executeWriteSession` + kotpass），携带源修订与会话凭据覆盖，提交后失效缓存并以 `openNativeSession` 重新解码校验标记与附件拓扑一致性，成功后执行 `rebaseAfterCommittedWrite`；无 Room-only 成功 | 已交付并通过审计 |
| **UI 状态与锁定清理** | [`SteamVaultUiState.kt`](../app/src/main/java/takagi/ru/monica/steam/ui/SteamVaultUiState.kt) | `clearedForVaultLock()` 彻底丢弃全部明文账号、TOTP 密钥、当前验证码、确认/待批准登录/已授权设备/市场库存，以及**包含明文导入密码的 `pendingMaFileSteamIdRequest`** | 已交付并通过审计 |
| **表现层生命周期与网络门禁** | [`SteamViewModel.kt`](../app/src/main/java/takagi/ru/monica/steam/ui/SteamViewModel.kt) | 单库模式绑定当前活动会话，无会话保持锁定；**250ms TOTP tick 与 1s 会话监视器**双重轮询锁定与切库；`requireLiveVaultForNetwork()` 前置守卫所有网络入口；确认、登录批准、设备列表、token 刷新与市场/库存**发布结果前复验会话并丢弃迟到响应**；单库模式移除本地账号观察与缓存同步 | 已交付并通过审计 |
| **二维码扫码页适配** | [`SteamQrScannerScreen.kt`](../app/src/main/java/takagi/ru/monica/steam/ui/SteamQrScannerScreen.kt) | 单库模式改用 `SteamActiveVaultBridge.loadAccounts()`，锁定轮询清空选择器，完全不读取 `repository.getAccounts()` | 已交付并通过审计 |
| **网络客户端安全收紧** | [`SteamApiClient.kt`](../app/src/main/java/takagi/ru/monica/steam/network/SteamApiClient.kt) | 针对携带 `access_token` 的 API 请求独立配置客户端，严格关闭 `followRedirects(false)` 与 `followSslRedirects(false)`，严禁凭据被重定向转发到第三方主机；保持既有社区 host/referer 过滤 | 已交付并通过审计 |
| **专属测试与探针套件** | [`app/src/test/java/takagi/ru/monica/steam/kdx13/`](../app/src/test/java/takagi/ru/monica/steam/kdx13/) | 覆盖策略、写协调器、加载器、UI 状态清理、存储落盘探针、源码守卫等 6 个测试类共 25 个单元测试 | **25/25 passed** |
| **实现记录文档** | [`docs/SINGLE_KDBX_KDX13_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX13_IMPLEMENTATION.zh-CN.md) | 记录完整设计决策、数据流、测试覆盖与残余风险 | 已交付 |

---

## 2. 核心架构与安全决策专项审计

### 2.1 关键架构决策审计表

1. **活动库会话是唯一内容与写入权威，彻底消除本地缓存回退**：
   - 在单库模式（`SteamActiveVaultBridge.isSingleVaultMode()`）下，账号加载、保存、删除、备注与刷新 token 统一绑定 `ActiveVaultRuntime` 的内存会话；
   - 彻底移除了对 `SteamDatabase` 的 Room 订阅、DAO 查询与离线持久化；移除了对 `SteamAccountRepository` 兼容加密及 `syncKeePassAccountsCache` 缓存同步的调用；
   - 进程重启或无活动会话时，Steam 页面直接进入锁定状态，绝不回退至旧 Room 账号表或本地未加密草稿。**审查通过**。
2. **maFile 敏感字节按投影大小精确读取并显式零化**：
   - `SteamVaultAccountLoader` 仅处理带有 `Monica.Type=steam_mafile_v1` 标记的合法条目；
   - 附件大小受到 `1 .. MAX_MAFILE_BYTES`（1 MiB）的硬性范围约束；
   - 采用 `readExact` 按活动库元数据声明的大小精确读取，多读或少读均拒绝解析，防止攻击者利用陈旧大小夹带附加字节；
   - 读取得到的明文字节缓冲区在 `finally` 块中通过 `bytes.fill(0)` 显式清零，解析产生的 `SteamAccount` 实例只在本次解锁会话的内存中流转，不落盘。**审查通过**。
3. **唯一写入器与提交后严格磁盘重读复核（No Room-only Success）**：
   - 保存、删除、修改备注、转移与 token 刷新写回统一经由 `SteamVaultWriteCoordinator` 进入 `SteamActiveVaultKdbxWriter`；
   - 严格复用 `KeePassKdbxService.executeWriteSession`，绑定 `lease.sourceRevision` 与会话内存凭据（`sessionCredentialOverride`）；
   - 写入提交后，强制调用 `KeePassKdbxService.invalidateProcessCache`，使用同一凭据重新执行 `openNativeSession`，从磁盘重新解码并核对源修订、条目标记与 `v1:<hash>:<name>` 附件引用；
   - 读回复核一致后才调用 `ActiveVaultRuntime.rebaseAfterCommittedWrite`；若复核失败返回 `DurableNeedsRecovery`，绝不向 UI 返回假冒成功，更不存在 Room-only 成功路径。**审查通过**。
4. **只读来源在写端口前强拦截，源文件绝对不变**：
   - `SteamVaultAccessPolicy` 与 `SteamVaultWriteCoordinator` 将只读（`readOnly = true`）判定置于最前置守卫；
   - 新 maFile 导入、代码密钥导入、登录结果保存、SteamID 补全、备注修改、删除、转移、远程移除认证器以及 token 刷新写回均直接拦截并返回 `ReadOnly`；
   - 单元测试与存储探针证实：只读拦截发生时，底层写入端口调用次数恒为 0，本地库写入为 0，活动库源文件 SHA-256 与文件字节严格保持不变；
   - 只读来源仍允许合法读取账号、计算并展示 TOTP 验证码、浏览确认与库存等无写副作用的网络操作。**审查通过**。
5. **250ms+1s 双重监视器及时清空状态并丢弃迟到网络响应**：
   - **双重监视器机制**：
     - 每 250ms 的 TOTP tick（`updateCodeTick`）在单库无活动会话时立即触发 `failClosedForVaultLock(showMessage = true)`；
     - 每 1s 的会话监视器（`startActiveVaultSessionMonitor`）周期检测锁定、换库与只读位变更并同步更新状态；
   - **敏感状态清空**：`clearedForVaultLock()` 彻底清空账号列表、当前验证码、确认/待批准登录/已授权设备/市场库存，以及**带有明文密码的待处理导入请求（`pendingMaFileSteamIdRequest`）**；
   - **网络防迟到门禁**：所有网络入口（登录、确认、批准、设备、库存、市场、token 刷新）在发起前通过 `requireLiveVaultForNetwork()` 校验会话；在网络响应返回后、发布到 UI 之前，再次复验 `SteamActiveVaultBridge.hasLiveSession()`，锁库后的迟到网络响应直接丢弃并触发闭门清空。**审查通过**。
6. **网络边界防御强化（禁止 HTTP 重定向转发 Token）**：
   - Steam API 请求将 `access_token` 包含在 Query 参数中；
   - `SteamApiClient` 为 API 请求构建了独立的 `apiClient` 实例，显式配置 `.followRedirects(false)` 与 `.followSslRedirects(false)`；
   - API 返回 301/302 重定向时直接按网络失败处理，从根本上防止访问令牌被跨域重定向泄漏至第三方主机；社区客户端继续保持既有严格 host/referer 白名单。**审查通过**。
7. **旧独立 `SteamDatabase` 数据完全隔离**：
   - 单库模式下不再观察本地 `SteamDatabase`，不加载其账号，不执行自动静默迁移；
   - 旧数据表和历史行物理保留，满足分支架构不变量与未来手动迁移/恢复需求。**审查通过**。

---

## 3. 规格 T05、T09、T13–T15 退出条件逐项核对

| 规格编号 | 规格要求 | 实施与实现策略 | 验证证据与结论 |
| :--- | :--- | :--- | :--- |
| **T05** | **只读文件全部入口保护** | 只读来源（`readOnly = true`）下，maFile 保存、备注修改、删除、转移、认证器移除与 token 刷新写回均在写端口前强拦截并返回 `ReadOnly`；只读允许浏览与 TOTP 计算；源文件字节保持不变。 | **通过（Steam 切片）**。<br>• 架构守卫：`SteamVaultWriteCoordinator` 前置拦截，写端口调用为 0。<br>• 测试证据：`SteamVaultAccessPolicyTest`、`SteamVaultWriteCoordinatorTest` 与 `SteamActiveVaultStorageProbeTest` 证实源文件哈希与字节未发生任何变化，端口写入为 0，缓存目录为空。 |
| **T09** | **锁定/切库与迟到结果丢弃** | 锁定或切库时取消运行中任务；250ms+1s 双重监视器及时清空内存敏感状态；网络入口前置校验；确认/登录批准/设备列表/token 刷新/市场库存发布结果前复验，迟到响应直接丢弃。 | **通过（Steam 切片）**。<br>• 架构守卫：`SteamViewModel` 的 `requireLiveVaultForNetwork()` 前置守卫 + 各网络响应 `onSuccess` 处 `hasLiveSession()` 复核门禁 + `clearedForVaultLock()` 彻底清空。<br>• 测试证据：`SteamVaultUiStateTest` 与 `SteamKdx13SourceGuardTest` 验证锁定清空全部明文秘密（包含导入明文密码）及前置/后置校验完整性。 |
| **T13** | **进入 Steam 不生成独立可恢复明文或设备密钥副本** | 进入 Steam 仅从当前活动 KDBX 租约流式读取 maFile 并精确解析；无本地 CEK，无 Room 账号投影，无明文缓存落盘；解析后明文缓冲立即 `fill(0)` 零化。 | **通过（Steam 切片）**。<br>• 架构守卫：`SteamVaultAccountLoader` 零持久化依赖，解析后 `bytes.fill(0)`。<br>• 测试证据：`SteamActiveVaultStorageProbeTest` 证实进入 Steam 加载账号时，缓存目录与本地数据库文件均不产生（文件数为 0）；`SteamKdx13SourceGuardTest` 证实代码零 Room/兼容加密依赖。 |
| **T14** | **存储与诊断检查（模块级落盘探针）** | 探针检查活动库文件、缓存目录与本地数据库写入计数；只读/锁定前后零写操作；可写只写入 KDBX 端口。 | **通过（Steam 模块级切片）**。<br>• 探针证据：`SteamActiveVaultStorageProbeTest` 4 个用例证实只读/锁定保存前后活动库字节不变、端口写入 0、本地库写入 0、缓存目录为空；加载不产生任何临时文件。<br>• 说明：全系统级真实设备 WAL/SHM、日志与偏好审计待 KDX-17 统筹完成。 |
| **T15** | **KDBX 写入失败/冲突/桥接缺失** | 写入经唯一写入器提交；必须携带 live 租约源修订；提交后必须从磁盘重读核对标记与附件引用拓扑并 rebase；冲突返回 `SourceChanged`；复核失败返回 `DurableNeedsRecovery`；无 Room-only 成功。 | **通过（Steam 切片）**。<br>• 架构守卫：`SteamActiveVaultKdbxWriter` 提交后重读磁盘 `verifyUpsert` / `verifyDelete`，rebase 成功才发布 Saved/Deleted。<br>• 测试证据：`SteamVaultWriteCoordinatorTest` 与 `SteamKdx13SourceGuardTest` 验证修订冲突、无写入回退、失败分类与强引用校验。 |

---

## 4. 全量测试与回归验证

本次收口评审独立运行了全部专属 KDX-13 测试类以及 Steam 模块全量测试套件，确认 100% 绿灯通过，无任何回归问题：

### 4.1 JVM 专属单元测试（6 个测试类 25 用例，0 失败，0 错误）

- **`takagi.ru.monica.steam.kdx13.SteamVaultAccessPolicyTest`（5 passed）**：
  - 锁定状态在前置端口前拦截 load、write 和 network；
  - 只读来源允许浏览但拦截所有业务写操作；
  - 只读来源允许非轮换 token 使用，拦截刷新写回；
  - 跨库写入前置拒绝；
  - 无 databaseId 的 live 会话安全失败关闭。
- **`takagi.ru.monica.steam.kdx13.SteamVaultWriteCoordinatorTest`（4 passed）**：
  - 只读拒绝绝不调用底层写入器（端口调用为 0，本地库写入为 0）；
  - 锁定与跨库拒绝绝不调用底层写入器；
  - 活动会话仅调用一次写端口且无本地库写入；
  - 端口异常安全映射为 `WriteFailed`，不产生本地回退成功。
- **`takagi.ru.monica.steam.kdx13.SteamVaultAccountLoaderTest`（6 passed）**：
  - 带标记的 maFile 附件成功解析为账号记录；
  - 未标记条目即便含 maFile 也不展示；
  - 超大附件跳过且不打开内容流；
  - 租约流撤销使整个加载安全失败关闭；
  - 投影大小不匹配时拒绝附件而不截断；
  - 无效 maFile 不产生记录且无本地回退。
- **`takagi.ru.monica.steam.kdx13.SteamVaultUiStateTest`（1 passed）**：
  - 锁定彻底清空所有明文账号秘密与待导入明文密码。
- **`takagi.ru.monica.steam.kdx13.SteamActiveVaultStorageProbeTest`（4 passed）**：
  - 只读保存源文件字节保持不变且零缓存写入；
  - 锁定保存源文件字节保持不变且零缓存写入；
  - 可写保存仅写入活动 KDBX 端口；
  - 进入 Steam 流式读取 maFile 不产生缓存或本地数据库文件。
- **`takagi.ru.monica.steam.kdx13.SteamKdx13SourceGuardTest`（5 passed）**：
  - Steam 写入使用既有 KDBX 写入器并携带租约修订与提交后 rebase；
  - 桥接绝不依赖 `SteamDatabase`、`SteamAccountRepository` 或兼容加密；
  - ViewModel 在锁定、只读与无会话时安全失败关闭；
  - Steam API 访问令牌绝不通过重定向转发；
  - QR 扫码页单库模式不加载本地 Room 账号表。
- **KDX-13 专属套件小计：25/25 全部通过**（执行耗时约 19s）。

### 4.2 Steam 模块全量回归测试（30 个套件 148 用例，0 失败，0 错误）

- 运行命令：`./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.steam.*' --console=plain`
- 结果：**30 test suites, 148 tests, failures = 0, errors = 0, skipped = 1**（1 skipped 为既有历史用例，零新增破坏，执行耗时约 17s）。

### 4.3 编译与静态检查

- 运行命令：`./gradlew :app:compileDebugKotlin --console=plain`
- 结果：`BUILD SUCCESSFUL in 10s`（仅既有 Compose 图标/分割线弃用警告，零错误）。

---

## 5. 残余风险与前瞻审计项（明确记录）

1. **风险关卡 G1 判定**：
   - **结论：风险关卡 G1 仍不可判定通过**。
   - 依据：G1 作为单 KDBX 架构的核心技术关卡，要求全系统（包含正式写入恢复协议 KDX-16、全系统落盘/日志与设备密钥集成审计 KDX-17 等）全面闭环。Steam 切片的成功收口是 M2 里程碑的重要支撑，但不能单独判定 G1 通过。
2. **回收站条目过滤（Recycle Bin Filter）**：
   - 当前 `ActiveVaultEntry` 投影由通用读模型构建，未包含 KeePass 回收站（Recycle Bin）元数据标记；
   - 若用户在 KeePass 中将带有 Steam 标记的条目移入回收站，在 Monica 单库模式下该条目仍可能被加载；后续应在通用投影层为 `ActiveVaultEntry` 增加非秘密的回收站标识并予以过滤。
3. **`DurableNeedsRecovery` 幂等重试限制**：
   - 若 KDBX 文件已持久化落盘，但读回复核或 rebase 阶段发生故障（返回 `DurableNeedsRecovery`），当前未引入持久化 idempotency key；若用户未重新加载而立即重复导入同一账号，可能会创建重复条目。该项将在 KDX-16 正式恢复协议中统一处理。
4. **加载诊断计数简化**：
   - 新 `SteamVaultAccountLoader` 专注于安全失败关闭与内存零化，未保留旧 `SteamKeePassLoadReport` 中的缺失附件/无效格式计数等细粒度统计，UI 侧诊断信息略有简化。
5. **设备与 Release 级未覆盖项**：
   - 本次评审完成 JVM 级别逻辑与模块级落盘探针验证；真机/模拟器环境下的锁屏、进程死亡、真实 Steam 网络环境、只读 SAF 存储以及 Release/R8 混淆验证，统一留待后续阶段（KDX-17/18）统筹完成。
6. **JVM 字符串内存驻留现实**：
   - 本实现严格做到了明文 `ByteArray` 缓冲区在解析后通过 `fill(0)` 零化；但 JSON 库解析出的 JVM String 对象受 Java 运行时管理，在垃圾回收前可能短暂驻留内存堆。此项符合 Android 平台运行时的通用安全边界现实。

---

## 6. 收口裁决

综合上述审计事实与全量测试证据：
- **KDX-13 交付物完备，代码设计严密，架构不变量与安全守卫坚固**；
- **核心架构决策经受了完备的 JVM 单元测试与落盘探针校验，25 个专属用例全量通过，Steam 全套件 148 用例全绿回归**；
- **彻底消除了旧 `SteamDatabase` 本地缓存回退与兼容加密依赖；写操作严格接入唯一写入器与提交后磁盘重读复核；只读来源写端口前强拦截；250ms+1s 双重监视器与网络防迟到门禁闭环运行；API 重定向严格禁止**；
- **明确记录了回收站元数据过滤等残余风险，确认风险关卡 G1 维持未通过状态**；
- **未修改 Room schema、未触碰共享 DAO、未改动 FeatureFlags、未破坏 0=1 守卫**；
- **裁决结果**：**同意 KDX-13 父任务正式收口，状态更新为 `已完成`**；**下一建议任务为 KDX-16（正式写入恢复实现）或 KDX-15（备份恢复与明文导出）**。
