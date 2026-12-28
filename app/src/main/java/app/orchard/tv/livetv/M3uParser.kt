package app.orchard.tv.livetv

/**
 * Pure Kotlin parser for `#EXTM3U` and domestic `name,url` (`#genre#`) IPTV playlists.
 * Aggregates duplicate channels into multi-line [LiveChannel] entries and prioritizes CCTV.
 */
object M3uParser {
    private val attrRegex = Regex("""([a-zA-Z0-9_-]+)="([^"]*)"""")
    private val cctvNumberRegex = Regex("""^CCTV[- ]?(\d+)(\+?)$""", RegexOption.IGNORE_CASE)
    private val cctvNormRegex = Regex("""^CCTV[- ]?(\d+\+?|4K|8K)$""", RegexOption.IGNORE_CASE)
    private val cctvPlusRegex = Regex("""^CCTV\+?\s*(\d+)$""", RegexOption.IGNORE_CASE)

    private data class RawItem(
        val name: String,
        val group: String,
        val logo: String?,
        val url: String,
    )

    fun parse(raw: String): List<LiveGroup> {
        if (raw.isBlank()) return emptyList()
        val items = mutableListOf<RawItem>()
        val lines = raw.lineSequence()
        var pendingName: String? = null
        var pendingGroup: String? = null
        var pendingLogo: String? = null
        var txtGroup = "其他频道"

        for (rawLine in lines) {
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTM3U", ignoreCase = true)) continue
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                val attrs = mutableMapOf<String, String>()
                for (match in attrRegex.findAll(line)) {
                    attrs[match.groupValues[1].lowercase()] = match.groupValues[2].trim()
                }
                val commaIdx = line.lastIndexOf(',')
                val title = if (commaIdx >= 0 && commaIdx + 1 < line.length) {
                    line.substring(commaIdx + 1).trim()
                } else {
                    ""
                }
                pendingName = title.ifEmpty { attrs["tvg-name"].orEmpty().ifEmpty { attrs["tvg-id"].orEmpty() } }
                pendingGroup = attrs["group-title"]?.takeIf { it.isNotEmpty() }
                pendingLogo = attrs["tvg-logo"]?.takeIf { it.isNotEmpty() }
                continue
            }
            if (line.startsWith("#")) continue

            if (line.endsWith(",#genre#", ignoreCase = true)) {
                txtGroup = line.substringBeforeLast(",#genre#").trim().ifEmpty { "其他频道" }
                pendingName = null
                pendingGroup = null
                pendingLogo = null
                continue
            }

            if (isStreamUrl(line)) {
                val name = cleanDisplayName(pendingName.orEmpty())
                val group = normalizeGroup(pendingGroup ?: txtGroup, name)
                if (isValidEntry(name, group, line)) {
                    items += RawItem(name = name, group = group, logo = pendingLogo, url = line)
                }
                pendingName = null
                pendingGroup = null
                pendingLogo = null
                continue
            }

            // Domestic TXT format: "CCTV-1,http://..."
            val comma = line.indexOf(',')
            if (comma > 0) {
                val candidateName = cleanDisplayName(line.substring(0, comma))
                val candidateUrl = line.substring(comma + 1).trim()
                if (isStreamUrl(candidateUrl)) {
                    val group = normalizeGroup(txtGroup, candidateName)
                    if (isValidEntry(candidateName, group, candidateUrl)) {
                        items += RawItem(name = candidateName, group = group, logo = null, url = candidateUrl)
                    }
                }
            }
            pendingName = null
            pendingGroup = null
            pendingLogo = null
        }

        if (items.isEmpty()) return emptyList()

        // Group channels while merging identical channels (same group + normalized name) into multi-line entries.
        val grouped = linkedMapOf<String, LinkedHashMap<String, MutableChannel>>()
        for (item in items) {
            val map = grouped.getOrPut(item.group) { linkedMapOf() }
            val key = channelMergeKey(item.name)
            val existing = map[key]
            if (existing == null) {
                map[key] = MutableChannel(
                    name = preferredDisplayName(item.name),
                    group = item.group,
                    logo = item.logo,
                    urls = linkedSetOf(item.url),
                )
            } else {
                existing.urls.add(item.url)
                if (existing.logo == null && item.logo != null) existing.logo = item.logo
            }
        }

        return grouped.entries
            .sortedWith(compareBy<Map.Entry<String, *>> { groupPriority(it.key) }.thenBy { it.key })
            .map { (groupName, channelsMap) ->
                val channels = channelsMap.values
                    .map { LiveChannel(it.name, it.group, it.logo, it.urls.toList()) }
                    .sortedWith(compareBy<LiveChannel> { channelPriority(it.name) }.thenBy { it.name })
                LiveGroup(groupName, channels)
            }
    }

