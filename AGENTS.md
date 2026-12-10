# Monica Android - `no-bitwarden` 分支开发与合并规范 (Agent 指南)

本文档是针对 AI Agent（及开发者）在 `no-bitwarden` 分支上进行功能开发、缺陷修复以及合并上游（`origin/main`）代码时的最高行为准则。

---

## 一、 分支定位与设计哲学

- **分支名称**：`no-bitwarden`
- **上游对应分支**：`origin/main`（本地对应跟踪分支为 `main`）
- **核心架构理念**：
  采用 **KeePass-Only 业务存储 + Room 辅助存储**：业务条目以 KDBX 为持久化目标，Room 保留数据库登记、查询投影、恢复协调和应用元数据。Monica 本地业务存储目标采用软隔离；这不等于停用 `PasswordDatabase`。
  **实施状态**：KeePass-Only 阶段 A–E 已实施完成并通过编译与配套行为单测验证。普通业务条目全面路由至本地 KeePass KDBX，软隔离 Monica 本地库；旧本地数据通过受限通道迁移。
  在**完全静默/禁用 Bitwarden 及自研 MDBX 的网络同步、后台调度、JNI 加载与全部交互入口**的前提下，保持与主干仓库最大程度的代码结构与数据架构兼容，实现**后续同步远程仓库提交时的低冲突（甚至零冲突）合并**。
- **设计模式**：**双轻量化软隔离与桩化（Dual Soft Isolation & Stubbing）**，严禁进行“物理硬删除”。

---

## 二、 核心架构不变量（绝对规则）

在 `no-bitwarden` 分支上进行任何修改时，必须严格遵守以下不变量：

### 1. 严禁物理删除数据模型与表结构
- **绝对禁止**删除 [`PasswordEntry.kt`](app/src/main/java/takagi/ru/monica/data/PasswordEntry.kt) 和 [`SecureItem.kt`](app/src/main/java/takagi/ru/monica/data/SecureItem.kt) 中的外部后端列（如 `bitwardenVaultId`、`bitwardenCipherId`、`mdbxDatabaseId`、`mdbxFolderId` 等）。
- **绝对禁止**删除 [`StorageTarget.kt`](app/src/main/java/takagi/ru/monica/data/model/StorageTarget.kt) 中的 `StorageTarget.Bitwarden` 和 `StorageTarget.Mdbx` sealed class 分支。
- **绝对禁止**从 [`PasswordDatabase.kt`](app/src/main/java/takagi/ru/monica/data/PasswordDatabase.kt) 中移除 `BitwardenVault`、`LocalMdbxDatabase` 等实体的 Entity 声明或历史数据库迁移（Migration 1~78+）。
  > **原因**：删除它们会破坏 Room Schema Hash 校验，导致无法读取现有数据库，并在上游新增数据库迁移时产生无法解决的合并冲突。

### 2. 全局开关是唯一真理 (`FeatureFlags`)
- [`takagi.ru.monica.data.FeatureFlags.ENABLE_BITWARDEN`](app/src/main/java/takagi/ru/monica/data/FeatureFlags.kt) 在此分支中**必须恒等于 `false`**。
- [`takagi.ru.monica.data.FeatureFlags.ENABLE_MDBX`](app/src/main/java/takagi/ru/monica/data/FeatureFlags.kt) 在此分支中**必须恒等于 `false`**。
- 所有 Bitwarden 与 MDBX 专有的业务逻辑、UI 渲染、后台调度必须受对应开关严格控制。

### 3. 数据层 0=1 守卫谓词（防御核心）
- **Bitwarden 数据层**：[`takagi.ru.monica.data.bitwarden.BitwardenDao.kt`](app/src/main/java/takagi/ru/monica/data/bitwarden/BitwardenDao.kt) 中：
  - `BitwardenVaultDao.getAllVaultsFlow()` 与 `getAllVaults()` 必须包含 `WHERE 0 = 1`。
  - `BitwardenFolderDao` 的查询必须包含 `WHERE vault_id = :vaultId AND 0 = 1`（绑定参数以满足 Room KSP 校验）。
- **MDBX 数据层**：[`takagi.ru.monica.data.LocalMdbxDatabase.kt`](app/src/main/java/takagi/ru/monica/data/LocalMdbxDatabase.kt) 与 [`takagi.ru.monica.data.MdbxRemoteSource.kt`](app/src/main/java/takagi/ru/monica/data/MdbxRemoteSource.kt) 中：
  - `LocalMdbxDatabaseDao.getAllDatabases()` 与 `getAllDatabasesSnapshot()` 必须包含 `WHERE 0 = 1`。
  - `LocalMdbxDatabaseDao` 其余按参数查询必须包含 `AND 0 = 1`（保留绑定参数以满足 Room 校验）。
  - `MdbxRemoteSourceDao.getAllSources()` 必须包含 `WHERE 0 = 1`。
- **效果**：使上层所有界面（分类选择器、分库概览、存储目标底栏）自动获得空列表，无需侵入式重写几十个屏幕组件，避免与上游 UI 变动产生冲突。

