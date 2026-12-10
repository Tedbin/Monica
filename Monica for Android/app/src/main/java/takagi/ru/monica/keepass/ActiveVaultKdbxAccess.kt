package takagi.ru.monica.keepass

import android.app.Application
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.passkey.ActiveVaultPasskeyReader
import takagi.ru.monica.passkey.ActiveVaultPasskeySigningService
import takagi.ru.monica.passkey.ActiveVaultPasskeyWriteService
import takagi.ru.monica.passkey.KeePassKdbxActiveVaultPasskeyPort
import takagi.ru.monica.passkey.VaultPasskeyWriteAdapter
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.steam.data.VaultSteamWriteAdapter
import takagi.ru.monica.utils.KeePassKdbxService
import takagi.ru.monica.utils.SettingsManager

/**
 * Main-process composition for components that read or replace the active KDBX.
 *
 * This is the only place that pairs the live [ActiveVaultAccessAuthority] with
 * an [Application]-backed KDBX service. Adapters receive a finished component
 * or the in-flight-write credential, never the authority or the application.
 */
internal class ActiveVaultKdbxAccess(
    private val application: Application,
    private val authority: ActiveVaultAccessAuthority,
    private val credentialProvider: () -> ActiveVaultCredentialOverride?,
) {
    private val initLock = Any()
    private val settingsManager by lazy(LazyThreadSafetyMode.NONE) { SettingsManager(application) }
    private var passwordWriteService: ActiveVaultPasswordWriteService? = null
    private var attachmentWriteService: ActiveVaultAttachmentWriteService? = null

    val processPackageName: String get() = application.packageName

    fun credentialForInFlightWrite(): ActiveVaultCredentialOverride? = credentialProvider()

    fun passwordWriteService(): ActiveVaultPasswordWriteService = synchronized(initLock) {
        passwordWriteService ?: run {
            val port = KeePassKdbxActiveVaultWritePort(
                writer = KeePassServiceWriteSession(newKdbxService()),
                credentialProvider = { credentialForInFlightWrite() },
                trashEnabled = {
                    runCatching { settingsManager.currentSettings().trashEnabled }
                        .getOrDefault(true)
                },
            )
            ActiveVaultPasswordWriteService(
                authority = authority,
                legacyStateSource = legacyStateSource(),
                createPort = port,
                mutationPort = port,
            ).also { passwordWriteService = it }
        }
    }

    fun attachmentWriteService(): ActiveVaultAttachmentWriteService = synchronized(initLock) {
        attachmentWriteService ?: run {
            ActiveVaultAttachmentWriteService(
                authority = authority,
                port = KeePassKdbxActiveVaultAttachmentPort(
                    writer = KeePassServiceWriteSession(newKdbxService()),
                    credentialProvider = { credentialForInFlightWrite() },
                ),
            ).also { attachmentWriteService = it }
        }
    }

    fun attachmentWritePort(): VaultAttachmentWritePort =
        VaultAttachmentWriteAdapter(attachmentWriteService())

    fun passkeyWritePort(): VaultPasskeyWritePort =
        VaultPasskeyWriteAdapter(passkeyWriteService())

    fun steamWritePort(vault: VaultSession): VaultSteamWritePort =
        VaultSteamWriteAdapter(vault)

    fun passkeyReader(): ActiveVaultPasskeyReader = ActiveVaultPasskeyReader(authority)

    fun passkeySigningService(): ActiveVaultPasskeySigningService =
        ActiveVaultPasskeySigningService(authority)

    fun passkeyWriteService(): ActiveVaultPasskeyWriteService =
        ActiveVaultPasskeyWriteService(
            authority = authority,
            legacyStateSource = legacyStateSource(),
            createPort = KeePassKdbxActiveVaultPasskeyPort(
                writer = KeePassServiceWriteSession(newKdbxService()),
                credentialProvider = { credentialForInFlightWrite() },
            ),
        )

    fun steamService(): KdbxWriteSessionPort = KeePassServiceWriteSession(newKdbxService())

    fun credentialForPassword(
        database: ActiveVaultRegisteredDatabase,
        password: String,
    ): ActiveVaultCredentialResult =
        ActiveVaultRegisteredCredentials.forPassword(
            application = application,
            database = database,
            password = password,
        )

    private fun legacyStateSource(): ActiveVaultProductionLegacyStateSource =
        ActiveVaultProductionLegacyStateSource(application)

    private fun newKdbxService(): KeePassKdbxService {
        val database = PasswordDatabase.getDatabase(application)
        return KeePassKdbxService(
            context = application,
            dao = database.localKeePassDatabaseDao(),
            securityManager = SecurityManager(application),
        )
    }
}
