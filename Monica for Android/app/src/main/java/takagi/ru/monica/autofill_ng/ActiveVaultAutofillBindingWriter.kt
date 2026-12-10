package takagi.ru.monica.autofill_ng

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import takagi.ru.monica.data.parseLinkedAppBindings
import takagi.ru.monica.data.encodeLinkedAppNames
import takagi.ru.monica.data.encodeLinkedAppPackageNames
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.ActiveVaultWritableKind
import takagi.ru.monica.keepass.VaultContentWrites
import takagi.ru.monica.keepass.VaultWriteIntent
import takagi.ru.monica.keepass.VaultWriteOutcome

/**
 * Writes the "fill and save URI" result back to the active KDBX.
 *
 * This runs only after the request was authenticated and the fill dataset was
 * published, so it never rewrites state under a request that still has to
 * revalidate its lease. The draft carries every value read from the live
 * entry, because an update replaces the standard fields wholesale.
 */
internal object ActiveVaultAutofillBindingWriter {

    /**
     * The write must finish even though the unlock activity is finishing, so it
     * runs on a process-owned scope rather than the activity's lifecycle scope.
     */
    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun launchBindingWrite(block: suspend CoroutineScope.() -> Unit): Job =
        writeScope.launch(block = block)

    suspend fun saveBinding(
        identity: String,
        credential: ActiveVaultAutofillCredential,
        webDomain: String?,
        appPackageName: String?,
        appDisplayName: String?,
    ): VaultWriteOutcome? {
        val draft = buildBindingDraft(
            credential = credential,
            webDomain = webDomain,
            appPackageName = appPackageName,
            appDisplayName = appDisplayName,
        ) ?: return null
        return VaultContentWrites.active.update(
            VaultWriteIntent.Update.Entry(
                uiKey = identity,
                draft = draft,
            )
        )
    }

    /**
     * Returns the write draft for one binding action, or null when the entry
     * already carries the website/app binding and no write is needed.
     */
    internal fun buildBindingDraft(
        credential: ActiveVaultAutofillCredential,
        webDomain: String?,
        appPackageName: String?,
        appDisplayName: String?,
    ): ActiveVaultPasswordDraft? {
        val domain = webDomain?.trim().orEmpty()
        val packageName = appPackageName?.trim().orEmpty()
        val isWebFlow = domain.isNotBlank()
        val shouldBindApp = !isWebFlow &&
            packageName.isNotBlank() &&
            !AutofillRequestContextPolicy.isKnownBrowserPackage(packageName)

        val existingUrls = (listOf(credential.website) + credential.additionalUrls)
            .filter { it.isNotBlank() }
        val urls = if (isWebFlow) {
            if (existingUrls.any { it.matchesDomain(domain) }) existingUrls else existingUrls + domain
        } else {
            existingUrls
        }

        val (appPackages, appNames) = if (shouldBindApp) {
            val existing = parseLinkedAppBindings(
                credential.appPackageName,
                credential.appName,
            )
            val alreadyBound = existing.any {
                it.packageName.equals(packageName, ignoreCase = true)
            }
            if (alreadyBound) {
                credential.appPackageName to credential.appName
            } else {
                val merged = existing + takagi.ru.monica.data.LinkedAppBinding(
                    packageName = packageName,
                    appName = appDisplayName?.trim().takeUnless { it.isNullOrBlank() }
                        ?: packageName,
                )
                encodeLinkedAppPackageNames(merged) to encodeLinkedAppNames(merged)
            }
        } else {
            credential.appPackageName to credential.appName
        }

        val urlChanged = urls != existingUrls
        val appChanged = appPackages != credential.appPackageName || appNames != credential.appName
        if (!urlChanged && !appChanged) return null

        return ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = credential.entryTitle,
            userName = credential.userName,
            password = credential.password,
            url = urls.firstOrNull().orEmpty(),
            additionalUrls = urls.drop(1),
            notes = credential.notes,
            groupPath = null,
            appName = appNames,
            appPackageName = appPackages,
            customFields = emptyList(),
            favorite = null,
        )
    }

    private fun String.matchesDomain(domain: String): Boolean =
        equals(domain, ignoreCase = true) ||
            removePrefix("https://").removePrefix("http://")
                .substringBefore('/')
                .equals(domain, ignoreCase = true)
}