### 4. 彻底杜绝网络请求、后台任务与 Native 动态库加载
- **Bitwarden 同步组件必须保持短路（No-op / Stub）**：
  - [`BitwardenSyncWorker.kt`](app/src/main/java/takagi/ru/monica/bitwarden/sync/BitwardenSyncWorker.kt)：`doWork()` 直接返回 `Result.success()`；周期调度直接 `cancelPeriodicSync` 并退出。
  - [`BitwardenMutationSyncBridge.kt`](app/src/main/java/takagi/ru/monica/bitwarden/sync/BitwardenMutationSyncBridge.kt)：`requestLocalMutationSync()` 直接拦截退出。
  - [`BitwardenPageAutoSyncScheduler.kt`](app/src/main/java/takagi/ru/monica/bitwarden/sync/BitwardenPageAutoSyncScheduler.kt)：直接返回 `0L`。
  - [`BitwardenSyncOrchestrator.kt`](app/src/main/java/takagi/ru/monica/bitwarden/sync/BitwardenSyncOrchestrator.kt)：`requestSync()` 直接返回完成状态的空 Job。
  - [`BitwardenRepository.kt`](app/src/main/java/takagi/ru/monica/bitwarden/repository/BitwardenRepository.kt)：`sync()` 直接返回空的 `SyncResult.Success`。
  - [`BitwardenAttachmentReconciler.kt`](app/src/main/java/takagi/ru/monica/attachments/executor/BitwardenAttachmentReconciler.kt)：`reconcile()` 直接返回 `Report(skipped = 1)`。
- **MDBX 原生 JNI 与调度隔离**：
  - [`Mdbx2NativeRuntime.kt`](app/src/main/java/takagi/ru/monica/repository/Mdbx2NativeRuntime.kt)：`ensureLoaded()` 头部必须包含 `if (!FeatureFlags.ENABLE_MDBX) return`，彻底杜绝将 7MB+ 的 `libmdbx_ffi.so` 载入内存。

### 5. UI 入口彻底屏蔽
- 任何 Bitwarden 相关的可见入口（设置项、选择器、概览文件夹、引导卡片）在渲染前必须通过 `if (takagi.ru.monica.data.FeatureFlags.ENABLE_BITWARDEN)` 短路隐藏。
- 任何 MDBX 相关的可见入口（同步备份页卡片、开发者设置菜单、条目长按中的“提交历史”菜单项）在渲染前必须通过 `if (takagi.ru.monica.data.FeatureFlags.ENABLE_MDBX)` 短路隐藏。

### 6. KeePass 远程数据库同步隔离
- `FeatureFlags.ENABLE_KEEPASS_REMOTE_SYNC` 在此分支中必须恒等于 `false`。KeePass 数据库的 WebDAV、OneDrive、Google Drive 来源连接、浏览、创建、手动/自动同步及上传入口必须隐藏或短路，服务与 Worker 也必须在边界处拒绝网络同步。
- 远端来源和同步状态 DAO 读取保持 `WHERE 0 = 1`；保留相关实体、列、迁移、源码和接口契约，不物理删除。关闭同步不等于删除旧数据库行，也不得让旧 Worker 绕过开关。
- 应用级云备份/恢复与 KeePass 数据库实时同步是不同能力。保持仍被备份路径使用的 provider/helper 和依赖；只有确认所有保留功能均无引用后才移除库，并用 `dependencyInsight` 核对编译与运行时 classpath。
- 修改 KeePass 远端来源或同步边界时，先阅读 [`docs/adr/0002-disable-keepass-remote-database-sync.md`](docs/adr/0002-disable-keepass-remote-database-sync.md)。

### 7. 关联笔记兼容性
- `FeatureFlags.ENABLE_PASSWORD_BOUND_NOTES` 在此分支中必须恒等于 `false`。密码页面不得创建、查看、筛选或修改密码与独立笔记之间的关联。
- `PasswordEntry.boundNoteId` 属于旧数据兼容字段；编辑密码其他内容时保留其原值，不因移除关联笔记 UI、编辑备注或嵌入式笔记而清空。
- 独立 KeePass 笔记、密码条目自带备注和嵌入式笔记仍可用；处理其中一种时不得误改另外两种。

### 8. KeePass-Only 实施边界与运行规范
- 修改存储目标、业务条目 DAO/Repository、导入恢复、自动填充保存、Passkey 或 Steam 存储时，先阅读 [KeePass-Only 实施计划](docs/KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md) 与 [ADR 0004](docs/adr/0004-keepass-only-business-storage.md)。
- 保留 `StorageTarget.MonicaLocal`、全部实体/列/历史迁移以及 Room 初始化。按条目归属隔离本地业务数据，保留 KeePass 投影、登记和写入恢复；不得给共享密码/安全条目 DAO 全局加 `0 = 1`。
- 新增业务内容写入 KDBX；无可写 KeePass 目标时进入选择、创建、解锁或修复流程。写入失败、桥接缺失或目标失效不得回退为 Room-only 成功。
- 旧本地数据通过受限的导出/迁移通道读取，普通列表、搜索、自动填充和编辑入口应隔离；升级不自动删除旧行，不自动迁移秘密，不清空 `boundNoteId`。
- 保留应用级备份恢复、设备安全存储和应用元数据；旧备份中的本地业务条目进入迁移预览，不直接恢复成可编辑本地库。Steam 独立库和 Passkey 私钥按实施计划单独验收。

