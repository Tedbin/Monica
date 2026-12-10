package takagi.ru.monica.autofill_ng

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.autofill.FillResponse
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import java.util.concurrent.atomic.AtomicInteger
import takagi.ru.monica.autofill_ng.builder.AutofillDatasetBuilder
import takagi.ru.monica.autofill_ng.model.AutofillRequest
import takagi.ru.monica.autofill_ng.model.AutofillView

/**
 * Builds an authenticated autofill response from metadata-only KDBX candidates.
 *
 * Dataset fields carry no values. Selecting one opens an Activity with only the
 * request token and the candidate's native identity; that Activity verifies the
 * request again before reading the credential and publishing a result.
 */
internal class ActiveVaultAutofillResponseBuilder(
    private val context: Context,
) {
    private companion object {
        const val MANUAL_PLACEHOLDER_VALUE = "PLACEHOLDER"
        const val MAX_CANDIDATE_DATASETS = 8
        val requestCode = AtomicInteger(1)
    }

    fun build(
        token: String,
        request: AutofillRequest.Fillable,
        matched: List<ActiveVaultAutofillCandidate>,
        saveEnabled: Boolean,
    ): FillResponse? {
        val loginViews = request.partition.views.filterIsInstance<AutofillView.Login>()
        if (loginViews.isEmpty()) return null
        ActiveVaultAutofillTargets.put(
            token,
            loginViews.map { view ->
                ActiveVaultAutofillFieldTarget(
                    autofillId = view.data.autofillId,
                    hintName = view.data.hint.name,
                    semanticHint = view.data.semanticHint,
                )
            },
        )

        val builder = FillResponse.Builder()
        var datasets = 0
        matched
            .distinctBy { it.identity }
            .take(MAX_CANDIDATE_DATASETS)
            .forEach { candidate ->
                val fields = linkedMapOf<AutofillId, AutofillDatasetBuilder.FieldData?>()
                val presentation = AutofillDatasetBuilder.RemoteViewsFactory.createPasswordEntry(
                    context = context,
                    title = candidate.title,
                    username = candidate.userNameHint.ifBlank { candidate.website },
                )
                loginViews.forEach { view ->
                    fields[view.data.autofillId] = AutofillDatasetBuilder.FieldData(
                        value = null,
                        presentation = presentation,
                    )
                }
                if (fields.isEmpty()) return@forEach
                val pendingIntent = pendingIntent(
                    target = AutofillUnlockActivity::class.java,
                    token = token,
                    identity = candidate.identity,
                )
                val dataset = AutofillDatasetBuilder.create(
                    menuPresentation = presentation,
                    fields = fields,
                ) {
                    inlinePresentation(
                        request = request,
                        pendingIntent = pendingIntent,
                        title = candidate.title,
                        subtitle = candidate.userNameHint.ifBlank { candidate.website },
                        index = 0,
                    )
                }
                dataset.setAuthentication(pendingIntent.intentSender)
                builder.addDataset(dataset.build())
                datasets += 1
            }

        val manualPresentation = AutofillDatasetBuilder.RemoteViewsFactory.createManualSelection(
            context = context,
            domain = request.uri,
            packageName = request.packageName,
        )
        val manualFields = linkedMapOf<AutofillId, AutofillDatasetBuilder.FieldData?>()
        request.partition.views.forEach { view ->
            manualFields[view.data.autofillId] = AutofillDatasetBuilder.FieldData(
                value = AutofillValue.forText(MANUAL_PLACEHOLDER_VALUE),
                presentation = manualPresentation,
            )
        }
        if (manualFields.isNotEmpty()) {
            val manualPendingIntent = pendingIntent(
                target = AutofillPickerActivityV2::class.java,
                token = token,
                identity = null,
            )
            val manualDataset = AutofillDatasetBuilder.create(
                menuPresentation = manualPresentation,
                fields = manualFields,
            ) {
                inlinePresentation(
                    request = request,
                    pendingIntent = manualPendingIntent,
                    title = context.getString(takagi.ru.monica.R.string.autofill_fill_manual_selection),
                    subtitle = request.uri ?: request.packageName,
                    index = 0,
                )
            }
            manualDataset.setAuthentication(manualPendingIntent.intentSender)
            builder.addDataset(manualDataset.build())
            datasets += 1
        }

        if (datasets == 0) return null

        AutofillSaveInfoPolicy.build(
            request.partition.views.map { it.data.autofillId to it.data.hint },
            enabled = saveEnabled,
            compatMode = request.isCompatMode,
        )?.let(builder::setSaveInfo)

        return builder.build()
    }

    fun buildLocked(
        token: String,
        request: AutofillRequest.Fillable,
    ): FillResponse? {
        val loginViews = request.partition.views.filterIsInstance<AutofillView.Login>()
        if (loginViews.isEmpty()) return null
        ActiveVaultAutofillTargets.put(
            token,
            loginViews.map { view ->
                ActiveVaultAutofillFieldTarget(
                    autofillId = view.data.autofillId,
                    hintName = view.data.hint.name,
                    semanticHint = view.data.semanticHint,
                )
            },
        )

        val builder = FillResponse.Builder()
        val unlockText = context.getString(takagi.ru.monica.R.string.autofill_unlock_monica)
        val presentation = AutofillDatasetBuilder.RemoteViewsFactory.createManualSelection(
            context = context,
            domain = unlockText,
            packageName = request.packageName,
        )
        val fields = linkedMapOf<AutofillId, AutofillDatasetBuilder.FieldData?>()
        loginViews.forEach { view ->
            fields[view.data.autofillId] = AutofillDatasetBuilder.FieldData(
                value = null,
                presentation = presentation,
            )
        }
        val pendingIntent = pendingIntent(
            target = AutofillUnlockActivity::class.java,
            token = token,
            identity = null,
        )
        val dataset = AutofillDatasetBuilder.create(
            menuPresentation = presentation,
            fields = fields,
        ) {
            inlinePresentation(
                request = request,
                pendingIntent = pendingIntent,
                title = unlockText,
                subtitle = "",
                index = 0,
            )
        }
        dataset.setAuthentication(pendingIntent.intentSender)
        builder.addDataset(dataset.build())
        return builder.build()
    }

    private fun inlinePresentation(
        request: AutofillRequest.Fillable,
        pendingIntent: PendingIntent,
        title: String,
        subtitle: String,
        index: Int,
    ): android.service.autofill.InlinePresentation? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            request.maxInlineSuggestionsCount <= 0
        ) return null
        val specs = request.inlinePresentationSpecs ?: return null
        val spec = specs.getOrNull(index) ?: specs.firstOrNull() ?: return null
        return runCatching {
            AutofillDatasetBuilder.InlinePresentationBuilder.tryCreate(
                context = context,
                spec = spec,
                specs = specs,
                index = index,
                pendingIntent = pendingIntent,
                title = title,
                subtitle = subtitle,
                icon = AutofillDatasetBuilder.InlinePresentationBuilder.createAppIcon(
                    context,
                    context.packageName,
                ),
                contentDescription = listOf(title, subtitle).filter { it.isNotBlank() }.joinToString(", "),
            )
        }.getOrNull()
    }

    private fun pendingIntent(
        target: Class<*>,
        token: String,
        identity: String?,
    ): PendingIntent {
        val intent = Intent(context, target).apply {
            putExtra(ActiveVaultAutofillExtras.EXTRA_REQUEST_TOKEN, token)
            if (identity != null) {
                putExtra(ActiveVaultAutofillExtras.EXTRA_IDENTITY, identity)
            }
        }
        val flags = PendingIntent.FLAG_CANCEL_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
        return PendingIntent.getActivity(
            context,
            requestCode.getAndIncrement(),
            intent,
            flags,
        )
    }
}

