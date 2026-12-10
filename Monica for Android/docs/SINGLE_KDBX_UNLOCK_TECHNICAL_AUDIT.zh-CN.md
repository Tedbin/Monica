# 单 KDBX 直接解锁：只读技术审计

日期：2026-10-19。源码基线：`1f85097e`，另有本轮文档修改。

状态：首轮静态审计完成；未修改业务代码、未执行原型、构建或设备操作。用户已确认 Q1–Q10 的整体评估基线，并授权本次只读审计，不代表授权实施。

依据：[范围评估](SINGLE_KDBX_UNLOCK_ASSESSMENT.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)、ADR 0004 和 KeePass-Only 实施计划。下列风险是对新安全目标的适配差距，不等同于已经动态复现的现有漏洞。

## 1. 结论

**技术方向可行，现有代码不能通过移除主密码页后直接满足新目标。** 已找到从 KDBX 读取内容后写入普通 Room 字段、设备密钥独立可解的副本，以及明文预览和备份中间文件的具体路径。只修改认证、仅加密密码字段、仅清理 KeePass 缓存，均不足以交付。

主要改造必须覆盖：

1. 显式复合凭据开库及库/请求作用域授权，替代无主密码自动放行和持久化凭据自动重开。
2. 全内容查询数据源及写入执行器，避免内容继续通过现有 Room 投影持久化；保留表结构和维护用途。
3. 附件、Steam、Passkey、凭据变更和备份路径，阻止读取时重新生成独立可恢复副本。
4. 投影恢复、源文件回滚和密文恢复副本分别处理，不能以“禁用恢复”代替安全设计。

不提供确定工期；跨进程授权、锁定时写入收尾及凭据变更崩溃恢复须通过最小原型验证。

## 2. 阻断级差距与证据

### A. 无应用主密码不代表由 KDBX 凭据保护

- `SecurityManager.kt:177` 的 `unlockVaultWithPassword()` 在未设置应用主密码时直接返回 true；`:320` 的主应用会话恢复检查有同类分支。新模式不能原样调用后视为开库成功。
- `SecurityManager.kt:1161` 的 `encryptData()` 在无 MDK、无应用主密码时落入设备兼容加密；`:1194` 的 `encryptDataLegacyCompat()` 在无应用主密码时直接使用兼容加密。
- `SecurePreferencesStore.kt:96` 使用 Android MasterKey 和 EncryptedSharedPreferences。其保护不自动等同于完整 KDBX 凭据保护。

要求：新模式有明确的秘密访问与落盘策略；不得通过生成一个隐藏主密码、重新生成旧 MDK 或继续兼容加密来冒充完成。旧加密实现保留给原有兼容用途，不全局删除。

本节及后续短文件名均指 `app/src/main/java/takagi/ru/monica/` 下文件，完整路径见证据索引。

### B. 标题、用户名、网址和备注存在实际明文投影链

确定事实：

- `viewmodel/PasswordViewModel.kt:1772` 接收 KDBX snapshot 并调用投影 upsert；`:1832` 单独对密码执行加密，而 `:1854` 起将标题、用户名、网址、备注和分组路径等直接赋给条目。
- `repository/PasswordRepository.kt:280` 将条目交给 DAO；归一化 helper `bitwarden/BitwardenMutationStateHelper.kt:8` 对无 Bitwarden 绑定条目原样返回。
- `data/PasswordEntryDao.kt:164` 是普通 Room insert；`:183` 的投影事务仅执行 block，不提供加密。
- `data/PasswordDatabase.kt:2485` 至 `:2577` 的数据库构造为普通 Room builder、迁移、多实例通知和 build，本路径未配置数据库加密工厂。
- 自定义字段经 `PasswordViewModel.kt:1990` 和 `repository/CustomFieldRepository.kt:101` 直接替换；`isProtected` 不能作为全内容凭据保护证据。
- 另一个 KDBX 导入路径 `ui/screens/KeePassKdbxViewModel.kt:590` 同样把标题、用户名、网址、备注等写入 Room，不能只修主列表刷新。

结论：不是仅凭实体注释猜测；已沿活动投影链确认字段写入。SQLite WAL、回滚页、自动备份和其他查询消费者仍需后续测试验证，不能声称已完成全路径动态取证。

### C. 首页保留可行，但持久化查询和写入分配不能原样保留

