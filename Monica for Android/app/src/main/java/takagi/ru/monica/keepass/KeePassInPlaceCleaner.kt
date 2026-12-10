package takagi.ru.monica.keepass

import takagi.ru.monica.R
import takagi.ru.monica.data.CustomField
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.dedup.DedupConflictPolicy
import takagi.ru.monica.data.dedup.DedupPasswordIdentity
import takagi.ru.monica.utils.StringResolver
import java.security.MessageDigest
import java.util.Locale

/**
 * Representation of a group of duplicate password entries found within a single KeePass database.
 */
internal data class KeePassDuplicateGroup(
    val key: String,
    val displayTitle: String,
    val displaySubtitle: String,
    val keeper: PasswordEntry,
    val duplicates: List<PasswordEntry>,
    val mergedEntry: PasswordEntry,
    val mergedCustomFields: List<CustomField>,
    val conflictFields: Set<String>
) {
    val totalEntries: Int get() = 1 + duplicates.size
}

/**
 * Preview summary for an in-place cleanup operation on a KeePass database.
 */
internal data class KeePassInPlaceCleanPreview(
    val databaseId: Long,
    val policy: DedupConflictPolicy,
    val groups: List<KeePassDuplicateGroup>,
    val totalDuplicatesCount: Int,
    val totalGroupsCount: Int
) {
    val hasDuplicates: Boolean get() = groups.isNotEmpty()
}

/**
 * Execution result after in-place cleaning and moving redundant items to Recycle Bin.
 */
internal data class KeePassInPlaceCleanResult(
    val databaseId: Long,
    val mergedGroupsCount: Int,
    val movedToRecycleBinCount: Int,
    val recoveryRecordCreated: Boolean,
    val recoveryRecord: KeePassRecoveryRecord? = null
)

/**
 * Core engine for detecting and merging duplicate entries inside a single KeePass database.
 */
internal object KeePassInPlaceCleaner {

