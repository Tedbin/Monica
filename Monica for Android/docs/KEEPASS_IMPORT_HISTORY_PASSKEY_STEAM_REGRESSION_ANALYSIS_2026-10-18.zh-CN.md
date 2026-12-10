# KeePass 导入、密码历史、Passkey 与 Steam 回归问题分析及代码修改方案

> 文档日期：2026-10-18<br>
> 分支：`no-bitwarden`<br>
> 分析基线：`b60e9ec1`<br>
> 现场证据：2026-10-18 21:26:59 的 `AndroidRuntime` 崩溃栈已确认 Steam 闪退根因<br>
> 状态：分析与修改方案已落地；评审跟进项已补齐同步串行、Steam 来源唯一重绑与密码编辑缓存刷新。

## 1. 结论摘要

这不是一个单点故障，而是四条数据路径在“写入 KDBX、生成 Room 投影、页面读取缓存”之间的边界不一致：

| 用户现象 | 当前代码证据 | 结论置信度 |
| --- | --- | --- |
| 修改密码后出现两条旧密码历史，其中一条时间为当前时间 | KeePass 原生编辑已经把旧条目写入 `entry.history`；`PasswordViewModel` 随后又用 `Date()` 写入 Room | 已确认 |
| 管理数据库原始信息页能搜到密码库/KeePassXC 看不到的条目 | `DatabaseManagerRepository.browse()` 直接映射 KeePass 原生的全部 group/entry，没有过滤 `isInRecycleBin`；普通投影和 KeePass 搜索默认过滤回收站 | 已确认路径；具体 UUID 仍需现场 dump 证明 |
| Passkey 导入明显慢于 TOTP | Passkey 任务共享全局兼容索引队列；每个条目重复解析 PKCS#8 并单独 `commit()` 受保护偏好；密码扫描还会触发 Passkey 保护副作用 | 高概率，多因素叠加 |
| Steam 为空 | marker/附件/缓存/数据库 ID 任一不一致都会使账号被静默丢弃 | 高概率，需要通过结构化加载诊断确认具体原因 |
| 重新打开点击 Steam 闪退 | `SteamViewModel.init` 在主线程调用同步 Room 查询 `getAllDatabasesSync()`；现场栈直接指向 `SteamViewModel.kt:263` | 已由 `FATAL EXCEPTION` 确认 |

重要判断：数据库原始信息页中的“额外条目”更可能是**回收站中的活动 Entry**，不是 KeePass 历史快照。`KeePassNativeBrowserBuilder` 只在构造引用解析上下文时遍历 history，`DatabaseManagerRepository` 映射的是 `native.entries`，不会把 history 快照作为独立节点展示。

## 2. 现象复现与证据采集

### 2.1 复现矩阵

1. 在已解锁的 KeePass 数据库中修改一个已有密码，记录修改前后 KDBX 条目的 UUID、`history` 数量及每个快照的 `lastModificationTime`。
2. 进入密码详情页记录 Room `password_history_entries` 的 `last_used_at`、解密后的密码和对应 `entry_id`。
3. 打开“管理数据库原始信息”，搜索同一标题、用户名或 UUID；同时在普通密码库和 KeePassXC 中搜索。
4. 删除/重新导入 KDBX 后重复步骤 1–3，并记录新旧 `local_keepass_databases.id`、`filePath`、源修订哈希。
5. 导入一个带 `.maFile` 的 Steam 条目和一个 Passkey，记录每个同步任务的排队、KDBX 读取、投影、私钥保护、Room 写入耗时。
6. 强制停止应用后重新打开，先确认保存的 Steam 来源是否仍指向有效 KeePass 数据库，再点击 Steam 页面。

### 2.2 现场日志要求

完整日志应保留以下信息：APK 路径、构建类型、Git SHA、设备序列号、解锁前置条件，以及完整 `FATAL EXCEPTION`、所有 `Caused by` 和 `AndroidRuntime` 栈。