- `repository/PasswordRepository.kt:52` 从 DAO 提供列表；`PasswordViewModel.kt:665`、`:865` 和 `:877` 使用 replay/state 缓存，不能假设界面隐藏即释放内容。
- `data/PasswordEntryDao.kt:127` 对标题、网址、用户名等执行 SQL LIKE；`PasswordViewModel.kt:696` 的当前搜索还使用内存筛选并补查自定义字段。仅替换 SQL 搜索不是完整改造。
- `keepass/KeePassPasswordCreateExecutor.kt:29` 先调用 `insertEntry(localEntry)` 分配 Room 行，再写 KDBX，失败回滚。即使最终 KDBX 成功，途中普通字段仍已落盘，事后删除不保证 WAL 无残留。
- `viewmodel/NoteViewModel.kt:190` 起同样从 KDBX 读快照并 upsert 安全条目。其他类型需按对应 ViewModel/Repository 逐一改造，不能只修密码表。

要求：保留表现层和业务行为，通过单库解锁期数据源适配分类、搜索、详情及系统读取；写入使用稳定原生 UUID 或经验证的临时标识映射，不依赖先落秘密 Room 行来取得 ID。最终数据源形式尚未选定，不直接宣称内存 Room 能无代价替换现有库。

### D. 密钥文件副本不仅来自首次开库，还来自修改凭据

- `utils/KeePassCredentialTransitionStore.kt:33` 保存加密密码，并调用 `KeePassKeyFileStore.copyBytes()` 保存密钥文件副本；`:53` 读取后可返回完整备用开库材料。
- `utils/KeePassKdbxService.kt:2125` 的凭据变更流程会 prepare；`:8722` 默认加载读取 fallback。
- `utils/KeePassKeyFileStore.kt:67` 优先内部副本；副本缺失或不可解时并非自动降级读取原 URI。

要求：新模式首次打开和修改凭据都不能调用这条持久化备用凭据链。旧 fallback 只检测隔离，不擅自使用或删除。密码/密钥文件变更中断后的恢复需要独立设计；不能因为不做旧迁移就省略新模式自身的崩溃恢复。

### E. 附件“已加密”仍可能由设备独立恢复，预览另有明文文件

- `attachments/executor/KeePassAttachmentExecutor.kt:104` 上传成功后写本地加密 blob；`:163` 的读取路径也会生成本地副本。
- `attachments/storage/AttachmentStorage.kt:45` 使用 `filesDir/secure_attachments`；`AttachmentKeyVault.kt:22` 以 `SecurityManager.encryptData()` 包装 CEK。因此无应用主密码时会受 A 节兼容分支影响。
- 附件名称、MIME、大小、hash 及 binary ref 等也有持久化元数据，需要纳入内容保护审查，不能只看 blob。
- `AttachmentPreviewCache.kt:35` 将明文输入写到 `cacheDir/attachment_preview`；`:52` 只定义 TTL 清理方法。本次全源码搜索未见 `purgeExpired` 调用，不应承诺十分钟自动清理或锁定即删除。
- `attachments/facade/AttachmentFacade.kt:659`、`:1434` 将预览文件经 FileProvider 提供。

要求：新模式禁止沿用独立可恢复 CEK 副本；内部预览优先采用受会话约束的内存/流式路径。外部已消费的数据不可撤回，但本应用保留的明文文件不能借此豁免。需审查已打开流、授权撤销和进程死亡残留。

### F. Steam 和 Passkey 不能因内容已入 KDBX 就忽略旁路缓存

- `steam/ui/SteamViewModel.kt:2508` 从 KDBX 加载后仍同步缓存；`steam/data/SteamAccountRepository.kt:184` 缓存账号名、OTP secrets、撤销码、token 及完整 JSON，`:153` 使用兼容加密 helper；`:167` 可从缓存恢复账号而不读 KDBX。
- `steam/data/SteamKeePassAccountStore.kt:52`、`:249` 的 KDBX maFile 读写可有条件复用，但账号对象、网络请求及 token 更新须纳入库会话、世代和只读规则。
- `passkey/PasskeyPrivateKeyStore.kt:34` 将私钥写 protected preferences；`SecurityManager.kt:1650` 的该写入不额外使用 MDK。不能把这些可导出私钥缓存误判为 KDBX 凭据约束存储。
- `passkey/PasskeyAuthActivity.kt:591` 签名前可能迁移私钥并更新 Room；`:608` 签名后写使用统计。WebAuthn signCount 在 `:547` 固定为零，不能声称它会递增并写 KDBX。

要求：新模式的可导出私钥来自合法库会话，不在签名时隐式迁移到设备独立保护；旧硬件凭据按 Q6 隔离。Q15 已确认只读库允许无持久化副作用的签名，不迁移私钥、不保存使用统计；需要持久化的操作明确拒绝。现有 Room 统计写入必须改造，不能称作已满足严格只读。

## 3. 授权与撤销路径