### 9. 附近设备同步（LAN Sync / Nearby Sync）隔离与静默规范
- `FeatureFlags.ENABLE_NEARBY_SYNC` 在此分支中**必须恒等于 `false`**。
- **后台常驻服务与协调器短路**：
  - [`DeviceSyncService.kt`](app/src/main/java/takagi/ru/monica/service/DeviceSyncService.kt)：检测到开关关闭时直接调用 `stopSelf()` 并返回 `START_NOT_STICKY`，绝不启动网络前台服务。
  - [`DeviceSyncCoordinator.kt`](app/src/main/java/takagi/ru/monica/sync/DeviceSyncCoordinator.kt)：状态流恒定返回空/未配对，所有配对请求、同步触发与设备扫描直接拦截短路（no-op）。
  - [`RustLanSync.kt`](app/src/main/java/takagi/ru/monica/sync/RustLanSync.kt)：网络与本地调度初始化直接短路，不加载并跳过 Rust 同步核心。
  - [`DeviceSyncPresence.kt`](app/src/main/java/takagi/ru/monica/sync/DeviceSyncPresence.kt)：设备局域网在线状态广播与监听短路，恒返回离线。
  - [`DeviceSyncEditGate.kt`](app/src/main/java/takagi/ru/monica/sync/DeviceSyncEditGate.kt)：并发编辑锁机制直接放行，返回本地未加锁状态。
  - [`MainActivity.kt`](app/src/main/java/takagi/ru/monica/MainActivity.kt)：不绑定也不启动 `DeviceSyncService`。
- **UI 与导航入口彻底屏蔽**：
  - 设置页面中的“附近设备同步 / 局域网同步”配置项、快捷入口必须通过 `if (FeatureFlags.ENABLE_NEARBY_SYNC)` 短路隐藏。
  - 顶部操作栏菜单项（[`NearbySyncTopActionsMenuItem.kt`](app/src/main/java/takagi/ru/monica/ui/components/NearbySyncTopActionsMenuItem.kt)）直接短路不显示。
  - 导航图中的相关页面（[`NearbySyncNavigation.kt`](app/src/main/java/takagi/ru/monica/ui/navigation/NearbySyncNavigation.kt) 及设备配对、发现界面）在未启用时重定向或不注册。
- **单测隔离与过滤**：
  - 在 `app/build.gradle` 的单元测试过滤规则中排除 `takagi/ru/monica/lansync/**` 等测试，杜绝在测试运行期间触发网络发现或原生 Rust 调度。

### 10. Room 数据库多分支版本冲突与递增原则（防止 Schema Hash 校验崩溃）
- **版本号冲突禁止原地复用**：当上游分支新增了版本迁移（例如上游新增 Migration 79 → 80，并将 `version` 升至 80），而 `no-bitwarden` 分支此前已因独有特性分配并使用了该版本号（例如本地也已有 `version = 80` 并已构建/运行过）时，**绝对禁止**将上游的字段补丁直接合并进现有的 `MIGRATION_79_80` 而不提升版本号。
- **Room 的升级与哈希校验机制**：已安装旧构建的设备其 SQLite `user_version` 已记录为 80。若合并后代码仍为 `version = 80`，SQLite 将判定无需升级并跳过 `onUpgrade`，合并进来的迁移 DDL 永远不会执行；随后 Room 在 `onOpen()` 执行 `checkIdentity()` 时，发现代码实体哈希（包含新字段）与数据库持久化的旧哈希不匹配，会抛出致命异常 `IllegalStateException: Room cannot verify the data integrity...`。
- **强制递增与幂等补齐**：
  1. 必须将 `@Database(version)` 递增为新版本（例如 `version = 81`）。
  2. 保留原有的 `MIGRATION_79_80`（服务于从更老版本升级的用户）。
  3. 新增 `MIGRATION_80_81`，在其中使用 `addColumnIfMissing` 及幂等 SQL 为已经处于版本 80 的设备补全字段。
  4. 在 `addMigrations` 中注册 `MIGRATION_80_81`。
- **全数据库通用**：该规则适用于 [`PasswordDatabase.kt`](app/src/main/java/takagi/ru/monica/data/PasswordDatabase.kt)、[`SteamDatabase.kt`](app/src/main/java/takagi/ru/monica/steam/data/SteamDatabase.kt) 等项目内所有的 Room 数据库。

---

## 三、 上游代码合并（Merge）操作规范

当远程仓库 `origin/main` 产生新提交需要同步到 `no-bitwarden` 分支时，请严格按以下流程执行：

