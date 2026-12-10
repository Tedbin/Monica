# 单 KDBX 项目 KDX-01：基线与测试 seam 审计

日期：2026-10-19

状态：**已完成**。本文件完成只读代码审计、非设备基线验证、类型/落盘/直接 DAO/凭据旁路/系统入口清单，以及 KDX-02/03 原型验收契约。统一活动库访问 seam 已获用户确认，作为后续原型的测试契约基线；它仍**未实现**。KDX-02/03 未开始。

依据：

- [直接解锁规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)
- [ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)
- [只读技术审计](SINGLE_KDBX_UNLOCK_TECHNICAL_AUDIT.zh-CN.md)
- [实施跟踪表](SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md)
- [ADR 0004](adr/0004-keepass-only-business-storage.md)
- [KeePass-Only 实施计划](KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md)

## 1. 基线与验证结果

### 1.1 Git 基线

| 项目 | 结果 |
| --- | --- |
| 分支 | `no-bitwarden` |
| Git SHA | `1f85097e159ef60f3f70ce72451facfb4746807a` |
| 提交 | `refactor(authenticator): 引入 AuthenticatorInventory 统一验证器投影并保留副本组元数据` |
| 工作区已有修改 | `CONTEXT.md` 的 Vault access 术语段为本次之前已存在修改 |
| 工作区已有未跟踪文件 | `docs/SINGLE_KDBX_AGENT_PROMPTS.zh-CN.md`、`SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md`、`SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md`、`SINGLE_KDBX_UNLOCK_ASSESSMENT.zh-CN.md`、`SINGLE_KDBX_UNLOCK_TECHNICAL_AUDIT.zh-CN.md`、`docs/adr/0005-credential-constrained-kdbx-unlock.md` |
| 本次新增 | 本文件；tracker 的 KDX-01 状态与接力记录 |

本轮没有修改业务代码、Gradle、Room schema、应用数据、依赖或设备状态，没有提交、推送或启动子 agent。

### 1.2 编译验证

命令：

```bash
./gradlew compileDebugKotlin --console=plain
```

结果：`BUILD SUCCESSFUL in 13s`。

仅有既有警告：AGP 对 `compileSdk 36` 的支持提示，以及 `SettingsScreen` 中已弃用的图标/`Divider` API。没有 Kotlin 编译错误。

### 1.3 目标单测验证

命令：

```bash
./gradlew testDebugUnitTest --console=plain \
  --tests takagi.ru.monica.utils.KeePassWriteSessionContractTest \
  --tests takagi.ru.monica.keepass.KeePassWriteRecoveryTest \
  --tests takagi.ru.monica.keepass.KeePassWriteExecutorGuardTest \
  --tests takagi.ru.monica.data.BusinessStoragePolicyTest \
  --tests takagi.ru.monica.data.BusinessStorageTargetResolverTest \
  --tests takagi.ru.monica.security.SessionManagerLockGenerationTest \
  --tests takagi.ru.monica.security.SessionManagerPersistencePolicyTest \
  --tests takagi.ru.monica.autofill_ng.auth.AutofillSessionGrantStoreTest \
  --tests takagi.ru.monica.passkey.PasskeyGetRequestPolicyTest \
  --tests takagi.ru.monica.passkey.PasskeyUserVerificationGuardTest \
  --tests takagi.ru.monica.keepass.KeePassDxPasskeyCodecTest
```

理由：这些测试是写入会话/恢复、业务存储策略、锁定世代、自动填充 grant、Passkey 请求策略的既有先例，用于确认基线未回归，并为 KDX-02/03 的测试设计提供可复用表面。它们**不证明**新规格已经实现。

结果：`BUILD SUCCESSFUL in 22s`；11 个测试套件、77 个测试，`skipped=0`、`failures=0`、`errors=0`。

| 测试套件 | 用例数 | 结果 |
| --- | ---: | --- |
| `KeePassWriteSessionContractTest` | 6 | 通过 |
| `KeePassWriteRecoveryTest` | 8 | 通过 |
| `KeePassWriteExecutorGuardTest` | 6 | 通过 |
| `BusinessStoragePolicyTest` | 6 | 通过 |
| `BusinessStorageTargetResolverTest` | 22 | 通过 |
| `SessionManagerLockGenerationTest` | 2 | 通过 |
| `SessionManagerPersistencePolicyTest` | 9 | 通过 |
| `AutofillSessionGrantStoreTest` | 7 | 通过 |
| `PasskeyGetRequestPolicyTest` | 7 | 通过 |
| `PasskeyUserVerificationGuardTest` | 2 | 通过 |
| `KeePassDxPasskeyCodecTest` | 2 | 通过 |

### 1.4 未执行的验证

- 未安装或启动设备/模拟器，未执行 ADB、Autofill、IME、Credential Provider、FileProvider 或锁屏设备验证。
- 未执行动态落盘探针、设备密钥恢复探针、R8/Release 构建或崩溃复现。
- 未执行 KDX-02/03 原型，未验证内存 Room、加密投影、SQLCipher 或受控代理等具体数据源方案。

### 1.5 测试过滤边界

`app/build.gradle:181-220` 的单元测试配置排除了 `takagi/ru/monica/lansync/**`、`bitwarden/**`、`attachments/**`、Mdbx 相关测试、部分多后端回归和旧 Autofill 测试。KDX-02/03 新增测试必须放在未被排除的包中，或显式增加受控过滤；不能把“测试命令成功”误读为被排除目录也执行过。

## 2. 全内容类型清单

“保护现状”描述当前代码事实，不代表新规格已满足。新规格要求标题、用户名、网址、分组、备注、自定义字段、OTP、附件及可导出私钥都受凭据约束保护。

