package takagi.ru.monica.keepass

import android.app.Application
import android.net.Uri
import java.io.File
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.data.isRemoteSource
import takagi.ru.monica.data.resolvedActiveFilePath
import takagi.ru.monica.data.resolvedActiveStorageLocation
import takagi.ru.monica.utils.KeePassUriPermissionState
import takagi.ru.monica.utils.keePassUriPermissionState

/**
 * Production binding for the KDX-07 startup surface.
 *
 * Listing reads only the KDBX registration rows; it never reads entry content.
 * Opening reuses [ActiveVaultRuntime.openRegisteredDatabase], so the only
 * accepted material is the credential built for this explicit attempt.
 */
internal object ActiveVaultStartBridge {

    fun coordinator(application: Application): ActiveVaultStartCoordinator =
        ActiveVaultStartCoordinator(environment(application))

    fun environment(application: Application): ActiveVaultStartEnvironment =
        object : ActiveVaultStartEnvironment {
            override fun listDatabases(): List<ActiveVaultStartDatabase> =
                listRegisteredDatabases(application)

            override fun open(
                databaseId: Long,
                credential: ActiveVaultCredential,
            ): ActiveVaultOpenResult =
                ActiveVaultRuntime.openRegisteredDatabase(databaseId, credential)

            override fun lock() {
                // Sets the active read surface to Locked and revokes the runtime
                // session, leases and grants. It never restores a session.
                VaultContentReads.active.lock()
            }
        }

    /**
     * Builds the one credential attempt for the selected database.
     *
     * A key file picked in this attempt wins; otherwise the remembered key-file
     * reference of the registered row is used exactly like the existing KeePass
     * manager does. Nothing here reads a stored database password.
     */
    fun credentialFor(
        application: Application,
        databaseId: Long,
        password: String,
        keyFile: ActiveVaultKeyFile?,
    ): ActiveVaultCredentialResult {
        if (keyFile != null) {
            return if (password.isEmpty()) {
                ActiveVaultCredentialResult.Ready(ActiveVaultCredential.KeyFileOnly(keyFile))
            } else {
                ActiveVaultCredentialResult.Ready(
                    ActiveVaultCredential.PasswordAndKeyFile(password, keyFile)
                )
            }
        }
        val database = ActiveVaultRegisteredDatabases.resolve(application, databaseId)
            ?: return ActiveVaultCredentialResult.Unavailable(ActiveVaultFailure.SourceUnavailable)
        return ActiveVaultRegisteredCredentials.forPassword(application, database, password)
    }

    /** Locks the current vault before an explicit switch to another database. */
    fun lockForSwitch() {
        VaultContentReads.active.lock()
    }

    /**
     * Registration probe that propagates failures instead of reporting "none".
     *
     * [listRegisteredDatabases] swallows errors and returns an empty list, which
     * callers cannot distinguish from "no database registered". Callers that must
     * fail closed toward KDBX-only mode need this stricter variant.
     */
    fun hasRegisteredDatabases(application: Application): Boolean =
        PasswordDatabase.getDatabase(application)
            .localKeePassDatabaseDao()
            .getAllDatabasesSync()
            .any { !it.isRemoteSource() }

    fun listRegisteredDatabases(application: Application): List<ActiveVaultStartDatabase> {
        val rows = runCatching {
            PasswordDatabase.getDatabase(application)
                .localKeePassDatabaseDao()
                .getAllDatabasesSync()
        }.getOrDefault(emptyList())
        return rows
            .asSequence()
            .filterNot { it.isRemoteSource() }
            .map { row -> row.toStartDatabase(application) }
            .toList()
    }

    private fun LocalKeePassDatabase.toStartDatabase(
        application: Application,
    ): ActiveVaultStartDatabase {
        val sourceAccess = ActiveVaultSourceAccessResolver.resolve(application, this)
        val access = when {
            !sourceAccess.readable && sourceAccess.reason == SourceAccessReason.PERMISSION_MISSING ->
                ActiveVaultStartSourceAccess.PERMISSION_LOST
            !sourceAccess.readable ->
                ActiveVaultStartSourceAccess.UNAVAILABLE
            else ->
                ActiveVaultStartSourceAccess.AVAILABLE
        }
        return ActiveVaultStartDatabase(
            databaseId = id,
            name = name.ifBlank { resolvedActiveFilePath().substringAfterLast('/') },
            readOnly = sourceAccess.effectiveReadOnly,
            requiresKeyFile = !keyFileUri.isNullOrBlank() || !keyFileInternalPath.isNullOrBlank(),
            sourceAccess = access,
        )
    }
}