    /**
     * Checks if a host string represents an IP address (IPv4 or IPv6).
     */
    fun isIpAddress(host: String): Boolean {
        val h = host.trim().lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]")
        val parts = h.split('.')
        if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
            return true
        }
        return h.contains(':')
    }

    /**
     * Checks if a host is a local/LAN host or private network IP.
     */
    fun isLanOrLocalHost(host: String): Boolean {
        val h = host.trim().lowercase(Locale.ROOT).removePrefix("www.").removePrefix("[").removeSuffix("]")
        if (h == "localhost" ||
            h.endsWith(".local") ||
            h.endsWith(".lan") ||
            h.endsWith(".home.arpa") ||
            h.endsWith(".internal")
        ) {
            return true
        }
        val parts = h.split('.')
        if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
            val p0 = parts[0].toInt()
            val p1 = parts[1].toInt()
            if (p0 == 127) return true // 127.0.0.0/8 loopback
            if (p0 == 10) return true  // 10.0.0.0/8 private
            if (p0 == 172 && p1 in 16..31) return true // 172.16.0.0/12 private
            if (p0 == 192 && p1 == 168) return true // 192.168.0.0/16 private
            if (p0 == 169 && p1 == 254) return true // 169.254.0.0/16 link-local
            if (p0 == 100 && p1 in 64..127) return true // 100.64.0.0/10 Carrier-grade NAT (Tailscale CGNAT)
        }
        if (h == "::1" || h.startsWith("fe80:") || h.startsWith("fc00:") || h.startsWith("fd00:")) {
            return true
        }
        return false
    }

    /**
     * Normalizes a website URL into a canonical service endpoint key.
     *
     * Port and host isolation rules:
     * - Different port numbers MUST NOT be treated as duplicates.
     * - For LAN IPs, private networks, localhost, or raw IP addresses:
     *   Port numbers (including default HTTP 80 and HTTPS 443) are strictly preserved as part
     *   of the endpoint identity, because distinct local services almost always run on different
     *   ports on the exact same host/IP (e.g. 192.168.1.1:80 vs :8080 vs :9000).
     * - For public domain names (e.g. github.com):
     *   Standard web ports (80 / 443 or unspecified) normalize to the domain name so that http
     *   and https versions can be deduplicated. However, custom non-standard ports (e.g. :8080)
     *   are strictly preserved so different services on the same domain are not merged.
     */
    fun normalizeHost(value: String): String {
        val raw = value.trim()
        if (raw.isBlank()) return ""

        val hasScheme = raw.contains("://")
        val scheme = if (hasScheme) raw.substringBefore("://").lowercase(Locale.ROOT) else null
        val afterScheme = if (hasScheme) raw.substringAfter("://") else raw
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#').trim()
        if (authority.isBlank()) return ""

        val rawHost: String
        val explicitPort: Int?

        if (authority.startsWith('[') && authority.contains(']')) {
            rawHost = authority.substringAfter('[').substringBefore(']').trim()
            val afterBracket = authority.substringAfter(']')
            explicitPort = if (afterBracket.startsWith(':')) afterBracket.removePrefix(":").toIntOrNull() else null
        } else if (authority.contains(':')) {
            val beforeColon = authority.substringBeforeLast(':').trim()
            val afterColon = authority.substringAfterLast(':').trim()
            val parsedPort = afterColon.toIntOrNull()
            if (parsedPort != null) {
                rawHost = beforeColon
                explicitPort = parsedPort
            } else {
                rawHost = authority
                explicitPort = null
            }
        } else {
            rawHost = authority
            explicitPort = null
        }

        val cleanHost = rawHost.lowercase(Locale.ROOT).removePrefix("www.").trim('.')
        if (cleanHost.isBlank()) return ""

        val isLan = isLanOrLocalHost(cleanHost)
        val isIp = isIpAddress(cleanHost)

        val effectivePort: Int = when {
            explicitPort != null -> explicitPort
            scheme == "https" -> 443
            else -> 80
        }

        return if (isLan || isIp) {
            "$cleanHost:$effectivePort"
        } else {
            if (explicitPort != null && explicitPort != 80 && explicitPort != 443) {
                "$cleanHost:$explicitPort"
            } else {
                cleanHost
            }
        }
    }

    /**
     * Computes the identity cluster key for a password entry.
     *
     * [resolvePassword] must return the plaintext password: rows loaded from Room keep the Monica
     * ciphertext in [PasswordEntry.password], and AES/GCM uses a fresh IV per write, so comparing
     * the stored value would never cluster entries that share the same real password.
     */
    fun computeIdentityKey(
        entry: PasswordEntry,
        resolvePassword: (PasswordEntry) -> String = { it.password }
    ): String {
        val host = normalizeHost(entry.website)
        val username = DedupPasswordIdentity.normalizeUsername(entry.username)
        val title = DedupPasswordIdentity.normalizeText(entry.title)
        val packageName = DedupPasswordIdentity.normalizeText(entry.appPackageName)
        val loginType = entry.loginType.uppercase(Locale.ROOT).ifBlank { "PASSWORD" }
        val plainPassword = resolvePassword(entry)

        return when {
            host.isNotBlank() && username.isNotBlank() -> "site|$loginType|$host|$username"
            packageName.isNotBlank() && username.isNotBlank() -> "app|$loginType|$packageName|$username"
            title.isNotBlank() && username.isNotBlank() -> "title_user|$loginType|$title|$username"
            host.isNotBlank() && title.isNotBlank() -> "site_title|$loginType|$host|$title"
            title.isNotBlank() && plainPassword.isNotBlank() ->
                "title_pass|$loginType|$title|${secretFingerprint(plainPassword)}"
            else -> "entry|${entry.id}"
        }
    }

    /**
     * Stable non-reversible fingerprint so plaintext secrets never travel inside cluster keys.
     */
    private fun secretFingerprint(value: String): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /**
     * Calculates the completeness score for a password entry and its custom fields.
     */
    fun fieldCompletenessScore(entry: PasswordEntry, customFields: List<CustomField>): Int {
        return listOf(
            entry.title,
            entry.website,
            entry.username,
            entry.password,
            entry.notes,
            entry.appPackageName,
            entry.appName,
            entry.email,
            entry.phone,
            entry.addressLine,
            entry.city,
            entry.state,
            entry.zipCode,
            entry.country,
            entry.creditCardNumber,
            entry.creditCardHolder,
            entry.creditCardExpiry,
            entry.creditCardCVV,
            entry.authenticatorKey,
            entry.passkeyBindings,
            entry.sshKeyData,
            entry.ssoProvider,
            entry.wifiMetadata,
            entry.customIconValue.orEmpty()
        ).count { it.isNotBlank() } + customFields.count { it.title.isNotBlank() && it.value.isNotBlank() }
    }

    /**
     * Selects the best entry to keep as the primary item in a duplicate group based on policy.
     */
    fun selectKeeper(
        entries: List<PasswordEntry>,
        customFieldsByEntry: Map<Long, List<CustomField>>,
        policy: DedupConflictPolicy
    ): PasswordEntry {
        require(entries.isNotEmpty()) { "Entries cannot be empty" }
        val comparator = when (policy) {
            DedupConflictPolicy.MOST_COMPLETE -> compareBy<PasswordEntry> { fieldCompletenessScore(it, customFieldsByEntry[it.id].orEmpty()) }
                .thenBy { it.updatedAt.time }
                .thenBy { if (it.isFavorite) 1 else 0 }
            DedupConflictPolicy.NEWEST -> compareBy<PasswordEntry> { it.updatedAt.time }
                .thenBy { fieldCompletenessScore(it, customFieldsByEntry[it.id].orEmpty()) }
        }
        return entries.maxWithOrNull(comparator) ?: entries.first()
    }

    /**
     * Merges a group of duplicate password entries into the keeper entry,
     * filling in any blank fields on the keeper from the other entries.
     */
    fun mergePasswordGroup(
        keeper: PasswordEntry,
        entries: List<PasswordEntry>
    ): PasswordEntry {
        fun firstNonBlank(current: String, selector: (PasswordEntry) -> String): String {
            if (current.isNotBlank()) return current
            return entries.asSequence().map(selector).firstOrNull { it.isNotBlank() } ?: current
        }

        val iconSource = entries.firstOrNull { it.customIconValue?.isNotBlank() == true }
        return keeper.copy(
            title = firstNonBlank(keeper.title) { it.title },
            website = firstNonBlank(keeper.website) { it.website },
            username = firstNonBlank(keeper.username) { it.username },
            password = keeper.password.ifEmpty {
                entries.firstOrNull { it.password.isNotEmpty() }?.password.orEmpty()
            },
            notes = firstNonBlank(keeper.notes) { it.notes },
            isFavorite = entries.any { it.isFavorite },
            appPackageName = firstNonBlank(keeper.appPackageName) { it.appPackageName },
            appName = firstNonBlank(keeper.appName) { it.appName },
            email = firstNonBlank(keeper.email) { it.email },
            phone = firstNonBlank(keeper.phone) { it.phone },
            addressLine = firstNonBlank(keeper.addressLine) { it.addressLine },
            city = firstNonBlank(keeper.city) { it.city },
            state = firstNonBlank(keeper.state) { it.state },
            zipCode = firstNonBlank(keeper.zipCode) { it.zipCode },
            country = firstNonBlank(keeper.country) { it.country },
            creditCardNumber = firstNonBlank(keeper.creditCardNumber) { it.creditCardNumber },
            creditCardHolder = firstNonBlank(keeper.creditCardHolder) { it.creditCardHolder },
            creditCardExpiry = firstNonBlank(keeper.creditCardExpiry) { it.creditCardExpiry },
            creditCardCVV = firstNonBlank(keeper.creditCardCVV) { it.creditCardCVV },
            authenticatorKey = firstNonBlank(keeper.authenticatorKey) { it.authenticatorKey },
            passkeyBindings = firstNonBlank(keeper.passkeyBindings) { it.passkeyBindings },
            sshKeyData = firstNonBlank(keeper.sshKeyData) { it.sshKeyData },
            ssoProvider = firstNonBlank(keeper.ssoProvider) { it.ssoProvider },
            wifiMetadata = firstNonBlank(keeper.wifiMetadata) { it.wifiMetadata },
            customIconType = iconSource?.customIconType ?: keeper.customIconType,
            customIconValue = iconSource?.customIconValue ?: keeper.customIconValue,
            customIconUpdatedAt = iconSource?.customIconUpdatedAt ?: keeper.customIconUpdatedAt
        )
    }

    /**
     * Merges custom fields from all entries in the group into a unique list attached to the keeper.
     */
    fun mergeCustomFields(
        keeper: PasswordEntry,
        entries: List<PasswordEntry>,
        customFieldsByEntry: Map<Long, List<CustomField>>
    ): List<CustomField> {
        val orderedEntries = listOf(keeper) + entries.filter { it.id != keeper.id }
        val seenFingerprints = mutableSetOf<String>()
        var nextSortOrder = 0
        return orderedEntries
            .flatMap { entry ->
                customFieldsByEntry[entry.id]
                    .orEmpty()
                    .sortedWith(compareBy<CustomField> { it.sortOrder }.thenBy { it.id })
            }
            .mapNotNull { field ->
                if (field.title.isBlank()) return@mapNotNull null
                val fingerprint = listOf(
                    field.title.trim().lowercase(Locale.ROOT),
                    field.value,
                    field.isProtected.toString()
                ).joinToString("\u0000")
                if (!seenFingerprints.add(fingerprint)) {
                    null
                } else {
                    field.copy(id = 0, entryId = keeper.id, sortOrder = nextSortOrder++)
                }
            }
    }

    /**
     * Identifies which fields have conflicting distinct values among entries in a group.
     *
     * [resolvePassword] mirrors [computeIdentityKey]: the password column holds ciphertext for
     * persisted rows, so it must be resolved to plaintext before comparing values.
     */
    fun detectConflictFields(
        entries: List<PasswordEntry>,
        customFieldsByEntry: Map<Long, List<CustomField>>,
        strings: StringResolver? = null,
        resolvePassword: (PasswordEntry) -> String = { it.password }
    ): Set<String> {
        if (entries.size <= 1) return emptySet()

        fun label(resId: Int, defaultLabel: String): String =
            strings?.get(resId) ?: defaultLabel

        return buildSet {
            if (hasDistinctValues(entries) { DedupPasswordIdentity.normalizeText(it.title) }) {
                add(label(R.string.title, "Title"))
            }
            if (hasDistinctValues(entries) { DedupPasswordIdentity.normalizeWebsite(it.website) }) {
                add(label(R.string.website, "Website"))
            }
            if (hasDistinctValues(entries) { DedupPasswordIdentity.normalizeUsername(it.username) }) {
                add(label(R.string.username, "Username"))
            }
            if (hasDistinctValues(entries) { resolvePassword(it) }) {
                add(label(R.string.password, "Password"))
            }
            if (hasDistinctValues(entries) { it.notes.trim() }) {
                add(label(R.string.notes, "Notes"))
            }
            if (hasDistinctValues(entries) { it.authenticatorKey.trim() }) {
                add(label(R.string.item_type_authenticator, "Authenticator"))
            }

            val customFieldConflicts = entries.flatMap { customFieldsByEntry[it.id].orEmpty() }
                .filter { it.title.isNotBlank() }
                .groupBy { DedupPasswordIdentity.normalizeText(it.title) to it.isProtected }
                .values.any { fields -> fields.map { it.value }.filter { it.isNotEmpty() }.toSet().size > 1 }
            if (customFieldConflicts) {
                add(label(R.string.custom_fields, "Custom fields"))
            }
        }
    }

    private fun hasDistinctValues(entries: List<PasswordEntry>, selector: (PasswordEntry) -> String): Boolean {
        val nonBlank = entries.map(selector).filter { it.isNotBlank() }.toSet()
        return nonBlank.size > 1
    }

    /**
     * Scans password entries of a KeePass database and clusters them into duplicate groups.
     *
     * [resolvePassword] must return the plaintext password of an entry (see [computeIdentityKey]).
     */
    fun findDuplicateGroups(
        entries: List<PasswordEntry>,
        customFieldsByEntry: Map<Long, List<CustomField>>,
        policy: DedupConflictPolicy = DedupConflictPolicy.MOST_COMPLETE,
        strings: StringResolver? = null,
        resolvePassword: (PasswordEntry) -> String = { it.password }
    ): List<KeePassDuplicateGroup> {
        return entries
            .groupBy { computeIdentityKey(it, resolvePassword) }
            .filter { (_, group) -> group.size > 1 }
            .map { (key, group) ->
                val keeper = selectKeeper(group, customFieldsByEntry, policy)
                val duplicates = group.filter { it.id != keeper.id }
                val mergedEntry = mergePasswordGroup(keeper, group)
                val mergedCustomFields = mergeCustomFields(keeper, group, customFieldsByEntry)
                val conflicts = detectConflictFields(group, customFieldsByEntry, strings, resolvePassword)

                val displayTitle = keeper.title.ifBlank {
                    keeper.username.ifBlank {
                        keeper.website.ifBlank { strings?.get(R.string.dedup_merge_untitled_password) ?: "Untitled" }
                    }
                }
                val displaySubtitle = buildString {
                    if (keeper.username.isNotBlank()) append(keeper.username)
                    if (keeper.website.isNotBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(DedupPasswordIdentity.normalizeWebsite(keeper.website))
                    }
                }

                KeePassDuplicateGroup(
                    key = key,
                    displayTitle = displayTitle,
                    displaySubtitle = displaySubtitle,
                    keeper = keeper,
                    duplicates = duplicates,
                    mergedEntry = mergedEntry,
                    mergedCustomFields = mergedCustomFields,
                    conflictFields = conflicts
                )
            }
            .sortedWith(
                compareByDescending<KeePassDuplicateGroup> { it.duplicates.size }
                    .thenByDescending { it.conflictFields.isNotEmpty() }
                    .thenBy { it.displayTitle.lowercase(Locale.ROOT) }
            )
    }

    /**
     * Builds a clean preview from list of entries.
     *
     * [resolvePassword] must return the plaintext password of an entry (see [computeIdentityKey]).
     */
    fun buildPreview(
        databaseId: Long,
        entries: List<PasswordEntry>,
        customFieldsByEntry: Map<Long, List<CustomField>>,
        policy: DedupConflictPolicy = DedupConflictPolicy.MOST_COMPLETE,
        strings: StringResolver? = null,
        resolvePassword: (PasswordEntry) -> String = { it.password }
    ): KeePassInPlaceCleanPreview {
        val groups = findDuplicateGroups(entries, customFieldsByEntry, policy, strings, resolvePassword)
        val totalDuplicates = groups.sumOf { it.duplicates.size }
        return KeePassInPlaceCleanPreview(
            databaseId = databaseId,
            policy = policy,
            groups = groups,
            totalDuplicatesCount = totalDuplicates,
            totalGroupsCount = groups.size
        )
    }
}