```bash
adb logcat -c
adb shell am force-stop takagi.ru.monica
adb shell monkey -p takagi.ru.monica 1
# 完成解锁并点击 Steam 后执行
adb logcat -d -v threadtime -s AndroidRuntime '*:S'
```

若设备仍停留在解锁页，正式验收前必须取得用户提供的解锁密码；不能猜测密码、清除应用数据或绕过认证。若截图为黑屏，先关闭防截屏设置再采集 UI，不能把黑屏当作空列表。

### 2.3 已确认的 Steam 闪退证据

2026-10-18 21:26:59 的现场日志已经给出确定性根因：

```text
java.lang.IllegalStateException: Cannot access database on the main thread
  at androidx.room.RoomDatabase.assertNotMainThread(RoomDatabase.kt:439)
  at takagi.ru.monica.data.LocalKeePassDatabaseDao_Impl.getAllDatabasesSync(...)
  at takagi.ru.monica.steam.ui.SteamViewModel$4.invokeSuspend(SteamViewModel.kt:263)
  at takagi.ru.monica.steam.ui.SteamViewModel.<init>(SteamViewModel.kt:261)
```

对应代码路径：

```text
SteamViewModel.init
  └─ viewModelScope.launch  // 默认 Dispatchers.Main.immediate
       └─ PasswordDatabase.getDatabase(appContext)
            .localKeePassDatabaseDao()
            .getAllDatabasesSync()  // Room 同步查询，禁止在主线程执行
```

当前 `FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE = false`。当保存的 Steam 来源是 `Local`，或初始化时没有其他有效来源，代码会进入该默认 KeePass 数据库选择分支。因此这不是尚未确认的缓存或来源异常，而是稳定可复现的主线程数据库访问错误。

## 3. 密码历史重复

### 3.1 当前调用链

```text
PasswordViewModel.updatePasswordEntryInternal()
  ├─ KeePassPasswordUpdateExecutor.syncUpdatedEntry()
  │    └─ KeePassNativeMutation.editEntry()
  │         ├─ snapshot = old entry.copy(history = emptyList())
  │         └─ entry.history += snapshot
  └─ savePasswordHistorySnapshot()
       └─ PasswordHistoryDao.insert(lastUsedAt = Date())

KDBX 投影刷新
  ├─ KeePassKdbxService.extractKeePassHistory()
  └─ PasswordViewModel.saveKeePassHistory()
```

关键实现位置：

- `app/src/main/java/takagi/ru/monica/viewmodel/PasswordViewModel.kt`：`updatePasswordEntryInternal`、`savePasswordHistorySnapshot`、`upsertKeePassEntries`、`saveKeePassHistory`。
- `app/src/main/java/takagi/ru/monica/keepass/KeePassNativeMutation.kt`：`editEntry` 将旧 Entry 放入 KDBX history，并把旧 Entry 的 `TimeData` 原样带入快照。
- `app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt`：`extractKeePassHistory` 按 KDBX 快照的修改时间提取历史。

### 3.2 根因

一次密码修改产生了两个来源不同的快照：

1. KDBX history 的时间是旧 Entry 的 `lastModificationTime`。
2. Room 临时快照的时间由 `savePasswordHistorySnapshot()` 强制使用当前 `Date()`。

`saveKeePassHistory()` 当前只按“密码 + 精确时间戳”判断重复。因此同一旧密码的两个时间戳不同，会被当成两个历史；“上次使用时间为当前时间”的那一条正是 Room 临时快照，不是 KDBX history。

另外，`saveKeePassHistory()` 在 `history.isEmpty()` 时直接返回，不能清理之前残留的 Room 历史。这会使“源 KDBX 已没有历史、Room 仍有旧行”的状态长期存在。