| 内容类别 | 当前承载类型/字段 | 当前持久化事实 | 风险结论 |
| --- | --- | --- | --- |
| 登录密码 | `PasswordEntry.title`、`website`、`username`、`password`、`notes` | 密码列通过 `SecurityManager.encryptData()` 加密；标题、网址、用户名、备注由 KDBX 投影直接写入普通 Room 列 | 不是全内容保护 |
| 个人信息 | `PasswordEntry.email`、`phone`、`addressLine`、`city`、`state`、`zipCode`、`country` | 普通 Room 列 | 明文/可检索投影 |
| 银行卡 | `PasswordEntry.creditCardNumber`、`creditCardHolder`、`creditCardExpiry`、`creditCardCVV` | 卡号/CVV 注释为加密；持卡人、有效期等为普通列 | 字段级加密不等于条目保护 |
| 安全项通用数据 | `SecureItem.title`、`notes`、`itemData`、`imagePaths` | `itemData` 是普通 Room JSON 列；不同类型内部字段可能单独加密 | 不能按列名判断已保护 |
| OTP | `PasswordEntry.authenticatorKey`；`SecureItem.itemData` 中的 `TotpData.secret`、`pin`、Steam 字段 | `authenticatorKey` 写入前加密；TOTP 的 `secret` 在部分路径加密，但整个 `itemData` 仍为普通列 | 存在投影/混合保护路径 |
| 独立笔记 | `SecureItem(ItemType.NOTE).itemData` 中的 `NoteData.content` | 普通 Room JSON；图片路径另存 | 笔记正文不受完整 KDBX 凭据约束 |
| 证件 | `SecureItem(ItemType.DOCUMENT).itemData` 中的证件号、姓名、地址、SSN 等 | 普通 Room JSON | 明文/可检索投影 |
| 账单地址 | `SecureItem(ItemType.BILLING_ADDRESS).itemData` | 普通 Room JSON | 明文/可检索投影 |
| 支付账户 | `SecureItem(ItemType.PAYMENT_ACCOUNT).itemData` | 普通 Room JSON | 明文/可检索投影 |
| 自定义字段 | `CustomField.title`、`value`、`isProtected` | 标题和值均为普通 Room 列；`isProtected` 主要控制 UI 隐藏/剪贴板标记 | 隐藏 UI 不是加密 |
| 密码历史 | `PasswordHistoryEntry.password` | 密码值加密；历史表仍为 Room 投影 | 仅字段级保护 |
| SSH 密钥 | `PasswordEntry.sshKeyData` JSON 中的公钥/私钥/指纹 | 主投影路径直接赋值，未看到整列加密 | 私钥可能落入普通列 |
| GPG 密钥 | 模板路径将 GPG 私钥映射到密码字段；公钥/指纹等进入内容字段 | 取决于具体路径，不能假定全部加密 | 需按路径验收 |
| API token / API key | `PasswordEntry` 密码字段或自定义字段；`ApiTokenMetadata` 等 | 混合路径 | 不能只检查密码列 |
| WiFi | `PasswordEntry.wifiMetadata`、`loginType=WIFI` | 普通 Room JSON | SSID/密码/高级配置需整体保护 |
| Passkey | `PasskeyEntry.credentialId`、`rpId`、`userName`、`publicKey`、`privateKeyAlias`、使用统计 | 元数据普通 Room；私钥材料放入 `PasskeyPrivateKeyStore` 保护的 preferences，Room 保存引用 | 不是 KDBX 凭据约束存储 |
| 附件 | `Attachment.fileName`、`mimeType`、`sizeBytes`、`sha256Hex`、`wrappedCek`、`localPath`、KeePass binary ref | 元数据普通 Room；附件 blob 在 `filesDir/secure_attachments`；CEK 经 `SecurityManager` 包裹 | 设备密钥可解路径 + 明文预览缓存 |
| 卡面/图片 | `CardFaceConfig`、`SecureItem.imagePaths`、附件/本地文件 | 引用和路径普通存储，图片字节在附件或文件系统 | 需纳入附件与预览验收 |
| Steam | `SteamAccountEntity` 的账号名、shared secret、identity secret、token、raw JSON | Room 缓存，字段通过 `encryptDataLegacyCompat()` 加密 | 设备兼容加密 + 可独立缓存恢复 |
| 内嵌钱包/文档/图片 | 条目内嵌 JSON、附件和本地图片 | 混合 | 不能按“主密码字段”覆盖 |

关键证据：

- `PasswordEntry.kt:31-153`：标题、网址、用户名、备注、个人信息、卡字段、TOTP、Passkey、SSH、WiFi、图标和后端 ID 同表存储；只有部分字段有“加密”注释。
- `SecureItem.kt:28-94`、`model/SecureItemModels.kt`：`itemData` 是普通 JSON 列，内含 TOTP、银行卡、证件、地址、支付账户和笔记内容。
- `CustomField.kt:36-51`：`title` 与 `value` 是普通 Room 列，`isProtected` 不是加密标志。
- `PasswordHistoryEntry.kt:31-39`：历史密码列由调用方加密，但历史行仍在 Room。
- `PasskeyEntry.kt:58-120`：credential/RP/用户/公钥/统计为 Room 字段，私钥通过 `privateKeyAlias` 间接保存。
- `Attachment.kt:54-125`：文件名、MIME、大小、hash、CEK 包裹值和本地路径均持久化。
- `SteamAccountEntity.kt:15-41`：账号名、secret、token 和 raw JSON 同表缓存。

## 3. 当前落盘与直接 DAO 路径

### 3.1 数据层事实

