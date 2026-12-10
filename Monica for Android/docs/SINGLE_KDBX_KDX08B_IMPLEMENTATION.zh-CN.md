# 单 KDBX：KDX-08-B 银行卡、证件、账单地址与支付账户接入活动库

状态：**KDX-08-B 已实现，并通过 JVM 与 `emulator-5556` Debug 验证**。KDX-08 仍为 `进行中`；T03/T05 仅部分覆盖，**不得据此宣称通过**；G1 仍**不可判定通过**。

日期：2026-10-23。分支：`no-bitwarden`。基线：`ea1d3edb`（KDX-08-A 已提交，开始前 `git status --short` 无输出）。设备：`emulator-5556`（`sdk_gphone16k_x86_64`、Android 17 / API 37、x86_64）。所有设备结论仅代表模拟器 Debug 验证，不代表真机或 Release 通过。设备操作只使用虚构口令与本地虚构 KDBX（`kdx08b-demo`、`kdx08b_ro`），未使用真实用户密码、密钥或真实库。

## 1. 范围与决策

### 1.1 本切片做什么

按 KDX-01 内容类型清单逐项接入活动库，本切片覆盖**银行卡、证件、账单地址、支付账户**四类既有卡包内容：

| 类型 | 列表 | 详情 | 搜索 | 新建 | 编辑 | 删除 | 只读来源 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 银行卡 `BANK_CARD` | 标题/银行 | 全部字段，卡号/CVV 掩码 | 仅元数据 | 是 | 是 | 是 | 拒绝 |
| 证件 `DOCUMENT` | 标题/类型 | 全部字段，证件号掩码 | 仅元数据 | 是 | 是 | 是 | 拒绝 |
| 账单地址 `BILLING_ADDRESS` | 标题/城市·国家 | 全部字段 | 仅元数据 | 是 | 是 | 是 | 拒绝 |
| 支付账户 `PAYMENT_ACCOUNT` | 标题/提供商 | 全部字段，账户 ID/账号掩码 | 仅元数据 | 是 | 是 | 是 | 拒绝 |
| 嵌入式卡包内容 | 不投影 | 父项详情中只读分组 | 不索引 | 否 | 否 | 否 | 只读 |

共同约束：

- 列表与搜索只包含标题、类型、分组、可用性等元数据；卡号、CVV、证件号、地址明细、备注正文只在显式打开详情后读取。
- 详情中的敏感值默认掩码，需在详情内显式点按 `Show` 才显示。
- 写入复用唯一写入器 `ActiveVaultPasswordWriteService` 与 `ActiveVaultKdbxMutationPort`，通过内容类型化草稿表达；不存在并行写入路径。
- 写入身份只来自已提交 KDBX 原生 UUID（`kdbx:<databaseId>:<nativeUuid>`）；正数、`room:`、`local:` 旧身份与嵌入式子键在端口前拒绝。
- 提交后读回校验、rebase、失败分类、提交前重试沿用 KDX-06-B；不新增写路径。
- 只读外部来源（`content://`/`file://`）显示 Read-only，不渲染新增/编辑/删除入口，授权与 ViewModel 在端口前拒绝写入，源文件字节不变。
- 锁定、后台超时、进程重启、换库、源修订变化清空列表/详情/编辑器，失败关闭，不回退 Room 或旧投影。
- 嵌入式银行卡/证件/地址按 KDX-05-B 父/子身份只读读取，不提供写入口；嵌入式内容不进入列表与搜索索引。
- 密码备注与 `boundNoteId` 保持 KDX-08-A 行为：编辑密码其他内容不清空旧关联字段，不恢复密码—独立笔记关联（`FeatureFlags.ENABLE_PASSWORD_BOUND_NOTES` 恒为 `false`）。

### 1.2 明确不做什么

