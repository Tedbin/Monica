package takagi.ru.monica.workers

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.utils.AutoBackupManager
import takagi.ru.monica.utils.ChangeTriggeredBackupScheduler

/**
 * KDX-14 / T21 规格守卫测试：
 * 单 KDBX 架构下全面停用自动备份入口、取消周期与变更触发调度、在 Worker 边界坚决阻断旧排队自动任务，
 * 同时完整保留用户显式手动备份能力与写入恢复能力。
 */
class Kdx14AutoBackupGuardTest {

    @Test
    fun constantsMatchWorkManagerNamingContract() {
        assertEquals("auto_webdav_backup", AutoBackupWorker.WORK_NAME)
        assertEquals("manual_trigger", AutoBackupWorker.KEY_MANUAL_TRIGGER)
        assertEquals("change_triggered", AutoBackupWorker.KEY_CHANGE_TRIGGERED)
        assertEquals("manual_webdav_backup", AutoBackupManager.MANUAL_WORK_NAME)
        assertEquals("change_triggered_webdav_backup", ChangeTriggeredBackupScheduler.WORK_NAME)
    }

    @Test
    fun workerBoundaryBlocksNonManualTasksAndClearsQueues() {
        val workerSource = projectFile("app/src/main/java/takagi/ru/monica/workers/AutoBackupWorker.kt").readText()

        assertTrue(
            "Worker must extract manual trigger and change triggered flags",
            workerSource.contains("val isManualTrigger = inputData.getBoolean(KEY_MANUAL_TRIGGER, false)") &&
                workerSource.contains("val isChangeTriggered = inputData.getBoolean(KEY_CHANGE_TRIGGERED, false)")
        )

        val doWorkBody = workerSource.substringAfter("override suspend fun doWork():")
            .substringBefore("val request = SyncRequest(")

        assertTrue(
            "Worker must intercept non-manual requests before queueing SyncRequest",
            doWorkBody.contains("if (!isManualTrigger)")
        )
        assertTrue(
            "Worker must cancel periodic work in WorkManager when intercepting non-manual execution",
            doWorkBody.contains("cancelUniqueWork(WORK_NAME)")
        )
        assertTrue(
            "Worker must cancel change-triggered work in WorkManager when intercepting non-manual execution",
            doWorkBody.contains("cancelUniqueWork(takagi.ru.monica.utils.ChangeTriggeredBackupScheduler.WORK_NAME)")
        )
        assertTrue(
            "Worker must log SyncDiagnostics.skipped with single KDBX disable reason",
            doWorkBody.contains("SyncDiagnostics.skipped(") &&
                doWorkBody.contains("\"auto_backup_disabled_under_single_kdbx\"")
        )
        assertTrue(
            "Worker must return Result.success() on interception to retire old queued jobs cleanly",
            doWorkBody.contains("return androidx.work.ListenableWorker.Result.success()")
        )
    }

    @Test
    fun workerAllowsExplicitManualTriggerToExecute() {
        val workerSource = projectFile("app/src/main/java/takagi/ru/monica/workers/AutoBackupWorker.kt").readText()

        val afterInterception = workerSource.substringAfter("val request = SyncRequest(")
            .substringBefore("private suspend fun runBackup(")

        assertTrue(
            "Manual requests must pass through to SyncTaskRunner coordinator",
            afterInterception.contains("SyncTaskRunner.requestAndAwait(request)")
        )
        assertTrue(
            "Manual trigger must use FOREGROUND mode and MANUAL trigger",
            workerSource.contains("trigger = trigger") &&
                workerSource.contains("mode = if (isManualTrigger) SyncMode.FOREGROUND else SyncMode.BACKGROUND")
        )
        assertTrue(
            "runBackup must preserve Monica-local scope and createAndUploadBackup",
            workerSource.contains("contentScope = BackupContentScope.MONICA_LOCAL_ONLY") &&
                workerSource.contains("webDavHelper.createAndUploadBackup(")
        )
    }

    @Test
    fun autoBackupManagerShortCircuitsScheduleAndCancelsWork() {
        val managerSource = projectFile("app/src/main/java/takagi/ru/monica/utils/AutoBackupManager.kt").readText()

        val scheduleBody = managerSource.substringAfter("fun scheduleAutoBackup()")
            .substringBefore("fun cancelAutoBackup()")

        assertTrue(
            "scheduleAutoBackup must directly call cancelAutoBackup",
            scheduleBody.contains("cancelAutoBackup()")
        )
        assertFalse(
            "scheduleAutoBackup must NOT enqueue any PeriodicWorkRequest",
            scheduleBody.contains("PeriodicWorkRequestBuilder") ||
                scheduleBody.contains("enqueueUniquePeriodicWork")
        )

        val triggerBody = managerSource.substringAfter("fun triggerBackupNow(): Boolean")
            .substringBefore("fun getLastBackupStatus()")

        assertTrue(
            "Manual triggerBackupNow must put KEY_MANUAL_TRIGGER = true",
            triggerBody.contains("putBoolean(AutoBackupWorker.KEY_MANUAL_TRIGGER, true)")
        )
        assertTrue(
            "Manual triggerBackupNow must use KEEP policy to coalesce taps",
            triggerBody.contains("ExistingWorkPolicy.KEEP")
        )
    }

