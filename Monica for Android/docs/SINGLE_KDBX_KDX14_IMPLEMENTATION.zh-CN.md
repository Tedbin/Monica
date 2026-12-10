# KDX-14 实现记录：关闭自动备份及阻断旧自动任务

- 任务/检查点：KDX-14（关闭自动备份及阻断旧自动任务）
- 状态：KDX-14 已完成实现并通过 Kotlin 编译与配套单元测试验证
- 基线：Git SHA `c8b2f395`（`no-bitwarden`）
- 日期：2026-10-24
- 工作区：`/home/zyj/ClaudeProject/Monica/Monica for Android`
- 对应规格：[单 KDBX 直接凭据开库规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md) 第 49、50 条用户故事及 T21 规格

---

## 1. 本次交付与修改清单

单 KDBX 架构下，为了防止在后台静默生成不安全的非显式加密内容副本，全面停用自动备份入口与后台调度，并在 Worker 边界阻断旧排队自动任务，同时完整保留用户显式手动备份能力与写入恢复能力：

### 1.1 修改文件

1. **`app/src/main/java/takagi/ru/monica/workers/AutoBackupWorker.kt`**
   - 严格区分手动请求（`isManualTrigger`）与自动触发（`isChangeTriggered` / 默认周期调度）；
   - 若非手动触发（`!isManualTrigger`），在 `doWork()` 入口处立即短路拦截并返回 `Result.success()`，同时调用 `WorkManager.cancelUniqueWork` 清理旧周期队列（`AutoBackupWorker.WORK_NAME`）与旧变更队列（`ChangeTriggeredBackupScheduler.WORK_NAME`），记录 `SyncDiagnostics.skipped`（reason 为 `auto_backup_disabled_under_single_kdbx`）；
   - 在 `runBackup()` 入口处增加深度防御短路；
   - 显式手动触发（`isManualTrigger == true`）正常放行并走 `SyncTaskRunner.requestAndAwait` 协调器队列，保留原有的 `contentScope = BackupContentScope.MONICA_LOCAL_ONLY` 与手动上传能力。
2. **`app/src/main/java/takagi/ru/monica/utils/AutoBackupManager.kt`**
   - `scheduleAutoBackup()` 头部短路，直接调用 `cancelAutoBackup()` 取消既有唯一周期工作，不再入队新的周期性工作请求（移除了 `PeriodicWorkRequestBuilder` 与 `enqueueUniquePeriodicWork` 调用）；
   - 保留 `triggerBackupNow()`，继续使用 `ExistingWorkPolicy.KEEP` 并传递 `KEY_MANUAL_TRIGGER = true`，确保用户主动发起的立即备份能力完好。
3. **`app/src/main/java/takagi/ru/monica/utils/ChangeTriggeredBackupScheduler.kt`**
   - `start()` 短路，调用 `cancel(context)` 取消任何排队的变更任务，不再向 Room `invalidationTracker` 注册监听器；
   - `onDataChanged()` 短路拦截，收到事件直接返回，不再调用 `enqueue`；
   - `stop()` 幂等移除监听器并取消工作队列；
   - 保留 `withoutTriggering` 协程挂起函数以满足批量写入工具（如 `BackupRestoreApplier`）契约。
4. **`app/src/main/java/takagi/ru/monica/MainActivity.kt`**
   - `initializeAutoBackupDeferred()` 短路：不在冷启动后自动触发任何后台备份，改为在启动延迟后异步调用 `AutoBackupManager.cancelAutoBackup()` 与 `ChangeTriggeredBackupScheduler.cancel()`，清理旧排队任务。