    private class MutableChannel(
        val name: String,
        val group: String,
        var logo: String?,
        val urls: LinkedHashSet<String>,
    )

    private fun isStreamUrl(value: String): Boolean =
        value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)

    private fun cleanDisplayName(raw: String): String =
        raw.replace(Regex("""\s*\[[^\]]*]"""), "").replace(Regex("""\s+"""), " ").trim()

    private fun isValidEntry(name: String, group: String, url: String): Boolean {
        if (name.isBlank() || !isStreamUrl(url)) return false
        val combined = "$group $name"
        if (combined.contains("更新时间") || combined.contains("公告") || combined.contains("说明") || combined.contains("失效")) {
            return false
        }
        return true
    }

    private fun normalizeGroup(rawGroup: String, channelName: String): String {
        val cleaned = rawGroup.replace(Regex("""^[^\p{L}\p{N}]+"""), "").trim()
        val upperName = channelName.uppercase()
        if (upperName.startsWith("CCTV") || upperName.startsWith("CGTN") || cleaned.contains("央视") || cleaned.contains("中央")) {
            return "央视频道"
        }
        if (cleaned.contains("卫视") || channelName.contains("卫视")) return "卫视频道"
        return cleaned.ifEmpty { "其他频道" }
    }

    private fun channelMergeKey(name: String): String {
        val compact = name.replace(Regex("""\s*\(\d+p\)\s*""", RegexOption.IGNORE_CASE), "")
            .replace("高清", "")
            .replace("超清", "")
            .replace("HD", "", ignoreCase = true)
            .trim()
        cctvNormRegex.matchEntire(compact)?.let { return "CCTV-${it.groupValues[1].uppercase()}" }
        return compact.uppercase()
    }

    private fun preferredDisplayName(name: String): String {
        val trimmed = name.replace(Regex("""\s*\(\d+p\)\s*""", RegexOption.IGNORE_CASE), "").trim()
        cctvNormRegex.matchEntire(trimmed)?.let { return "CCTV-${it.groupValues[1].uppercase()}" }
        return trimmed.ifEmpty { name }
    }

    private fun groupPriority(group: String): Int = when {
        group == "央视频道" -> 0
        group == "卫视频道" -> 1
        group.contains("电影") || group.contains("影视") -> 2
        group.contains("体育") -> 3
        else -> 10
    }

    private fun channelPriority(name: String): Int {
        val upper = name.uppercase()
        cctvNumberRegex.matchEntire(upper)?.let { m ->
            val num = m.groupValues[1].toIntOrNull() ?: 99
            val plus = if (m.groupValues[2].isNotEmpty()) 1 else 0
            return num * 10 + plus
        }
        if (upper.startsWith("CCTV-4K")) return 200
        if (upper.startsWith("CCTV-8K")) return 210
        if (upper.startsWith("CCTV+")) {
            val num = cctvPlusRegex.matchEntire(upper)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 9
            return 300 + num
        }
        if (upper.startsWith("CCTV")) return 400
        if (upper.startsWith("CGTN")) return 500
        return 1000
    }
}