- KDX-09 自动填充、KDX-10 输入法、KDX-11 Passkey、KDX-12 附件、KDX-13 Steam。
- Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags` 修改。
- 删除/清空/迁移/覆盖旧 Room 行、密文或密钥。
- 新密码学依赖、KDBX 格式变化、Bitwarden/MDBX/附近同步/KeePass 远程同步。
- 嵌入式卡包内容的写入（父项字段补丁）；只读边界见第 6 节。
- Release/R8 与推送。

### 1.3 实现决策

1. **类型化草稿，复用唯一写入器**
   - `ActiveVaultWritableKind` 增加 `BANK_CARD`、`DOCUMENT`、`BILLING_ADDRESS`、`PAYMENT_ACCOUNT`。
   - `ActiveVaultWalletDraft(kind, data, notes)` 携带 KDBX 原生 JSON 载荷；`ActiveVaultPasswordDraft`、`ActiveVaultCreateDraft` 通过可选 `secureItem` 传递。
   - 字段构造集中在 `ActiveVaultContentFields.createFields/updateFields/removeFieldsFor/verify`：银行卡使用标准字段 + `MonicaItemType=BANK_CARD` + 独立卡片字段；证件/地址/支付使用标准字段 + `MonicaItemType=<KIND>` + 加密 `MonicaItemData` JSON。
   - 编辑时保留未暴露的 JSON 成员（`walletBaseJson` 合并基线）；银行卡只补丁受管卡片字段并删除被清空的字段。
2. **列表/详情/搜索隔离**
   - 索引行只来自活动库元数据；证件/地址/支付的副标题从 `MonicaItemData` 解码非敏感元数据（类型、城市/国家、提供商），不投影敏感值。
   - 详情只在显式打开后读取；敏感字段由 `ActiveVaultWalletProjection` 标记并在 UI 掩码。
3. **嵌入式卡包内容只读**
   - `ActiveVaultEmbeddedContentReader.embeddedWallet()` 读取 `monica.content.wallet.bank_card|document|address`，按 KDX-05-B 子身份 `#hex("embedded-wallet:<slot>")` 解析，挂在密码详情中只读展示；不写父项、不进入列表/搜索。
4. **只读来源拒绝写入**
   - 外部 `content://`/`file://` 注册为只读；VC 不渲染写入口，写入服务在端口调用前返回 `ReadOnly`，测试断言端口调用次数为 0、文件 SHA-256 不变。
5. **失败关闭**
   - 锁定/过期/换库/源修订变化由既有授权与读协调器清空全部内容；读操作在 `SourceChanged` 时只允许从**当前活动授权**重建一次，真实外部修订无法取得新租约，仍然失败关闭。

### 1.4 本切片修复的两个真实问题

1. **生产写桥丢弃 `secureItem` 导致新建钱包条目读回失败**
   - 现象：设备上每次新建银行卡/证件/地址/支付账户后，KDBX 已提交且重新打开后数据存在，但应用立即进入 `Vault locked / SourceChanged`。
   - 根因：`ActiveVaultPasswordWriteBridge.toContentDraft()` 把 `ActiveVaultCreateDraft` 投影为读回校验草稿时漏掉 `secureItem`；`ActiveVaultContentFields.verify()` 对钱包类型要求 `secureItem` 非空，读回因此判定失败并返回 `DurableNeedsRecovery`（`read-back-verification-failed`），随后清空并锁定。
   - 修复：新增 `ActiveVaultCreateDraft.toContentVerificationDraft()`，显式携带 `secureItem`，生产桥统一使用该投影；新增 JVM 回归用例对四类钱包逐一走“字段写入 → 条目映射 → 读回校验”。
   - 该缺陷是 KDX-08-B 新增类型才触发的生产路径缺口；KDX-08-A 的 OTP/笔记无 `secureItem`，未受影响。
2. **与提交重叠的读校验把刚 rebase 的会话误锁**
   - 现象：写替换 KDBX 约需 2–4 秒（Argon2 编码），期间 2 秒轮询读若仍持有提交前会话，会在 rebase 后返回 `SourceChanged` 并撤销**新**会话。
   - 修复：`ActiveVaultHomeReadCoordinator` 在 `revalidate()`/`rows()`/`detail()`/`detailView()` 收到 `SourceChanged` 时，先丢弃旧会话并从当前活动授权重建一次再重试；只有在真实外部修订无法取得新租约时才失败关闭并撤销。授权、租约、锁世代与只读判定未放宽。
   - 回归：新增 2 个用例（`sync` 与 `rows` 在提交后自动重建且不锁库）；既有“真实外部修订仍失败关闭并撤销”用例保持不变。

## 2. 文件

生产代码（新增）：

- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultWalletProjection.kt`：钱包详情字段投影、敏感字段标记、编辑器字段顺序与值回填。

生产代码（修改）：

- `ActiveVaultWriteIdentity.kt`：新增四类 `ActiveVaultWritableKind`、`ActiveVaultWalletDraft`、`ActiveVaultCreateDraft.secureItem`、`toContentVerificationDraft()`。
- `ActiveVaultPasswordWrite.kt`：`ActiveVaultPasswordDraft.secureItem` 与内容类型映射。
- `ActiveVaultPasswordWriteBridge.kt`：创建读回校验使用完整投影（修复 1.4-1）。
- `ActiveVaultContentFields.kt`：四类字段常量、创建/更新/删除字段集合、校验、JSON 合并与类型解析。
- `ActiveVaultContentReadModel.kt`：详情携带嵌入式卡包视图；证件/地址/支付非敏感元数据副标题。
- `ActiveVaultEmbeddedContentReader.kt`：嵌入式卡包只读读取。
- `ActiveVaultHomeRead.kt`：详情聚合、钱包行查询、`SourceChanged` 重建重试（修复 1.4-2）。
- `ActiveVaultContentReadViewModel.kt`：钱包表面、标签切换、钱包字段草稿、创建/编辑/删除状态机。
- `ActiveVaultPasswordReadViewModel.kt`、`ActiveVaultPasswordPane.kt`：密码详情展示只读嵌入式卡包。
- `ActiveVaultContentPane.kt`：钱包标签栏、列表、详情掩码、编辑器、删除确认与只读/锁定状态。
- `SimpleMainScreen.kt`：钱包 ViewModel（`active_vault_content_wallet`）、状态接线与 Card/CardWallet 页接管。
- `strings.xml` / `values-zh-rCN/strings.xml`：四类文案。

测试（新增/修改）：

- `app/src/test/java/takagi/ru/monica/keepass/kdx08b/Kdx08bFixture.kt`
- `kdx08b/ActiveVaultWalletReadTest.kt`（10）
- `kdx08b/ActiveVaultWalletWriteTest.kt`（11，含读回投影回归）
- `kdx08b/ActiveVaultWalletIsolationTest.kt`（5）
- `kdx08a/Kdx08aFixture.kt`：读回失败与更新丢字段故障注入。
- `kdx08a/ActiveVaultReadMutationGateTest.kt`：新增 2 个提交后重建用例。
- `kdx05b/Kdx05bFixture.kt`：四类钱包创建映射。

## 3. 测试结果

### 3.1 JVM

- KDX-08-B：**26 个用例，0 failures / 0 errors / 0 skipped**
  - 读：四类列表/搜索仅元数据；详情显式读取；嵌入式卡包父/子只读；嵌入式子键写入拒绝；旧身份拒绝；锁定/源修订/换库失败关闭；跨库键拒绝。
  - 写：四类 CRUD 往返与重新开库持久化；只读拒绝且源文件不变；锁定/源修订失败关闭；类型不匹配/旧身份/跨库拒绝；非法草稿在端口前拒绝；银行卡清空字段删除；密码 Notes 与 `boundNoteId` 保留；暂时失败可重试；读回失败不可重试；创建读回投影携带全部钱包载荷。
  - 隔离：生产文件无 Room/旧投影/日志/SavedState/`FeatureFlags`/`boundNoteId` 触碰；钱包 VM 使用独立 key；无并行写入路径。
- 门闩/协调器：`kdx06a` 15（含真实外部修订失败关闭）、`kdx08a` 29（含 2 个新增提交后重建用例）。
- 指定回归合计：**155 个用例，0 failures / 0 errors / 0 skipped**
  - `kdx05a` 9、`kdx05b` 21、`kdx06a` 15、`kdx06b` 24、`kdx07` 28、`kdx08a` 29、`kdx08b` 26、`MainAppStartupSettingsTest` 3。
- 命令：
  - `./gradlew compileDebugKotlin` 成功。
  - `./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx05a.*' ... kdx08b.* --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest'` 成功（155）。
  - `./gradlew assembleDebug assembleDebugAndroidTest` 成功。

### 3.2 设备（`emulator-5556`）

证据目录：`docs/verification/kdx08b-device/`。应用窗口启用安全窗口标志，截图为黑屏，因此以 `uiautomator` 语义树（`.xml`）为权威证据。

| 验收项 | 结果 | 证据 |
| --- | --- | --- |
| 卡片列表仅元数据 | 列表行只显示 `Demo Card A` + 银行名，无卡号/CVV | `05-bank-card-list-metadata-only.xml` |
| 银行卡详情与掩码 | 详情显示全部字段；卡号/CVV 为掩码并提供 `Show`；编辑/删除入口可见 | `02-bank-card-detail-masked.xml` |
| 银行卡编辑后不锁库 | 昵称从 `Work` 改为 `Work 2`，详情立即更新，库保持 Active | `03-bank-card-detail-after-edit.xml` |
| 银行卡新建 | 保存后直接打开新卡详情，未再出现 `Vault locked` | `04-created-bank-card-detail.xml` |
| 重新开库持久化 | 重新解锁后卡包仍只有 `Demo Card A`，昵称 `Work 2` 保留；新建后删除的 `Demo Card B` 不再出现 | `13-reopen-list-after-create-edit-delete.xml`、`14-reopen-detail-persisted-nickname.xml` |
| 证件详情与掩码 | 证件号掩码；类型/姓名/日期/签发机关可读 | `07-document-detail-masked.xml` |
| 地址详情 | 姓名/公司/街道/城市/邮编/国家/联系方式/备注可读（仅详情） | `08-address-detail-masked.xml` |
| 支付账户详情与掩码 | 账户 ID 与账号掩码；提供商/持有人/联系方式可读 | `09-payment-detail-masked.xml` |
| 只读外部库 | 标题显示 `Read-only`；无 `Add bank card`，详情无 `Edit`/`Delete` | `10-readonly-external-list-no-write-actions.xml`、`11-readonly-external-detail-no-edit-delete.xml` |
| 搜索仅元数据 | 搜索卡号片段 `4111` 无结果；搜索标题 `Demo` 命中 `Demo Card A` | `12-readonly-search-metadata-only.xml` |
| 显式锁定 | 显示 `Vault locked / Content has been cleared`，`Locked` | 会话内语义树 |
| force-stop 重启 | 重启后停留在“内容已清空”的锁定页，不显示任何旧卡片/证件/地址/账户行 | `06-force-stop-locked-no-content.xml` |
| 崩溃 | 全流程 `FATAL EXCEPTION` 计数 = 0 | `adb logcat -d` |

设备步骤摘要：

1. 新建虚构库 `kdx08b-demo`（虚构口令，未记录），在 Card 页依次新建银行卡、证件、账单地址、支付账户。
2. 逐类检查列表只含元数据、详情敏感值掩码；编辑银行卡昵称并删除一张新建卡。
3. 显式锁定 → 内容清空；force-stop 后重启 → 无旧内容；重新解锁 → 编辑与删除结果持久化。
4. 将虚构库复制到 `Download/kdx08b_ro.kdbx`，通过“Open existing KDBX”注册为外部来源；确认 `Read-only`、无写入口，搜索卡号片段无结果。

## 4. 身份、只读与失败关闭

- 列表/详情只来自活动会话；界面 key 为 `kdbx:<databaseId>:<nativeUuid>`，正数旧 Room id、`room:`、`local:` 与嵌入式子键一律拒绝。
- 只读库不渲染写入口，且写入在端口前被拒绝；源文件不被修改。
- 锁定、源修订变化、换库、进程重启清空内容；不读取 Room 或旧投影。
- 未新增 Room 写入、秘密持久化或 SavedState 存储。

## 5. 与 KDX-06-B 的一致性

- 提交后读回、rebase、失败分类、提交前重试均沿用既有实现；本切片只补充钱包字段构造与读回投影。
- 新增的唯一行为修正是“读重叠提交时的 `SourceChanged` 重建重试”，只影响读会话重建时序，不放宽授权、租约、锁世代或只读判定；真实外部修订仍会失败关闭。
- 只读来源在端口前拒绝，端口调用计数为 0，源文件 SHA-256 不变（JVM 断言）。

## 6. 残余风险与未覆盖项

- **T03/T05 未判定通过**：分类/标签/原生浏览、在途提交并发、导入/自动保存只读拒绝等未在本切片设备覆盖。
- **Release/R8 未验证**：仅 Debug 构建与模拟器；未执行 `clean assembleRelease`、签名校验与真机验收。
- **嵌入式卡包写入未实现**：银行卡/证件/地址嵌入内容只读；写入父项字段的安全边界仍需单独评审。
- **编辑器为字段级文本**：日期、证件类型、支付类型等未接入选择器；非法值由数据模型解析失败在端口前拒绝。
- **列表副标题有限**：仅展示非敏感元数据；未实现分类/分组筛选或排序。
- **搜索为元数据前缀/包含匹配**：卡号、证件号、地址明细、备注正文不进入索引（按设计）。
- **地址详情未掩码**：地址明细仅在显式详情中可见，未额外掩码；如需与卡号一致的掩码策略需另行确认。
- **只读外部库的授权层拒绝**由 JVM 用例覆盖设备上未构造直接写入调用（UI 无入口）。

## 7. 结论

KDX-08-B 已完成四类卡包内容的读、写、搜索、只读与失败关闭接入，JVM 与模拟器 Debug 验收通过；KDX-08 仍保持 `进行中`，须由父任务收口评审。T03/T05 与 G1 不因本切片通过。
