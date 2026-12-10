# KeePass-Only 业务存储实施计划

状态：已完成代码与测试实施。普通业务条目已全面路由至 KeePass KDBX，Monica 本地业务库已软隔离；Room 完整保留用于 KeePass 登记、查询投影、写入恢复和应用元数据。
阶段 A–E 均已落地，配套单元测试已全部通过。

## 1. 目标与保留范围

密码、登录自带 OTP、独立 OTP、独立笔记、卡包、安全条目和可迁移的 Passkey/Steam 内容以本地 KDBX 为业务持久化目标。普通用户流程不显示、创建、修改或接收 Monica 本地业务条目。可使用多个本地 KeePass 数据库和显式跨库副本，不强制单库。

保留 `PasswordDatabase`、`SteamDatabase`、现有实体、表列、迁移、DAO 契约及 `StorageTarget.MonicaLocal`。Room 仍承载 KeePass 登记、查询投影、附件索引、写入恢复、历史协调及应用元数据；Settings/DataStore、设备私钥保护和主密码/生物识别机制继续存在。KeePass-Only 不承诺设备上只有一个 KDBX 文件，也不承诺所有辅助状态均可从 KDBX 重建。

Bitwarden、MDBX、KeePass 远程同步和密码关联独立笔记继续禁用。应用级云备份/恢复按 ADR 0002 保留，备份中恢复业务条目的路由受本计划约束。

## 2. 已确认的代码依据

路径均相对项目根目录；实施前重新定位调用点，不把本文当作完整调用清单。

| 文件/模块 | 当前行为 | 改造要求 |
| --- | --- | --- |
| `app/src/main/java/takagi/ru/monica/data/FeatureFlags.kt` | 没有 Monica 本地业务库开关 | 新增专用开关，不能用它禁用整个 Room |
| `data/model/StorageTarget.kt` | `normalizedStorageTargets` 等默认回退到 `MonicaLocal(null)` | 保留接口，在业务入口使用不含隐式本地回退的解析器 |
| `ui/components/MultiStorageTargetPickerBottomSheet.kt` | `showMonicaLocal` 默认开启，空目标仍回退本地 | 显示参数与全局策略共同限制；空目标显示需要选择 |
| `ui/components/MultiStorageTargetSelectorCard.kt` | 空目标展示和目标转换包含本地回退 | 展示明确的未选择状态，确认操作重新验证 |
| `repository/DatabaseManagerRepository.kt` | `stores()` 无条件加入 Monica | 普通管理列表只提供允许的 KDBX |
| `credentialexchange/ImportDestinationWriter.kt` | `destinations()` 无条件加入 Monica | 目标枚举和实际写入同时受策略约束 |
| `credentialexchange/CredentialExportActivity.kt` | 初始目标为 `ImportDestination.Local` | 初始化为未选择/解析结果；分清导出来源与导入目的地 |
| `keepass/KeePassPasswordCreateExecutor.kt` | 先写 Room；数据库 ID 或桥接缺失时返回成功 ID | 严格业务模式拒绝缺失目标/桥接；保留失败回滚与恢复 |
| `keepass/KeePassSecureItemCreateExecutor.kt` | 数据库 ID 或桥接缺失时保留 Room 条目 | 同上，不能形成有效的 Room-only 业务条目 |
| `repository/PasswordRepository.kt`、`SecureItemRepository.kt`、`PasskeyRepository.kt` | 直接使用共享 DAO | 区分普通业务、投影维护和旧数据迁移权限 |
| `utils/KeePassKdbxService.kt`、`keepass/KeePassWriteRecovery.kt` | KDBX 保存依赖 Room 登记、提交意图与恢复状态 | 保持可用，不能被本地业务库开关短路 |
| `autofill_ng/WalletAutofillRepository.kt`、`passkey/MonicaCredentialProviderService.kt` | 从 Room 读取条目 | 过滤业务归属，同时维持解锁/只读等访问规则 |
| `steam/data/SteamAccountRepository.kt`、`SteamKeePassAccountStore.kt` | Steam 独立库与 KDBX maFile 路径并存 | 普通操作路由 KDBX，独立库用于投影/旧数据迁移 |
| `passkey/PasskeyPrivateKeyStore.kt` | 可导出私钥保存在受保护偏好中，Room 持有引用 | 保留保护机制，核对 KDBX 中真正的可迁移密钥材料 |

## 3. 统一策略与结果契约

### 3.1 开关

拟新增 `FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE: Boolean = false`，含义仅为“启用独立 Monica 本地业务存储目标”。不增加用户设置绕过此分支约束；关闭它不关闭应用设置、Room、KeePass 投影或恢复机制。

