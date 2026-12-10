package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Entry
import takagi.ru.monica.data.model.TotpData

/** Deletion is opt-in and is allowed only for a demonstrably standalone, pure OTP entry. */
object KeePassOtpConsolidationPolicy {
    fun hasExtraMetadata(data: TotpData): Boolean =
        data.associatedApp.isNotBlank() || !data.customIconValue.isNullOrBlank() ||
            data.steamRevocationCode.isNotBlank() || data.steamIdentitySecret.isNotBlank() ||
            data.steamRawJson.isNotBlank() || data.steamDeviceId.isNotBlank() || data.steamSerialNumber.isNotBlank()

    fun hasUnmigratableContent(data: TotpData): Boolean =
        data.steamRevocationCode.isNotBlank() || data.steamIdentitySecret.isNotBlank() ||
            data.steamRawJson.isNotBlank() || data.steamDeviceId.isNotBlank() || data.steamSerialNumber.isNotBlank()

    fun mergeNotes(targetNotes: String?, sourceNotes: String?): String {
        val target = targetNotes?.trim().orEmpty()
        val source = sourceNotes?.trim().orEmpty()
        return when {
            source.isEmpty() -> target
            target.isEmpty() -> source
            target == source || target.contains(source) -> target
            source.contains(target) -> source
            else -> "$target\n\n$source"
        }
    }

    fun loginPatch(
        entry: Entry,
        data: TotpData,
        title: String,
        notes: String? = null
    ): KeePassEntryFieldPatch {
        val fields = mutableListOf<Pair<String, EntryValue>>()
        KeePassTotpCodec.toStandardLoginTotpFields(data, title).forEach { (key, value) ->
            fields += key to EntryValue.Encrypted(EncryptedValue.fromString(value))
        }
        if (hasExtraMetadata(data) || data.otpType != takagi.ru.monica.data.model.OtpType.TOTP) {
            val portable = data.copy(boundPasswordId = null, categoryId = null, keepassDatabaseId = null)
            fields += "MonicaTotpData" to EntryValue.Encrypted(EncryptedValue.fromString(
                kotlinx.serialization.json.Json.encodeToString(TotpData.serializer(), portable)))
        }
        val removeNames = entry.fields.keys.filter { KeePassTotpCodec.isOtpField(it) || it == "MonicaTotpData" }.toMutableList()
        if (entry.fields["App Package Name"]?.content.isNullOrBlank() && data.associatedApp.isNotBlank()) {
            fields += "App Package Name" to EntryValue.Plain(data.associatedApp)
            removeNames += "App Package Name"
        }
        if (entry.fields["URL"]?.content.isNullOrBlank() && data.link.isNotBlank()) {
            fields += "URL" to EntryValue.Plain(data.link)
            removeNames += "URL"
        }
        if (!notes.isNullOrBlank()) {
            fields += "Notes" to EntryValue.Plain(notes)
            removeNames += "Notes"
        }
        return KeePassEntryFieldPatch.fromEntryFields(
            EntryFields.of(*fields.toTypedArray()), removeManagedField = { false },
            removeFieldNames = removeNames
        )
    }

    fun sourcePatch(entry: Entry, payload: String, notes: String): KeePassEntryFieldPatch {
        val sidecar = if (entry.fields["MonicaItemType"]?.content.equals("TOTP", true)) "MonicaItemData" else "MonicaTotpData"
        return KeePassEntryFieldPatch.fromEntryFields(
            EntryFields.of(sidecar to EntryValue.Encrypted(EncryptedValue.fromString(payload)), "Notes" to EntryValue.Plain(notes)),
            removeManagedField = { false }, removeFieldNames = listOf(sidecar, "Notes")
        )
    }

    fun matching(a: TotpData, b: TotpData): Boolean =
        KeePassTotpCodec.normalizeSecret(a.secret) == KeePassTotpCodec.normalizeSecret(b.secret) &&
            a.period == b.period && a.digits == b.digits &&
            a.algorithm.equals(b.algorithm, ignoreCase = true) && a.otpType == b.otpType &&
            a.counter == b.counter && a.pin == b.pin

    private val payloadJson = kotlinx.serialization.json.Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val knownPayloadKeys = (payloadJson.parseToJsonElement(payloadJson.encodeToString(
        TotpData.serializer(), TotpData(secret = ""))) as kotlinx.serialization.json.JsonObject).keys

    private fun hasUnknownPayloadFields(entry: Entry): Boolean = listOf("MonicaItemData", "MonicaTotpData").any { key ->
        val raw = entry.fields[key]?.content.orEmpty()
        if (raw.isBlank()) false else runCatching {
            val payload = payloadJson.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject
            payload.keys.any { it !in knownPayloadKeys }
        }.getOrDefault(true)
    }

    fun hasExtraContent(entry: Entry): Boolean {
        val overlayFields = setOf(
            "Title", "MonicaItemType", "MonicaItemData", "MonicaTotpData",
            "MonicaSecureItemId", "MonicaImagePaths", "MonicaIsFavorite",
            "Notes", "App Package Name", "URL"
        )
        return hasUnknownPayloadFields(entry) || entry.binaries.isNotEmpty() || entry.tags.isNotEmpty() || entry.customData.isNotEmpty() ||
            entry.fields.any { (key, value) ->
                key !in overlayFields && !KeePassTotpCodec.isOtpField(key) && value.content.isNotBlank()
            } || entry.fields["MonicaImagePaths"]?.content?.let { it.isNotBlank() && it != "[]" } == true
    }
}
