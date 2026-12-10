# 单 KDBX：KDX-08 OTP、笔记、卡包及其他内容类型适配父任务收口评审

- **任务 ID**：`KDX-08`（其他内容类型适配：OTP、独立笔记、密码备注与嵌入式笔记、银行卡、证件、账单地址、支付账户及嵌入式卡包）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-08 满足全部退出条件，正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `f245254e`。

---

## 1. 评审背景与子任务交付核查

KDX-08 负责在单 KDBX 架构下对既有密码以外的所有通用业务内容类型进行纵向闭环接入。依据 KDX-01 内容类型清单，本任务划分为两个协同子切片：
1. **`KDX-08-A`（OTP 与独立笔记切片）**：接入 TOTP 动态验证码计算（HOTP 显式不可用）、独立笔记正文详情隔离、密码备注与 `boundNoteId` 保护、嵌入式笔记只读以及读写并发门闩机制；
2. **`KDX-08-B`（银行卡、证件、账单地址与支付账户切片）**：接入四类既有卡包内容（`BANK_CARD`、`DOCUMENT`、`BILLING_ADDRESS`、`PAYMENT_ACCOUNT`），实现类型化草稿、敏感值掩码（卡号/CVV/证件号/账户 ID）、嵌入式卡包只读以及读回校验完整投影。

### 1.1 子切片交付物核查表