拟新增 `data/BusinessStoragePolicy.kt`，供 UI、Repository、导入及服务调用。复用 `PasswordOwnership`、`SecureItemOwnership`、`PasskeyOwnership` 判断归属；冲突归属不能仅凭 `keepassDatabaseId != null` 被判为合法。

最小职责：枚举允许的业务目标、校验已有条目是否能进入普通流程、校验业务写入目标。数据库存在性、是否可写、锁定状态、SAF 权限和源修订检查使用现有 KeePass 访问策略与写入预检，不在每个页面重复实现。

### 3.2 目标解析

拟新增 `BusinessStorageTargetResolver`，返回明确结果，示例：

```text
Ready(KeePass target)
NeedsDatabaseCreation
NeedsDatabaseSelection(candidates)
NeedsUnlock(databaseId)
Unavailable(databaseId, reason)
```

解析顺序：显式用户目标 → 当前有效 KeePass 页面/分组 → 已设置默认 KeePass 库 → 唯一可用库 → 选择/创建。显式目标失效、只读、锁定或 URI 失权时，报告对应状态，不静默换库。自动选择唯一库仍需完成解锁与可写校验。

无数据库时允许浏览设置及创建/打开库；新增/导入不能成功保存。草稿可保留在当前交互内存中，不新增 Room 持久化业务草稿。多目标操作允许多个 KDBX；包含本地或禁用后端时整体预检失败，不能静默删掉目标后报全部成功。

`StorageTarget` 及原有帮助函数签名保持兼容。新增严格业务解析入口，逐一替换普通业务调用；兼容帮助函数的本地默认值不能穿透最终写入校验。

### 3.3 权限边界

区分三类入口，优先通过独立方法/内部封装表达，避免公共 `allowLocal=true` 参数：

| 入口 | 允许读取 | 允许写入 |
| --- | --- | --- |
| 普通业务 | 合法归属且满足访问规则的 KeePass 投影/原生内容 | 经验证的 KDBX 业务修改及其投影 |
| KeePass/应用维护 | 投影、登记、恢复与相关应用状态 | 投影刷新、恢复协调、应用元数据及必要的兼容修复 |
| 旧本地迁移/导出 | 明确选择的旧本地数据和所需关联内容 | 目标 KDBX、迁移进度；旧业务内容默认保留 |

维护路径不能变成普通保存的后门。清理孤儿、数据库删除、迁移及备份仍需要读取隐藏数据；读取这些内容不代表重新开放本地库。

## 4. 读取隔离

修改 `PasswordEntryDao`、`SecureItemDao`、`PasskeyDao` 的普通业务读取范围，包括列表、轻量行、搜索、收藏、计数、回收站、归档、安全分析、去重、卡包、自动填充和 Credential Provider。

普通查询只返回合法 KeePass 归属；同时保持已有启用状态与访问规则。密码表使用 `keepassDatabaseId`，安全条目表使用 `keepass_database_id`，SQL 按实际 `@ColumnInfo` 核对，不能复制错列名。排除多后端冲突归属，并避免失去数据库登记的投影进入普通入口。库锁定时是否可显示摘要沿用现有访问策略，不能因新过滤放宽秘密访问。

优先复用共享谓词/策略；对被业务和维护共用的查询增加专用业务方法或 Repository 封装。保留用于备份、迁移、投影匹配与恢复的原始读取契约，不给共享表全局加 `WHERE 0 = 1`。本地分类读取按消费场景隔离，保留旧分类迁移数据。

按 ID、记录 ID、凭据 ID、批量 ID 的详情和修改入口也必须校验。历史筛选值为 `local`、本地分类或已失效库时，转换为可用的 KeePass 范围或未选择状态，不清空历史数据。通知、深链、快捷入口与旧 Intent 不能绕过检查。

完成标准：普通页面及系统服务看不到旧本地条目；同一批旧数据仍能由受限迁移/导出读取，KeePass 投影查询和恢复可用。

## 5. 写入与保存结果

在新增、更新、复制、移动、归档/恢复、OTP 分离、批量合并、导入和系统服务保存边界验证目标。仅添加 UI 开关或只约束 `insert` 不足以完成隔离。

针对 `KeePassPasswordCreateExecutor`、`KeePassSecureItemCreateExecutor` 及同类更新/Passkey 执行器：严格业务路径先校验数据库、桥接和可写条件，再进入已有写入流程。保留旧方法签名，必要时增加内部严格入口或参数对象，不通过改接口破坏上游调用。