重新导入后看到只剩一条，不能说明去重逻辑已经修复。`LocalKeePassViewModel.deleteDatabase()` 会先调用
`passwordEntryDao.deleteByKeePassDatabaseId()`；密码历史表通过外键级联删除，重新导入时再从 KDBX 创建新的 Room 投影，因此之前的 Room 临时快照随旧条目一起消失。当前实现仍没有保证每次投影都删除过时 Room 行，不能把该现象当作修复完成。

### 3.3 代码修改方案

#### A. 明确历史所有权

1. KeePass 归属条目（`keepassDatabaseId` 和 `keepassEntryUuid` 有效）只允许 KDBX history 产生 Room 历史投影。
2. 在 `updatePasswordEntryInternal()` 中，密码已成功提交 KDBX 后，不再调用 `savePasswordHistorySnapshot()` 为 KeePass 条目追加第二份快照。
3. Monica 本地兼容条目仍可保留 `savePasswordHistorySnapshot()`，但必须通过显式的本地路径判断，不能只判断 `keepassDatabaseId == null` 后绕过归属冲突校验。
4. KDBX 写入完成后立即触发同一数据库的 history 投影；不要依赖用户离开页面或下一次冷启动才收敛。

#### B. 用“替换权威集合”代替追加去重

建议在 `PasswordHistoryDao`/`PasswordRepository` 增加一个事务性内部方法：

```text
replaceKeePassHistory(entryId, canonicalHistory)
  delete password_history_entries where entry_id = entryId
  insert canonicalHistory in KDBX chronological order
  trim to PASSWORD_HISTORY_LIMIT
```

当 KDBX history 为空时也必须执行 delete。这样不需要给 `password_history_entries` 增加新的 schema 列，就能清除已有的“当前时间”伪快照。

`canonicalHistory` 应由 `extractKeePassHistory()` 生成，并保留以下语义：

- 连续相同密码只保留一个快照；
- 非连续地再次使用同一旧密码仍保留多个时间点；
- 时间来自 KDBX，不使用当前时间兜底，除非 KDBX 明确没有任何时间字段；
- 受 KDBX history 数量/大小上限和 `PASSWORD_HISTORY_LIMIT` 双重限制。

如果未来需要增量同步而不是整集合替换，才考虑给 `KeePassEntryHistoryData` 和 Room 表增加稳定的 `source_key`（Entry UUID + history index/指纹）。届时必须按仓库的 Room 版本递增规则新增迁移，不能复用已有版本号。

#### C. 一次性修复旧数据

在 KeePass 投影刷新时对已有 KeePass 条目执行一次 canonical replacement，覆盖旧版本已经写入的 Room 临时快照。不要用“密码相同就全部合并”的方式修复，因为这会误删非连续复用旧密码的合法历史。

#### D. 定义删除与清空历史的所有权

当前密码详情页的单条删除和清空只删除 `password_history_entries` 中的 Room 行；KDBX 的 `entry.history` 不变。若直接改为每次投影都替换权威集合，用户删除的 KeePass 历史会在下一次投影时重新出现。

因此实施 canonical replacement 时必须同时满足以下之一：

1. 当前阶段禁用 KeePass 归属条目的单条删除/清空历史入口，并明确提示历史由 KDBX 管理；
2. 或者把删除/清空请求路由到 KeePass 原生 history mutation，成功提交 KDBX 后再执行同一事务性的 Room 投影替换。

Monica 本地兼容条目可以保留现有删除/清空语义，但必须走显式本地路径。不得只删除 Room 行后继续把 KDBX 当作可重新同步的权威来源，否则 UI 行为与数据所有权互相矛盾。

### 3.4 回归测试

新增或扩展以下测试：

- `KeePassHistoryExtractionTest`：KDBX 时间与 Room 当前时间不同，最终只有 KDBX 时间的一条记录。
- 连续相同密码、非连续复用旧密码、history 为空清理、重复投影幂等、history 数量/大小上限。
- `PasswordViewModel`/Repository 集成测试：KeePass 写入失败时不能写 Room 历史；KDBX 写入成功后重复刷新不增加行数。
- KeePass 历史删除入口要么不可用，要么在 KDBX 删除成功后不会因下一次投影重新出现；本地条目仍保持原删除行为。
- 保留 `boundNoteId` 和其他旧字段，不因历史修复被清空。

