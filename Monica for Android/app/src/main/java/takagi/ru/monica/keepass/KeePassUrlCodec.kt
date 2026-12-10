package takagi.ru.monica.keepass

import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryValue
import takagi.ru.monica.utils.KeePassEntryResolutionContext
import takagi.ru.monica.utils.KeePassFieldReferenceResolver
import takagi.ru.monica.utils.PasswordWebsiteCodec
import java.util.Locale

/**
 * KeePass URL 编解码器与多网址兼容层。
 *
 * 写入时遵循 KP2A / KeePassXC 的标准方式持久化多个 URL：
 * - 主 URL 存储在 KeePass 标准字段 "URL"
 * - 附加 URL 依次存储在 "KP2A_URL", "KP2A_URL_1", "KP2A_URL_2", ...
 *
 * 读取时同时兼容：
 * - KeePassXC / KP2A 生成的 "KP2A_URL", "KP2A_URL_1", ...
 * - KeePassDX 生成的 "URL_1", "URL_2", ...
 * - 历史旧版本中可能写入标准 "URL" 字段的逗号分隔字符串
 */
object KeePassUrlCodec {

    private val KP2A_URL_REGEX = Regex("(?i)^kp2a_url(_?(\\d+))?$")
    private val KEEPASS_DX_URL_REGEX = Regex("(?i)^url_?(\\d+)$")

    const val FIELD_URL = "URL"
    const val FIELD_KP2A_URL = "KP2A_URL"

    /**
     * 判断字段名是否为 KeePassXC、KP2A 或 KeePassDX 生成的附加 URL 属性。
     * 例如：KP2A_URL, KP2A_URL_1, kp2a_url_2, URL_1, url_2 等（忽略大小写）。
     */
    fun isAdditionalUrlField(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        return KP2A_URL_REGEX.matches(trimmed) || KEEPASS_DX_URL_REGEX.matches(trimmed)
    }

    /**
     * 获取指定附加 URL 索引对应的 KP2A / KeePassXC 属性名。
     * @param additionalIndex 0-based 索引（对应全局第 2 个 URL，即第一个附加 URL）
     * 0 -> KP2A_URL
     * 1 -> KP2A_URL_1
     * 2 -> KP2A_URL_2
     */
    fun additionalUrlFieldName(additionalIndex: Int): String {
        require(additionalIndex >= 0) { "additionalIndex must be >= 0" }
        return if (additionalIndex == 0) {
            FIELD_KP2A_URL
        } else {
            "${FIELD_KP2A_URL}_$additionalIndex"
        }
    }

    /**
     * 将逗号/换行分隔的多网址字符串编码为 KeePassXC 格式的 Entry 字段列表。
     */
    fun toKeePassFields(rawWebsite: String): List<Pair<String, EntryValue>> {
        val urls = PasswordWebsiteCodec.parse(rawWebsite)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { PasswordWebsiteCodec.normalizeForKey(it).ifEmpty { it.lowercase(Locale.ROOT) } }
        return toKeePassFields(urls)
    }

    /**
     * 将 URL 列表编码为 KP2A / KeePassXC 标准格式的字段对：
     * - urls[0] -> "URL"
     * - urls[1] -> "KP2A_URL"
     * - urls[2] -> "KP2A_URL_1"
     * - urls[3] -> "KP2A_URL_2"
     * ...
     */
    fun toKeePassFields(urls: List<String>): List<Pair<String, EntryValue>> {
        val cleaned = urls
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { PasswordWebsiteCodec.normalizeForKey(it).ifEmpty { it.lowercase(Locale.ROOT) } }

        if (cleaned.isEmpty()) {
            return listOf(FIELD_URL to EntryValue.Plain(""))
        }

        val pairs = mutableListOf<Pair<String, EntryValue>>()
        pairs += FIELD_URL to EntryValue.Plain(cleaned[0])

        for (i in 1 until cleaned.size) {
            val additionalIndex = i - 1
            val fieldName = additionalUrlFieldName(additionalIndex)
            pairs += fieldName to EntryValue.Plain(cleaned[i])
        }
        return pairs
    }