- `PasswordDatabase.kt:2483-2579` 使用普通 `Room.databaseBuilder()`，没有数据库加密工厂；数据库、WAL 和 SHM 仍是设备密钥/系统文件保护下的普通 SQLite 文件。
- `PasswordEntryDao.kt:163-185` 的 insert/update 和投影事务没有认证参数、租约参数或内容加密；`SecureItemDao.kt:84-128` 相同。
- `BusinessStoragePolicy.kt:104-117` 只按 `keepass_database_id`、Bitwarden/MDBX 归属过滤“业务条目”，不等于凭据约束访问控制。
- `PasswordEntryDao.kt:127` 对标题、网址、用户名、应用名做 SQL LIKE；`PasswordEntryDao.kt:604-618` 的普通列表直接读取投影。锁定后只要调用方拿到 DAO，就能读取或修改投影。

### 3.2 直接写入分类

以下清单以本轮 `rg` 结果和已读调用链为准。分类用于 KDX-02/03 设计测试，不表示每一处都必须删除；部分维护/恢复路径需要保留，但必须隔离授权和落盘。

#### A. 业务创建/更新主链

| 路径 | 行为 | 风险 |
| --- | --- | --- |
| `keepass/KeePassPasswordCreateExecutor.kt:29-59` | 先 `insertEntry(localEntry)` 分配 Room ID，再写 KDBX，失败回滚 | 秘密行在提交前落盘；事后删除不保证 WAL 无残留 |
| `keepass/KeePassSecureItemCreateExecutor.kt:25-40` | 先 `insertItem(item)` 分配 ID，再写 KDBX | 同上 |
| `repository/PasswordRepository.kt:280-353` | 普通 insert/批量 insert 先写 Room，再处理 MDBX 镜像 | 没有 KDBX 成功绑定；策略过滤不阻止调用方读取 |
| `repository/PasswordRepository.kt:355-390+` | update 先处理镜像/Room | 直接 DAO 更新不要求活动库租约 |
| `repository/SecureItemRepository.kt:247-303` | insert/update 直接写 Room，再处理 MDBX 镜像 | 同上 |
| `repository/PasskeyRepository.kt:133-245` | 保存/更新 Passkey，私钥转 protected preferences，Room 写元数据 | 私钥不是 KDBX 约束；统计和引用可直接写 |
| `credentialexchange/ImportDestinationWriter.kt:158-170,200-237` | 导入时直接插入/更新 Room 行，KeePass 原生批次在 `finish()` 才提交 | 导入先落内容投影，且“找到原生条目”也先建 Room 索引 |
| `utils/BackupRestoreApplier.kt:184-260,564-566` | 恢复直接插入/更新密码和安全项 | 旧备份路径可绕过新授权 |
| `utils/LocalBackupReplacement.kt:17-32` | 本地替换先删除本地行，再在事务中恢复 | 维护/替换路径，必须与新模式隔离 |
| `viewmodel/PasswordViewModel.kt:1555,1901,1942,2836,2974,3441-3446,3532,3814,3924-3974,4062-4185,5840-5871` | 编辑、投影、回收站、归档、收藏、绑定等直接更新/插入 | 大量调用点没有统一租约 |
| `viewmodel/NoteViewModel.kt:236-255,526,943-966,1135-1259` | 笔记创建/更新/投影 | 同上 |
| `viewmodel/BankCardViewModel.kt:261-280,552-557,695-708,897,1072-1121` | 银行卡创建/更新/软删除 | 同上 |
| `viewmodel/DocumentViewModel.kt:345-364,568-573,703-716,905,1080-1129` | 证件创建/更新/软删除 | 同上 |
| `viewmodel/TotpViewModel.kt:916-962,1183-1202,1549-1557,2128,2192,2284-2347,2414-2451,2512-2557,2594,2658-2736,2859` | OTP 创建、绑定、更新、投影 | 存在密码与 OTP 跨表更新 |
| `viewmodel/BillingAddressViewModel.kt:381-486` | 地址创建/更新 | 同上 |
| `viewmodel/TrashViewModel.kt:549-586` | 恢复/回滚 | 维护路径 |
| `viewmodel/TimelineViewModel.kt:374-478,616-774` | 时间线恢复/更新 | 维护路径 |
| `viewmodel/DataExportImportViewModel.kt:395-475,746-792,896-987,1198,1572` | 导入/恢复 | 直接业务写入 |
| `viewmodel/LocalKeePassViewModel.kt:912-916` | 直接更新密码并插入自定义字段 | 未走统一写入事务 |
| `ui/screens/KeePassKdbxViewModel.kt:590-625,795-809` | KDBX 导入写密码、TOTP、自定义字段、历史 | 投影与导入混合 |
| `autofill_ng/AutofillPickerActivityV2.kt:1650` | 自动填充页面直接更新密码 | 系统入口写路径 |
| `passkey/PasskeyAuthActivity.kt:591-620` | 签名时迁移私钥引用并更新使用统计 | 只读 Passkey 会被写统计/迁移 |

#### B. KDBX 投影/兼容桥接

| 路径 | 行为 | 风险 |
| --- | --- | --- |
| `viewmodel/PasswordViewModel.kt:1772-1958` | `applyKeePassWorkspaceSnapshot` 将 KDBX 快照投影到 Room；标题、用户名、网址、备注、SSH、WiFi 等直接赋值 | 投影是普通内容落盘主路径 |
| `viewmodel/PasswordViewModel.kt:1990-2005` | 自定义字段逐条写入 Room | 字段值明文 |
| `ui/screens/KeePassKdbxViewModel.kt:560-750` | 导入 KDBX 后写密码、TOTP、自定义字段、历史 | 另一条投影路径 |
| `utils/KeePassKdbxService.kt:9344` | 恢复描述符回放时更新 Room passkey 绑定 | 投影副作用 |
| `repository/KeePassCompatibilityBridge.kt:26-97` | 高层桥接最终落到 workspace/service | 可作为未来 seam 复用点，但目前不携带租约 |
| `repository/KeePassWorkspaceRepository.kt:60-95,626-675` | 暴露 load/open/projection/add/update 等高层接口 | 读取与写入均以 `databaseId` 为主，没有调用者/用途作用域 |