## 4. 原始数据库管理页出现额外条目

### 4.1 当前调用链

```text
KeePassNativeSessionBuilder.build()
  └─ 遍历所有 Group/Entry，并给节点标记 isInRecycleBin

DatabaseManagerRepository.browse(KEEPASS)
  └─ keepass.openNativeBrowser()
     ├─ native.groups -> 管理页 folder 节点
     └─ native.entries -> 管理页 entry 节点（当前未过滤）

DatabaseManagerPaneContent()
  └─ 在 snapshot.nodes 上执行搜索
```

`KeePassNativeSearch` 的默认 `KeePassNativeSearchOptions.includeRecycleBin = false`，普通密码投影也会把 `item.isInRecycleBin` 写入删除状态。因此管理页目前和其他入口使用了不同的可见性策略。

### 4.2 根因与重新导入解释

回收站 Group 及其子 Entry 在原生 KDBX 中仍然是合法数据；KeePassXC 的普通搜索和 Monica 普通密码列表默认不展示它们，但管理页把它们当成普通节点。删除并重新导入同一个 KDBX 不会自动清空回收站，所以额外条目仍会出现。

### 4.3 代码修改方案

1. 给 `DatabaseManagerRepository.browse()` 增加显式浏览模式，例如 `includeRecycleBin: Boolean = false` 或 `DatabaseManagerVisibility.ACTIVE_ONLY`。
2. KeePass 分支在转换为 `MdbxStructureNode` 前同时过滤 `native.groups` 和 `native.entries` 的 `isInRecycleBin`；被回收站父组包含的节点也必须被过滤。
3. 普通管理页、搜索、选择、复制/移动默认使用 `ACTIVE_ONLY`。过滤必须在 Repository 边界完成，不能只在 Compose 的 `visible` 列表中做，否则传输和刷新仍可能选择隐藏节点。
4. 若未来需要维护回收站，提供独立的 `RECYCLE_BIN_MAINTENANCE` 模式和明显的回收站标记；该模式不能与普通搜索复用，也不能隐式永久删除。
5. 在刷新、按 UUID 详情、传输前再次校验可见性和 revision，避免旧 UI 选择的回收站 UUID 绕过过滤。
6. 不要只修 `browse()`。`DatabaseManagerPortable.kt` 中按 UUID 读取条目或组、构建移动/复制快照的路径也直接调用 `openNativeBrowser()`；这些路径必须复用统一的 ACTIVE_ONLY 可见性解析或显式接受维护模式，否则复制、移动和详情查询仍能访问回收站节点。

不建议修改 `KeePassNativeBrowserSnapshot.entries` 的含义，也不建议删除 KDBX 回收站内容。该修复只调整普通管理视图的可见性。

### 4.4 回归测试

- 构造带回收站 Group、嵌套子 Group 和活动 Group 的 KDBX，验证默认 `browse()` 只返回活动节点。
- 验证 `includeRecycleBin = true` 的维护模式能返回回收站节点，并保留 `isInRecycleBin` 标记。
- 在普通模式下搜索回收站条目的标题、用户名、UUID 均返回空。
- 重复导入同一 KDBX 后，回收站条目仍只在显式维护模式出现。

## 5. Passkey 导入慢于 TOTP

### 5.1 当前调用链与瓶颈

相关位置：

