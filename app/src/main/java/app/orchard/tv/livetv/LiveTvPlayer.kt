package app.orchard.tv.livetv

import android.content.Context
import android.util.Log
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Media3 ExoPlayer wrapper for live TV streams with automatic multi-line fallback,
 * 302 host tracking, HLS ad/VOD pre-screening, and automatic skipping of silent lines.
 */
@OptIn(UnstableApi::class)
class LiveTvPlayer(
    context: Context,
    private val scope: CoroutineScope,
    private val failedLabel: String,
    private val onLineChanged: (channelName: String, lineIndex: Int) -> Unit,
    private val onGoodLineConfirmed: (channelName: String, url: String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val httpFactory = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(6_000)
        .setReadTimeoutMs(8_000)
        .setUserAgent(USER_AGENT)

    private val defaultSourceFactory = DefaultMediaSourceFactory(httpFactory)
        .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(1))

    private val hlsSourceFactory = HlsMediaSource.Factory(httpFactory)
        .setAllowChunklessPreparation(true)
        .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(1))

    val player: ExoPlayer = ExoPlayer.Builder(
        appContext,
        DefaultRenderersFactory(appContext).setEnableDecoderFallback(true),
    )
        .setMediaSourceFactory(defaultSourceFactory)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(1_500, 12_000, 800, 1_500)
                .build(),
        )
        .build()

    var state by mutableStateOf<LivePlaybackState>(LivePlaybackState.Loading)
        private set
    var lineIndex by mutableIntStateOf(0)
        private set
    var videoWidth by mutableIntStateOf(0)
        private set
    var videoHeight by mutableIntStateOf(0)
        private set
    var currentUrl by mutableStateOf<String?>(null)
        private set
    var currentHosts by mutableStateOf<Set<String>>(emptySet())
        private set

    private var currentChannel: LiveChannel? = null
    private var triedCurrentAsHls = false
    private var attemptsOnChannel = 0
    private var lineToken = 0
    private var probeJob: Job? = null
    private var watchdogJob: Job? = null
    private var audioCheckJob: Job? = null
    private var goodConfirmJob: Job? = null
    private var attachedView: TextureView? = null
    private var released = false

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (released) return
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    if (state !is LivePlaybackState.SwitchingLine) {
                        state = LivePlaybackState.Loading
                    }
                }
                Player.STATE_READY -> {
                    watchdogJob?.cancel()
                    state = LivePlaybackState.Playing(videoWidth, videoHeight)
                    scheduleAudioAndQualityChecks()
                }
                Player.STATE_ENDED -> tryNextLineOrFail("stream ended", SwitchReason.Error)
                else -> Unit
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (released) return
            if (hasSelectedAudio(tracks)) {
                audioCheckJob?.cancel()
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (released) return
            if (videoSize.width > 0 && videoSize.height > 0) {
                videoWidth = videoSize.width
                videoHeight = videoSize.height
                if (player.playbackState == Player.STATE_READY) {
                    state = LivePlaybackState.Playing(videoWidth, videoHeight)
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (released) return
            Log.w(TAG, "Stream error on ${currentChannel?.name} line=$lineIndex: ${error.errorCodeName}", error)
            val channel = currentChannel ?: return
            val url = channel.urls.getOrNull(lineIndex)
            if (!triedCurrentAsHls && url != null && error.cause is UnrecognizedInputFormatException) {
                triedCurrentAsHls = true
                playUrl(url, forceHls = true)
                return
            }
            tryNextLineOrFail(error.errorCodeName, SwitchReason.Error)
        }
    }

    init {
        player.addListener(listener)
        player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
    }

    fun attachTextureView(view: TextureView) {
        if (released || attachedView === view) return
        attachedView = view
        player.setVideoTextureView(view)
    }

    fun play(channel: LiveChannel, startLine: Int = 0) {
        if (released || channel.urls.isEmpty()) {
            cancelTimers()
            state = LivePlaybackState.Error(failedLabel)
            return
        }
        currentChannel = channel
        attemptsOnChannel = 0
        lineIndex = startLine.coerceIn(0, channel.urls.lastIndex)
        videoWidth = 0
        videoHeight = 0
        startCurrentLine(isSwitch = false, reason = SwitchReason.Manual)
    }

    fun switchLine(delta: Int): Boolean {
        val channel = currentChannel ?: return false
        if (channel.urls.size <= 1) return false
        attemptsOnChannel = 0
        lineIndex = (lineIndex + delta + channel.urls.size) % channel.urls.size
        startCurrentLine(isSwitch = true, reason = SwitchReason.Manual)
        return true
    }

    fun retryCurrent() {
        val channel = currentChannel ?: return
        play(channel, lineIndex)
    }

    private fun startCurrentLine(isSwitch: Boolean, reason: SwitchReason) {
        val channel = currentChannel ?: return
        val url = channel.urls.getOrNull(lineIndex) ?: return
        cancelTimers()
        val token = ++lineToken
        attemptsOnChannel += 1
        currentUrl = url
        currentHosts = setOfNotNull(StreamFilter.extractHost(url))
        triedCurrentAsHls = url.contains(".m3u8", ignoreCase = true)
        state = if (isSwitch) LivePlaybackState.SwitchingLine(lineIndex + 1, channel.urls.size, reason) else LivePlaybackState.Loading
        onLineChanged(channel.name, lineIndex)

        probeJob = scope.launch {
            val probe = withContext(Dispatchers.IO) { probeStream(url) }
            if (released || token != lineToken) return@launch
            if (probe.hosts.isNotEmpty()) currentHosts = currentHosts + probe.hosts
            if (probe.suspiciousAd && attemptsOnChannel < channel.urls.size) {
                Log.i(TAG, "Skipping suspicious ad/VOD playlist for ${channel.name} line=$lineIndex")
                tryNextLineOrFail("suspicious playlist", SwitchReason.SuspiciousAd)
                return@launch
            }
            val effectiveUrl = probe.finalUrl ?: url
            triedCurrentAsHls = effectiveUrl.contains(".m3u8", ignoreCase = true) || probe.isHls
            playUrl(effectiveUrl, forceHls = triedCurrentAsHls)
            armWatchdog(channel.name, lineIndex, token)
        }
    }

    private fun playUrl(url: String, forceHls: Boolean) {
        val item = MediaItem.fromUri(url)
        if (forceHls) {
            player.setMediaSource(hlsSourceFactory.createMediaSource(item))
        } else {
            player.setMediaSource(defaultSourceFactory.createMediaSource(item))
        }
        player.prepare()
        player.playWhenReady = true
    }

    private fun armWatchdog(channelName: String, watchedLine: Int, token: Int) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            delay(LINE_TIMEOUT_MS)
            if (released || token != lineToken) return@launch
            val ch = currentChannel ?: return@launch
            if (ch.name == channelName && lineIndex == watchedLine && player.playbackState != Player.STATE_READY) {
                Log.w(TAG, "Watchdog timeout for $channelName line=$watchedLine")
                tryNextLineOrFail("timeout", SwitchReason.Error)
            }
        }
    }

    private fun scheduleAudioAndQualityChecks() {
        val channel = currentChannel ?: return
        val url = currentUrl ?: return
        val token = lineToken

        audioCheckJob?.cancel()
        audioCheckJob = scope.launch {
            delay(AUDIO_CHECK_DELAY_MS)
            if (released || token != lineToken || player.playbackState != Player.STATE_READY) return@launch
            if (!hasSelectedAudio(player.currentTracks)) {
                if (attemptsOnChannel < channel.urls.size) {
                    Log.w(TAG, "No supported audio track on ${channel.name} line=$lineIndex; switching")
                    tryNextLineOrFail("no audio track", SwitchReason.NoAudio)
                    return@launch
                }
            }
        }

        goodConfirmJob?.cancel()
        goodConfirmJob = scope.launch {
            delay(GOOD_CONFIRM_MS)
            if (released || token != lineToken || player.playbackState != Player.STATE_READY) return@launch
            if (hasSelectedAudio(player.currentTracks)) {
                onGoodLineConfirmed(channel.name, url)
            }
        }
    }

    private fun hasSelectedAudio(tracks: Tracks): Boolean =
        tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }

    private fun tryNextLineOrFail(reason: String, switchReason: SwitchReason) {
        cancelTimers()
        val channel = currentChannel ?: return
        if (attemptsOnChannel < channel.urls.size) {
            lineIndex = (lineIndex + 1) % channel.urls.size
            Log.i(TAG, "Auto-switching ${channel.name} to line $lineIndex ($reason)")
            startCurrentLine(isSwitch = true, reason = switchReason)
        } else {
            state = LivePlaybackState.Error(failedLabel)
        }
    }

    private fun cancelTimers() {
        probeJob?.cancel()
        watchdogJob?.cancel()
        audioCheckJob?.cancel()
        goodConfirmJob?.cancel()
    }

    private data class ProbeResult(
        val finalUrl: String? = null,
        val hosts: Set<String> = emptySet(),
        val isHls: Boolean = false,
        val suspiciousAd: Boolean = false,
    )

    private fun probeStream(startUrl: String): ProbeResult {
        val hosts = linkedSetOf<String>()
        StreamFilter.extractHost(startUrl)?.let(hosts::add)
        var current = startUrl
        repeat(4) {
            val conn = runCatching {
                (URL(current).openConnection() as HttpURLConnection).apply {
                    connectTimeout = PROBE_TIMEOUT_MS
                    readTimeout = PROBE_TIMEOUT_MS
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", USER_AGENT)
                }
            }.getOrNull() ?: return ProbeResult(finalUrl = current, hosts = hosts)

            try {
                val code = conn.responseCode
                if (code in 300..308 && code != 304) {
                    val location = conn.getHeaderField("Location")?.trim()
                    if (!location.isNullOrEmpty()) {
                        val next = runCatching { URL(URL(current), location).toString() }.getOrNull()
                        if (next != null) {
                            StreamFilter.extractHost(next)?.let(hosts::add)
                            current = next
                            return@repeat
                        }
                    }
                }
                val contentType = conn.contentType?.lowercase().orEmpty()
                val looksLikePlaylist = contentType.contains("mpegurl") || current.contains(".m3u8", ignoreCase = true)
                if (code in 200..299 && looksLikePlaylist) {
                    val buf = ByteArray(4096)
                    val read = conn.inputStream.use { it.read(buf) }
                    if (read > 0) {
                        val head = String(buf, 0, read, Charsets.UTF_8)
                        val suspicious = StreamFilter.isSuspiciousPlaylist(head)
                        return ProbeResult(
                            finalUrl = current,
                            hosts = hosts,
                            isHls = head.trimStart().startsWith("#EXTM3U", ignoreCase = true),
                            suspiciousAd = suspicious,
                        )
                    }
                }
                return ProbeResult(finalUrl = current, hosts = hosts)
            } catch (_: Throwable) {
                return ProbeResult(finalUrl = current, hosts = hosts)
            } finally {
                conn.disconnect()
            }
        }
        return ProbeResult(finalUrl = current, hosts = hosts)
    }

    fun release() {
        if (released) return
        released = true
        cancelTimers()
        player.removeListener(listener)
        runCatching { player.clearVideoTextureView(attachedView) }
        attachedView = null
        player.release()
    }

    private companion object {
        const val TAG = "LiveTvPlayer"
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android TV) HaloTV/4.0"
        const val PROBE_TIMEOUT_MS = 3_000
        const val LINE_TIMEOUT_MS = 10_000L
        const val AUDIO_CHECK_DELAY_MS = 2_500L
        const val GOOD_CONFIRM_MS = 12_000L
    }
}