#### C. 维护、备份、导入与旧状态

| 路径 | 行为 | 风险 |
| --- | --- | --- |
| `utils/BackupRestoreApplier.kt:277-296,434` | 直接写自定义字段、历史 | 恢复路径绕过新授权 |
| `utils/WebDavHelper.kt:3768,3820` | 备份恢复直接插入密码/安全项 | 旧备份路径 |
| `repository/DatabaseManagerPortable.kt:74-79,161,236-243` | 分类、字段、软删除直接写 | 维护路径 |
| `repository/DatabaseManagerRepository.kt:141-142,281-284` | 重命名、软删除直接写 | 维护路径 |
| `data/dedup/DedupMergeExecutor.kt:52-107` | 去重合并直接插入/更新 | 可能复制秘密 |
| `data/LegacyLocalMigrationService.kt:79-181` | 读取旧本地条目并迁移 | 旧状态读取通道，需限制 |
| `lansync/DevicePasswordSyncProvider.kt:497-572` | LAN 同步直接写 Room | 功能开关关闭时不得启用，但源码仍是旁路 |
| `steam/data/SteamBitwardenAccountStore.kt:144-498` | Steam 账号缓存写入/更新 | 禁用后端路径 |
| `viewmodel/MdbxViewModel.kt:3531-3532,4168-4172,4318-4322,4383` | MDBX 投影直接写 Room | 功能开关关闭，保留兼容 |

#### D. 附件、Steam 与偏好存储

| 路径 | 行为 | 风险 |
| --- | --- | --- |
| `attachments/repository/AttachmentRepository.kt` + `AttachmentDao` | 附件元数据/状态直接写 Room | 文件名、MIME、hash、路径为普通列 |
| `attachments/storage/AttachmentKeyVault.kt:22-37` | CEK 通过 `SecurityManager.encryptData()` 包裹 | 无应用主密码时受兼容加密影响 |
| `attachments/storage/AttachmentPreviewCache.kt:35-60` | 将明文流写入 `cacheDir/attachment_preview` | 明文持久化；`purgeExpired` 在本轮搜索中未见调用 |
| `attachments/facade/AttachmentFacade.kt:1445` 等 | 预览文件经 FileProvider 提供给外部 | 外部已消费内容不可撤回 |
| `steam/data/SteamAccountRepository.kt:136-230` | 账号缓存、token、maFile 内容写入 Room | `encryptDataLegacyCompat`，可缓存恢复 |
| `passkey/PasskeyPrivateKeyStore.kt:24-95` | PKCS#8 私钥写入 protected preferences | 设备保护而非 KDBX 凭据保护 |
| `security/SecurePreferencesStore.kt:31-101` | Android MasterKey + EncryptedSharedPreferences | 设备密钥可解，不等同完整 KDBX 凭据 |
| `security/SecurityManager.kt:1650-1670` | protected string 读写 | 可被同一设备上的旧/旁路代码读取 |

#### E. 只读/维护 DAO 读取

`PasswordEntryDao` 与 `SecureItemDao` 的大量 `@Query` 读取（列表、搜索、分类、收藏、归档、按 ID、按 KeePass UUID、钱包字段、IME 字段）均不接收租约或调用者身份。KDX-02 必须证明新模式不会让这些共享 DAO 直接成为系统入口的明文数据源；不能只给 UI 加 `if (unlocked)`。

## 4. 凭据旁路与隐式读取清单