| 子切片 | 交付物类别 | 具体文件 / 产物路径 | 状态 / 提交 SHA |
| :--- | :--- | :--- | :--- |
| **KDX-08-A** | 核心内容字段与投影 | [`ActiveVaultContentFields.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentFields.kt)、[`ActiveVaultOtpProjection.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultOtpProjection.kt) | 已交付 (`ea1d3edb`) |
| | 嵌入读取与并发门闩 | [`ActiveVaultEmbeddedContentReader.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultEmbeddedContentReader.kt)、[`ActiveVaultHomeRead.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultHomeRead.kt) (`ActiveVaultReadMutationGate`) | 已交付 (`ea1d3edb`) |
| | ViewModel 与表现面板 | [`ActiveVaultContentReadViewModel.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadViewModel.kt)、[`ActiveVaultContentPane.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentPane.kt) | 已交付 (`ea1d3edb`) |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX08A_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX08A_IMPLEMENTATION.zh-CN.md) | 已交付 (`ea1d3edb`) |
| | 专属单元测试 | `ActiveVaultContentIsolationTest` (5)、`ActiveVaultContentReadTest` (10)、`ActiveVaultContentWriteTest` (10)、`ActiveVaultReadMutationGateTest` (4) | **29/29 passed** |
| | 模拟器验收证据 | [`docs/verification/kdx08a-device/`](verification/kdx08a-device/)（11 份 uiautomator XML，FATAL=0） | 已归档 (`ea1d3edb`) |
| **KDX-08-B** | 钱包字段投影与敏感掩码 | [`ActiveVaultWalletProjection.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultWalletProjection.kt)（敏感字段识别、掩码、回填） | 已交付 (`ea1d3edb`) |
| | 读回校验草稿完整投影 | [`ActiveVaultWriteIdentity.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultWriteIdentity.kt) (`toContentVerificationDraft`)、[`ActiveVaultPasswordWriteBridge.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWriteBridge.kt) | 已交付 (`ea1d3edb`) |
| | 嵌入式卡包只读聚合 | [`ActiveVaultEmbeddedContentReader.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultEmbeddedContentReader.kt)、[`ActiveVaultContentReadModel.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadModel.kt) | 已交付 (`ea1d3edb`) |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX08B_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX08B_IMPLEMENTATION.zh-CN.md) | 已交付 (`ea1d3edb`) |
| | 专属单元测试 | `ActiveVaultWalletIsolationTest` (5)、`ActiveVaultWalletReadTest` (10)、`ActiveVaultWalletWriteTest` (11) | **26/26 passed** |
| | 模拟器验收证据 | [`docs/verification/kdx08b-device/`](verification/kdx08b-device/)（14 份 uiautomator XML，FATAL=0） | 已归档 (`ea1d3edb`) |

---

## 2. 核心架构决策与关键问题修复审计

### 2.1 架构决策审计
1. **复用唯一写入器（No Parallel Write Pipeline）**：
   - 所有 6 类扩展条目（TOTP、独立笔记、银行卡、证件、账单地址、支付账户）均统一表示为内容类型化草稿（`ActiveVaultPasswordDraft` / `ActiveVaultWalletDraft`），经由 `ActiveVaultPasswordWriteService` 与 `ActiveVaultKdbxMutationPort` 走唯一的持久化、缓存失效、重开复核与 rebase 链路；
   - 彻底杜绝了为不同数据类型开辟旁路写入器或维护多套会话的隐患。**审查通过**。
2. **嵌入式内容（笔记与卡包）严格只读**：
   - 嵌入式笔记（`monica.content.wallet.note`）与嵌入式卡包（`monica.content.wallet.*`）按 KDX-05-B 父/子身份确定性映射挂载在父项详情中展示；
   - 明确不提供直接写入或编辑入口，避免在未完成复合条目事务保障前破坏父项完整性。**审查通过**。
3. **列表/搜索元数据隔离与敏感值掩码**：
   - 列表与搜索索引仅含非敏感元数据（标题、类型、分组、副标题）；
   - 笔记正文、OTP 密钥、银行卡号、CVV、证件号、账号均不进入索引；
   - 详情中的卡号/CVV/证件号/账号默认掩码并提供显式 `Show` 点按。**审查通过**。

### 2.2 生产真实问题修复审计
1. **写读并发误锁与 `ActiveVaultReadMutationGate` 门闩（KDX-08-A）**：
   - 写入替换 KDBX 后、rebase 与读会话重建期间，ViewModel 的 2 秒轮询读曾将旧会话误判为 `SourceChanged` 并触发整库误锁；
   - 引入读写并发门闩，在写操作期间置位，轮询直接返回当前状态而不触发校验；门闩解除后恢复正常，外部真实修订变化仍严格失败关闭。**修复合理受控**。
2. **ViewModel 默认 Key 冲突（KDX-08-A）**：
   - OTP 与笔记 ViewModel 曾共用默认 key 导致笔记页复用 OTP 实例；修复为 `active_vault_content_otp` 与 `active_vault_content_note` 显式 key，并增补了源码隔离守卫。**修复有效**。
3. **换库后重新解锁导航（KDX-08-A）**：
   - 换库锁定时应用已处认证态，重新解锁后未触发导航；修复为在 `onVaultOpened` 时显式导航回 Main，仅改导航不改授权判定。**修复有效**。
4. **生产写桥丢弃 `secureItem` 导致读回失败（KDX-08-B）**：
   - 钱包条目新建时漏传 `secureItem`，导致 `ActiveVaultContentFields.verify()` 校验失败误触发 `DurableNeedsRecovery`；修复为 `toContentVerificationDraft()` 完整携带 `secureItem` 并增补了四类型读回回归。**修复有效**。
5. **重叠读会话在 rebase 后的重建重试（KDX-08-B）**：
   - 与提交重叠的读操作在收到 `SourceChanged` 时，读协调器先尝试从当前活动授权重建一次；无法取得合法新租约时才失败关闭并撤销。**修复有效**。

---

## 3. 规格与退出条件逐项核对

依据跟踪表退出条件要求：
> “退出条件：每个类型有读、写、只读、撤销及落盘探针结果；无 Room-only 成功或隐含旧缓存回退。”

| 检查维度 | 具体内容类型 | 读/查表现 | 写/改/删表现 | 只读外部库表现 | 撤销/锁定表现 | 落盘探针与重开验证 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **认证器** | **TOTP** | 列表仅元数据；验证码按需计算；HOTP 不可用 | 新建、修改、删除；旧侧车字段清理 | 写入口隐藏；写端口前置拒绝且源不变 | 显式锁定清空；超时撤销；重启无旧内容 | 重新开库校验验证码周期与账号一致 |
| **文本** | **独立笔记** | 列表仅标题/元数据；正文仅在详情可见 | 新建、编辑正文、删除；`boundNoteId` 保留 | 写入口隐藏；写端口前置拒绝且源不变 | 显式锁定清空；重启无旧内容 | 重新开库校验笔记正文完好持久化 |
| | **嵌入式笔记** | 详情挂载只读展示 | 严格只读，无写入口 | 严格只读，无写入口 | 随父项一同撤销/清空 | 保持父项 KDBX 原生结构 |
| **卡包** | **银行卡** | 列表无卡号/CVV；详情掩码显示 | 新建、编辑、删除；清空字段删除 | 写入口隐藏；写端口前置拒绝且源不变 | 显式锁定清空；重启无旧内容 | 重新开库校验卡片昵称与字段一致 |
| | **证件** | 列表仅类型；详情证件号掩码 | 新建、编辑、删除；JSON 合并更新 | 写入口隐藏；写端口前置拒绝且源不变 | 显式锁定清空；重启无旧内容 | 重新开库校验敏感证件数据完好持久化 |
| | **账单地址** | 列表仅国家/城市；明细仅详情可见 | 新建、编辑、删除；保留基线字段 | 写入口隐藏；写端口前置拒绝且源不变 | 显式锁定清空；重启无旧内容 | 重新开库校验地址各字段持久化 |
| | **支付账户** | 列表仅提供商；账号/ID 详情掩码 | 新建、编辑、删除；保留未暴露字段 | 写入口隐藏；写端口前置拒绝且源不变 | 显式锁定清空；重启无旧内容 | 重新开库校验账户信息完整持久化 |
| | **嵌入式卡包** | 详情挂载只读分组 | 严格只读，无写入口 | 严格只读，无写入口 | 随父项一同撤销/清空 | 保持父项 KDBX 原生结构 |
| **通用不变量** | **零 Room 回退** | 拒绝正数 Room id 与旧前缀 | 经由 KDBX 真实提交，无 Room-only 成功 | 端口调用计数为 0 | 失败关闭，不读旧缓存 | 存储探针确认零明文/设备秘密落盘 |

---

## 4. 全量测试与回归验证

本次收口复核运行了 KDX-08 专属全部 7 个测试类以及跨模块关联测试，并在最新 HEAD (`f245254e`) 上确认通过：

### 4.1 JVM 专属单元测试（7 类 55 用例，0 失败，0 错误）
- **KDX-08-A 套件（29 用例全部通过）**：
  - `takagi.ru.monica.keepass.kdx08a.ActiveVaultContentIsolationTest`：**5 passed**；
  - `takagi.ru.monica.keepass.kdx08a.ActiveVaultContentReadTest`：**10 passed**；
  - `takagi.ru.monica.keepass.kdx08a.ActiveVaultContentWriteTest`：**10 passed**；
  - `takagi.ru.monica.keepass.kdx08a.ActiveVaultReadMutationGateTest`：**4 passed**。
- **KDX-08-B 套件（26 用例全部通过）**：
  - `takagi.ru.monica.keepass.kdx08b.ActiveVaultWalletIsolationTest`：**5 passed**；
  - `takagi.ru.monica.keepass.kdx08b.ActiveVaultWalletReadTest`：**10 passed**；
  - `takagi.ru.monica.keepass.kdx08b.ActiveVaultWalletWriteTest`：**11 passed**。
- **KDX-08 专属用例小计：55/55 全部通过**（执行耗时约 18s）。

### 4.2 跨模块与核心回归测试（21 类 168 用例全部通过）
- 覆盖 KDX-05-A/B、KDX-06-A/B、KDX-07（含 UI 状态机 13 用例）、KDX-08-A/B 以及启动语义测试，执行结果：**168/168 全部通过**。

### 4.3 模拟器宿主验收
- `docs/verification/kdx08a-device/`（11 份 XML）与 `docs/verification/kdx08b-device/`（14 份 XML）完整覆盖了各类型 CRUD、掩码、搜索隔离、只读拒绝、锁定清空与 force-stop 重启，全程 `FATAL EXCEPTION = 0`。

---

## 5. 残余风险与前瞻审计项（明确记录）

1. **风险关卡 G1 判定**：
   - **结论：G1 仍不可判定通过**。
   - 依据：全系统关卡 G1 要求覆盖 Passkey（KDX-11）、附件（KDX-12）、Steam（KDX-13）、凭据变更与中断恢复（KDX-16）及全量内存/落盘审计（KDX-17）。通用内容切片的收口是必要里程碑，但不能替代整体安全裁决。
2. **嵌入式卡包只读约束**：
   - 嵌入式卡包目前仅支持挂载展示，不支持直接在父项内编辑或新建；如需支持嵌入式内容的写回，需在独立规划中设计父项复合字段原子提交协议。
3. **地址明细掩码策略**：
   - 目前地址详情按设计完整展示明细，未如卡号般加星号掩码；若后续产品有掩码诉求，可作为体验增强单独配置。

---

## 6. 收口裁决

综合上述审计事实：
- **KDX-08-A 与 KDX-08-B 均已达到既定交付要求与工程质量标准**；
- **6 类通用业务内容（TOTP、笔记、银行卡、证件、地址、支付账户）及 2 类嵌入式内容全面覆盖**；
- **每个类型均有读、写、只读、撤销及落盘探针结果，无 Room-only 成功或旧缓存回退**；
- **未修改 Room schema、未触碰 FeatureFlags、未破坏 0=1 守卫、未清空 `boundNoteId`**；
- **裁决结果**：**同意 KDX-08 父任务正式收口，状态更新为 `已完成`**。