- `app/src/main/java/takagi/ru/monica/viewmodel/PasskeyViewModel.kt`：`requestKeePassPasskeyRefresh`、`refreshKeePassPasskeysNow`。
- `app/src/main/java/takagi/ru/monica/sync/SyncContracts.kt`：`SyncTarget.KeePassCompatibilityIndex`。
- `app/src/main/java/takagi/ru/monica/sync/DefaultSyncCoordinator.kt`：按 `dedupeKey` 串行执行任务。
- `app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt`：`readPasskeyEntries`、`analyzePasswordEntry`、`entryToPasskey`。
- `app/src/main/java/takagi/ru/monica/passkey/PasskeyPrivateKeySupport.kt`：`decodePkcs8Bytes` 尝试 EC/RSA/Ed25519 及备用 Provider。
- `app/src/main/java/takagi/ru/monica/passkey/PasskeyPrivateKeyStore.kt`：`protectPasskey` 对每个条目调用受保护偏好的单值写入。

当前 `KeePassCompatibilityIndex.defaultDedupeKey` 固定为 `keepass_compat`。不同数据库、PASSWORD/TOTP/PASSKEY 投影任务共享同一个队列，Passkey 可能在密码和 TOTP 任务后才开始。即使排队问题消除，每个 Passkey 还会：

1. 解码 Base64/PEM 并尝试多个私钥算法；
2. 计算存储指纹；
3. 单独执行一次 `EncryptedSharedPreferences.commit()`。

更隐蔽的问题是 `analyzePasswordEntry()` 为判断纯 Passkey 会调用 `entryToPasskey(entry, -1L, ...)`。`entryToPasskey()` 最后仍然调用 `PasskeyPrivateKeyStore.protectPasskey()`，导致密码投影扫描阶段也可能解析私钥并产生持久化副作用。

### 5.2 代码修改方案

#### A. 按数据库合并同步任务

1. 将兼容索引的去重范围至少收窄到 `databaseId`，不能让不同数据库互相阻塞。
2. 同一数据库的 PASSWORD/TOTP/PASSKEY 请求仍需串行访问 KDBX，但应合并成一次解锁/遍历，返回统一的兼容索引结果，再批量写入各投影表。
3. 不要简单地把所有任务改成无锁并发；KDBX 解码、源 revision 校验和写入恢复仍需保持数据库级串行。
4. 保留 `SyncDiagnostics`，记录 queue wait、KDBX read、projection、Room upsert 各阶段耗时。

#### B. 把识别与保护副作用分开

1. 新增无副作用的 `isReadablePasskeyEntry()`/`decodePasskeyMetadata()`，供 `analyzePasswordEntry()` 只做分类判断。
2. `entryToPasskey()` 负责生成内存对象；只有 Passkey 投影即将写入 Room 时才执行 `protectPasskey()`。
3. 对已经是 `REF_PREFIX` 的引用走快速路径；对相同 PKCS#8 指纹增加进程内缓存，不能缓存私钥明文到日志或长期持久化。

#### C. 批量保护私钥

在 `PasskeyPrivateKeyStore` 增加批量 API：先为所有 Passkey 计算引用和待写入键值，再调用一次 `SecurityManager.putProtectedStrings()`。批量 API 要求：

- 一次导入只提交一次偏好写事务；
- 单个坏私钥只标记该条目失败，不阻塞其他 Passkey；
- `ByteArray` 和临时明文在使用后清理；
- 不能把私钥、PKCS#8 内容或完整 credential ID 写入日志。

#### D. 让首屏不依赖慢缓存

KDBX 读取成功后先发布 Passkey 列表，再异步更新 Room 投影缓存。缓存失败不能让用户看到空列表，也不能把缓存成功误报为 KDBX 写入成功。

### 5.3 性能与行为测试

- 以 1、10、100 个 Passkey 的合成 KDBX 测量排队等待、私钥解析、受保护偏好提交和 Room upsert，建立基线而不是写脆弱的绝对耗时断言。
- 验证密码投影扫描不会调用 `putProtectedString(s)`。
- 验证批量保护只产生一次 commit，重复刷新不会重复解析已经保护的引用。
- 验证不同数据库的 Passkey 任务互不阻塞，同一数据库仍保持串行和 revision 一致性。
- 验证一个坏私钥不会隐藏其他有效 Passkey，且诊断信息不含秘密。

