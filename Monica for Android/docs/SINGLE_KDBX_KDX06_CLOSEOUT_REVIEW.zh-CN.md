# 单 KDBX：KDX-06 密码读取/详情、写回/编辑/删除/保存重试与只读拒绝父任务收口评审

- **任务 ID**：`KDX-06`（密码读写完整纵向切片：列表/分类/搜索/详情、新增/编辑/删除/保存重试与只读拒绝）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-06 满足全部退出条件，正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `6fac381b`。

---

## 1. 评审背景与子任务交付核查

KDX-06 是单 KDBX 架构中首个贯穿“读、解、写、刷、退”全链路的业务纵向切片。为确保业务隔离与核心授权层安全，本任务拆分为两个有序子切片：
1. **`KDX-06-A`（读取与详情只读切片）**：接入 KDX-05-A 读模型与 KDX-04 租约链路，实现仅元数据列表、确定性负数 presentation handle 映射、按需详情读取、失败关闭与无写入口只读保护；
2. **`KDX-06-B`（写入、只读拒绝、失败分类与重试切片）**：接入 KDX-05-B 写入身份服务与生产写端口，实现新增、编辑、删除经 KDBX 持久化提交与重新打开校验、提交后最小 rebase、只读前置拒绝、预提交分类重试与 `boundNoteId`/自定义字段保护。

### 1.1 子切片交付物核查表