internal object ActiveVaultAutofillExtras {
    const val EXTRA_REQUEST_TOKEN = "monica_active_vault_request_token"
    const val EXTRA_IDENTITY = "monica_active_vault_identity"

    /** Optional [ActiveVaultPickerAction] name; absent means plain fill. */
    const val EXTRA_ACTION = "monica_active_vault_action"
}

/** One fill target captured with the request; no field value is retained. */
internal data class ActiveVaultAutofillFieldTarget(
    val autofillId: AutofillId,
    val hintName: String,
    val semanticHint: String?,
)

/**
 * Android-only target snapshot keyed by request token. Targets never cross an
 * Intent or SavedState; they exist only while the corresponding live request
 * exists in the main process.
 */
internal object ActiveVaultAutofillTargets {
    private val targets = linkedMapOf<String, List<ActiveVaultAutofillFieldTarget>>()

    @Synchronized
    fun put(token: String, value: List<ActiveVaultAutofillFieldTarget>) {
        targets[token] = value.toList()
        while (targets.size > 32) {
            val eldest = targets.keys.firstOrNull() ?: break
            targets.remove(eldest)
        }
    }

    @Synchronized
    fun get(token: String): List<ActiveVaultAutofillFieldTarget> =
        targets[token].orEmpty()

    @Synchronized
    fun remove(token: String) {
        targets.remove(token)
    }