## 6. Steam 为空与点击页面闪退

### 6.1 当前 KeePass Steam 契约

Steam KDBX 条目必须同时满足：

- 自定义字段 `Monica.Type = steam_mafile_v1`；
- 一个可读的 `.maFile` 附件（兼容旧版本时允许经过内容校验的旧附件名）；
- `SteamMaFileParser` 能成功解析附件内容。

写入入口是 `SteamKeePassAccountStore.upsertAccounts()`，读取入口是 `loadAccounts()`/`loadEntry()`。

### 6.2 空列表的高概率路径

`loadAccounts()` 先调用 `readPasswordEntries()`，再筛 marker；`loadEntry()` 对附件读取失败、大小非法、解析异常都返回 `null`。当前实现将以下情况全部表现为“没有账号”：

1. 旧导入/恢复路径丢失 `Monica.Type` 字段；
2. `.maFile` 附件未恢复、文件名/二进制引用异常或超过 1 MiB；
3. maFile JSON 损坏，异常在 `loadEntry()` 中被静默吞掉；
4. 重新导入 KDBX 后 Room 数据库 ID 改变，但 `steam_qr_preferences` 仍保存旧的 `SteamStorageSource.KeePass(databaseId)`。

### 6.3 闪退根因与次要风险

#### A. 已确认根因：主线程同步 Room 查询

`SteamViewModel` 的初始化逻辑在 `viewModelScope.launch` 中直接调用 `localKeePassDatabaseDao().getAllDatabasesSync()`。`viewModelScope` 默认使用 `Dispatchers.Main.immediate`，普通 `launch` 不会自动切换到 IO，因此 Room 在 `assertNotMainThread()` 处抛出致命异常。

当前触发条件是保存来源为 `Local`，或者初始化时没有进入其他非本地来源分支；在本分支 `ENABLE_MONICA_LOCAL_STORAGE = false` 时，该分支用于选择默认 KeePass 数据库：

```text
SteamViewModel.init
  └─ readSteamStorageSource() == Local
       └─ viewModelScope.launch
            └─ getAllDatabasesSync()  // 主线程崩溃点
```

最小修复是在 IO 上下文内完成同步查询，再回到主线程更新 UI 和调用 `selectStorageSource()`：

```kotlin
viewModelScope.launch {
    val kpDbs = withContext(Dispatchers.IO) {
        PasswordDatabase.getDatabase(appContext)
            .localKeePassDatabaseDao()
            .getAllDatabasesSync()
    }
    val targetDb = kpDbs.firstOrNull {
        it.writeOperationAvailability().canOperate
    } ?: kpDbs.firstOrNull()
    // 后续状态发布仍应在主线程执行。
}
```

这只是修复已确认的闪退，不替代后续的来源校验和缓存异常隔离。所有同步 Room DAO 调用都必须遵守同样的线程边界；不能因为某次查询只在启动时执行而例外。

#### B. 缓存读取与写入的次要风险

`SteamViewModel.selectStorageSource(KeePass)` 先在 `runCatching` 外读取：

```text
repository.getKeePassAccountRecords(source.databaseId)
  └─ dao.getAccountsByKeePass().map(::decryptEntity)
```

如果旧缓存某一行解密失败，异常会从 `sourceLoadJob` 穿透。KDBX 读取成功后，`onSuccess` 中的 `syncKeePassAccountsCache()` 也未独立隔离；缓存写入异常可能终止整个加载协程。另一方面，UI 目前把 `Loading`、真正的空列表和加载失败都压成 `accounts = emptyList()`，掩盖了原因。

这些是需要在主线程修复之后继续处理的高概率风险，但不是本次 `FATAL EXCEPTION` 的根因；现场栈已经明确指向主线程 Room 查询。

### 6.4 代码修改方案

#### A. 先修复主线程 Room 查询

