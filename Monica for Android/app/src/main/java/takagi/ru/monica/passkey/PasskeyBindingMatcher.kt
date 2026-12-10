package takagi.ru.monica.passkey

import java.net.URI
import java.util.Locale
import takagi.ru.monica.data.PasswordEntry

data class PasskeyMatchingContext(
    val rpId: String = "",
    val rpName: String = "",
    val userName: String = "",
    val keepassDatabaseId: Long? = null,
    val keepassGroupPath: String? = null,
    val boundPasswordId: Long? = null,
) {
    fun isBlank(): Boolean =
        rpId.isBlank() && rpName.isBlank() && userName.isBlank() && boundPasswordId == null
}

data class ScoredPasswordEntry(
    val entry: PasswordEntry,
    val score: Int,
    val matchReason: String
)

object PasskeyBindingMatcher {

    private const val SCORE_BOUND_PASSWORD = 1000
    private const val SCORE_EXACT_DOMAIN = 100
    private const val SCORE_SUBDOMAIN = 70
    private const val SCORE_EXACT_USER = 50
    private const val SCORE_USER_PREFIX = 30
    private const val SCORE_TITLE_MATCH = 30
    private const val SCORE_APP_MATCH = 40
    private const val SCORE_EXACT_DATABASE = 20
    private const val SCORE_EXACT_GROUP = 15
    private const val MIN_RECOMMENDATION_THRESHOLD = 40

    fun matchCandidates(
        context: PasskeyMatchingContext,
        passwords: List<PasswordEntry>,
        threshold: Int = MIN_RECOMMENDATION_THRESHOLD
    ): Pair<List<ScoredPasswordEntry>, List<PasswordEntry>> {
        if (context.isBlank() || passwords.isEmpty()) {
            return Pair(emptyList(), passwords.sortedBy { it.title.lowercase(Locale.ROOT) })
        }

        val targetRpId = PasskeyRpIdNormalizer.normalize(context.rpId)
        val targetUserName = context.userName.trim().lowercase(Locale.ROOT)
        val targetRpName = context.rpName.trim().lowercase(Locale.ROOT)
        val rpIdMain = targetRpId?.substringBeforeLast('.')?.substringAfterLast('.') ?: ""

        val recommended = mutableListOf<ScoredPasswordEntry>()
        val others = mutableListOf<PasswordEntry>()

        for (entry in passwords) {
            var score = 0
            val reasons = mutableListOf<String>()

            // 0. 当前已绑定置顶
            if (context.boundPasswordId != null && entry.id == context.boundPasswordId) {
                score += SCORE_BOUND_PASSWORD
                reasons.add("当前已绑定")
            }

            // 1. 同数据库与分组匹配
            if (context.keepassDatabaseId != null && entry.keepassDatabaseId == context.keepassDatabaseId) {
                score += SCORE_EXACT_DATABASE
                reasons.add("相同数据库")
                if (!context.keepassGroupPath.isNullOrBlank() && entry.keepassGroupPath == context.keepassGroupPath) {
                    score += SCORE_EXACT_GROUP
                    reasons.add("相同分组")
                }
            }

            // 2. 域名比对
            val websiteHosts = extractHosts(entry.website)
            var domainMatched = false
            if (targetRpId != null && websiteHosts.isNotEmpty()) {
                if (websiteHosts.any { it == targetRpId }) {
                    score += SCORE_EXACT_DOMAIN
                    reasons.add("域名完全匹配")
                    domainMatched = true
                } else if (websiteHosts.any { it.endsWith(".$targetRpId") || targetRpId.endsWith(".$it") }) {
                    score += SCORE_SUBDOMAIN
                    reasons.add("子域名匹配")
                    domainMatched = true
                }
            }

            // 3. 账号比对
            val entryUser = entry.username.trim().lowercase(Locale.ROOT)
            if (targetUserName.isNotBlank() && entryUser.isNotBlank()) {
                if (entryUser == targetUserName) {
                    score += SCORE_EXACT_USER
                    reasons.add("账号完全匹配")
                } else if (
                    entryUser.substringBefore('@') == targetUserName.substringBefore('@') &&
                    entryUser.substringBefore('@').isNotBlank()
                ) {
                    score += SCORE_USER_PREFIX
                    reasons.add("账号前缀匹配")
                }
            }

            // 4. 标题与 RP 显示名比对
            val entryTitle = entry.title.trim().lowercase(Locale.ROOT)
            if (entryTitle.isNotBlank()) {
                if (targetRpName.isNotBlank() && (entryTitle == targetRpName || entryTitle.contains(targetRpName) || targetRpName.contains(entryTitle))) {
                    score += SCORE_TITLE_MATCH
                    reasons.add("名称匹配")
                } else if (rpIdMain.length >= 3 && entryTitle.contains(rpIdMain)) {
                    score += SCORE_TITLE_MATCH
                    reasons.add("域名主体匹配")
                }
            }

            // 5. 应用包名比对
            val entryPackage = entry.appPackageName.trim().lowercase(Locale.ROOT)
            if (entryPackage.isNotBlank() && targetRpId != null) {
                if (entryPackage.contains(targetRpId) || (rpIdMain.length >= 4 && entryPackage.contains(rpIdMain))) {
                    score += SCORE_APP_MATCH
                    reasons.add("应用包名匹配")
                }
            }

            if (score >= threshold) {
                val combinedReason = when {
                    reasons.contains("当前已绑定") -> "当前已绑定"
                    reasons.contains("域名完全匹配") && reasons.contains("账号完全匹配") -> "域名与账号完全匹配"
                    domainMatched && reasons.contains("账号完全匹配") -> "域名与账号匹配"
                    domainMatched -> reasons.firstOrNull { it.contains("域名") } ?: "域名匹配"
                    reasons.contains("账号完全匹配") -> "账号完全匹配"
                    else -> reasons.joinToString(" · ")
                }
                recommended.add(ScoredPasswordEntry(entry = entry, score = score, matchReason = combinedReason))
            } else {
                others.add(entry)
            }
        }

        val sortedRecommended = recommended.sortedWith(
            compareByDescending<ScoredPasswordEntry> { it.score }
                .thenBy { it.entry.title.lowercase(Locale.ROOT) }
        )
        val sortedOthers = others.sortedBy { it.title.lowercase(Locale.ROOT) }
        return Pair(sortedRecommended, sortedOthers)
    }

    private fun extractHosts(website: String): List<String> {
        if (website.isBlank()) return emptyList()
        return website.split('\n', ',', ' ', ';')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .mapNotNull { raw ->
                val fixed = if (raw.contains("://")) raw else "https://$raw"
                runCatching {
                    val uri = URI(fixed)
                    uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.")?.let {
                        PasskeyRpIdNormalizer.normalize(it)
                    }
                }.getOrNull()
            }
            .distinct()
    }
}
