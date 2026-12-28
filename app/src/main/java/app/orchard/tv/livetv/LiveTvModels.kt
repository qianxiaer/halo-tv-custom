package app.orchard.tv.livetv

/** Single live TV channel aggregated across one or more backup stream URLs. */
data class LiveChannel(
    val name: String,
    val group: String,
    val logo: String?,
    val urls: List<String>,
)

/** Ordered channel group displayed in the live TV channel drawer. */
data class LiveGroup(
    val name: String,
    val channels: List<LiveChannel>,
)

/** Built-in or user-supplied IPTV playlist preset. */
data class LiveSourcePreset(
    val id: String,
    val label: String,
    val urls: List<String>,
)

/** Video scaling mode inside the full-screen TV viewport. */
enum class AspectMode(val key: String) {
    Fit("fit"),
    Fill("fill");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: Fit
    }
}

/** Why a channel line switch was triggered. */
enum class SwitchReason { Manual, Error, NoAudio, SuspiciousAd }

/** Live stream player status shown in the bottom OSD and loading state. */
sealed interface LivePlaybackState {
    data object Loading : LivePlaybackState
    data class SwitchingLine(val line: Int, val total: Int, val reason: SwitchReason = SwitchReason.Error) : LivePlaybackState
    data class Playing(val width: Int, val height: Int) : LivePlaybackState
    data class Error(val message: String) : LivePlaybackState
}