### 1. 标准合并步骤
```bash
# 步骤 1：拉取远程最新主干到本地 main
git checkout main
git pull origin main

# 步骤 2：切换到 no-bitwarden 精简分支
git checkout no-bitwarden

# 步骤 3：将 main 合并到 no-bitwarden
git merge main
```

### 2. 常见冲突处置原则（速查表）

| 冲突文件类别 | 冲突原因 | 解决裁决原则 |
| :--- | :--- | :--- |
| **`BitwardenDao.kt` / `LocalMdbxDatabase.kt`** | 上游可能调整了查询字段或新增了辅助查询 | **保留 0=1 守卫**：确保 `getAllDatabases`、`getAllVaults` 等关键查询仍带有 `0 = 1` 谓词，且所有命名参数均被绑定。 |
| **UI 屏幕文件**<br>(如 `SyncBackupScreen.kt`、`DeveloperSettingsScreen.kt`) | 上游优化了界面布局或修改了相邻代码 | **保留包装层**：将上游的新逻辑保留，但把针对 Bitwarden / MDBX 的入口继续包裹在 `if (FeatureFlags.ENABLE_xxx)` 中。 |
| **同步与调度层**<br>(如 `BitwardenSyncWorker.kt`、`Mdbx2NativeRuntime.kt`) | 上游修改了同步逻辑或加载处理 | **保留短路逻辑**：在方法头部保留 `if (!FeatureFlags.ENABLE_xxx) return` 或返回空桩。 |
| **`PasswordDatabase.kt` / `SteamDatabase.kt`** | 上游新增了表或 Migration（如 v79/v80），可能与本分支已占用的版本号冲突 | **版本冲突必须递增版本号并追加迁移**：若本分支已占用该版本号（例如双方都有 Migration 79→80），绝对不可原地合入同一个 Migration 中且不升版本。必须递增 `@Database(version)`（如 81），保留既有迁移，并新建 Migration 80→81 使用 `addColumnIfMissing` 幂等补齐字段；若无版本冲突，直接保留上游新增的迁移代码并同步提升版本号。 |
| **新增调用了隔离模块的代码** | 上游在公共逻辑中调用了 Bitwarden 或 MDBX 某些方法 | **不要删除调用**：确保该方法在桩实现中返回 safe fallback（如 null、empty 或 0），无需修改调用方。 |
| **KeePass-Only 实施后的目标/写入/读取边界** | 上游新增 Monica 默认目标、共享 DAO 查询或直接 Room 保存 | 保留接口兼容并接入统一策略；维护类读取和 KeePass 投影仍可用，普通业务写入禁止本地回退。按实施计划复核新增调用路径。 |
| **附近设备同步组件**<br>(如 `DeviceSyncService.kt`、`DeviceSyncCoordinator.kt`、`RustLanSync.kt`) | 上游修改了 LAN/Nearby 同步或调度逻辑 | **保留短路逻辑**：在方法头部保留 `if (!FeatureFlags.ENABLE_NEARBY_SYNC) return` 或返回空桩。 |

---

## 四、 本地日常开发指引

在 `no-bitwarden` 分支上开发 KeePass、自动填充、本地密码管理、卡包、安全与 UI 体验等新功能时：

1. **坚持 KeePass 业务存储与 Room 辅助存储**：
   新功能（如 Steam 令牌、通行密钥绑定、卡包堆叠）的业务内容依托 KDBX；Room 可存查询投影与应用元数据，不再新增 Monica 本地业务写入或离线持久化草稿路径。避免引入对 `StorageTarget.Bitwarden` 或 `StorageTarget.Mdbx` 的依赖。
2. **每次提交前的验收命令**：
   必须确保 Kotlin 编译正常且无破坏性改动：
   ```bash
   ./gradlew compileDebugKotlin
   ```
   ### 编译耗时与 Gradle daemon 诊断
   - 本项目首次或大范围增量 Kotlin 编译可能在 `:app:compileDebugKotlin` 阶段持续数分钟；一次完整验证实测约 8 分 26 秒。看到该任务后至少等待 10 分钟再判定异常。
   - 若 Gradle daemon 日志出现 `client disconnection detected`、`Broken pipe` 或 `Daemon vm is shutting down`，优先判断为终端/客户端连接中断导致构建被取消，不要据此修改 Kotlin 源码或 Gradle 配置。
   - 复核顺序：保留现有 daemon，使用 `./gradlew compileDebugKotlin --console=plain` 重跑；检查 `~/.gradle/daemon/<gradle-version>/daemon-*.out.log` 的最终错误；只有出现明确的 Kotlin 编译错误、OOM 或 daemon 异常退出时才进入代码/工具链排查。
   - 在受限 WSL/沙箱环境中，`--no-daemon` 可能因 Gradle 用户目录只读或本地 socket 权限失败；这不代表项目构建失败。应使用可用的现有 daemon，并在报告中区分“构建仍在运行”“客户端断开取消”和“编译失败”。
   - 本次 Steam 登录修复的目标单测 `./gradlew testDebugUnitTest --tests takagi.ru.monica.steam.SteamLoginImportServiceGuardTest` 已验证通过，耗时约 32 秒；编译阶段的弃用/类型提示为既有 warning，不影响成功判定。

   如需打包验证：
   ```bash
   ./gradlew assembleDebug
   ```
