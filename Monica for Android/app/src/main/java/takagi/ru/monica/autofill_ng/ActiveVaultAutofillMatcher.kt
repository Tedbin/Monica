package takagi.ru.monica.autofill_ng

import java.net.URL
import java.util.Locale
import takagi.ru.monica.data.model.PasswordUrlRules

/**
 * Package/host matcher for metadata-only active-vault candidates.
 *
 * The scoring rules intentionally mirror [BitwardenLikeAutofillMatcherNg]:
 * exact package/domain signals are required in strict mode, subdomain and base
 * domain are opt-in, and no match falls back to Room or to a previous vault.
 */
internal object ActiveVaultAutofillMatcher {
    private val PACKAGE_TOKEN_STOPWORDS = setOf(
        "com", "android", "app", "net", "org", "io",
        "mobile", "client", "common", "ui", "view", "service",
        "lib", "utils", "core", "main", "v2", "prod", "dev",
        "test", "debug",
    )

    private data class EntrySignals(
        val packages: Set<String>,
        val hosts: Set<String>,
        val roots: Set<String>,
        val label: String,
    )

    private enum class Reason {
        EXACT_PACKAGE,
        EXACT_DOMAIN,
        SUBDOMAIN,
        BASE_DOMAIN,
        PACKAGE_DOMAIN_COMBO,
        EXACT_APP_TITLE,
        PACKAGE_TOKEN_TITLE,
        HEURISTIC_FALLBACK,
    }

    fun rank(
        candidates: List<ActiveVaultAutofillCandidate>,
        packageName: String,
        webDomain: String?,
        appDisplayName: String?,
        config: ActiveVaultAutofillMatchConfig,
    ): List<ActiveVaultAutofillCandidate> {
        if (candidates.isEmpty() || config.maxSuggestions <= 0) return emptyList()

        val targetPackage = normalizePackageName(packageName)
        val targetPackageTokens = targetPackage
            ?.split('.')
            ?.filter { it.length >= 3 }
            ?.filter { it !in PACKAGE_TOKEN_STOPWORDS }
            ?.distinct()
            ?: emptyList()
        val targetHost = normalizeHost(webDomain)
        val targetUrl = webDomain?.trim().orEmpty()
        val preferDomainSignals = !targetHost.isNullOrBlank()
        val targetRoot = targetHost?.let(::extractBaseDomain)
        val targetLabel = normalizeLabel(appDisplayName)

        return candidates
            .mapNotNull { candidate ->
                score(
                    candidate = candidate,
                    targetPackage = targetPackage,
                    targetPackageTokens = targetPackageTokens,
                    targetHost = targetHost,
                    targetUrl = targetUrl,
                    preferDomainSignals = preferDomainSignals,
                    targetRoot = targetRoot,
                    targetLabel = targetLabel,
                    config = config,
                )
            }
            .sortedWith(
                compareByDescending<Pair<ActiveVaultAutofillCandidate, Int>> { it.second }
                    .thenBy { it.first.title.lowercase(Locale.ROOT) }
                    .thenBy { it.first.identity },
            )
            .take(config.maxSuggestions.coerceAtLeast(1))
            .map { it.first }
    }

    private fun score(
        candidate: ActiveVaultAutofillCandidate,
        targetPackage: String?,
        targetPackageTokens: List<String>,
        targetHost: String?,
        targetUrl: String,
        preferDomainSignals: Boolean,
        targetRoot: String?,
        targetLabel: String,
        config: ActiveVaultAutofillMatchConfig,
    ): Pair<ActiveVaultAutofillCandidate, Int>? {
        if (!targetHost.isNullOrBlank() && candidate.urlRules.isNotEmpty()) {
            // Explicit per-URL rules own the decision; no label/package fallback
            // may widen matching beyond what the user configured.
            val ruleScore = candidate.urlRules.maxOfOrNull { rule ->
                if (rule.mode == PasswordUrlRules.Mode.DEFAULT) {
                    score(
                        candidate = candidate.copy(website = rule.url, urlRules = emptyList()),
                        targetPackage = null,
                        targetPackageTokens = emptyList(),
                        targetHost = targetHost,
                        targetUrl = targetUrl,
                        preferDomainSignals = true,
                        targetRoot = targetRoot,
                        targetLabel = "",
                        config = config.copy(strictOnly = true, allowPackageMatch = false),
                    )?.second ?: 0
                } else {
                    PasswordUrlRuleMatcher.score(rule, targetUrl)
                }
            } ?: 0
            return if (ruleScore > 0) candidate to ruleScore else null
        }

        val signals = signals(candidate)
        val reasons = linkedSetOf<Reason>()
        var score = 0

        if (!preferDomainSignals &&
            config.allowPackageMatch &&
            !targetPackage.isNullOrBlank() &&
            targetPackage in signals.packages
        ) {
            score += 120
            reasons += Reason.EXACT_PACKAGE
        }

        if (!preferDomainSignals &&
            config.allowPackageMatch &&
            targetLabel.isNotBlank() &&
            targetLabel == signals.label
        ) {
            score += 95
            reasons += Reason.EXACT_APP_TITLE
        }

        if (!preferDomainSignals && config.allowPackageMatch && targetPackageTokens.isNotEmpty()) {
            val tokenMatched = targetPackageTokens.any { token -> signals.label.contains(token) }
            if (tokenMatched) {
                score += 70
                reasons += Reason.PACKAGE_TOKEN_TITLE
            }
        }

        if (!targetHost.isNullOrBlank() && signals.hosts.isNotEmpty()) {
            val exact = targetHost in signals.hosts
            val subdomain = signals.hosts.any { isSubdomainRelation(it, targetHost) }
            when {
                exact -> {
                    score += 140
                    reasons += Reason.EXACT_DOMAIN
                }

                subdomain && !config.exactDomainOnly && config.allowSubdomainMatch -> {
                    score += 115
                    reasons += Reason.SUBDOMAIN
                }

                subdomain && !config.allowSubdomainMatch -> Unit

                !config.exactDomainOnly &&
                    config.allowBaseDomainMatch &&
                    !targetRoot.isNullOrBlank() &&
                    targetRoot in signals.roots -> {
                    score += 100
                    reasons += Reason.BASE_DOMAIN
                }
            }
        }

        if (Reason.EXACT_PACKAGE in reasons &&
            (Reason.EXACT_DOMAIN in reasons ||
                Reason.SUBDOMAIN in reasons ||
                Reason.BASE_DOMAIN in reasons)
        ) {
            score += 30
            reasons += Reason.PACKAGE_DOMAIN_COMBO
        }

        if (!config.strictOnly && score == 0) {
            score = heuristicFallbackScore(
                candidate = candidate,
                targetPackage = if (preferDomainSignals || !config.allowPackageMatch) null else targetPackage,
                targetHost = targetHost,
            )
            if (score > 0) reasons += Reason.HEURISTIC_FALLBACK
        }

        if (score <= 0) return null
        if (config.strictOnly) {
            val strong = reasons.any {
                it == Reason.EXACT_PACKAGE ||
                    it == Reason.EXACT_DOMAIN ||
                    it == Reason.SUBDOMAIN ||
                    it == Reason.BASE_DOMAIN ||
                    it == Reason.EXACT_APP_TITLE
            }
            if (!strong) return null
        }
        return candidate to score
    }