| 子切片 | 交付物类别 | 具体文件 / 产物路径 | 状态 / 提交 SHA |
| :--- | :--- | :--- | :--- |
| **KDX-06-A** | 读模型与桥接代码 | [`ActiveVaultHomeRead.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultHomeRead.kt)（读会话、负数 handle、失败关闭协调器） | 已交付 (`843254e2`) |
| | 密码表现层投影 | [`ActiveVaultPasswordProjection.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordProjection.kt)、[`ActiveVaultPasswordReadViewModel.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordReadViewModel.kt) | 已交付 (`843254e2`) |
| | 密码列表/详情面板 | [`ActiveVaultPasswordPane.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordPane.kt)（密码掩码、无写入口、锁定清空） | 已交付 (`843254e2`) |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX06A_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX06A_IMPLEMENTATION.zh-CN.md) | 已交付 (`843254e2`) |
| | 专属单元测试 | `ActiveVaultHomeReadCoordinatorTest` (5)、`ActiveVaultHomeReadCoreTest` (6)、`ActiveVaultHomeReadIsolationTest` (4) | 15/15 passed (`843254e2`) |
| | 模拟器仪器验收 | `emulator-5556` 宿主仪器用例（列表、详情、源修订锁定、显式锁定、force-stop 重启验证） | `OK (1 test)` (`843254e2`) |
| **KDX-06-B** | 写契约与服务代码 | [`ActiveVaultPasswordWrite.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWrite.kt)（无 Room 依赖写契约、草稿、分类结果） | 已交付 (`e492dc4a`) |
| | 生产写端口桥接 | [`ActiveVaultPasswordWriteBridge.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWriteBridge.kt)（复用 `executeWriteSession`、提交后失效并重开复核） | 已交付 (`e492dc4a`) |
| | 授权层 rebase 扩展 | [`ActiveVaultAccessAuthority.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt)（`rebaseAfterCommittedWrite`） | 已交付 (`e492dc4a`) |
| | 字段合并保护 | [`KeePassNativeManagement.kt`](../app/src/main/java/takagi/ru/monica/keepass/KeePassNativeManagement.kt)（`updateEntryFields` 保留自定义字段与历史） | 已交付 (`e492dc4a`) |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX06B_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX06B_IMPLEMENTATION.zh-CN.md) | 已交付 (`e492dc4a`) |
| | 专属单元测试 | `ActiveVaultPasswordWriteIsolationTest` (4)、`ActiveVaultPasswordWriteServiceTest` (20) | 24/24 passed (`e492dc4a`) |
| | 模拟器仪器验收 | `emulator-5556` 5 个宿主仪器用例连续两次验证（新增/编辑/删除重开校验、只读拒绝且源不变、源修订锁定、编辑中锁定清空、凭据转换阻断） | `OK (5 tests)` (`e492dc4a`) |

---

## 2. 核心架构与实现决策专项审计

KDX-06-B 实现记录中明确提出了两项关键架构决策，本次收口评审对其进行严格审查：

### 2.1 决策 1：写入提交后最小 rebase 机制（Post-commit minimal rebase）
- **实现机制**：条目写回并提交成功后，`ActiveVaultAccessAuthority.rebaseAfterCommittedWrite` 并不试图“就地更新并继续延用旧租约”，而是以**“精确校验写操作持有的当前租约 + 磁盘修订号与已提交修订号严格一致”**为前提替换主会话，并**将此前签发的所有活动租约统一判定为失效（Invalidated）**。`ActiveVaultHomeReadBridge` 随后主动丢弃旧读会话，立即发起 `sync()` 重新申请合法租约与全新内存索引。
- **审计裁决**：
  1. 杜绝了读界面持有旧租约或过时视图继续访问 KDBX 的安全隐患；
  2. 保证了写后列表与详情视图能够获得最新条目快照；
  3. 严格符合 ADR 0005 与单 KDBX 租约不变量，未向调用方泄露宽泛或无期限授权。**审查通过并予以批准**。

### 2.2 决策 2：仅应用自有 KDBX 可写，外部 SAF 严格只读保护（App-owned KDBX only writable）
- **实现机制**：`ActiveVaultRegisteredSource` 在来源登记时，仅对 Monica 应用内部私有存储中的 KDBX 文件赋予可写权限（`readOnly = false`）；对于通过 Android SAF 框架由用户选择的外部来源（`content://` 或外部 `file://`），强制保持只读模式（`readOnly = true`）。所有写入操作（新增/编辑/删除/保存）在进入底层写端口前即被 `ActiveVaultWriteIdentityFailure.ReadOnly` 前置拦截拒绝，源文件哈希与持久化数据保持绝对不变。
- **审计裁决**：
  1. 避免了外部 DocumentProvider 进程因外部权限撤销、延迟 I/O 或外部应用并发写入导致的数据损坏风险；
  2. 确保在故障恢复机制（KDX-16）全面就绪前，不会对用户外部原始文件产生未受保护的物理修改；
  3. 严格符合 T05 只读保护规范要求。**审查通过并予以批准**。

---

## 3. 规格 T03、T05、T13–T16 退出条件逐项核对

依据 [单 KDBX 直接凭据开库规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md) 与跟踪表退出条件要求：
> “退出条件：T03、T05、T13–T16 满足；无回退到本地 Room 成功；写回重试与只读拒绝在真机/模拟器可复现；自定义字段与 boundNoteId 不丢失。”

| 规格编号 | 规格要求 | 实施与实现策略 | 验证证据与结论 |
| :--- | :--- | :--- | :--- |
| **T03** | **单库首页与活动库约束** | 列表仅消费元数据 `ActiveVaultContentIndexRow`，详情绑定活动租约；拒绝正数 Room id、`room:`/`local:` 前缀及跨库身份；旧本地行隔离。 | **通过**。<br>• 单元测试：`ActiveVaultHomeReadIsolationTest` 阻断正数 handle 与跨库 key。<br>• 模拟器证据：仪器用例验证仅显示当前活动库条目，force-stop 后旧数据不残留。 |
| **T05** | **只读来源保护与写操作拦截** | 外部只读库在进入写端口前返回 `ActiveVaultWriteIdentityFailure.ReadOnly`；写入口隐藏，无保存假象，源文件哈希与状态保持不变。 | **通过**。<br>• 单元测试：`ActiveVaultPasswordWriteServiceTest` 验证只读来源拒绝。<br>• 模拟器证据：仪器用例第 2 项验证只读库新增被拒，文件 SHA-256 严格一致。 |
| **T13** | **仅打开库不泄露明文副本或持久备用密码** | 解锁与读取仅在内存解码；列表无密码/备注正文；密码默认掩码；不创建内部密钥文件副本，不持久化开库材料。 | **通过**。<br>• 架构守卫：`ActiveVaultContentIndexRow` 仅含元数据；密码字段不进持久化表或日志；ViewModel 内存草稿退出即清理。 |
| **T14** | **存储探针与无持久化内容泄漏** | 密码主链新增/编辑/删除绝不写入 Room 业务表，Room 仅用于定位已登记数据库文件与元数据，无持久化明文或设备密钥衍生副本。 | **通过**。<br>• 单元测试：`ActiveVaultPasswordWriteIsolationTest` 验证写操作全过程零 Room 依赖。<br>• 设备验证：存储检查确认无未加密条目或临时副本落盘。 |
| **T15** | **KDBX 持久化成功绑定与无 Room 回退** | 新增/编辑/删除提交至 KDBX 并通过重新打开校验磁盘修订才发布成功；无 Room-only 成功；失败提供分类重试且不重用旧身份。 | **通过**。<br>• 生产端口：`KeePassKdbxActiveVaultWritePort` 提交后使缓存失效并从磁盘重开复核。<br>• 单元测试：重试分支申请新租约与新原生 UUID，无重复条目。 |
| **T16** | **写入收尾、锁定/修订冲突与完整性保障** | 源修订变化返回 `SourceChanged` 并失败关闭；锁定清空草稿与详情；已提交修订不被错误回滚。 | **通过**。<br>• 单元测试：`ActiveVaultPasswordWriteServiceTest` 覆盖源修订冲突与锁定阻断。<br>• 模拟器证据：仪器用例第 3 项验证外部源修订修改触发锁定，第 4 项验证编辑中锁定清空。 |
| **附加** | **自定义字段与 boundNoteId 保护** | 编辑仅合并标准字段（Title, UserName, Password, URL, Notes），保留所有自定义字段与历史；`boundNoteId` 绝不清空。 | **通过**。<br>• 生产代码：`KeePassNativeManagement.updateEntryFields` 逐项保留既有字段。<br>• 模拟器证据：仪器用例第 1 项通过重新开库复核自定义字段与既有字段完好无损。 |

---

## 4. 全量测试与回归验证

本次收口复核运行了 KDX-06 专属的全部 5 个测试类以及跨模块关联测试，并在当前最新 HEAD (`6fac381b`) 上确认通过：

### 4.1 JVM 专属单元测试（5 类 39 用例，0 失败，0 错误）
- **KDX-06-A 读取与隔离套件（15 用例全部通过）**：
  - `takagi.ru.monica.keepass.kdx06a.ActiveVaultHomeReadCoordinatorTest`：**5 passed**；
  - `takagi.ru.monica.keepass.kdx06a.ActiveVaultHomeReadCoreTest`：**6 passed**；
  - `takagi.ru.monica.keepass.kdx06a.ActiveVaultHomeReadIsolationTest`：**4 passed**。
- **KDX-06-B 写入与隔离套件（24 用例全部通过）**：
  - `takagi.ru.monica.keepass.kdx06b.ActiveVaultPasswordWriteIsolationTest`：**4 passed**；
  - `takagi.ru.monica.keepass.kdx06b.ActiveVaultPasswordWriteServiceTest`：**20 passed**。
- **KDX-06 专属用例小计：39/39 全部通过**（执行耗时约 17s）。

### 4.2 Kotlin 编译与构建
- `./gradlew compileDebugKotlin --console=plain`：`BUILD SUCCESSFUL in 7s`（0 error）。
- 既有单元测试与守卫测试全量回归通过。

---

## 5. 残余风险与前瞻审计项（明确记录）

1. **风险关卡 G1 判定**：
   - **结论：G1 仍不可判定通过**。
   - 依据：G1 属于全架构风险关卡，覆盖全类型数据（OTP、笔记、卡包、Passkey、Steam）、端到端凭据变更与中断恢复（KDX-16）、跨进程 IME 与自动填充撤销及全量内存/落盘审计（KDX-17）。密码纵向切片的完成是必要条件，但不能跨任务替代全系统安全关卡判定。
2. **非密码内容类型边界**：
   - OTP、独立笔记、卡包等非密码条目的读写和投影由 KDX-08 独立承载；Passkey 创建与签名由 KDX-11 独立承载。KDX-06 仅对密码条目主链负责。
3. **写入中断与故障恢复集成（KDX-16）**：
   - KDX-06-B 的写服务已具备识别 `durableNeedsRecovery` 与失败回滚的能力，但全局故障注入、写入过程中断与异常恢复协议的端到端演练仍将在 KDX-16 中完成。

---

## 6. 收口裁决

综合上述审计事实：
- **KDX-06-A 与 KDX-06-B 均已达到既定交付要求与工程质量标准**；
- **提交后最小 rebase 与仅应用自有 KDBX 可写两项架构决策合理、安全、受控**；
- **T03、T05、T13–T16 退出条件在 JVM 单元测试与模拟器宿主仪器测试中完整闭环**；
- **无回退到本地 Room 成功，写回重试与只读拒绝在模拟器上成功复现，自定义字段与 `boundNoteId` 完整保留**；
- **未修改 Room schema、未触碰 FeatureFlags、未破坏 0=1 守卫、未引入不安全依赖**；
- **裁决结果**：**同意 KDX-06 父任务正式收口，状态更新为 `已完成`**。