3. **提交规范**：
   提交信息需清晰表明改动范围，例如：
   - `merge: 合并上游 main 分支提交并保持 Bitwarden 与 MDBX 桩化状态`
   - `feat(keepass): ...`
   - `fix(autofill): ...`
   - `feat(cardwallet): ...`

---

## 五、 红线禁止事项清单

- ❌ **绝对不要**执行 `git rm -rf takagi/ru/monica/bitwarden` 或 `git rm -rf mdbx-engine`。
- ❌ **绝对不要**从 Room `@Database` 的 `entities` 数组中移除任何实体。
- ❌ **绝对不要**重命名或删除已有的数据库表列。
- ❌ **绝对不要**让任何后台 Worker 或异步任务向 Bitwarden 服务器发出网络请求。
- ❌ **绝对不要**触发加载 `libmdbx_ffi.so` 原生动态库。
- ❌ **绝对不要**启动 `DeviceSyncService` 前台服务或向局域网广播设备发现（mDNS/UDP/TCP）。
- ❌ **绝对不要**破坏 `PasswordEntry`、`SecureItem` 和 `StorageTarget` 的接口签名。

---

## 六、崩溃诊断与变更验证规范

### 1. 先收集证据，再修改业务代码

- 发生闪退、启动失败或页面退出时，必须先获取完整的 `FATAL EXCEPTION`、调用栈和全部 `Caused by` 信息。
- Release APK 必须结合对应的 `mapping.txt` 进行 R8 反混淆；同时记录 APK 路径、构建类型、Git SHA 和设备信息。
- 不得仅凭“点击某页面后闪退”的表象直接猜测 Room、导航、数据或 UI 原因。
- 出现 `IncompatibleClassChangeError`、`VerifyError`、`NoSuchMethodError`、`NoClassDefFoundError` 时，优先检查 R8/ProGuard、依赖版本、mapping 和 APK 内容。

### 2. Debug 与 Release 分层验收

- 快速反馈可以使用：
  ```bash
  ./gradlew compileDebugKotlin
  ./gradlew testDebugUnitTest
  ```
- Debug APK 验证可以使用：
  ```bash
  ./gradlew assembleDebug
  ```
- Release 或涉及 R8、ProGuard、资源压缩、ABI split 的改动必须使用：
  ```bash
  ./gradlew clean assembleRelease
  ```
- Debug 编译通过不能替代 Release APK 的安装、冷启动和核心页面验证。
- Release 验收至少覆盖：全新安装冷启动、点击密码库、输入密码后重启、旧数据升级启动，以及 Bitwarden/MDBX 入口隐藏状态。

### 3. R8、ProGuard 与工具链兼容性

- 不得未经 Release 真机或模拟器验证，将 `proguard-android.txt` 改为更激进的 `proguard-android-optimize.txt`。
- Kotlin、Android Gradle Plugin、R8、Compose Compiler 的版本必须按兼容工具链整体升级和验证，不得孤立升级其中一个组件。
- R8 配置变化后必须检查混淆 mapping，并执行实际 APK 启动测试；不能只检查 Gradle 是否成功结束。
- 保留可回溯的 Release 构建产物与 mapping，确保运行时错误可以反混淆到源码类和方法。

## 七、WSL 与 Android CLI 验证规范

### 1. Android CLI 的职责

- `android run --debug` 用于日常 Debug 构建、安装和启动。
- `android install` 用于指定 APK、设备和 split APK 安装。
- `android layout` 用于无 GUI 获取 UI 布局树。
- `android screen capture` 用于无 GUI 截图和页面状态检查。
- `adb logcat` 仍是崩溃堆栈和运行时错误的标准来源，Android CLI 不替代它。
- 使用前先执行 `android --version`；若 CLI 在 bundle lock、权限或文件系统只读阶段失败，记录原始错误并立即回退到同一 `platform-tools` 提供的 `adb` 流程，不要把 CLI 启动失败误判为应用失败。

### 2. WSL 无 GUI 环境

- WSL 负责源码、Gradle 构建和测试；Android Emulator 优先运行在 Windows 主机或远程设备上。
- WSL 通过 ADB 连接 Windows Emulator 或实体设备后，才可以执行 CLI 安装和交互验证。
- 连接状态必须先确认：
  ```bash
  android info
  adb devices
  ```
- 没有可用设备时，只能报告编译/单元测试结果，不得声称完成真机验证。

### 2.1 Windows 文件系统隔离（硬性安全边界）

