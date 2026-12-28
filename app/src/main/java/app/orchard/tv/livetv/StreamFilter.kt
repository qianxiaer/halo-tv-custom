package app.orchard.tv.livetv

import java.net.URI

/**
 * Pure Kotlin helpers to filter blocked stream hosts, prioritize verified clean lines,
 * and flag suspicious HLS VOD/discontinuity playlists commonly used for injected ads.
 */
object StreamFilter {

    fun extractHost(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val host = runCatching { URI(trimmed).host }.getOrNull()
            ?: Regex("""^[a-zA-Z]+://(?:\[([^\]]+)]|([^/:?#]+))""").find(trimmed)?.let {
                it.groupValues[1].ifEmpty { it.groupValues[2] }
            }
        return host?.trim('[', ']')?.lowercase()?.takeIf { it.isNotEmpty() }
    }

    fun filterGroups(
        groups: List<LiveGroup>,
        blockedHosts: Set<String>,
        preferredUrls: Map<String, String>,
    ): List<LiveGroup> {
        val normalizedBlocked = blockedHosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        return groups.mapNotNull { group ->
            val filteredChannels = group.channels.mapNotNull { ch ->
                val cleanUrls = if (normalizedBlocked.isEmpty()) {
                    ch.urls
                } else {
                    ch.urls.filter { url ->
                        val h = extractHost(url)
                        h == null || h !in normalizedBlocked
                    }
                }
                if (cleanUrls.isEmpty()) return@mapNotNull null
                val preferred = preferredUrls[ch.name]
                val orderedUrls = if (preferred != null && preferred in cleanUrls && cleanUrls.first() != preferred) {
                    listOf(preferred) + cleanUrls.filter { it != preferred }
                } else {
                    cleanUrls
                }
                ch.copy(urls = orderedUrls)
            }
            if (filteredChannels.isEmpty()) null else group.copy(channels = filteredChannels)
        }
    }

    /**
     * Flags playlists that look like looped VOD ad clips or carry discontinuity ad-insertion markers.
     * Note: Master playlists (`#EXT-X-STREAM-INF`) do not trigger this check.
     */
    fun isSuspiciousPlaylist(body: String): Boolean {
        val trimmed = body.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (!trimmed.startsWith("#EXTM3U", ignoreCase = true)) return false
        val upper = trimmed.uppercase()
        if (upper.contains("#EXT-X-STREAM-INF")) return false
        return upper.contains("#EXT-X-ENDLIST") ||
            upper.contains("#EXT-X-PLAYLIST-TYPE:VOD") ||
            upper.contains("#EXT-X-DISCONTINUITY")
    }
}
