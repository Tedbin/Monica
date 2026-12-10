package takagi.ru.monica.ui.password

import takagi.ru.monica.data.passwordProjectKey
import java.net.URI
import java.util.Locale
import takagi.ru.monica.data.PasswordEntry

enum class WebsiteStackMatchMode(val storageValue: String) {
    STRICT("strict"),
    RELAXED("relaxed")
}

private val COMMON_SECOND_LEVEL_DOMAINS = setOf(
    "ac",
    "co",
    "com",
    "edu",
    "gov",
    "mil",
    "net",
    "nom",
    "org"
)

private fun parseWebsiteStackMatchMode(mode: String): WebsiteStackMatchMode {
    return when (mode.lowercase(Locale.ROOT)) {
        WebsiteStackMatchMode.RELAXED.storageValue -> WebsiteStackMatchMode.RELAXED
        else -> WebsiteStackMatchMode.STRICT
    }
}

fun getPasswordInfoKey(entry: PasswordEntry): String = entry.passwordProjectKey()

fun buildPasswordSourceKey(entry: PasswordEntry): String {
    return when {
        !entry.bitwardenCipherId.isNullOrBlank() ->
            "bw:${entry.bitwardenVaultId}:${entry.bitwardenCipherId}"
        entry.bitwardenVaultId != null ->
            "bw-local:${entry.bitwardenVaultId}:${entry.bitwardenFolderId.orEmpty()}"
        entry.keepassDatabaseId != null ->
            "kp:${entry.keepassDatabaseId}:${entry.keepassGroupPath.orEmpty()}"
        entry.mdbxDatabaseId != null ->
            "mdbx:${entry.mdbxDatabaseId}:${entry.categoryId ?: "root"}"
        else -> "local:${entry.categoryId ?: "root"}"
    }
}