- 文件写入、重命名和删除仅限当前项目工作区 `/home/zyj/ClaudeProject/Monica/Monica for Android` 及明确创建的 `/tmp` 临时目录。
- 严禁对 `/mnt/c`、`/mnt/d` 等 Windows 挂载盘、`/home/zyj` 下的 Windows 互操作路径、Windows 用户目录、UNC 路径或 Windows 盘符路径执行写入、删除、格式化或批量移动。
- 不得使用 `rm -rf`、`find ... -delete`、`del`、`Remove-Item` 或等价命令处理未确认的路径；执行任何破坏性操作前，必须用绝对路径检查目标，并确认目标位于允许的工作区内。
- 不得为了调用 Windows 工具而修改、清理或覆盖 Windows 文件；优先使用 WSL 中的 Linux 工具和 `/home/zyj/android-sdk/platform-tools`。Windows 侧仅作为外部设备或 Emulator 运行环境。
- 发现命令参数、环境变量或脚本解析后指向 Windows 文件系统时，立即停止该操作并报告路径，不得通过提升权限绕过此边界。

### 2.2 UI 可见性与解锁前置条件（硬性）

- 如果 `android layout` 失败且 `android screen capture` 得到黑屏，先提醒用户关闭应用的防截屏/安全窗口设置，再重新截图、抓取 layout 和日志；将其作为可观测性阻塞处理，不得把黑屏误判为空白页面、崩溃或据此跳过正式验收任务。
- 如果应用停留在解锁页面且没有已确认的解锁密码，必须先向用户询问解锁密码再继续正式入口验收；不得猜测、暴力尝试、绕过验证、执行 `pm clear`/“忘记密码”重置或仅因未知密码而跳过任务。用户提供的密码只用于当前设备操作，不得写入报告、日志或提交。

### 3. 标准 Android CLI/ADB 流程

```bash
./gradlew assembleDebug
android install --apks=<debug-apk> --device=<serial>
adb logcat -c
adb shell am force-stop takagi.ru.monica
adb shell monkey -p takagi.ru.monica 1
adb logcat -d -s AndroidRuntime
```

Release 验证必须显式安装 `assembleRelease` 生成的 APK，并保留对应 `mapping.txt`。涉及 UI 的无 GUI 检查可补充：

```bash
android layout --full --pretty --output=/tmp/monica-layout.json
android screen capture --output=/tmp/monica-screen.png
```

### 4. Android CLI 的边界

- `android run --debug` 适合日常部署，不代表 Release/R8 验证完成。
- `android layout` 和 `android screen` 只能检查设备上已经成功运行的 UI，不能替代崩溃日志。
- split APK、R8、资源压缩和 ABI 相关改动必须保留独立的 Gradle Release 构建步骤。

### 5. Release 产物与无 GUI 验收经验

- Release 验收先确认设备和工具来源：使用同一套 Linux `platform-tools/adb`，执行 `adb devices -l` 并记录设备序列号；不要让 WSL ADB 与 Windows ADB 并发操作同一设备。
- `packageRelease` 失败后必须检查产物目录。若目标 APK 已生成，仍须记录 Gradle 非零退出，并用 `file`、`unzip -t` 检查文件完整性；不能仅凭 APK 存在就宣称构建成功。
- 安装前必须检查签名：`apksigner verify --verbose <apk>`。未配置 release signing 时，产物会触发 `INSTALL_PARSE_FAILED_NO_CERTIFICATES`；仅可使用本地 debug keystore 临时签名做模拟器功能验证，并在报告中明确这不是正式发布签名。
- R8/ProGuard 改动的验收证据至少包括对应 `mapping.txt`、APK 路径、Git SHA、设备信息，以及启动和核心流程的 `AndroidRuntime` 日志。mapping 中不得出现已知的错误残留类/接口签名。
- 无 GUI 验收使用 `adb shell uiautomator dump` 获取控件文本、边界和可点击状态，再用 `adb shell input` 操作；每个关键动作后等待 UI 稳定并重新抓取日志。密码库问题至少覆盖：全新数据启动、设置主密码、点击 `Pwd`、强制停止重启、输入密码解锁。
- 若 ADB 出现 `daemon ... did not ACK` 或无法连接，先停止并重新连接同一工具链后再继续；连接未恢复前不得把流程结果判定为通过。


---

# Monica Android 维护指南

本文件供维护者和编码代理使用，只记录长期适用的约定。当前版本以构建配置为准，任务进度、提交记录和测试流水另存，不在这里持续追加。

## 项目入口