| 路径 | 当前行为 | 对新模式的影响 |
| --- | --- | --- |
| `security/SecurityManager.kt:176-190` | `unlockVaultWithPassword()` 在未设置应用主密码时直接返回 `true` | 不能把该结果当作 KDBX 开库成功 |
| `security/SecurityManager.kt:202-220` | `unlockVaultWithBiometric()` 同样存在无主密码直接放行 | 首版不应以生物识别替代完整 KDBX 凭据 |
| `security/SecurityManager.kt:320-356` | `canRestoreMainAppSession()` 无主密码直接可访问 | 旧主会话检查不能作为活动库授权 |
| `security/SecurityManager.kt:365-420` | `canAccessVaultNow()` 无主密码直接可访问 | Autofill/IME 等入口会继承该放行 |
| `security/SecurityManager.kt:1161-1195` | `encryptData()`/`encryptDataLegacyCompat()` 无 MDK 时落入设备兼容加密 | 附件 CEK、Steam、历史/投影可能由设备密钥独立解密 |
| `utils/KeePassKdbxService.kt:8519-8562` | `loadDatabase()` 缓存未命中时自动 `buildCredentials(database)` 开库 | 没有显式用户凭据也能自动重开 |
| `utils/KeePassKdbxService.kt:8714-8751` | `buildCredentials()` 读取登记的 `encryptedPassword`、内部密钥文件副本、pending transition | 持久化备用凭据链 |
| `utils/KeePassKeyFileStore.kt:67-74` | 优先读取 `keyFileInternalPath` 内部副本，缺失才读原 URI | 新流程禁止内部副本 |
| `utils/KeePassCredentialTransitionStore.kt:33-65` | 保存加密新密码和密钥文件副本，读取时可返回完整备用凭据 | 凭据变更中断恢复会持久化备用开库材料 |
| `security/SessionManager.kt:125-131` | 新进程 `attachAppContext()` 先 `markLocked()` | 这是应保留的防跨进程恢复逻辑，但不能修复上述 fast path |
| `security/SecondarySessionManager.kt:17-79` | 进程级共享时间窗口，无库 ID/请求 ID；`autoLockMinutes<=0` 有 60 秒宽限 | 不能作为 Autofill/IME 的库授权 |
| `security/DeveloperVerificationPolicy.kt:6-11` | `disablePasswordVerification` 可绕过身份验证 | 会进入 MainActivity、Autofill、IME 和身份验证路径 |
| `security/SecurePreferencesStore.kt:69-101` | Android MasterKey/EncryptedSharedPreferences | 设备密钥可解，不等同完整 KDBX 凭据 |
| `passkey/PasskeyPrivateKeyStore.kt:24-95` | 私钥写入 protected preferences | 可导出私钥仍可由设备保护读取 |
| `attachments/storage/AttachmentKeyVault.kt:22-37` | CEK 经 `SecurityManager` 包裹 | 受兼容加密/旧 MDK 影响 |
| `attachments/storage/AttachmentPreviewCache.kt:35-60` | 明文预览文件 | 锁定后文件仍在 cacheDir |
| `steam/data/SteamAccountRepository.kt:153-230` | 账号/token/maFile 缓存使用兼容加密，`getKeePassAccounts` 可从缓存恢复 | 进入 Steam 页面即可生成独立可恢复副本 |
| `utils/WebDavHelper.kt:1784-1810,2005,2836-2896` | 先写明文 CSV/JSON/临时目录，最后才加密 ZIP；finally 清理不保证崩溃执行 | 旧备份路径有应用侧明文中间文件 |
| `autofill_ng/auth/AutofillSessionGrantStore.kt:62-111` | 进程内包/域 grant，不含库 ID、请求 ID、源修订 | 不能证明当前请求绑定活动库 |
| `autofill_ng/auth/AutofillUnlockRequestStore.kt:8-75` | pending request 持有 Room password IDs 和 TTL | 旧请求可能在换库后按旧 ID 读取 |
| `ime/MonicaInputMethodService.kt:122-161` | 解锁 Activity 通过包内广播返回成功 | 广播结果没有请求/库/进程租约身份 |

## 5. 系统入口清单

### 5.1 Manifest 入口

| 入口 | Manifest 事实 | 当前秘密路径/风险 |
| --- | --- | --- |
| `MainActivity` | exported，`otpauth` deep link | 启动后走主应用认证；OTP deep link 可触发导入/添加流程 |
| `CredentialExportActivity` | exported，`IMPORT_CREDENTIALS` | 凭据导入导出；需要活动库授权和逐次确认 |
| `MonicaAutofillServiceNg` | Autofill service，绑定权限 | `AutofillUnlockActivity` 校验应用密码后直接读 Room |
| `MonicaCredentialProviderService` | exported，Credential Provider，绑定权限 | 直接读 `passkeyDao`；PendingIntent 携带 request JSON |
| `PasskeyCreateActivity` / `PasskeyAuthActivity` | 非 exported | 创建/签名；签名会迁移私钥引用并写使用统计 |
| `PasskeySettingsActivity` | exported | 系统设置入口 |
| `MonicaInputMethodService` | exported，`:ime` 独立进程 | 直接读 Room 投影；`ImeUnlockActivity` 成功后 `markSecondaryVaultAuthenticated` |
| `MonicaAccessibilityService` | exported，无障碍绑定权限 | 自动填充保护/辅助入口 |
| `AutofillTileService` | exported，Quick Settings tile | 手动自动填充入口 |
| `AutofillOtpNotificationService` / `AutofillOtpCopyActivity` | 前台服务/Activity | OTP 展示和复制 |
| `NotificationValidatorService` | 前台服务 | TOTP 通知校验 |
| `FileProvider` | 非 exported，grant URI | 附件/卡面/预览文件外供 |
| `ShizukuProvider` | exported，跨用户权限 | 特权/恢复辅助入口 |
| `DeviceSyncService` | 非 exported，foreground connectedDevice | `ENABLE_NEARBY_SYNC=false` 时必须短路，不能启动 |
| `DatabaseExportService` | 非 exported，foreground dataSync | 数据库导出维护 |

### 5.2 Autofill

- `AutofillUnlockActivity.kt:139` 使用 `securityManager.unlockVaultWithPassword(input)`；`:151-173` 随后用 `PasswordRepository.getAllPasswordEntries()` 读取 Room，再用 `FilledDataBuilderNg(requireAuthentication=false)` 构建响应。
- `FilledDataBuilderNg.kt:60-63` 明确注释“verified request or scoped grant already authorized this response”，因此不再检查主应用计时器；这是当前设计事实，但不等于请求已绑定活动库和源修订。
- `AutofillSessionGrantStore` 只比较包名和归一化域名，`interactionIdentifier`/`fieldSignatureKey` 被清空；grant 可跨同一应用/域名的多个请求复用。
- `AutofillUnlockRequestStore` 只按 token/TTL 保存 pending request 和 Room password IDs；没有数据库 ID、entry UUID、源修订或锁世代。
- `AutofillSaveTransparentActivity.kt:75-106` 通过 Intent extras 携带 `username`/`password`/`website`；保存路径需在锁定时拒绝并避免日志/任务快照泄露。

### 5.3 IME