| 路径 | 当前事实 | 新模式要求 |
| --- | --- | --- |
| 主应用 | `PasswordViewModel.kt:3144` 校验应用密码并发布主会话，不验证 KDBX | 仅实际成功解码活动库后授予对应权限 |
| 库加载 | `KeePassKdbxService.kt:8521` 缓存未命中自动用登记凭据开库，缓存发布未见统一锁世代校验 | 显式凭据开库；加载/读取/结果发布均验证租约和世代 |
| secondary | `security/SecondarySessionManager.kt:22` 是共享时间窗口，无库或请求 ID，`:73` 存在最短宽限 | 替换新模式用途为请求作用域授权，不顺带解锁主界面 |
| 自动填充 | `AutofillUnlockActivity.kt:139` 校验应用密码，`:151` 读取 Room；builder 的 `requireAuthentication=false` 信任已授权调用方 | 输入凭据、选中条目、响应构建和最终发布绑定同一请求及活动库 |
| 填充 grant | `autofill_ng/auth/AutofillSessionGrantStore.kt:103` 为包/主机作用域短期 grant，不是当前请求专属；`AutofillUnlockRequestStore.kt:7` 保存请求和投影 IDs | 新模式不能以该 grant 替代 Q9 租约；锁定/切库撤销 pending request |
| 输入法 | `ime/MonicaInputMethodService.kt:764`、`:1111` 已有刷新和输入目标世代检查；`:363` 结束面板不撤销共享 secondary | 保留局部反迟到保护，追加统一库/请求租约与结束回收 |
| Passkey | `PasskeyAuthActivity.kt:367` 应用密码；`:459` 生物识别回调进入签名；局部 attempt 不是库世代 | 不启用快捷开库旁路；保留 RP/origin/UV 要求，签名前后校验请求授权 |

准确性补充：`SessionManager.kt:133` 的 `attachAppContext()` 会在新进程首次 attach 时锁定。因此不能仅凭存在持久化时间戳恢复方法就断言“当前会话跨进程重启恢复”。现有该防护应保留；需要解决的是它与无主密码 fast path、库缓存和多入口授权缺少统一契约的问题。

`PasswordDatabase.kt:2574` 明确为独立 `:ime` 进程启用多实例通知。进程内单例会话或单个内存数据库不会自动跨进程共享，新方案必须验证受权限限制的内容提供/请求代理路径，不能通过持久化完整凭据或共享明文数据库解决。跨进程 IPC 身份、生命周期及目标请求校验尚未完成审计。

## 4. 恢复副作用的分类与纠偏

| 类别 | 已确认行为 | 对新模式的影响 |
| --- | --- | --- |
| pending write intent replay | `KeePassKdbxService.kt:9349` 根据修订标记 aborted/durable/conflict，调用投影回放；`:9272` 更新 Room 登记、Passkey 投影和绑定 | 这是持久化投影副作用，不等于自动重写 KDBX 源；必须改造保护方式 |
| 恢复描述符 | `keepass/KeePassWriteRecovery.kt:318` 当前 PasskeyCreateBind 保存 credential ID、UUID 和绑定 ID；`:397` 直接 JSON 编码 | 本次未见密码/私钥字段，不写成完整秘密日志；关联标识仍需分类及保护 |
| 显式恢复源 | `KeePassKdbxService.kt:3474` restoreRecoveryCopy，在 `:3479` 校验可写 | 保留可写校验，单测验证只读入口不可穿透 |
| 写失败回滚 | `KeePassKdbxService.kt:10315` 起先建恢复副本，失败时尝试恢复源 | 是写操作收尾，不能主动锁定时随意取消或删除材料 |
| KDBX 原始/编码缓存 | `:8821`、`:10174` 写原始或编码后的 KDBX 文件 | 是 KDBX 密文，不与明文预览混淆；需验证异常清理及历史凭据保留边界 |
| 密文恢复副本 | `keepass/KeePassSourceSafety.kt:151` 保存旧源 KDBX，根目录见服务 `:669` | Q16 已确认：改密码不自动删除或重新加密历史副本，操作前明确提示旧凭据边界 |

Q16 已确认该历史副本边界：不自动清除或重新加密，而在凭据变更前明确提示，不把改密码描述为对历史副本的全局凭据撤销。显式清理需另行确认，不能削弱在途写入安全或承诺物理擦除。

远端 outbox payload 也存在，但 `KeePassKdbxService.kt:9255` 在远端同步开关关闭时返回 null，不应把未启用路径写成当前必经秘密落盘。

## 5. 备份审计与后续决策

已确认：

- `utils/WebDavHelper.kt:1784` 创建备份临时目录，`:1810` 将输入转换为便携条目，`:2005` 写 JSON；配置加密时在 `:2836` 才对生成的 ZIP 加密。
- `:2890` 的 finally 清理临时目录和中间 ZIP，但不能保证进程死亡时执行，也不能把最终 ZIP 加密当作中间文件始终无明文的证据。
- `:2648` 备份分支读取内部密钥文件副本；新模式禁止内部副本后不能沿用该分支。
- `workers/AutoBackupWorker.kt:241` 使用 MONICA_LOCAL_ONLY scope，不能声称当前自动备份必然导出全部 KeePass 投影；但公共备份 helper 支持其他 scope 和调用者，必须审计整体。
- `AndroidManifest.xml:88` 关闭 Android 自动应用备份；这不关闭应用自己的 WebDAV/ZIP 备份。