- Android 工程位于 `Monica for Android/`，使用 Kotlin、Jetpack Compose 和 Material 3 Expressive；Gradle 配置使用 Groovy。
- 业务源码位于 `Monica for Android/app/src/main/java/takagi/ru/monica/`；界面在 `ui/`，状态管理在 `viewmodel/`，存储与同步分布在 `data/`、`repository/`、`keepass/`、`bitwarden/` 等目录。先查现有实现，再增加抽象或依赖。
- JVM 测试在 `app/src/test/`，设备测试在 `app/src/androidTest/`，以上路径相对 Android 工程。原生模块和 `kotpass/` 有各自的测试。
- 涉及 MDBX 时先读 [跨端存储契约](docs/storage/MDBX-CROSS-CLIENT-CONTRACT.zh-CN.md)和 [MDBX 接入指南](mdbx/CLIENT_INTEGRATION_GUIDE.zh-CN.md)。
- F-Droid 独立维护于 [Monica-Fdroid](https://github.com/Monica-Pass/Monica-Fdroid)。同步前核对目标 checkout 的远端和分支，不把同名目录或旧副本视为发布来源。浏览器扩展有自己的仓库和维护指南。

## 开始修改前

- 查看 `git status --short`、当前分支及远端，确认本次目标和已有改动。优先用 `rg` 查找同类功能、调用方及测试，不只修改搜索命中的第一处。
- 从用户入口沿界面、ViewModel、Repository 到实际存储核对完整行为。新增业务逻辑放入对应模块，避免继续堆入 `MainActivity` 或大型 Compose 页面。
- 涉及普通版与 F-Droid 时，先列出共享文件和平台差异，再分别应用和验证；不要整目录覆盖，也不要仅凭文件同名认定实现一致。
- 遇到旧文档中的“当前版本”“已通过”“待实现”，用现有源码、构建配置及对应提交的验证证据重新核对；不要把历史描述当作本轮结论。

## 构建与验证

使用仓库 Gradle Wrapper，JDK 17；SDK、NDK 和 Rust 环境按构建配置及 `.github/workflows/` 准备。原生构建入口见 `Monica for Android/gradle/monica-rust-jni.gradle`。本机 SDK 路径和签名材料留在本地。

在 `Monica for Android/` 内执行；Windows PowerShell 将 `./gradlew` 替换为 `./gradlew.bat`：

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PincludeX86TestAbi
```

- 最后一条用于准备 x86_64 模拟器主包和测试包；默认应用只输出 ARM 包，不能仅改文件名冒充其他 ABI。打包成功不等于设备测试通过。
- 启动、安全存储、迁移、依赖或 R8 变更，必须使用旧版 Release 创建合成数据，再以同包名、同签名的实际混淆 Release 覆盖升级，禁止卸载或清数据；验证原密码、旧记录、新写入、备份恢复和新进程冷启动。相关系统入口单独验证，Debug 与全新安装不能替代升级验收；记录 APK 哈希、签名和实际 ABI。
- 按改动选择相关 JVM 和设备回归；安全、存储和同步修改需覆盖失败、取消、锁定、冲突及原数据保留。修改原生模块时补跑其对应测试；涉及 R8 的问题需要 Release 验证。
- 纯文档修改检查链接、命令及 `git diff --check`，无需重新打包应用。报告区分实际通过、失败后复测、跳过和未验证，不将合成数据或模拟器结果泛化为真机验收。
- Android 设备测试尽可能优先使用 MuMu：先检查已有实例，已运行且适用就直接复用，未运行则优先启动已有合适实例，不重复新建或克隆。只有 MuMu 无法覆盖所需 API / ABI、无法运行所需测试或当前不可用时才回退到公共 AVD，并记录具体原因。使用隔离的合成数据；只清理本任务创建的用户、夹具和进程，保留原用户、应用数据、模拟器配置及数据盘，结束时保留虚拟机运行，只有用户明确要求时才关闭，避免重新启动出现广告。
- 默认完成构建和测试即可；只有明确要求交付时，才额外复制安装包或提供下载链接。

### 按改动选择检查

| 改动 | 需要核对的行为 |
| --- | --- |
| Compose 页面、导航、文案 | 编译与相关 UI 测试；实际打开、保存、返回、取消、大字号及锁定后的敏感内容隐藏 |
| 本地存储、迁移、编辑保存 | 相关 JVM 与设备测试；旧数据读取、保存重开、失败回滚、进程重启及未知字段保留 |
| KeePass / MDBX / Bitwarden | 对应来源的读写、外部修订冲突、锁库和跨端往返；不能仅验证 Room 投影或界面显示 |
| Keystore、自动填充、Passkey、输入法 | 主应用及系统入口分别验证；冷进程、认证失败、取消、超时和迟到结果 |
| Rust / JNI / MDBX 引擎 | 对应原生测试、目标 ABI 打包及实际加载；同时核对运行时来源与哈希记录 |
| 权限、Manifest、R8 | 合并后 Manifest 或最终 APK 的实际声明；相关系统授权流程，R8 问题使用 Release 包 |

### 构建和设备常见问题

- `gradle.properties` 已有内存和并发限制；先检查错误原因，再作本任务所需的局部调整。不要为一次构建修改全局 Gradle 配置、结束所有 Java 进程或清空其他任务缓存。
- 原生 JNI 随当前源码构建，不从旧安装包拷贝 `.so` 充当新代码。MDBX 引擎的实际来源另见 `Monica for Android/mdbx-engine/MDBX3_RUNTIME_PROVENANCE.json`；修改引擎时同步其来源、补丁和产物校验。
- 多设备环境中先确认 serial、Android 用户、包名及 ABI，ADB 操作显式指定目标。普通版与 F-Droid 的包名和安装结果分别核对。
- 主包和测试包必须来自预期源码与构建参数；修改生产代码后不能只重建测试包。测试前确认前台窗口没有系统弹窗遮挡，截图中的实际页面与测试目标一致。
- 失败先保留原始日志和测试结果，再定位原因。不要通过删断言、扩大超时或反复运行直到偶然通过来宣称修复；复测仍注明初次失败及修正范围。

## 数据与安全边界

- 不为修复界面、性能或兼容问题降低加密、KDF、认证、锁定、只读或修订冲突保护。密码、Token、私钥及真实密码库不得进入源码、日志、截图或测试夹具。
- Keystore 异常、解密失败、超时或不可读数据不能作为自动清库、重建密钥或覆盖旧材料的依据。保留已有密文和恢复材料，沿现有认证与确认流程恢复。
- 锁定、后台、取消和请求替换后，异步结果必须重新核验有效会话，不能发布迟到的明文、密钥或写入权限；主线程避免阻塞式解密、开库和网络调用。
- KeePass、MDBX、Bitwarden 的原生数据语义分别保留。编辑、导入、迁移和去重需保留未知字段、账号与密码对应关系、UUID、保护位、附件、历史和引用；无法证明完整保留时，不静默覆盖或删除。
- 跨库操作应明确目标、部分成功和恢复行为；文件写入及同步继续执行来源与修订校验，不把多个文件或远端请求描述为原子事务。
- 本地 Room 写入遵守既有事务和认证边界；原生库的 Room 投影或 UI 缓存不能替代原文件、引擎或服务器的真实修订。空列表、未加载、锁定、不可读和真正的空库要区分。
- 输入法包含独立 `:ime` 进程，主应用单例和内存锁状态不能自动覆盖它。安全入口改动同时检查 Manifest 中的服务、Activity、调用方验证及跨进程行为。
- Android 权限以实际功能需要为准；系统文件选择器返回的 URI 授权不能扩大成任意路径读取。保留系统服务绑定权限、导出组件保护及自动填充的来源匹配。

## 界面与多语言

- 界面采用 Material 3 Expressive 风格，善用官方组件、形状与图标。默认直接实现并验证实际页面，不使用 M3E Canvas 或先画草图；只有用户明确要求草图时才制作。
- 让 Claude Code 使用 default 模型自由设计并直接实现代表页面，不预先限定布局、配色、图形或动效，也不以草图约束发挥。Codex 负责保留功能、后端、安全与实际页面验证；相似页面可复用设计语言。CC 服务异常时可重开新会话继续。
- 设置项使用共享 `Setting` 定义和要求该定义的设置组件，搜索自动枚举；不要另维护搜索白名单。手写控件也从定义读取文案，条件项/受保护项定位到原有父入口，动态用户数据不得入索引。新增页面补导航回归，详见 `Monica for Android/docs/development/settings-search.md`。
- 新增用户文案使用字符串资源，补齐应用当前支持的全部语言，保留占位符与复数语义。检查大字号、深浅主题及关键返回、取消、锁定流程。
- 容器高度变化使用单层平滑过渡，尊重系统动画设置；敏感内容在锁定时立即隐藏。
- 共用功能同步维护普通版与 F-Droid，但保留其功能和安全策略差异。F-Droid 不提供 OneDrive，不复制相关依赖、功能或发行说明。

## 版本与发行说明

- 已处理的 issue 或 PR 必须在对应版本的发行说明中写明编号、可点击链接和实际处理内容；同步中英文及适用的 F-Droid 说明。未完成或仅调查的问题不标成已修复。

- Android 版本入口是 `Monica for Android/app/build.gradle` 中的 `baseVersionName`、`appVersionCode` 和现有构建标识生成逻辑。普通版 `versionCode` 有意冻结以支持同签名回退，常规发版不要自行递增；F-Droid 使用独立递增的 `versionCode`。
- 修复默认归入当前未发布版本；切换版本时同步已确定范围内的版本配置、根目录发行说明和对应 F-Droid fastlane changelog。开发版本变更不代表已经发布。
- 根目录 [Android 发行说明](<Monica Android发行说明.md>)按 `## 中文`、`## English` 分区，不再拆简要版与详细版。已发布说明保存在 `docs/releases/`，保留历史标签和 changelog，新改动记入未发布部分。
- 提交、推送、打标签、创建 Release 和交付 APK 按用户授权的范围执行；操作前查看对应 CI 的触发条件，避免普通维护意外触发发布。

## 提交与记录

- 开始前查看 Git 状态，保留其他任务的改动；按文件明确暂存，提交前检查实际差异，不用整仓暂存夹带无关内容。
- 本文件不写日期流水、构建耗时、测试计数、设备编号或机器绝对路径。可公开的验证结论放在 `Monica for Android/docs/verification/`，详细过程和私有原始证据留在本地任务目录。
- 设计草图和真机截图只留本地，遵循 `.gitignore`；不强制加入 `docs/design/` 或被忽略的图片，提交文档也不使用图片语法引用这些本地文件。签名材料、数据库、构建包和临时脚本不混入文档提交。
- 完成时说明改动、实际验证结果及仍未验证的范围；不要把历史任务记录当作当前源码已通过验证的证明。