fun getPasswordNoteStackLabel(entry: PasswordEntry): String? {
    return entry.notes
        .lineSequence()
        .firstOrNull { it.isNotBlank() }
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

fun getGroupKeyForMode(
    entry: PasswordEntry,
    mode: String,
    websiteStackMatchMode: String = WebsiteStackMatchMode.STRICT.storageValue
): String {
    val noteLabel = getPasswordNoteStackLabel(entry)
    val website = normalizeWebsiteForStackGroupKey(entry.website, websiteStackMatchMode)
    val appName = entry.appName.trim()
    val packageName = entry.appPackageName.trim()
    val title = entry.title.trim()
    val idKey = "id-${entry.id}"

    return when (mode) {
        "folder" -> getPasswordFolderStackKey(entry)
        "note" -> noteLabel.takeUnless { it.isNullOrEmpty() } ?: idKey
        "website" -> website.takeUnless { it.isEmpty() } ?: idKey
        "app" -> appName.takeUnless { it.isEmpty() }
            ?: packageName.takeUnless { it.isEmpty() }
            ?: idKey
        "title" -> title.takeUnless { it.isEmpty() } ?: idKey
        else -> {
            noteLabel.takeUnless { it.isNullOrEmpty() }
                ?: website.takeUnless { it.isEmpty() }
                ?: appName.takeUnless { it.isEmpty() }
                ?: packageName.takeUnless { it.isEmpty() }
                ?: title.takeUnless { it.isEmpty() }
                ?: idKey
        }
    }
}

/** Stable folder identity for the password page. External database paths are preferred;
 * local categories fall back to their numeric id so same-named folders never merge. */
fun getPasswordFolderStackKey(entry: PasswordEntry): String {
    return when {
        entry.keepassDatabaseId != null ->
            "kp-folder:${entry.keepassDatabaseId}:${entry.keepassGroupPath.orEmpty().ifBlank { "root" }}"
        entry.bitwardenVaultId != null ->
            "bw-folder:${entry.bitwardenVaultId}:${entry.bitwardenFolderId.orEmpty().ifBlank { "root" }}"
        entry.mdbxDatabaseId != null ->
            "mdbx-folder:${entry.mdbxDatabaseId}:${entry.mdbxFolderId.orEmpty().ifBlank { "root" }}"
        entry.categoryId != null -> "local-folder:${entry.categoryId}"
        else -> "root"
    }
}

fun getPasswordFolderStackLabel(entry: PasswordEntry): String {
    val raw = when {
        !entry.keepassGroupPath.isNullOrBlank() -> entry.keepassGroupPath.orEmpty()
        !entry.bitwardenFolderId.isNullOrBlank() -> entry.bitwardenFolderId.orEmpty()
        !entry.mdbxFolderId.isNullOrBlank() -> entry.mdbxFolderId.orEmpty()
        entry.categoryId != null -> "Category ${entry.categoryId}"
        else -> "Root"
    }
    return raw.substringAfterLast('/').substringAfterLast('\\').ifBlank { "Root" }
}

fun getPasswordGroupTitle(
    entry: PasswordEntry,
    websiteStackMatchMode: String = WebsiteStackMatchMode.STRICT.storageValue
): String = getGroupKeyForMode(entry, "smart", websiteStackMatchMode)

private fun normalizeWebsiteStrict(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return ""
    val singleUrl = if (trimmed.contains(',')) trimmed.substringBefore(',').trim() else trimmed
    if (singleUrl.isBlank()) return ""

    val hasScheme = singleUrl.contains("://")
    val scheme = if (hasScheme) singleUrl.substringBefore("://").lowercase(Locale.ROOT) else null
    val afterScheme = if (hasScheme) singleUrl.substringAfter("://") else singleUrl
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

private fun normalizeWebsiteForInfoKey(value: String): String {
    val raw = value.trim()
    if (raw.isEmpty()) return ""
    return normalizeWebsiteStrict(raw)
}

private fun normalizeWebsiteForStackGroupKey(
    value: String,
    websiteStackMatchMode: String
): String {
    val raw = value.trim()
    if (raw.isEmpty()) return ""
    return when (parseWebsiteStackMatchMode(websiteStackMatchMode)) {
        WebsiteStackMatchMode.STRICT -> normalizeWebsiteStrict(raw)
        WebsiteStackMatchMode.RELAXED -> extractPrimaryDomain(raw) ?: raw
    }
}

private fun extractPrimaryDomain(raw: String): String? {
    val endpoint = normalizeWebsiteStrict(raw)
    if (endpoint.isBlank()) return null

    val rawHost = if (endpoint.contains(':') && endpoint.substringAfterLast(':').all { it.isDigit() }) {
        endpoint.substringBeforeLast(':')
    } else {
        endpoint
    }
    val portSuffix = if (rawHost != endpoint) ":" + endpoint.substringAfterLast(':') else ""

    if (isIpAddress(rawHost) || isLanOrLocalHost(rawHost)) {
        return endpoint
    }

    val labels = rawHost.split('.').filter { it.isNotBlank() }
    if (labels.size <= 2) return "$rawHost$portSuffix"

    val tld = labels.last()
    val secondLevel = labels[labels.lastIndex - 1]
    val thirdLevel = labels[labels.lastIndex - 2]

    val domain = if (isCountryCodeTld(tld) && secondLevel in COMMON_SECOND_LEVEL_DOMAINS) {
        "$thirdLevel.$secondLevel.$tld"
    } else {
        "$secondLevel.$tld"
    }
    return "$domain$portSuffix"
}

private fun extractHost(raw: String): String? {
    val endpoint = normalizeWebsiteStrict(raw)
    return endpoint.ifBlank { null }
}

private fun isCountryCodeTld(tld: String): Boolean =
    tld.length == 2 && tld.all { it in 'a'..'z' }

private fun isIpAddress(host: String): Boolean {
    val h = host.trim().lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]")
    val parts = h.split('.')
    if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
        return true
    }
    return h.contains(':')
}

private fun isLanOrLocalHost(host: String): Boolean {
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

enum class StackCardMode {
    AUTO,
    ALWAYS_EXPANDED;

    companion object {
        /** Maps persisted values; the short-lived NEVER_STACKED alias expands like ALWAYS_EXPANDED. */
        fun fromStorageValue(value: String?): StackCardMode = when {
            value.equals(ALWAYS_EXPANDED.name, ignoreCase = true) -> ALWAYS_EXPANDED
            value.equals("NEVER_STACKED", ignoreCase = true) -> ALWAYS_EXPANDED
            else -> AUTO
        }
    }
}
