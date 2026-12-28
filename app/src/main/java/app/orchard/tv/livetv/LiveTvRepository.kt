package app.orchard.tv.livetv

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Persists user playlist preset / custom M3U URL, caches fetched playlists on disk for instant
 * startup, and remembers the last watched channel and stream line index.
 */
object LiveTvRepository {
    private const val TAG = "LiveTvRepository"
    private const val PREFS = "livetv"
    private const val KEY_PRESET = "active_preset"
    private const val KEY_CUSTOM_URL = "custom_url"
    private const val KEY_LAST_CHANNEL = "last_channel"
    private const val KEY_LAST_LINE = "last_line"
    private const val KEY_ASPECT = "aspect_mode"
    private const val KEY_LAST_FETCH_MS = "last_fetch_ms"
    private const val KEY_BLOCKED_HOSTS = "blocked_hosts"
    private const val KEY_PREF_PREFIX = "pref_url_"
    private const val CACHE_MAX_AGE_MS = 6L * 60 * 60 * 1000L

    val PRESETS = listOf(
        LiveSourcePreset(
            id = "guovin_ipv4",
            label = "国内 IPv4 央卫源",
            urls = listOf(
                "https://raw.githubusercontent.com/Guovin/iptv-api/gd/output/ipv4/result.m3u",
                "https://gh-proxy.com/https://raw.githubusercontent.com/Guovin/iptv-api/gd/output/ipv4/result.m3u",
            ),
        ),
        LiveSourcePreset(
            id = "iptv_org_cn",
            label = "IPTV-org 公开源",
            urls = listOf(
                "https://iptv-org.github.io/iptv/countries/cn.m3u",
                "https://gh-proxy.com/https://iptv-org.github.io/iptv/countries/cn.m3u",
            ),
        ),
        LiveSourcePreset(
            id = "custom",
            label = "自定义订阅源",
            urls = emptyList(),
        ),
    )

    private val FALLBACK_M3U = """
        #EXTM3U
        #EXTINF:-1 group-title="央视频道",CCTV-1
        http://63.141.230.178:82/gslb/zbdq5.m3u8?id=cctv1hd
        #EXTINF:-1 group-title="央视频道",CCTV-1
        http://74.91.26.218:82/live/cctv1hd.m3u8
        #EXTINF:-1 group-title="央视频道",CCTV-1
        http://204.12.221.218:8181/3m1080p/cctv1.m3u8
        #EXTINF:-1 group-title="央视频道",CCTV-2
        http://74.91.26.218:82/live/cctv2hd.m3u8
        #EXTINF:-1 group-title="央视频道",CCTV-2
        http://204.12.221.218:8181/3m1080p/cctv2.m3u8
        #EXTINF:-1 group-title="央视频道",CCTV-3
        http://74.91.26.218:82/live/cctv3hd.m3u8
        #EXTINF:-1 group-title="央视频道",CCTV-4K
        http://198.204.240.250:82/live/cctv4k.m3u8
        #EXTINF:-1 group-title="央视频道",CCTV-6
        http://69.30.245.50/live/cctv6.m3u8
        #EXTINF:-1 group-title="央视频道",CCTV+ 1
        https://cd-live-stream.news.cctvplus.com/live/smil:CHANNEL1.smil/playlist.m3u8
        #EXTINF:-1 group-title="央视频道",CCTV+ 2
        https://cd-live-stream.news.cctvplus.com/live/smil:CHANNEL2.smil/playlist.m3u8
    """.trimIndent()

    /** Incremented when phone config updates the playlist source so open Live TV reloads immediately. */
    var configVersion by mutableIntStateOf(0)
        private set

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun cacheFile(context: Context): File =
        File(File(context.applicationContext.filesDir, "livetv"), "playlist.m3u")

    fun activePresetId(context: Context): String =
        prefs(context).getString(KEY_PRESET, null)?.takeIf { id -> PRESETS.any { it.id == id } } ?: PRESETS.first().id

    fun activePreset(context: Context): LiveSourcePreset {
        val id = activePresetId(context)
        return PRESETS.firstOrNull { it.id == id } ?: PRESETS.first()
    }

    fun customUrl(context: Context): String =
        prefs(context).getString(KEY_CUSTOM_URL, "").orEmpty().trim()

    fun aspectMode(context: Context): AspectMode =
        AspectMode.of(prefs(context).getString(KEY_ASPECT, null))

    fun setAspectMode(context: Context, mode: AspectMode) {
        prefs(context).edit { putString(KEY_ASPECT, mode.key) }
    }

    fun lastChannelName(context: Context): String? =
        prefs(context).getString(KEY_LAST_CHANNEL, null)

    fun lastLineIndex(context: Context): Int =
        prefs(context).getInt(KEY_LAST_LINE, 0).coerceAtLeast(0)

    fun saveLastSelection(context: Context, channelName: String, lineIndex: Int) {
        prefs(context).edit {
            putString(KEY_LAST_CHANNEL, channelName)
            putInt(KEY_LAST_LINE, lineIndex.coerceAtLeast(0))
        }
    }