- `MonicaInputMethodService` 运行在 `:ime` 进程，`onCreate()` 直接打开 `PasswordDatabase` 并观察 Room。
- `onStartInputView()` 增加 `inputGeneration`，`onFinishInputView()`/`onWindowHidden()` 只取消本地刷新/输入任务，**没有撤销共享 secondary session**。
- `refreshVaultEntries()` 通过 `database.passwordEntryDao().getImePasswordRows()` 等直接读取 Room 投影。
- `ImeUnlockActivity` 成功后广播 `ACTION_IME_BIOMETRIC_RESULT`；接收端只信任包内广播和布尔成功值，没有请求/库/调用者租约。
- 现有 `inputGeneration`、`currentInputConnection` 和目标包检查应保留，但不能替代统一活动库授权。

### 5.4 Passkey

- `MonicaCredentialProviderService` 直接 `passkeyDao` 查询 RP/credential，构建 `PendingIntent` 时携带 request JSON、credential ID 和 record ID。
- `PasskeyAuthActivity.kt:591-620` 在签名前可能把私钥迁移到 protected preferences 并写 Room，签名后写 `updateUsage`/`updateUsageByRecordId`；`signCount` 固定为 0。
- RP/origin/UV 校验存在，但不是库作用域授权租约；只读库签名必须避免私钥迁移和统计写入。

### 5.5 附件与外部文件

- `AttachmentFacade` 通过 `AttachmentPreviewCache.materialize()` 写明文预览，再经 FileProvider 提供。
- `AttachmentPreviewCache.purgeExpired()` 只定义 TTL 清理；本轮全源码搜索未确认有调用点。
- FileProvider 已打开/已交付给外部应用的流无法在锁库时撤回；应用自身保留的明文文件仍必须受清理/会话约束。

## 6. 统一活动库访问 seam 契约

**状态：已获用户确认，未实现。** 本提案作为 KDX-02/03 的测试契约基线；具体 API 形态和数据源仍须由原型验证，不能视为已交付实现。

### 6.1 设计原则

1. 复用现有 `KeePassWorkspaceRepository`、`KeePassCompatibilityBridge`、`PasswordRepository`、`SecureItemRepository` 和写入执行器附近的高层边界，不新建多个互相竞争的授权/读取/写入模块。
2. 认证、库作用域、请求作用域、源修订和锁世代集中在一个 seam 中；调用方不自行拼装“先开 MDK、再 verify、再读投影”。
3. 不以全局 `isUnlocked` 布尔值作为授权；每个读取/写入/系统响应发布都必须携带租约。
4. 旧 `SecurityManager`/`SessionManager`/`SecondarySessionManager` 保留给兼容路径，但不能为新模式签发授权。
5. 数据源实现（内存 Room、受保护投影、代理等）未定；seam 只约束外部行为和可观察结果。

### 6.2 概念契约

以下为概念示意，不是已编译 API：

```kotlin
data class VaultSourceDescriptor(
    val databaseId: Long,
    val sourceRevision: String,
    val readOnly: Boolean,
)

data class VaultLease(
    val leaseId: String,
    val databaseId: Long,
    val sourceRevision: String,
    val purpose: VaultPurpose,
    val callerIdentity: String,
    val lockGeneration: Long,
    val expiresAtMillis: Long,
)

enum class VaultPurpose {
    HOME, AUTOFILL, IME, PASSKEY, ATTACHMENT, BACKUP_EXPORT
}

sealed interface VaultFailure {
    data object Locked : VaultFailure
    data object InvalidCredential : VaultFailure
    data object CredentialSourceUnavailable : VaultFailure
    data object ReadOnly : VaultFailure
    data object SourceChanged : VaultFailure
    data object WriteUnavailable : VaultFailure
    data object Cancelled : VaultFailure
    data object Expired : VaultFailure
    data object CrossVaultRejected : VaultFailure
    data object RecoveryBlocked : VaultFailure
}

sealed interface VaultWriteResult<out T> {
    data class Committed<T>(val value: T) : VaultWriteResult<T>
    data class Aborted(val failure: VaultFailure) : VaultWriteResult<Nothing>
    data class Conflict(val currentRevision: String) : VaultWriteResult<Nothing>
    data class ProjectionPending<T>(val value: T, val revision: String) : VaultWriteResult<T>
}
```

建议的高层操作：

- `open(compositeCredential, sourceDescriptor): Result<VaultSession, VaultFailure>`：只接受用户本次提供的密码/原密钥文件材料；不读取 `encryptedPassword`、内部密钥文件副本、pending transition 或设备兼容密钥。
- `requestLease(purpose, databaseId, expectedRevision?, ttl): Result<VaultLease, VaultFailure>`：绑定库、源修订、用途、调用者/进程身份、锁世代和过期时间。
- `read(lease, query): Result<VaultContent, VaultFailure>`：查询、搜索、详情、OTP、附件元数据等都必须携带同一 lease。
- `write(lease, baseRevision, mutation): VaultWriteResult<T>`：候选修订成功持久化后才返回业务成功；失败不得回退 Room-only。
- `withLease(lease) { ... }`：统一检查租约有效性、用途和库 ID；结束时释放。
- `revoke(leaseId | databaseId | lockGeneration)`：主动锁定、换库、超时、进程重启、系统请求结束均撤销。
- `publish(lease, result)`：系统入口在最终发布 FillResponse、IME 文本、Passkey 响应、附件流/URI 前再次校验 lease ID、库 ID、用途、源修订、锁世代和调用者身份。

### 6.3 失败与并发语义

- 错误凭据、缺失原密钥文件、损坏源文件、只读源、源被外部修改、桥接缺失、投影回放失败、取消和过期必须是不同类型，不能统一映射为“未解锁”。
- 锁世代在主动锁定、超时、进程重启、主任务移除和换库时递增；租约在请求时记录世代，迟到结果按世代拒绝。
- `SourceChanged` 不能自动用旧投影覆盖新源；是否提示、只读加载或显式恢复由上层状态机决定。
- 写入提交点必须可观察：候选编码/验证、源替换、Room 登记/投影、outbox/恢复记录分别有阶段结果；锁定不承诺撤回已提交源，但不得让迟到结果重新发布授权。