    @Synchronized
    fun clear() {
        targets.clear()
    }
}

internal object ActiveVaultAutofillState {
    fun invalidateAll() {
        ActiveVaultAutofillRequests.manager.invalidateAll()
        ActiveVaultAutofillTargets.clear()
        ActiveVaultAutofillSaves.coordinator.invalidateAll()
    }
}

/**
 * Turns an authenticated credential into the dataset returned to Android.
 * Only the exact targets captured for this request are filled.
 */
internal object ActiveVaultAutofillResultBuilder {
    fun buildDataset(
        context: Context,
        credential: ActiveVaultAutofillCredential,
        targets: List<ActiveVaultAutofillFieldTarget>,
        fillEmailWithAccount: Boolean,
    ): android.service.autofill.Dataset? {
        if (targets.isEmpty()) return null
        val needsPassword = targets.any { isStoredPasswordHint(it.hintName, it.semanticHint) }
        if (needsPassword && credential.password.isBlank()) return null

        val values = linkedMapOf<AutofillId, String>()
        targets.forEach { target ->
            val hint = target.semanticHint ?: target.hintName
            val value = when {
                isNewPasswordHint(hint, target.hintName) -> null
                isStoredPasswordHint(target.hintName, target.semanticHint) -> credential.password
                else -> AutofillAccountValues.resolve(
                    hint,
                    credential.userName,
                    fillEmailWithAccount || credential.userName.contains("@"),
                )
            }
            if (!value.isNullOrBlank()) values[target.autofillId] = value
        }
        if (values.isEmpty()) return null

        val presentation = AutofillDatasetBuilder.RemoteViewsFactory.createPasswordEntry(
            context = context,
            title = credential.title.ifBlank { credential.userName.ifBlank { "Credential" } },
            username = credential.userName.ifBlank { credential.website },
        )
        val fields = linkedMapOf<AutofillId, AutofillDatasetBuilder.FieldData?>()
        values.forEach { (id, value) ->
            fields[id] = AutofillDatasetBuilder.FieldData(
                value = AutofillValue.forText(value),
                presentation = presentation,
            )
        }
        return AutofillDatasetBuilder.create(
            menuPresentation = presentation,
            fields = fields,
        ) { null }.build()
    }

    private fun isStoredPasswordHint(hintName: String, semanticHint: String?): Boolean {
        val normalized = (semanticHint ?: hintName).trim().lowercase()
        if (isNewPasswordHint(normalized, hintName)) return false
        return normalized == EnhancedAutofillStructureParserV2.FieldHint.PASSWORD.name.lowercase() ||
            normalized.contains("password") ||
            normalized.contains("pass")
    }

    private fun isNewPasswordHint(normalized: String, hintName: String): Boolean =
        normalized == EnhancedAutofillStructureParserV2.FieldHint.NEW_PASSWORD.name.lowercase() ||
            hintName.equals(
                EnhancedAutofillStructureParserV2.FieldHint.NEW_PASSWORD.name,
                ignoreCase = true,
            )
}