兼容流程仍可能先分配 Room ID；这不等于业务已提交。成功必须绑定 KDBX 候选修订已持久化。KDBX 失败时维持回滚，进程死亡或源冲突使用已有恢复机制；如果 KDBX 已提交但投影待恢复，应返回明确的已提交/投影待恢复状态，避免把它当作失败再创建一条。

批量跨库操作不承诺跨文件原子性。先预检所有目标，再分别提交并记录逐库结果；部分成功要明确呈现，重试只处理未提交部分。Room 更新不能冒充 KDBX 成功，也不能通过吞异常产生假成功。

`PasswordRepository`、`SecureItemRepository`、`PasskeyRepository` 的公开业务方法拒绝本地归属，投影维护使用明确内部入口。直接 DAO 写入调用逐一归类：正常业务接策略，维护/兼容修复记录理由；不能盲目封禁所有 Room 写入。

完成标准：无库、桥接缺失、只读、锁定、权限失效或 KDBX 写入失败均不产生有效本地业务保存；重启后成功条目来自 KDBX，恢复和重试不制造重复。

## 6. UI 与特殊入口

| 范围 | 拟修改文件/模块 | 目标行为 |
| --- | --- | --- |
| 默认目标 | `ui/MainScreenHelpers.kt`、`MainActivity.kt`、`ui/cardwallet/CardWalletInitialStorageTarget.kt` | 各类型新增共用解析器，旧本地筛选不产生本地目标 |
| 选择/移动 | `MultiStorageTargetPickerBottomSheet`、`MultiStorageTargetSelectorCard`、统一移动目标转换 | 隐藏本地选项、禁用空目标确认、清楚显示不可用状态 |
| 列表/概览 | `ui/password/PasswordDatabaseFiltersSection.kt`、数据库筛选/概览组件 | 普通业务不显示 Monica 库、本地分类和本地计数 |
| 条目编辑 | Password/Totp/Note/BankCard/Document/BillingAddress 等 ViewModel 及编辑器 | 本地复制/移动菜单关闭，新增、更新、拆分均验证目标 |
| 自动填充保存 | `AutofillSaveStorageResolver.kt`、`AutofillSaveDecision.kt`、`AutofillSaveTransparentActivity.kt` | 旧默认值不回退本地；透明保存无法取得目标时转交互或明确取消 |
| Passkey 创建 | `PasskeyCreateActivity.kt`、`PasskeyBindingCoordinator.kt` | 目标必须为可用 KDBX；缺少密钥材料不得生成虚假可用凭据 |
| 去重/批量 | `data/dedup`、相关 ViewModel | 来源/目标分离，正常合并只写 KDBX，迁移来源按受限流程处理 |
| 原生内容 | API token/API key/GPG 编辑器及 transfer 模块 | 确认原生 KDBX 路径和目标校验，避免通过兼容代码回落本地 |

组件现有 `showMonicaLocal` 参数不能覆盖全局禁用。原生 KDBX 浏览器保留，不把 KeePass 条目强制转换为新的 Monica 本地副本。

### Steam

`steam/ui/SteamViewModel.kt` 的导入、编辑、选择账号、删除和令牌刷新需区分本地账号与 KDBX 账号。普通业务以 `SteamKeePassAccountStore` 为权威路径；`SteamDatabase` 中的 KDBX 账号可作加密查询缓存，旧无库账号仅作迁移来源。令牌等业务更新先保存到所属 KDBX，再更新缓存，不能只更新独立 Room 行。Steam 网络登录能力不因存储隔离被额外禁用。

### Passkey

保留 `PasskeyPrivateKeyStore` 与设备安全存储。审查 `KeePassPasskeySyncCodec`、`KeePassDxPasskeyCodec` 及实际创建/导出链：Room/设备私钥引用不能代替可迁移的 KDBX 密钥内容。可导出模式需验证 KDBX 中已含可用材料，并通过仅持有 KDBX 的重新导入与签名测试；硬件不可导出私钥必须标明设备依赖，不承诺跨设备恢复。

旧本地 Passkey 不能仅设置数据库 ID 完成迁移。无法恢复密钥的条目在迁移预览中报告为不可迁移，不删除、不伪造。正常业务不能继续新建无 KeePass 归属的 Passkey。

## 7. 旧数据、备份与迁移

第一步提供受限的旧本地数据检测/导出/迁移入口，再启用普通读取隔离，避免升级后数据没有取回渠道。入口可显示旧数据类型与数量，查看秘密沿用应用解锁与身份验证要求；不得成为可编辑本地库。

拟新增 `LegacyLocalMigrationService`，复用 `DatabaseManagerRepository`、凭据交换、KDBX 写入与附件转移能力；先核实这些路径的实际覆盖，不假定现有导出完整。

