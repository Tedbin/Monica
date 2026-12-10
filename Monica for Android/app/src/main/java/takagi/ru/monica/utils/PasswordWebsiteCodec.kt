package takagi.ru.monica.utils

import java.util.Locale

object PasswordWebsiteCodec {
    fun parse(rawValue: String): List<String> {
        val urls = rawValue
            .split(',', '，', '\n', '\r')
            .map { it.trim() }
            .filter { it.isNotBlank() }
        return urls.ifEmpty { listOf("") }
    }

    fun encode(urls: List<String>): String {
        return urls
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .joinToString(", ")
    }

    fun normalizeForDisplay(input: String): List<String> {
        return parse(input)
            .filter { it.isNotBlank() }
            .map(::normalizeSingle)
            .distinct()
    }

    fun normalizeSingleOrNull(input: String): String? {
        return normalizeForDisplay(input).firstOrNull()
    }

    fun normalizeForKey(value: String): String {
        val raw = value.trim()
        if (raw.isEmpty()) return ""
        return raw
            .lowercase(Locale.ROOT)
            .removePrefix("http://")
            .removePrefix("https://")
            .removePrefix("www.")
            .trimEnd('/')
    }

    fun normalizeSingle(value: String): String {
        return if (value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)
        ) {
            value
        } else {
            "https://$value"
        }
    }

    private val GENERIC_LOGIN_PATHS = setOf(
        "login", "signin", "sign_in", "auth", "oauth", "oauth2",
        "authorize", "session", "index.html", "index.htm", "index.php",
        "web", "default.aspx", "home", "portal"
    )

    private val IPV4_REGEX = Regex("^(?:[0-9]{1,3}\\.){3}[0-9]{1,3}$")

    /**
     * 判断一个字符串是否形如 URL（如带有协议、典型主机+端口、或域名结构）
     */
    fun isUrlLike(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("ftp://", ignoreCase = true)
        ) {
            return true
        }
        val hostCandidate = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
        if (hostCandidate.contains(':') && hostCandidate.substringAfterLast(':').all { it.isDigit() }) {
            return true
        }
        val tld = hostCandidate.substringAfterLast('.', "")
        if (tld.isNotBlank() && tld.length in 2..6 && tld.all { it.isLetter() }) {
            return true
        }
        return false
    }

    /**
     * 将原始 URL 提纯为简洁友好的主机展示名：
     * - 去除协议头 (http://, https://) 与 www.
     * - 针对默认端口（http 80 / https 443）进行静默隐藏
     * - 对所有非标准端口（如局域网服务 192.168.1.100:8080，nas.local:5000，git.corp.net:8443）完整保留
     * - 过滤掉 /login, /signin 等无意义认证路径；局域网无端口反代服务保留第一级有意义业务路径
     */
    fun formatFriendlyHost(rawUrl: String): String {
        val raw = rawUrl.trim()
        if (raw.isBlank()) return ""

        val scheme = when {
            raw.startsWith("https://", ignoreCase = true) -> "https"
            raw.startsWith("http://", ignoreCase = true) -> "http"
            else -> ""
        }

        val withoutScheme = if (scheme.isNotEmpty()) raw.substring(scheme.length + 3) else raw
        val hostPart = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val pathAndQuery = withoutScheme.substringAfter('/', "").substringBefore('#')
        val pathPart = pathAndQuery.substringBefore('?')

        val host: String
        val port: Int?
        if (hostPart.startsWith("[")) { // IPv6 地址，如 [::1]:8080
            val closingBracket = hostPart.indexOf(']')
            if (closingBracket != -1) {
                host = hostPart.substring(0, closingBracket + 1)
                val portStr = hostPart.substring(closingBracket + 1).removePrefix(":")
                port = portStr.toIntOrNull()
            } else {
                host = hostPart
                port = null
            }
        } else if (':' in hostPart) {
            host = hostPart.substringBefore(':')
            port = hostPart.substringAfterLast(':').toIntOrNull()
        } else {
            host = hostPart
            port = null
        }

        val cleanHost = host.trim().let {
            if (!IPV4_REGEX.matches(it) && !it.startsWith("[")) it.removePrefix("www.") else it
        }
        if (cleanHost.isBlank()) return raw

        // 默认端口静默隐藏：http 80 与 https 443
        val hasCustomPort = when {
            port == null -> false
            scheme == "http" && port == 80 -> false
            scheme == "https" && port == 443 -> false
            else -> true
        }

        val hostWithPort = if (hasCustomPort && port != null) {
            "$cleanHost:$port"
        } else {
            cleanHost
        }

        // 路径特征保留：仅针对无非标端口的局域网主机，保留一级非登录特征路径（例如 192.168.1.1/openwrt）
        val segments = pathPart.split('/').map { it.trim() }.filter { it.isNotBlank() }
        val isLocalNetwork = IPV4_REGEX.matches(cleanHost) || cleanHost == "localhost" ||
                cleanHost.endsWith(".local", ignoreCase = true) || cleanHost.endsWith(".lan", ignoreCase = true)

        if (!hasCustomPort && isLocalNetwork && segments.isNotEmpty()) {
            val firstSegment = segments[0]
            if (firstSegment.lowercase(Locale.ROOT) !in GENERIC_LOGIN_PATHS) {
                return "$hostWithPort/$firstSegment"
            }
        }

        return hostWithPort
    }

    /**
     * 格式化展示标题：
     * - 若 title 为空，使用主网址提纯出的名称；
     * - 若 title 形如 URL 或与 website 完全一致，执行智能美化（保留非标端口与特征路径）；
     * - 若用户填写了自定义业务标题（如“群晖NAS”、“家庭路由器”），100% 保持原样不篡改。
     */
    fun formatDisplayTitle(title: String, website: String): String {
        val trimmedTitle = title.trim()
        val primaryWebsite = parse(website).firstOrNull { it.isNotBlank() }.orEmpty()

        if (trimmedTitle.isEmpty()) {
            return if (primaryWebsite.isNotBlank()) formatFriendlyHost(primaryWebsite) else ""
        }

        val isSameAsWebsite = primaryWebsite.isNotBlank() && (
            trimmedTitle.equals(primaryWebsite, ignoreCase = true) ||
            normalizeForKey(trimmedTitle) == normalizeForKey(primaryWebsite)
        )

        if (isSameAsWebsite || isUrlLike(trimmedTitle)) {
            val formatted = formatFriendlyHost(trimmedTitle)
            if (formatted.isNotBlank()) {
                return formatted
            }
        }

        return trimmedTitle
    }

    /**
     * 解析多网址卡片摘要信息：
     * @return Pair(friendlyPrimaryUrl, extraCount)
     * 例如输入 "http://192.168.1.100:8080, https://nas.example.com"
     * 返回 ("192.168.1.100:8080", 1)
     */
    fun formatDisplayWebsiteSummary(rawWebsite: String): Pair<String, Int> {
        val urls = parse(rawWebsite).filter { it.isNotBlank() }
        if (urls.isEmpty()) return "" to 0
        val friendlyFirst = formatFriendlyHost(urls[0])
        val extraCount = urls.size - 1
        return friendlyFirst to extraCount
    }
}