    @Test
    fun changeTriggeredBackupSchedulerShortCircuitsAndCancelsQueues() {
        val schedulerSource = projectFile("app/src/main/java/takagi/ru/monica/utils/ChangeTriggeredBackupScheduler.kt").readText()

        val startBody = schedulerSource.substringAfter("fun start() {")
            .substringBefore("fun stop()")

        assertTrue(
            "start() must call cancel(context)",
            startBody.contains("cancel(context)")
        )
        assertFalse(
            "start() must NOT register observer to database invalidation tracker",
            startBody.contains("database.invalidationTracker.addObserver(observer)")
        )

        val onDataChangedBody = schedulerSource.substringAfter("private fun onDataChanged() {")
            .substringBefore("private fun enqueue(")

        assertTrue(
            "onDataChanged() must short-circuit and return immediately",
            onDataChangedBody.contains("return")
        )
        assertFalse(
            "onDataChanged() must NOT call enqueue",
            onDataChangedBody.contains("enqueue(config)")
        )

        assertTrue(
            "withoutTriggering must remain available for restore operations",
            schedulerSource.contains("suspend fun <T> withoutTriggering(block: suspend () -> T): T")
        )
    }

    @Test
    fun mainActivityColdStartDoesNotTriggerAutoBackup() {
        val mainActivitySource = projectFile("app/src/main/java/takagi/ru/monica/MainActivity.kt").readText()

        val deferredBody = mainActivitySource.substringAfter("private fun initializeAutoBackupDeferred() {")
            .substringBefore("private fun shouldTriggerAutoBackup(")

        assertFalse(
            "initializeAutoBackupDeferred must NOT trigger backup on cold start",
            deferredBody.contains("AutoBackupManager(this@MainActivity).triggerBackupNow()")
        )
        assertTrue(
            "initializeAutoBackupDeferred must cancel any existing auto backup work",
            deferredBody.contains("AutoBackupManager(this@MainActivity).cancelAutoBackup()")
        )
        assertTrue(
            "initializeAutoBackupDeferred must cancel any change-triggered backup work",
            deferredBody.contains("ChangeTriggeredBackupScheduler.cancel(this@MainActivity)")
        )
    }

    @Test
    fun webDavBackupScreenHidesAutoBackupSwitchAndPreservesManualBackup() {
        val screenSource = projectFile("app/src/main/java/takagi/ru/monica/ui/screens/WebDavBackupScreen.kt").readText()

        assertTrue(
            "WebDavBackupScreen must display clear notice that auto backup is disabled to protect single KDBX architecture",
            screenSource.contains("自动备份已停用（保护单 KDBX 架构，仅保留手动备份）")
        )
        assertFalse(
            "WebDavBackupScreen must NOT contain auto backup toggle Switch",
            screenSource.contains("Switch(checked = autoBackupEnabled")
        )

        val launchedEffectBody = screenSource.substringAfter("LaunchedEffect(Unit) {")
            .substringBefore("// 加载加密配置")

        assertTrue(
            "WebDavBackupScreen must force autoBackupEnabled to false on entry",
            launchedEffectBody.contains("autoBackupEnabled = false")
        )
        assertTrue(
            "WebDavBackupScreen must cancel any existing auto backup work on entry",
            launchedEffectBody.contains("AutoBackupManager(context).cancelAutoBackup()") &&
                launchedEffectBody.contains("ChangeTriggeredBackupScheduler.cancel(context)")
        )

        assertTrue(
            "WebDavBackupScreen must preserve manual '立即备份' action",
            screenSource.contains("stringResource(R.string.webdav_backup_now)") &&
                screenSource.contains("::triggerAutomaticBackup")
        )
        assertTrue(
            "WebDavBackupScreen must preserve manual '创建新备份' primary button",
            screenSource.contains("createBackup()") &&
                screenSource.contains("R.string.webdav_create_new_backup")
        )

        val syncDialogBody = screenSource.substringAfter("internal fun WebDavSyncSettingsDialog(")
            .substringBefore("@Composable")

        assertTrue(
            "Sync settings dialog must state change-triggered backup is disabled",
            syncDialogBody.contains("数据改动后自动备份已停用（保护单 KDBX 架构）")
        )
        assertFalse(
            "Sync settings dialog must NOT contain change-triggered option switch",
            syncDialogBody.contains("CloudBackupOptionSwitch(\n            title = stringResource(R.string.webdav_change_triggered_title)")
        )
    }

    @Test
    fun historicalBackupsAndRoomMigrationsArePreserved() {
        val databaseSource = projectFile("app/src/main/java/takagi/ru/monica/data/PasswordDatabase.kt").readText()
        val webDavHelperSource = projectFile("app/src/main/java/takagi/ru/monica/utils/WebDavHelper.kt").readText()

        assertTrue(
            "Room database must retain all entities and migrations",
            databaseSource.contains("class PasswordDatabase") &&
                databaseSource.contains("MIGRATION_")
        )
        assertTrue(
            "WebDavHelper must retain manual upload and download capabilities",
            webDavHelperSource.contains("fun createAndUploadBackup(") &&
                webDavHelperSource.contains("suspend fun downloadBackup(")
        )
    }

    private fun projectFile(path: String): File {
        var dir = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            dir.parentFile != null &&
            !File(dir, "settings.gradle").exists() &&
            !File(dir, "settings.gradle.kts").exists()
        ) {
            dir = dir.parentFile!!.canonicalFile
        }
        return File(dir, path)
    }
}