迁移流程：

1. 预览密码、OTP、笔记、卡包、Steam、Passkey，以及自定义字段、附件、备注、分组、归档、历史和关联元数据。给出支持/需转换/无法迁移明细，输出中不记录秘密。
2. 用户明确选择目标 KDBX 和分组；校验容量、权限、只读状态、密钥及源修订。处理重复内容和冲突，禁止悄悄覆盖。
3. 按库提交，持久化源记录到目标原生 UUID/修订的映射与进度。对提交后断电的恢复核对目标内容，重复执行不会盲目追加。
4. 重新打开 KDBX，验证数量、关键字段、附件字节及特殊类型内容；报告未迁移项目和投影状态。
5. 原行默认保留；此次实现不自动删除源内容。清理必须由独立明确操作发起，并遵守现有删除确认与备份要求。

`boundNoteId` 保留原值；关联笔记 UI 继续禁用。关联关系未支持迁移时明确报告，密码备注、嵌入式笔记和独立笔记分别处理，不清空或混写。

`BackupRestoreApplier.kt`、`LocalBackupReplacement.kt`、`LegacyMonicaZipCsvRestoreParser.kt`、`DataExportImportViewModel.kt` 和 `ImportDestinationWriter.kt` 需区分应用状态恢复与业务条目恢复：登记、设置、KDBX 文件、设备安全材料和投影协调保持现有恢复能力；旧备份中的本地业务条目进入迁移预览并显式选择 KDBX。若需要暂存，使用受限恢复状态，不向普通本地列表发布。替换备份不能因隐藏本地行而把它们当空数据覆盖/清理。

完成标准：升级和旧备份恢复不丢数据，不恢复成新的可编辑本地库；迁移可恢复、可重复运行、部分失败有记录，源秘密不进入日志。

## 8. 实施顺序与验收

| 阶段 | 工作 | 完成标准 | 状态 |
| --- | --- | --- | --- |
| A | 审计共享读写，定义策略/结果契约和迁移入口 | 每个直接 DAO 写入、目标默认值和服务入口已归类；定义 BusinessStoragePolicy、BusinessStorageTargetResolver | **已完成** |
| B | 实现旧数据导出/迁移及目标解析 | 无库、多库、锁定/失效目标有明确结果；实现 LegacyLocalMigrationService（预览、迁移、进度反馈） | **已完成** |
| C | 执行器及 Repository 写入守卫 | 所有正常业务写入要求有效 KDBX；创建与更新执行器均增加前置守卫与失败阻断 | **已完成** |
| D | 共享查询、UI 和系统入口隔离，统一启用开关 | 普通流程没有本地目标/数据泄露，共享 DAO 采用业务过滤谓词，过滤 UI 选择器与过滤器，Autofill/Credential Provider 路由守卫 | **已完成** |
| E | Steam、Passkey、备份恢复和迁移故障验收 | 特殊内容持久化、Steam ViewModel 隔离本地库、替换备份守卫、编写并全通配套行为测试 | **已完成** |

已落地行为测试集：
- `BusinessStoragePolicyTest`：目标过滤、禁用后端拒绝、实体业务归属与 SQL 谓词常量校验；
- `BusinessStorageTargetResolverTest`：空库创建引导、多库选择引导、只读/锁定库拒绝、显式目标解析；
- `KeePassWriteExecutorGuardTest`：创建/更新密码、安全条目、Passkey 缺失 KeePass 目标时严格失败并阻断 Room 写入；
- `LegacyLocalMigrationServiceTest`：旧数据预览统计、源 Room 数据完整性保留与业务 DAO 查询隔离。

代码实施后验证通过 `./gradlew compileDebugKotlin --console=plain` 编译与 `./gradlew testDebugUnitTest` 目标单元测试集。真机/模拟器设备未连接，因此记录真机验收未执行。

## 9. 实施前定位命令

```bash
rg -n 'MonicaLocal|ImportDestination.Local|showMonicaLocal|normalizedStorageTargets' app/src/main/java
rg -n 'insertPasswordEntry|insertItem|insertItems|insertPasskey|updatePasswordEntry|updateItem' app/src/main/java
rg -n 'keepassDatabaseId = null|keepass_database_id|clearKeePassBinding' app/src/main/java
rg -n 'passwordEntryDao\(|secureItemDao\(|passkeyDao\(|steamAccountDao\(' app/src/main/java
```

检索结果按普通业务、维护、迁移归类后逐一核对，不批量替换 `null` 或删去兼容分支。实际调用新增时同时补充审计与验收记录。