### 6.4 测试 seam

建议在测试层提供一个统一的 `VaultAccessHarness`（仅测试代码），注入：

- 可替换的复合凭据提供器（明确区分“用户本次提供”与“持久化备用材料”）；
- 固定/可推进的时钟与锁世代；
- 可替换的源修订读取器；
- 受控进程身份/调用者身份；
- 可控的写入阶段故障注入；
- 存储探针目录（cache/database/WAL/SHM/temp/logs）和虚构标记。

测试应通过真实高层契约观察“是否授予访问、返回哪些内容、是否写源、是否生成可恢复材料、是否提交修订、锁定后是否拒绝”，避免只断言私有字段、helper 调用次数或源码字符串。

## 7. KDX-02 原型验收契约

**状态：待 KDX-01 关闭且用户授权后开始。** 以下为验收契约建议，不是已执行结果。

### 7.1 KDX-02-A：显式复合凭据开库

使用测试 KDBX 和虚构标记，至少覆盖：

1. 密码库、仅密钥文件库、密码+密钥文件库分别用用户提供的完整材料成功解码；不要求应用主密码。
2. 错误密码、错误密钥文件、取消、缺失原文件、损坏文件分别得到可区分失败；失败后列表、搜索、详情为空，不显示旧投影。
3. 在没有任何 `encryptedPassword`、内部密钥文件副本、pending transition、设备兼容密钥和 developer bypass 的条件下仍能开库；若存在这些材料，原型必须证明未读取。
4. 解锁后列表/搜索/详情只返回测试库内容；锁定、超时、进程重启、主任务移除后全部读取失败。
5. 锁定/取消发生在解码、列表构建和详情读取之间时，迟到结果不得发布。
6. 只读源允许浏览/搜索/读取填充；新增、修改、删除、导入和自动保存被拒绝，不复制可写库。

### 7.2 KDX-02-B：独立进程受限读取与撤销

至少覆盖：

1. 在真实独立进程（优先 `:ime` 或最小受控 provider）中，通过受控代理/提供器读取一个测试条目；调用者身份、进程身份、库 ID、请求 ID 和用途均被校验。
2. 旧请求在锁定、换库、超时或进程重启后不能读取新库，也不能按碰巧相同的 Room ID 读取其他条目。
3. 请求完成、取消、面板结束、输入目标切换后租约撤销；迟到的 IPC 响应被拒绝。
4. 原型数据源不是共享明文持久数据库；若使用 Room 投影，必须证明投影受会话/凭据约束，或明确标记为待淘汰方案。
5. 记录 `cacheDir`、`filesDir`、Room 数据库/WAL/SHM、temp、日志和 preferences 的探针结果；使用虚构标记，不读取真实用户秘密。

### 7.3 KDX-02 退出证据

- 原型说明、保留/淘汰的方案及理由；
- 目标测试和可重复命令；
- 存储探针结果；
- 明确声明未决定内存 Room、加密投影或代理形式；
- T01–T05、T07–T11 中与本原型相关的行为结果。

## 8. KDX-03 原型验收契约

**状态：待 KDX-02 完成后另行授权。**

### 8.1 KDX-03-A：提交与锁定/进程死亡

在准备、候选创建、候选验证、源持久化、Room 登记/投影完成各阶段注入锁定、取消和进程死亡：

1. 识别提交点；提交前失败不留下可被误认为成功的内容，提交后失败不回滚已持久化修订。
2. 源 KDBX 可重新打开；候选文件、临时文件和恢复记录有明确所有权与清理边界。
3. 重试不产生重复条目；投影回放可识别 durable/aborted/conflict。
4. 锁定只阻止新的内容操作，不破坏已提交修订或恢复材料。

### 8.2 KDX-03-B：凭据变更中断与恢复

1. 在密码/密钥文件变更的准备、源写入、登记更新和投影收尾阶段中断。
2. 恢复不依赖持久化备用密码或内部密钥文件副本；旧材料不被新凭据覆盖。
3. 区分只读加载、投影回放、显式源恢复和写失败回滚，分别验证副作用和权限。
4. 旧 KDBX 副本仍可由旧凭据打开时，提示历史凭据边界；不自动删除或重新加密历史副本。

### 8.3 G1 结论要求

G1 只有在以下条件同时具备时才可判定通过：

- 显式复合凭据能建立会话；
- 活动内容不通过旧持久化投影泄露；
- 独立进程可取得受限授权并被撤销；
- 锁定不破坏提交；
- 凭据变更恢复不保存内部密钥文件副本或备用密码。

任一条件失败，应记录失败条件、替代方案和对下游估算的影响，不继续在错误基础上改大量调用点。

## 9. T01–T24 任务映射