1. 把 `getAllDatabasesSync()` 及其需要使用同步 DAO 的数据库选择逻辑放入 `withContext(Dispatchers.IO)`。
2. 不允许通过普通 `viewModelScope.launch`、`runCatching` 或空白 `accounts` 状态掩盖 `IllegalStateException`。
3. 新增回归测试：在 `Dispatchers.Main` 构造 `SteamViewModel`，保存来源为 `Local`，在 `ENABLE_MONICA_LOCAL_STORAGE = false` 下验证启动不抛出 Room 主线程异常。
4. 检查同一初始化路径和后续来源切换路径中是否还有其他同步 DAO 调用；统一使用 IO 或 suspend DAO API。

#### B. 返回结构化加载结果

将 `SteamKeePassAccountStore.loadAccounts()` 改为返回记录和诊断，例如：

```text
SteamKeePassLoadReport(
  records,
  markedEntryCount,
  attachmentCount,
  parsedCount,
  missingAttachmentCount,
  invalidMaFileCount,
  skippedRecycleBinCount
)
```

单个坏条目继续隔离，但必须统计原因并输出脱敏的 UUID 后缀/文件名；不记录 maFile、shared secret 或 token。KDBX 读取失败与“读取成功但没有合法 Steam 条目”必须是两个不同结果。

#### C. 在 ViewModel 边界验证来源

1. `selectStorageSource(KeePass)` 首先用 `localKeePassDatabaseDao().getDatabaseById()` 验证来源。
2. 来源不存在时不要向旧 ID 发起 KDBX 读取；若能通过稳定的 `filePath`/源指纹唯一匹配新登记，则执行显式 rebind 并持久化新 ID，否则切换到选择状态并提示用户。
3. 不要仅依赖 `SteamScreen` 的 `LaunchedEffect` 在页面加载后才处理失效来源。
4. 重新导入流程应记录旧/新数据库 ID 和源身份，避免把旧缓存误关联到新 KDBX。

#### D. 隔离 Room 缓存故障

1. `SteamAccountRepository.getKeePassAccountRecords()` 对单行解密失败进行 `runCatching` 隔离，跳过坏行并记录计数；必要时删除该行并由 KDBX 重建。
2. 缓存读取、KDBX 读取、缓存写入分别包裹异常。KDBX 记录成功后应先更新 UI，缓存写入失败只显示可重试诊断，不清空已读取账号。
3. 缓存是投影，不是 Steam KDBX 的权威来源；不能因为缓存为空就认定 KDBX 没有账号。

#### E. 明确 UI 状态

将 Steam 账号加载状态拆为 `Loading`、`Ready(records, diagnostics)`、`Error(error, retry)`。`Ready(empty)` 才显示“没有 Steam 账号”，`Error` 显示来源不可用/附件损坏/缓存修复等具体提示。

### 6.5 回归测试

- marker 保留、附件保留、正常 maFile 解析。
- marker 缺失、附件缺失、多个附件、坏 JSON、超大附件、回收站条目均产生可见诊断而不是静默空列表。
- 删除并重新导入 KDBX 后旧来源 ID 自动失效并进入 rebind/选择流程，不崩溃。
- 构造一行损坏加密缓存，验证 KDBX 账号仍能显示，坏缓存被隔离并可重建。
- 模拟缓存写入异常，验证 UI 仍显示 KDBX 读取结果。
- 在 `Dispatchers.Main` 构造 ViewModel 并保存 `Local` 来源，验证不会发生主线程 Room 访问。
- `SteamViewModel` source load 协程的所有异常路径均转换为 `Error` 状态；在真实设备上用 `AndroidRuntime` 栈补充最终闪退回归。

## 7. 数据兼容与分支不变量

本方案必须遵守 `no-bitwarden` 分支的软隔离约束：