    /**
     * 从 KeePass 条目中提取所有 URL 列表，按以下顺序解析与排序并去重：
     * 1. 标准 "URL"（或 "Url", "Website", "URI"）字段中的 URL，支持解析历史逗号分隔形式
     * 2. KP2A / KeePassXC 的 "KP2A_URL", "KP2A_URL_1", "KP2A_URL_2", ... 按序号排序
     * 3. KeePassDX 的 "URL_1", "URL_2", ... 按序号排序
     */
    internal fun extractUrls(
        entry: Entry,
        resolutionContext: KeePassEntryResolutionContext? = null
    ): List<String> {
        val standardUrl = KeePassFieldReferenceResolver.getFieldValueIgnoreCase(
            entry = entry,
            context = resolutionContext,
            "URL", "Url", "Website", "URI"
        )
        val customMap = entry.fields.entries.associate { (k, _) ->
            k to KeePassFieldReferenceResolver.getFieldValue(entry, k, resolutionContext)
        }
        return extractUrls(standardUrl, customMap)
    }

    /**
     * 根据主 URL 与自定义字段集合提取全部规范化去重的 URL 列表。
     */
    fun extractUrls(
        primaryUrl: String,
        customFields: Map<String, String>,
    ): List<String> {
        val primaryUrls = PasswordWebsiteCodec.parse(primaryUrl)
            .map { it.trim() }
            .filter { it.isNotBlank() }

        val kp2aFields = mutableListOf<Pair<Int, String>>()
        val dxFields = mutableListOf<Pair<Int, String>>()

        customFields.forEach { (key, value) ->
            val trimmedKey = key.trim()
            val kp2aMatch = KP2A_URL_REGEX.matchEntire(trimmedKey)
            if (kp2aMatch != null) {
                val indexStr = kp2aMatch.groupValues[2]
                val index = if (indexStr.isEmpty()) 0 else (indexStr.toIntOrNull() ?: 0)
                val trimmedVal = value.trim()
                if (trimmedVal.isNotBlank()) {
                    kp2aFields += index to trimmedVal
                }
                return@forEach
            }

            val dxMatch = KEEPASS_DX_URL_REGEX.matchEntire(trimmedKey)
            if (dxMatch != null) {
                val indexStr = dxMatch.groupValues[1]
                val index = indexStr.toIntOrNull() ?: 0
                val trimmedVal = value.trim()
                if (trimmedVal.isNotBlank()) {
                    dxFields += index to trimmedVal
                }
            }
        }

        val sortedKp2a = kp2aFields.sortedBy { it.first }.flatMap { PasswordWebsiteCodec.parse(it.second) }
        val sortedDx = dxFields.sortedBy { it.first }.flatMap { PasswordWebsiteCodec.parse(it.second) }

        val allCandidateUrls = mutableListOf<String>()
        allCandidateUrls.addAll(primaryUrls)
        allCandidateUrls.addAll(sortedKp2a)
        allCandidateUrls.addAll(sortedDx)

        val seen = mutableSetOf<String>()
        val distinctUrls = mutableListOf<String>()
        for (candidate in allCandidateUrls) {
            val key = PasswordWebsiteCodec.normalizeForKey(candidate).ifEmpty { candidate.lowercase(Locale.ROOT) }
            if (seen.add(key)) {
                distinctUrls.add(candidate)
            }
        }
        return distinctUrls
    }

    /**
     * 提取条目中的所有 URL 并使用 PasswordWebsiteCodec.encode 拼接为规范字符串。
     */
    internal fun extractUrlString(
        entry: Entry,
        resolutionContext: KeePassEntryResolutionContext? = null
    ): String {
        val urls = extractUrls(entry, resolutionContext)
        return PasswordWebsiteCodec.encode(urls)
    }
}