5. **`app/src/main/java/takagi/ru/monica/ui/screens/WebDavBackupScreen.kt`**
   - 页面启动加载（`LaunchedEffect(Unit)`）时，强制 `autoBackupEnabled = false` 并调用 `cancelAutoBackup()` 与 `cancel(context)` 清理既有调度；
   - 移除自动备份卡片中的 `Switch` 开关，显示明确提示文案：`自动备份已停用（保护单 KDBX 架构，仅保留手动备份）`；
   - 在 `WebDavSyncSettingsDialog` 中移除数据改动后自动备份的开关与参数调节滑块，显示 `数据改动后自动备份已停用（保护单 KDBX 架构）`，仅保留备份保留策略（`webdav_retention_title`）设置；保存时强制持久化 `enabled = false` 并调用 `cancel(context)`；
   - 保留“立即备份”按钮（调用 `triggerAutomaticBackup()` -> `AutoBackupManager.triggerBackupNow()`）与“创建新备份”主按钮（调用 `createBackup()`），保留备份恢复、删除及永久标记等手动操作入口。

### 1.2 新增测试

- **`app/src/test/java/takagi/ru/monica/workers/Kdx14AutoBackupGuardTest.kt`**
  - `constantsMatchWorkManagerNamingContract`：验证工作名称与输入键契约匹配；
  - `workerBoundaryBlocksNonManualTasksAndClearsQueues`：验证 Worker 区分手动/非手动，非手动触发时短路、清理旧队列并返回 `Result.success()`；
  - `workerAllowsExplicitManualTriggerToExecute`：验证手动触发放行并经由协调器执行 `createAndUploadBackup`；
  - `autoBackupManagerShortCircuitsScheduleAndCancelsWork`：验证 `scheduleAutoBackup` 短路取消且不再入队周期任务，`triggerBackupNow` 保持手动标记；
  - `changeTriggeredBackupSchedulerShortCircuitsAndCancelsQueues`：验证变更监听短路不注册监听器且不入队，`withoutTriggering` 正常可用；
  - `mainActivityColdStartDoesNotTriggerAutoBackup`：验证冷启动不再触发备份，只做队列清理；
  - `webDavBackupScreenHidesAutoBackupSwitchAndPreservesManualBackup`：验证 UI 开关移除、提示文案呈现、手动备份按钮与恢复入口完好；
  - `historicalBackupsAndRoomMigrationsArePreserved`：验证 Room 结构、历史迁移及 WebDavHelper 核心读写逻辑不受破坏。

---

## 2. 行为与验收映射表（T21 退出条件逐项核对）

| 规格/退出条件（T21） | 实施策略 | 验证证据 |
| :--- | :--- | :--- |
| **所有自动入口与调度停用** | `AutoBackupManager.scheduleAutoBackup()` 短路不再调度周期工作；`ChangeTriggeredBackupScheduler` 短路不再注册 Room 观察者；`MainActivity.initializeAutoBackupDeferred()` 不再触发备份。 | `Kdx14AutoBackupGuardTest` 验证 `PeriodicWorkRequestBuilder`、`invalidationTracker.addObserver`、冷启动触发均已消除。 |
| **执行边界阻断旧任务** | `AutoBackupWorker.doWork()` 检查 `!isManualTrigger`，立即短路拦截并返回 `Result.success()`，同时 `cancelUniqueWork` 清除排队工作。 | `Kdx14AutoBackupGuardTest.workerBoundaryBlocksNonManualTasksAndClearsQueues` 断言短路拦截、诊断日志记录与队列清理。 |
| **手动能力不被误禁用** | 显式手动触发（`isManualTrigger == true`）放行走 `SyncTaskRunner.requestAndAwait`；保留“立即备份”与“创建新备份”按钮。 | `Kdx14AutoBackupGuardTest.workerAllowsExplicitManualTriggerToExecute` 与 `webDavBackupScreenHidesAutoBackupSwitchAndPreservesManualBackup` 断言通过。 |
| **正常 KDBX 写入恢复不受影响** | 仅操作 WebDAV 自动备份工作器与调度器，不修改任何 KDBX 写入、事务回滚或持久化恢复逻辑。 | 未触碰 `ActiveVaultAccess*`、`ActiveVaultRuntime` 或恢复相关类；现有 KDBX 回归测试通过。 |
| **不引入后台 KDBX 复制替代** | 纯粹关闭与阻断，不添加任何隐式后台拷贝或静默同步替代。 | 源码守卫核验无新增后台复制任务。 |
| **旧备份保留、手动 helper/provider 仍可用** | 绝不删除远程旧备份文件，保留 `WebDavHelper` 与 `SyncBackupProvider` 手动备份/恢复/删除/永久标记逻辑。 | `WebDavHelper` 与 `PasswordDatabase` 契约断言通过。 |