    private fun heuristicFallbackScore(
        candidate: ActiveVaultAutofillCandidate,
        targetPackage: String?,
        targetHost: String?,
    ): Int {
        val hostToken = targetHost
            ?.substringBefore('.')
            ?.takeIf { it.length >= 3 }
        val packageToken = targetPackage
            ?.substringAfterLast('.')
            ?.takeIf { it.length >= 3 }
        val token = hostToken ?: packageToken ?: return 0
        val haystack = buildString {
            append(candidate.title.lowercase(Locale.ROOT))
            append(' ')
            append(candidate.userNameHint.lowercase(Locale.ROOT))
            append(' ')
            append(candidate.website.lowercase(Locale.ROOT))
        }
        return if (haystack.contains(token)) 55 else 0
    }

    private fun signals(candidate: ActiveVaultAutofillCandidate): EntrySignals {
        val website = candidate.website
        val packages = extractWebsiteTokens(website)
            .mapNotNull(::extractAndroidAppPackage)
            .toCollection(linkedSetOf())
        val hosts = extractWebsiteTokens(website)
            .mapNotNull(::normalizeHost)
            .toCollection(linkedSetOf())
        return EntrySignals(
            packages = packages,
            hosts = hosts,
            roots = hosts.map(::extractBaseDomain).toSet(),
            label = normalizeLabel(candidate.title),
        )
    }

    private fun normalizeLabel(value: String?): String {
        if (value.isNullOrBlank()) return ""
        return value.trim().lowercase(Locale.ROOT)
    }

    private fun normalizePackageName(value: String?): String? =
        value
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.removePrefix("androidapp://")
            ?.removePrefix("android-app://")
            ?.substringBefore(':')
            ?.substringBefore('/')
            ?.substringBefore('?')
            ?.substringBefore('#')
            ?.takeIf { it.isNotBlank() }

    private fun extractWebsiteTokens(value: String?): List<String> {
        if (value.isNullOrBlank()) return emptyList()
        return value
            .split(',', ';', '|', '\n', '\r', '\t')
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    private fun extractAndroidAppPackage(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val raw = value.trim().lowercase(Locale.ROOT)
        if (!raw.startsWith("androidapp://") && !raw.startsWith("android-app://")) return null
        return normalizePackageName(raw)
    }

    private fun normalizeHost(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val raw = value.trim().lowercase(Locale.ROOT)
        if (raw.startsWith("androidapp://")) return null

        val fullValue = if (raw.contains("://")) raw else "https://$raw"
        val parsedHost = runCatching { URL(fullValue).host }
            .getOrNull()
            ?.trim()
            ?.lowercase(Locale.ROOT)
        val fallbackHost = raw
            .substringBefore('/')
            .substringBefore(':')
            .trim()
            .lowercase(Locale.ROOT)
        return (parsedHost ?: fallbackHost)
            .removePrefix("www.")
            .trim('.')
            .takeIf { it.isNotBlank() }
    }

    private fun extractBaseDomain(host: String): String {
        val parts = host.split(".").filter { it.isNotBlank() }
        if (parts.size < 2) return host
        val twoPartTlds = setOf(
            "co.uk", "com.cn", "net.cn", "org.cn", "gov.cn", "ac.uk",
            "co.jp", "ne.jp", "or.jp", "com.au", "net.au", "org.au",
        )
        val lastTwo = parts.takeLast(2).joinToString(".")
        return if (parts.size >= 3 && lastTwo in twoPartTlds) {
            parts.takeLast(3).joinToString(".")
        } else {
            lastTwo
        }
    }

    private fun isSubdomainRelation(left: String, right: String): Boolean {
        if (left == right) return false
        return left.endsWith(".$right") || right.endsWith(".$left")
    }
}