| 规格编号 | 主要验证任务 | 说明 |
| --- | --- | --- |
| T01 | KDX-02、KDX-04、KDX-06/07 | 首次打开/创建、完整凭据、首页 |
| T02 | KDX-02、KDX-04、KDX-07 | 错误凭据/取消/失权/损坏 |
| T03 | KDX-02、KDX-05、KDX-06 | 活动库列表/分类/搜索/详情 |
| T04 | KDX-04、KDX-05、KDX-07 | 换库、撤销旧授权、失败回退 |
| T05 | KDX-02、KDX-06、KDX-08 | 只读全部入口 |
| T06 | KDX-11 | 只读 Passkey 无副作用签名 |
| T07 | KDX-04、KDX-09/10/11 | 主动锁定/超时/重启/任务移除 |
| T08 | KDX-04、KDX-09/10/11 | 锁屏与设备解锁 |
| T09 | KDX-04、KDX-09/10/11 | 构建中锁定与迟到结果 |
| T10 | KDX-04、KDX-09/10/11 | 主会话复用与临时请求 |
| T11 | KDX-04、KDX-09/10/11 | 请求结束/取消/换库后旧请求 |
| T12 | KDX-04、KDX-10 | 独立 IME 进程与目标切换 |
| T13 | KDX-05、KDX-12、KDX-13、KDX-16 | 打开库/附件/Steam/Passkey 的落盘 |
| T14 | KDX-05、KDX-12、KDX-17 | 存储与诊断检查 |
| T15 | KDX-05、KDX-06、KDX-16 | KDBX 创建/更新/失败/桥接缺失 |
| T16 | KDX-03、KDX-16 | 提交阶段锁定/进程死亡 |
| T17 | KDX-03、KDX-16 | 投影回放/显式恢复/写失败回滚 |
| T18 | KDX-05、KDX-16 | 外部修改与未知修订 |
| T19 | KDX-03、KDX-16 | 密码/密钥文件变更中断 |
| T20 | KDX-05、KDX-16、KDX-17 | 旧 MDK/副本/投影/未完成恢复 |
| T21 | KDX-14 | 自动备份入口/调度/旧任务 |
| T22 | KDX-15 | 手动备份与恢复 |
| T23 | KDX-15 | 明文导出确认/取消/锁定 |
| T24 | KDX-17、KDX-18 | 分支兼容与升级 schema |

## 10. 既有测试先例与缺口

### 10.1 可复用先例

- `KeePassWriteSessionContractTest`、`KeePassWriteRecoveryTest`：写入会话、提交结果和恢复阶段。
- `KeePassWriteExecutorGuardTest`：执行器结构/策略保护，可作为辅助，不证明落盘。
- `BusinessStoragePolicyTest`、`BusinessStorageTargetResolverTest`：业务目标过滤和无本地回退。
- `SessionManagerLockGenerationTest`、`SessionManagerPersistencePolicyTest`：锁世代和持久化策略。
- `AutofillSessionGrantStoreTest`：包/域 grant 的现有语义，需扩展库/请求/修订作用域。
- `PasskeyGetRequestPolicyTest`、`PasskeyUserVerificationGuardTest`、`KeePassDxPasskeyCodecTest`：RP/origin/UV 和凭据互操作。

### 10.2 缺口

- 没有“完整复合凭据开库”行为测试；现有测试不区分用户本次提供与持久化备用材料。
- 没有库作用域租约、锁世代、源修订、调用者身份的统一测试表面。
- 没有跨进程 IPC 身份/撤销测试。
- 没有存储探针/设备密钥恢复测试。
- 没有只读 Passkey 无统计写入测试。
- 没有附件明文预览清理与外部消费边界测试。
- 没有旧状态隔离、凭据变更中断恢复和 G1 结论测试。
- `GuardTest` 的源码结构断言不能替代行为证据。

## 11. 残余风险与待决事项

1. **seam 已确认但未实现**：用户已确认本文第 6 节的活动库访问 seam 及第 7–8 节验收契约；具体 API、IPC 协议和数据源仍需 KDX-02/03 原型验证，不能视为已交付实现。
2. **数据源选型未定**：内存 Room、受保护投影、代理/内容提供器或其他方案均需 KDX-02 原型比较；不预先定案。
3. **跨进程授权未验证**：`:ime` 进程、Credential Provider、Autofill 和 FileProvider 的真实生命周期/身份校验需要设备或最小 IPC 原型。
4. **落盘未动态取证**：本轮只读审计确认代码路径，没有对 Room WAL/SHM、cache、temp、preferences、日志做动态标记探针。
5. **设备验证未执行**：Debug 编译和 JVM 单测不能替代 Autofill/IME/Passkey/FileProvider/锁屏/Release 验收。
6. **恢复协议未实现**：现有 `KeePassCredentialTransitionStore` 仍会持久化备用密码/内部密钥文件副本；新模式必须替换而非复用。
7. **历史材料边界**：旧副本、旧备份、旧 MDK 和旧投影不得自动删除或覆盖；但新模式必须阻断其作为授权/读取旁路。
8. **只读 Passkey 统计**：当前签名路径会迁移私钥引用并写使用统计，需在 KDX-11/16 中改造并测试。
9. **附件外部消费**：FileProvider 已交付外部应用的内容无法撤回；应用内明文预览缓存仍需清理和会话约束。
10. **旧状态迁移**：首版不迁移旧主密码/MDK、旧本地业务内容和设备专属秘密；但必须检测并安全阻断，不能以清数据作为验收手段。

## 12. KDX-01 退出判定

本轮已完成：

- 基线 SHA、工作区状态和既有修改记录；
- `compileDebugKotlin` 成功；
- 11 个既有先例测试套件、77 个用例通过；
- 全内容类型、直接 DAO/落盘、凭据旁路和系统入口清单；
- 统一 seam 契约；
- KDX-02/03 原型验收契约；
- T01–T24 负责人映射。

用户已确认 seam 与 KDX-02/03 验收契约，因此 KDX-01 退出条件满足并标记为 **已完成**。

以下内容不属于 KDX-01 的退出条件，仍由后续任务完成：

- KDX-02/03 原型行为证据；
- 动态落盘/设备密钥探针；
- 设备/Release 验收。

KDX-02/03 仍未开始，须另行授权后才能进入原型或业务代码改造。