---

## 3. 关键设计与防御决策

1. **执行边界双重拦截与队列清理**：
   不仅在调度源头（`AutoBackupManager` / `ChangeTriggeredBackupScheduler`）阻断入队，更在 WorkManager Worker 执行入口（`AutoBackupWorker.doWork()`）实施刚性守卫。即使设备系统数据库中残留了此前版本排队的周期性或延迟性 WorkRequest，它们被唤醒时也会在毫秒级被拦截，记录 `auto_backup_disabled_under_single_kdbx` 诊断，并主动调用 `cancelUniqueWork` 拔除残余队列。
2. **Result.success() 退出旧任务**：
   拦截非手动任务时返回 `Result.success()` 而非 `Result.retry()` 或异常，确保 WorkManager 认为该任务已处理完毕，彻底移除该次执行实例，杜绝因返回重试导致无限循环调度。
3. **UI 显式透明沟通**：
   不采用“开关置灰”或“静默隐藏导致用户困惑”的做法，而是在备份设置中明确展示：`自动备份已停用（保护单 KDBX 架构，仅保留手动备份）`，让用户明确知晓这是安全架构层面的主动保护。
4. **手动能力完全独立解耦**：
   “立即备份”按钮通过 `AutoBackupManager.triggerBackupNow()` 发送带有 `KEY_MANUAL_TRIGGER = true` 的单次请求，与后台自动任务完全解耦；页面主按钮直接调用 `WebDavHelper.createAndUploadBackup`，两条手动路径均受到完整保留。

---

## 4. 验证记录

### 4.1 Kotlin 编译验证

```bash
./gradlew compileDebugKotlin
```
- **结果**：`BUILD SUCCESSFUL in 11s`，31 actionable tasks，无破坏性报错。

### 4.2 单元测试验证

```bash
./gradlew testDebugUnitTest --tests takagi.ru.monica.workers.Kdx14AutoBackupGuardTest
```
- **结果**：`BUILD SUCCESSFUL in 15s`，8/8 用例全部通过：
  - `constantsMatchWorkManagerNamingContract` PASSED
  - `workerBoundaryBlocksNonManualTasksAndClearsQueues` PASSED
  - `workerAllowsExplicitManualTriggerToExecute` PASSED
  - `autoBackupManagerShortCircuitsScheduleAndCancelsWork` PASSED
  - `changeTriggeredBackupSchedulerShortCircuitsAndCancelsQueues` PASSED
  - `mainActivityColdStartDoesNotTriggerAutoBackup` PASSED
  - `webDavBackupScreenHidesAutoBackupSwitchAndPreservesManualBackup` PASSED
  - `historicalBackupsAndRoomMigrationsArePreserved` PASSED

### 4.3 相关守卫回归

```bash
./gradlew testDebugUnitTest --tests takagi.ru.monica.security.SensitiveLocalStorageGuardTest
./gradlew testDebugUnitTest --tests takagi.ru.monica.steam.SteamLoginImportServiceGuardTest
```
- **结果**：`BUILD SUCCESSFUL`，既有守卫用例全部通过。

---

## 5. 剩余风险与后续任务衔接

- **剩余风险**：无新增安全风险。自动备份停用后，单 KDBX 数据不会在后台静默产生备份快照，用户需按需通过手动备份保存数据库。
- **下一任务**：后续手动备份/恢复及明文导出任务（KDX-15）可基于已停用自动备份的稳定边界继续推进。