    fun saveSourceConfig(context: Context, presetId: String, customUrl: String?) {
        val cleanedUrl = customUrl?.trim().orEmpty()
        val resolvedPreset = when {
            presetId == "custom" && cleanedUrl.isNotEmpty() -> "custom"
            PRESETS.any { it.id == presetId && it.id != "custom" } -> presetId
            cleanedUrl.isNotEmpty() -> "custom"
            else -> PRESETS.first().id
        }
        prefs(context).edit {
            putString(KEY_PRESET, resolvedPreset)
            if (customUrl != null) putString(KEY_CUSTOM_URL, cleanedUrl)
            remove(KEY_LAST_FETCH_MS)
        }
        runCatching { cacheFile(context).delete() }
        configVersion += 1
    }

    fun cyclePreset(context: Context): LiveSourcePreset {
        val custom = customUrl(context)
        val available = PRESETS.filter { it.id != "custom" || custom.isNotEmpty() }
        val currentIdx = available.indexOfFirst { it.id == activePresetId(context) }
        val next = available[(currentIdx + 1) % available.size]
        prefs(context).edit {
            putString(KEY_PRESET, next.id)
            remove(KEY_LAST_FETCH_MS)
        }
        runCatching { cacheFile(context).delete() }
        configVersion += 1
        return next
    }

    fun blockedHosts(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_BLOCKED_HOSTS, emptySet()).orEmpty()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun blockHosts(context: Context, hosts: Collection<String>): List<String> {
        val clean = hosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty()) return emptyList()
        val existing = blockedHosts(context)
        val merged = existing + clean
        prefs(context).edit { putStringSet(KEY_BLOCKED_HOSTS, merged) }
        return clean
    }

    fun clearBlockedHosts(context: Context) {
        prefs(context).edit { remove(KEY_BLOCKED_HOSTS) }
        configVersion += 1
    }

    fun savePreferredUrl(context: Context, channelName: String, url: String) {
        if (channelName.isBlank() || url.isBlank()) return
        prefs(context).edit { putString(KEY_PREF_PREFIX + channelName, url) }
    }

    fun preferredUrls(context: Context): Map<String, String> {
        val result = mutableMapOf<String, String>()
        for ((k, v) in prefs(context).all) {
            if (k.startsWith(KEY_PREF_PREFIX) && v is String && v.isNotBlank()) {
                result[k.removePrefix(KEY_PREF_PREFIX)] = v
            }
        }
        return result
    }

    suspend fun loadCached(context: Context): List<LiveGroup> = withContext(Dispatchers.IO) {
        filterWithPrefs(context, loadRawGroups(context))
    }

    suspend fun loadFiltered(context: Context): List<LiveGroup> = loadCached(context)

    private fun loadRawGroups(context: Context): List<LiveGroup> {
        val file = cacheFile(context)
        val cachedRaw = if (file.isFile) runCatching { file.readText() }.getOrNull() else null
        val parsed = cachedRaw?.let { M3uParser.parse(it) }.orEmpty()
        return if (parsed.isNotEmpty()) parsed else M3uParser.parse(FALLBACK_M3U)
    }

    private fun filterWithPrefs(context: Context, rawGroups: List<LiveGroup>): List<LiveGroup> {
        val filtered = StreamFilter.filterGroups(
            groups = rawGroups,
            blockedHosts = blockedHosts(context),
            preferredUrls = preferredUrls(context),
        )
        return if (filtered.isNotEmpty()) filtered else rawGroups
    }

    fun isCacheStale(context: Context): Boolean {
        val file = cacheFile(context)
        if (!file.isFile) return true
        val fetchedAt = prefs(context).getLong(KEY_LAST_FETCH_MS, 0L)
        return System.currentTimeMillis() - fetchedAt > CACHE_MAX_AGE_MS
    }

    suspend fun refresh(context: Context): List<LiveGroup> = withContext(Dispatchers.IO) {
        val presetId = activePresetId(context)
        val candidateUrls = if (presetId == "custom") {
            listOfNotNull(customUrl(context).takeIf { it.startsWith("http://") || it.startsWith("https://") })
        } else {
            PRESETS.firstOrNull { it.id == presetId }?.urls.orEmpty()
        }

        for (url in candidateUrls) {
            val body = fetchText(url) ?: continue
            val parsed = M3uParser.parse(body)
            if (parsed.isNotEmpty()) {
                runCatching {
                    val file = cacheFile(context)
                    file.parentFile?.mkdirs()
                    file.writeText(body)
                }
                prefs(context).edit { putLong(KEY_LAST_FETCH_MS, System.currentTimeMillis()) }
                Log.i(TAG, "Loaded ${parsed.sumOf { it.channels.size }} channels from $url")
                return@withContext filterWithPrefs(context, parsed)
            }
        }
        loadCached(context)
    }

    private fun fetchText(url: String): String? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 10_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android TV) HaloTV/4.0")
        }
        try {
            val code = conn.responseCode
            if (code in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                Log.w(TAG, "Fetch $url returned HTTP $code")
                null
            }
        } finally {
            conn.disconnect()
        }
    }.onFailure {
        Log.w(TAG, "Fetch $url failed: ${it.message}")
    }.getOrNull()
}
