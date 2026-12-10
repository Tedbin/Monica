package takagi.ru.monica.autofill_ng

import android.app.assist.AssistStructure
import android.service.autofill.SaveRequest
import android.view.View
import android.view.autofill.AutofillId
import java.util.Locale
import takagi.ru.monica.autofill_ng.EnhancedAutofillStructureParserV2.FieldHint
import takagi.ru.monica.autofill_ng.EnhancedAutofillStructureParserV2.ParsedStructure
import takagi.ru.monica.autofill_ng.core.safeTextOrNull

/**
 * Android adapter: turns a [SaveRequest] into a typed [AutofillSaveProposal].
 * No storage is read here, so the decision module remains independent of AssistStructure.
 */
internal class AutofillSaveProposalFactory(
    private val parser: EnhancedAutofillStructureParserV2,
    private val preferences: AutofillPreferences,
    private val resolvePackageName: (parsedApplicationId: String?, fallbackPackage: String) -> String,
    private val isSelfPackage: (String) -> Boolean,
) {
    suspend fun create(request: SaveRequest): AutofillSaveProposal? {
        val structure = request.fillContexts.lastOrNull()?.structure ?: return null
        val parsed = parser.parse(
            structure = structure,
            respectAutofillOff = false,
        )

        val usernameId = parsed.items.firstOrNull {
            it.hint == FieldHint.USERNAME ||
                it.hint == FieldHint.EMAIL_ADDRESS ||
                it.hint == FieldHint.PHONE_NUMBER
        }?.id
        val currentUsername = usernameId?.let { extractTextFromStructure(structure, it) }.orEmpty()
        val username = if (usernameId != null || parsed.formPurpose != AutofillFormPurpose.PASSWORD_STEP) {
            currentUsername
        } else {
            val snapshots = request.fillContexts.takeLast(8).dropLast(1).map { context ->
                snapshot(context.structure, parser.parse(context.structure, respectAutofillOff = false))
            } + snapshot(structure, parsed)
            AutofillSaveContextPolicy.username(snapshots)
        }
        val password = AutofillSaveValuePolicy.password(
            parsed.items
                .filter { it.hint == FieldHint.PASSWORD || it.hint == FieldHint.NEW_PASSWORD }
                .map { it.hint to extractTextFromStructure(structure, it.id) }
        ) ?: return null

        val packageName = resolvePackageName(
            parsed.applicationId,
            structure.activityComponent?.packageName.orEmpty(),
        )
        val website = parsed.webDomain.orEmpty()
        if (isSelfPackage(packageName)) return null
        if (packageName.isNotBlank() && preferences.isInBlacklist(packageName)) return null
        if (preferences.isSaveBlocked(packageName = packageName, webDomain = website)) return null

        return AutofillSaveProposal(
            username = username,
            password = password,
            origin = AutofillSaveOrigin(
                packageName = packageName,
                scheme = parsed.webScheme?.lowercase(Locale.ROOT),
                host = parsed.webDomain?.lowercase(Locale.ROOT),
            ),
            formPurpose = parsed.formPurpose,
        )
    }

    private fun snapshot(
        source: AssistStructure,
        form: ParsedStructure,
    ): AutofillSaveContextPolicy.Snapshot {
        val account = form.items.firstOrNull {
            it.hint in setOf(FieldHint.USERNAME, FieldHint.EMAIL_ADDRESS, FieldHint.PHONE_NUMBER)
        }
        return AutofillSaveContextPolicy.Snapshot(
            origin = AutofillSaveOrigin(
                packageName = source.activityComponent?.packageName.orEmpty(),
                scheme = form.webScheme?.lowercase(Locale.ROOT),
                host = form.webDomain?.lowercase(Locale.ROOT),
            ),
            purpose = form.formPurpose,
            hasAccount = account != null,
            username = account?.let { extractTextFromStructure(source, it.id) }.orEmpty(),
        )
    }

    private fun extractTextFromStructure(
        structure: AssistStructure,
        targetId: AutofillId,
    ): String? {
        for (index in 0 until structure.windowNodeCount) {
            val root = structure.getWindowNodeAt(index).rootViewNode
            val value = extractTextFromNode(root, targetId)
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun extractTextFromNode(
        node: AssistStructure.ViewNode,
        targetId: AutofillId,
    ): String? {
        if (node.autofillId == targetId) {
            return node.autofillValue.safeTextOrNull(
                tag = "AF",
                fieldDescription = node.idEntry ?: node.className ?: "field",
            )
        }
        for (childIndex in 0 until node.childCount) {
            val child = node.getChildAt(childIndex) ?: continue
            if (child.visibility != View.VISIBLE) continue
            val value = extractTextFromNode(child, targetId)
            if (!value.isNullOrBlank()) return value
        }
        return null
    }
}