- 不删除 `PasswordEntry`、`SecureItem`、`StorageTarget`、`SteamAccountEntity`、`LocalKeePassDatabase` 或历史迁移。
- 不给共享业务 DAO 全局添加 `WHERE 0 = 1`；KeePass 投影、Room 登记和恢复协调仍必须可读写。
- 不重新启用 Bitwarden、MDBX、KeePass 远程同步或 LAN Sync；性能修复只作用于本地 KDBX 兼容索引。
- 回收站过滤是管理页可见性策略，不是物理删除；永久删除只能由显式维护操作完成。
- Room 同步 DAO 查询不得在 `Dispatchers.Main` 上执行；`viewModelScope.launch` 本身不提供 IO 调度保证。
- 若确需新增 Room 列（例如 history `source_key`），必须递增 `@Database(version)`、保留旧迁移并追加幂等的新迁移，不能原地复用已发布版本号。
- KeePass history、Steam maFile 和 Passkey 私钥材料以 KDBX/设备安全存储为权威；Room 仅为投影、缓存和恢复状态。

## 8. 实施顺序与验收门槛

建议按以下顺序提交，便于每一步回归：

1. 修复 Steam 启动主线程 Room 查询并补充主线程回归测试，先消除已确认的闪退。
2. 补充诊断日志和最小复现测试，保持用户可见行为可观测。
3. 修复密码历史单一事实来源、空 history 清理、重复投影幂等，并定义 KeePass 历史删除/清空语义。
4. 修复管理页默认回收站过滤，并增加显式维护模式契约；覆盖 `DatabaseManagerPortable` 等直接原生浏览路径。
5. 重构 Passkey 兼容索引调度、识别/保护边界和批量偏好写入。
6. 加固 Steam 来源校验、缓存读取/写入隔离和结构化加载状态。
7. 完成单元测试后运行：

```bash
./gradlew compileDebugKotlin --console=plain
./gradlew testDebugUnitTest --tests takagi.ru.monica.keepass.KeePassHistoryExtractionTest
./gradlew testDebugUnitTest --tests takagi.ru.monica.steam.SteamExternalMaFileContractTest
./gradlew testDebugUnitTest --tests takagi.ru.monica.steam.SteamMaFileParserTest
./gradlew testDebugUnitTest --tests takagi.ru.monica.sync.DefaultSyncCoordinatorTest
```

涉及 Release/R8 或真实 KDBX 文件时，另行执行 `clean assembleRelease`，保留 APK、mapping、Git SHA 和设备日志。没有可用设备时只能报告编译/单测结果，不能声称完成 Steam 闪退或导入速度的真机验收。

最终验收必须同时满足：

- 修改密码后 Room 历史与 KDBX history 一一对应，没有当前时间伪快照；
- KeePass 历史删除/清空行为与 KDBX 所有权一致，不出现删除后重新投影又恢复；
- 管理页普通模式与密码库/KeePassXC 对活动条目可见性一致；
- Passkey 导入不被其他数据库任务无界等待，批量保护和 KDBX 扫描耗时可观测；
- Steam 页面在来源为 `Local` 且本地存储关闭时可正常启动，不产生主线程 Room 崩溃；
- Steam 正常导入、重启、重新导入后能显示账号；坏附件/坏缓存显示错误而不是空白或闪退；
- 所有旧实体、字段、迁移和禁用后端的边界保持不变。

## 9. 不应执行的“快速修复”

- 不要只把 Room 历史去重条件改成“相同密码即合并”，这会删除合法的非连续复用历史。
- 不要从 KDBX 中批量永久删除回收站，也不要为了隐藏管理页条目修改源文件。
- 不要把所有 Passkey/密码/TOTP 任务改成无锁并发，避免 KDBX 解码和写入恢复竞争。
- 不要在 Steam 失败时直接 `accounts = emptyList()`，也不要静默删除全部缓存来掩盖解密异常。
- 不要把 Steam 启动逻辑放进普通 `viewModelScope.launch` 后就认为已经离开主线程；同步 Room DAO 调用必须显式使用 IO。
- 不要把已确认的 `getAllDatabasesSync()` 主线程异常继续描述为“高概率风险”，也不要用缓存或来源异常替代该根因。