审计后的用户决策 Q11：舍弃自动备份，不采用后台复制 KDBX 的替代方案。后续实施须同时关闭自动入口、周期与变更触发调度，并在执行边界阻断已排队旧任务；手动操作与自动任务可能共享 Worker/helper，不能无差别桩化全部入口。保留历史备份、不物理删除共享源码或依赖；事务恢复副本和正常 KDBX 保存仍必需。Q12 已确认保留显式手动备份/恢复及导出；Q13 已确认逐次授权的明文导出例外，但不保留应用侧明文中间文件；Q14 已确认手动备份不含密钥文件、数据库密码或其他开库材料，用户自行保管密钥文件。本轮未修改调度或备份代码，此决定不表示自动备份已停用。

## 6. 后续技术顺序与验收探针

以下是建议，不是已授权的实现计划：

1. 建立新模式秘密持久化禁入清单，测试所有 helper 在无应用主密码时不会悄悄 fallback 到设备密钥。覆盖创建、读取、导入、凭据变更和后台路径。
2. 最小库会话原型验证显式凭据开库、活动库与修订绑定、锁世代、请求租约、在途提交收尾及独立 IME 进程访问。此步需要另外授权。
3. 以密码首页单条链验证解锁期投影和原生 UUID 路由；禁止先插入含内容的持久化 Room 行来分配 ID。验证新库与旧 Room ID/关联的隔离，不制造已解锁旧内容混入。
4. 扩展到全部条目类型、附件、Steam 与 Passkey；读取库、查看附件、进入 Steam 本身也必须做落盘探针，不能只测试保存按钮。
5. 验证普通投影回放、严格只读、明确恢复、写失败回滚、密码轮换和异常退出；分别记录测试，不合并成“恢复测试已通过”。
6. 审核备份/导出、崩溃和诊断日志。已知 `PasswordViewModel.kt:1837` 的跳过覆盖日志可包含标题，Passkey 日志可含 RP/credential 标识，需按 Q10 收敛而非只过滤密码。

静态审计尚不能证明：真实设备下竞争窗口的发生、SAF 提供方的一致性、全部历史/附件路径覆盖、R8 后行为、旧状态隔离的实际可用性，或任何物理内存擦除保证。不报告构建、单测或设备验收通过。

## 7. 证据索引

共同前缀：`app/src/main/java/takagi/ru/monica/`。

- 认证：`security/SecurityManager.kt`、`security/SessionManager.kt`、`security/SecondarySessionManager.kt`、`security/SecurePreferencesStore.kt`。
- 投影：`viewmodel/PasswordViewModel.kt`、`viewmodel/NoteViewModel.kt`、`repository/PasswordRepository.kt`、`repository/CustomFieldRepository.kt`、`data/PasswordEntryDao.kt`、`data/PasswordDatabase.kt`、`ui/screens/KeePassKdbxViewModel.kt`。
- 文件与恢复：`utils/KeePassKdbxService.kt`、`utils/KeePassKeyFileStore.kt`、`utils/KeePassCredentialTransitionStore.kt`、`keepass/KeePassWriteRecovery.kt`、`keepass/KeePassSourceSafety.kt`、`keepass/KeePassPasswordCreateExecutor.kt`。
- 附件：`attachments/executor/KeePassAttachmentExecutor.kt`、`attachments/storage/AttachmentStorage.kt`、`attachments/storage/AttachmentKeyVault.kt`、`attachments/storage/AttachmentPreviewCache.kt`、`attachments/facade/AttachmentFacade.kt`。
- 系统入口：`autofill_ng/AutofillUnlockActivity.kt`、`autofill_ng/builder/FilledDataBuilderNg.kt`、`autofill_ng/auth/AutofillSessionGrantStore.kt`、`autofill_ng/auth/AutofillUnlockRequestStore.kt`、`ime/MonicaInputMethodService.kt`、`passkey/PasskeyAuthActivity.kt`、`passkey/PasskeyPrivateKeyStore.kt`。
- Steam 与备份：`steam/data/SteamAccountRepository.kt`、`steam/data/SteamKeePassAccountStore.kt`、`steam/ui/SteamViewModel.kt`、`utils/WebDavHelper.kt`、`utils/BackupContentPolicy.kt`、`utils/BackupEncryptionPolicy.kt`、`workers/AutoBackupWorker.kt`。
