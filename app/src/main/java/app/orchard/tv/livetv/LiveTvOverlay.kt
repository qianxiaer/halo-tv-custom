package app.orchard.tv.livetv

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.KeyEvent as NativeKeyEvent
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.orchard.tv.R
import app.orchard.tv.ui.components.Pressable
import app.orchard.tv.ui.components.consumeTaps
import app.orchard.tv.ui.components.dismissOnTap
import app.orchard.tv.ui.components.isSelect
import app.orchard.tv.ui.components.liquidGlass
import app.orchard.tv.ui.theme.Glyph
import app.orchard.tv.ui.theme.GlyphIcon
import app.orchard.tv.ui.theme.Motion
import app.orchard.tv.ui.theme.Palette
import app.orchard.tv.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun LiveTvOverlay(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val failedLabel = stringResource(R.string.livetv_failed)
    val allLabel = stringResource(R.string.livetv_all_channels)

    val livePlayer = remember {
        LiveTvPlayer(
            context = context,
            scope = scope,
            failedLabel = failedLabel,
            onLineChanged = { name, line -> LiveTvRepository.saveLastSelection(context, name, line) },
            onGoodLineConfirmed = { name, url -> LiveTvRepository.savePreferredUrl(context, name, url) },
        )
    }

    var groups by remember { mutableStateOf<List<LiveGroup>>(emptyList()) }
    val allChannels = remember(groups) { groups.flatMap { it.channels } }
    var currentChannel by remember { mutableStateOf<LiveChannel?>(null) }
    var selectedGroupIndex by remember { mutableIntStateOf(0) }
    var drawerOpen by remember { mutableStateOf(false) }
    var osdVisible by remember { mutableStateOf(true) }
    var osdNonce by remember { mutableIntStateOf(0) }
    var aspectMode by remember { mutableStateOf(LiveTvRepository.aspectMode(context)) }
    var refreshing by remember { mutableStateOf(false) }
    var presetLabel by remember { mutableStateOf(LiveTvRepository.activePreset(context).label) }
    var blockedCount by remember { mutableIntStateOf(LiveTvRepository.blockedHosts(context).size) }
    var noticeText by remember { mutableStateOf<String?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    val playerFocus = remember { FocusRequester() }
    val activeChannelFocus = remember { FocusRequester() }
    val firstChannelFocus = remember { FocusRequester() }

    val drawerGroups = remember(groups, allChannels, allLabel) {
        if (groups.isEmpty()) emptyList()
        else groups + LiveGroup(allLabel, allChannels)
    }

    fun showOsd(notice: String? = null) {
        if (notice != null) noticeText = notice
        osdVisible = true
        osdNonce += 1
    }

    fun playChannel(channel: LiveChannel, preferredLine: Int = 0) {
        currentChannel = channel
        livePlayer.play(channel, preferredLine)
        val gIdx = groups.indexOfFirst { it.name == channel.group }
        if (gIdx >= 0) selectedGroupIndex = gIdx
        showOsd()
    }

    fun stepChannel(delta: Int) {
        if (allChannels.isEmpty()) return
        val idx = allChannels.indexOfFirst { it.name == currentChannel?.name && it.group == currentChannel?.group }
        val next = if (idx < 0) 0 else (idx + delta + allChannels.size) % allChannels.size
        playChannel(allChannels[next], 0)
    }

    fun applyLoadedGroups(loaded: List<LiveGroup>, keepCurrentIfPresent: Boolean) {
        if (loaded.isEmpty()) return
        groups = loaded
        val flat = loaded.flatMap { it.channels }
        val existing = currentChannel
        if (keepCurrentIfPresent && existing != null) {
            val matched = flat.firstOrNull { it.name == existing.name && it.group == existing.group }
                ?: flat.firstOrNull { it.name == existing.name }
            if (matched != null) {
                currentChannel = matched
                return
            }
        }
        val savedName = LiveTvRepository.lastChannelName(context)
        val savedLine = LiveTvRepository.lastLineIndex(context)
        val initial = flat.firstOrNull { it.name == savedName } ?: flat.firstOrNull()
        if (initial != null) {
            val line = if (initial.name == savedName) savedLine else 0
            playChannel(initial, line)
        }
    }

    fun blockCurrentAdHost() {
        val hosts = livePlayer.currentHosts
        if (hosts.isEmpty()) return
        val blocked = LiveTvRepository.blockHosts(context, hosts)
        if (blocked.isEmpty()) return
        blockedCount = LiveTvRepository.blockedHosts(context).size
        val hostLabel = blocked.last()
        val prevChannelName = currentChannel?.name
        drawerOpen = false
        scope.launch {
            val updated = LiveTvRepository.loadFiltered(context)
            groups = updated
            val flat = updated.flatMap { it.channels }
            val nextChannel = flat.firstOrNull { it.name == prevChannelName } ?: flat.firstOrNull()
            if (nextChannel != null) {
                playChannel(nextChannel, 0)
            }
            showOsd(context.getString(R.string.livetv_blocked_notice, hostLabel))
        }
    }

    fun clearBlocked() {
        LiveTvRepository.clearBlockedHosts(context)
        blockedCount = 0
        noticeText = null
        scope.launch {
            val updated = LiveTvRepository.loadFiltered(context)
            applyLoadedGroups(updated, keepCurrentIfPresent = true)
            showOsd()
        }
    }

    fun refreshPlaylist(force: Boolean) {
        if (refreshing) return
        scope.launch {
            refreshing = true
            presetLabel = LiveTvRepository.activePreset(context).label
            val fresh = LiveTvRepository.refresh(context)
            applyLoadedGroups(fresh, keepCurrentIfPresent = !force)
            refreshing = false
            showOsd()
        }
    }

    // Keep screen awake while watching live TV and always release the ExoPlayer on exit.
    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            livePlayer.release()
        }
    }

    // Initial load from cache (instant) + background refresh if stale or phone updated config.
    val configVersion = LiveTvRepository.configVersion
    LaunchedEffect(configVersion) {
        presetLabel = LiveTvRepository.activePreset(context).label
        val cached = LiveTvRepository.loadCached(context)
        applyLoadedGroups(cached, keepCurrentIfPresent = false)
        if (configVersion > 0 || LiveTvRepository.isCacheStale(context)) {
            refreshPlaylist(force = configVersion > 0)
        }
    }

    // Re-apply aspect transform whenever video dimensions or scaling mode change.
    LaunchedEffect(livePlayer.videoWidth, livePlayer.videoHeight, aspectMode, textureViewRef) {
        val tv = textureViewRef ?: return@LaunchedEffect
        applyAspectMatrix(tv, livePlayer.videoWidth, livePlayer.videoHeight, aspectMode)
    }

    // Auto-hide bottom OSD after 3.5s when drawer is closed and stream is playing.
    LaunchedEffect(osdVisible, osdNonce, drawerOpen, livePlayer.state) {
        if (osdVisible && !drawerOpen && livePlayer.state is LivePlaybackState.Playing) {
            delay(3_500)
            osdVisible = false
            noticeText = null
        }
    }

    // Ensure remote focus sits on the player root when drawer closes, or inside the drawer when opened.
    LaunchedEffect(drawerOpen, allChannels.isNotEmpty()) {
        if (!drawerOpen) {
            runCatching { playerFocus.requestFocus() }
        }
    }

    BackHandler {
        if (drawerOpen) drawerOpen = false else onClose()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(playerFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = event.nativeKeyEvent.keyCode
                if (code == NativeKeyEvent.KEYCODE_BACK || code == NativeKeyEvent.KEYCODE_ESCAPE) {
                    if (drawerOpen) drawerOpen = false else onClose()
                    return@onPreviewKeyEvent true
                }
                if (drawerOpen) return@onPreviewKeyEvent false
                when (code) {
                    NativeKeyEvent.KEYCODE_DPAD_UP, NativeKeyEvent.KEYCODE_CHANNEL_UP -> {
                        stepChannel(-1); true
                    }
                    NativeKeyEvent.KEYCODE_DPAD_DOWN, NativeKeyEvent.KEYCODE_CHANNEL_DOWN -> {
                        stepChannel(1); true
                    }
                    NativeKeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (livePlayer.switchLine(-1)) showOsd() else showOsd()
                        true
                    }
                    NativeKeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (livePlayer.switchLine(1)) showOsd() else showOsd()
                        true
                    }
                    NativeKeyEvent.KEYCODE_DPAD_CENTER,
                    NativeKeyEvent.KEYCODE_ENTER,
                    NativeKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        drawerOpen = true; showOsd(); true
                    }
                    NativeKeyEvent.KEYCODE_MENU, NativeKeyEvent.KEYCODE_INFO -> {
                        if (osdVisible) osdVisible = false else showOsd()
                        true
                    }
                    else -> false
                }
            }
            .pointerInput(drawerOpen) {
                detectTapGestures(
                    onTap = { if (!drawerOpen) { drawerOpen = true; showOsd() } },
                )
            },
    ) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                            applyAspectMatrix(this@apply, livePlayer.videoWidth, livePlayer.videoHeight, aspectMode)
                        }
                        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                            applyAspectMatrix(this@apply, livePlayer.videoWidth, livePlayer.videoHeight, aspectMode)
                        }
                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                    }
                    textureViewRef = this
                    livePlayer.attachTextureView(this)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Center status badge while buffering / switching line / stream failed.
        val playbackState = livePlayer.state
        if (playbackState !is LivePlaybackState.Playing && !drawerOpen) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .liquidGlass(20.dp)
                    .padding(horizontal = 24.dp, vertical = 14.dp),
            ) {
                val msg = when (playbackState) {
                    is LivePlaybackState.Loading -> stringResource(R.string.livetv_loading)
                    is LivePlaybackState.SwitchingLine -> when (playbackState.reason) {
                        SwitchReason.NoAudio -> stringResource(R.string.livetv_no_audio_switching, playbackState.line, playbackState.total)
                        SwitchReason.SuspiciousAd -> stringResource(R.string.livetv_ad_switching, playbackState.line, playbackState.total)
                        else -> stringResource(R.string.livetv_retrying, playbackState.line, playbackState.total)
                    }
                    is LivePlaybackState.Error -> playbackState.message
                    is LivePlaybackState.Playing -> ""
                }
                BasicText(
                    msg,
                    style = Type.Body.copy(
                        color = if (playbackState is LivePlaybackState.Error) Color(0xFFFFB4AB) else Palette.Label,
                    ),
                )
            }
        }

        // Bottom OSD bar with channel info, line counter and remote hints.
        AnimatedVisibility(
            visible = osdVisible && !drawerOpen,
            enter = fadeIn(tween(180, easing = Motion.EaseOut)),
            exit = fadeOut(tween(240, easing = Motion.EaseOut)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 42.dp, vertical = 28.dp),
        ) {
            LiveOsdBar(
                channel = currentChannel,
                channelIndex = allChannels.indexOfFirst { it.name == currentChannel?.name && it.group == currentChannel?.group },
                totalChannels = allChannels.size,
                lineIndex = livePlayer.lineIndex,
                playbackState = playbackState,
                aspectMode = aspectMode,
                noticeText = noticeText,
            )
        }

        // Tap outside drawer to close when using mouse/touch.
        if (drawerOpen) {
            Box(Modifier.fillMaxSize().dismissOnTap { drawerOpen = false })
        }

        // Left two-column LiquidGlass channel & group drawer.
        AnimatedVisibility(
            visible = drawerOpen,
            enter = slideInHorizontally(tween(240, easing = Motion.Drawer)) { -it } + fadeIn(tween(180)),
            exit = slideOutHorizontally(tween(200, easing = Motion.EaseOut)) { -it } + fadeOut(tween(160)),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 26.dp, top = 26.dp, bottom = 26.dp),
        ) {
            ChannelDrawer(
                groups = drawerGroups,
                selectedGroupIndex = selectedGroupIndex.coerceIn(0, (drawerGroups.lastIndex).coerceAtLeast(0)),
                currentChannel = currentChannel,
                aspectMode = aspectMode,
                presetLabel = presetLabel,
                refreshing = refreshing,
                blockedCount = blockedCount,
                activeChannelFocus = activeChannelFocus,
                firstChannelFocus = firstChannelFocus,
                onSelectGroup = { selectedGroupIndex = it },
                onSelectChannel = { ch ->
                    playChannel(ch, 0)
                    drawerOpen = false
                },
                onToggleAspect = {
                    val next = if (aspectMode == AspectMode.Fit) AspectMode.Fill else AspectMode.Fit
                    aspectMode = next
                    LiveTvRepository.setAspectMode(context, next)
                },
                onCyclePreset = {
                    val next = LiveTvRepository.cyclePreset(context)
                    presetLabel = next.label
                },
                onRefresh = { refreshPlaylist(force = true) },
                onBlockHost = { blockCurrentAdHost() },
                onClearBlocked = { clearBlocked() },
            )
        }
    }
}

@Composable
private fun LiveOsdBar(
    channel: LiveChannel?,
    channelIndex: Int,
    totalChannels: Int,
    lineIndex: Int,
    playbackState: LivePlaybackState,
    aspectMode: AspectMode,
    noticeText: String?,
) {
    val lineCount = channel?.urls?.size ?: 0
    val lineText = if (lineCount > 0) stringResource(R.string.livetv_line, lineIndex + 1, lineCount) else ""
    val resText = when (playbackState) {
        is LivePlaybackState.Playing -> if (playbackState.width > 0 && playbackState.height > 0) {
            "${playbackState.width}×${playbackState.height}"
        } else "LIVE"
        is LivePlaybackState.Loading -> stringResource(R.string.livetv_loading)
        is LivePlaybackState.SwitchingLine -> when (playbackState.reason) {
            SwitchReason.NoAudio -> stringResource(R.string.livetv_no_audio_switching, playbackState.line, playbackState.total)
            SwitchReason.SuspiciousAd -> stringResource(R.string.livetv_ad_switching, playbackState.line, playbackState.total)
            else -> stringResource(R.string.livetv_retrying, playbackState.line, playbackState.total)
        }
        is LivePlaybackState.Error -> "信号异常"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .liquidGlass(22.dp)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (channelIndex >= 0) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Palette.Focus.copy(alpha = 0.16f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    BasicText(
                        String.format("%02d", channelIndex + 1),
                        style = Type.Title.copy(fontSize = 20.sp, color = Palette.Label),
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(
                    channel?.name ?: stringResource(R.string.livetv_title),
                    style = Type.Title.copy(fontSize = 21.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = if (!noticeText.isNullOrEmpty()) {
                    noticeText
                } else {
                    buildList {
                        channel?.group?.let { add(it) }
                        if (lineText.isNotEmpty()) add(lineText)
                        if (resText.isNotEmpty()) add(resText)
                        add(stringResource(if (aspectMode == AspectMode.Fit) R.string.livetv_aspect_fit else R.string.livetv_aspect_fill))
                        if (totalChannels > 0) add(stringResource(R.string.livetv_channels_count, totalChannels))
                    }.joinToString("  ·  ")
                }
                BasicText(
                    meta,
                    style = Type.Callout.copy(color = if (!noticeText.isNullOrEmpty()) Palette.Green else Palette.SecondaryLabel),
                )
            }
        }
        BasicText(
            stringResource(R.string.livetv_key_hint),
            style = Type.Caption.copy(color = Palette.SecondaryLabel),
        )
    }
}

@Composable
private fun ChannelDrawer(
    groups: List<LiveGroup>,
    selectedGroupIndex: Int,
    currentChannel: LiveChannel?,
    aspectMode: AspectMode,
    presetLabel: String,
    refreshing: Boolean,
    blockedCount: Int,
    activeChannelFocus: FocusRequester,
    firstChannelFocus: FocusRequester,
    onSelectGroup: (Int) -> Unit,
    onSelectChannel: (LiveChannel) -> Unit,
    onToggleAspect: () -> Unit,
    onCyclePreset: () -> Unit,
    onRefresh: () -> Unit,
    onBlockHost: () -> Unit,
    onClearBlocked: () -> Unit,
) {
    val groupRequesters = remember(groups.size) { List(groups.size) { FocusRequester() } }
    val activeGroup = groups.getOrNull(selectedGroupIndex)
    val channels = activeGroup?.channels.orEmpty()
    val channelListState = rememberLazyListState()
    val activeIdx = remember(channels, currentChannel) {
        channels.indexOfFirst { it.name == currentChannel?.name && it.group == currentChannel?.group }
    }

    LaunchedEffect(selectedGroupIndex, channels.size) {
        val target = if (activeIdx >= 0) activeIdx else 0
        if (channels.isNotEmpty()) {
            channelListState.scrollToItem((target - 2).coerceAtLeast(0))
            delay(30)
            runCatching {
                if (activeIdx >= 0) activeChannelFocus.requestFocus() else firstChannelFocus.requestFocus()
            }
        } else if (groupRequesters.isNotEmpty()) {
            runCatching { groupRequesters[0].requestFocus() }
        }
    }

    Row(
        Modifier
            .width(460.dp)
            .fillMaxHeight()
            .liquidGlass(24.dp)
            .consumeTaps()
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Left rail: channel groups + bottom utility actions.
        Column(
            Modifier
                .width(156.dp)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlyphIcon(Glyph.Antenna, Palette.Label, 16.dp)
                    BasicText(stringResource(R.string.livetv_title), style = Type.Headline, maxLines = 1)
                }
                Spacer(Modifier.height(2.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    itemsIndexed(groups) { idx, group ->
                        val selected = idx == selectedGroupIndex
                        val rightTarget = when {
                            activeIdx >= 0 -> activeChannelFocus
                            channels.isNotEmpty() -> firstChannelFocus
                            else -> FocusRequester.Cancel
                        }
                        Pressable(
                            onClick = { onSelectGroup(idx) },
                            focusRequester = groupRequesters.getOrNull(idx),
                            focusedScale = 1.02f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusProperties { right = rightTarget },
                        ) { state ->
                            val bg = when {
                                state.focused -> Palette.Focus
                                selected -> Palette.FillStrong
                                else -> Color.Transparent
                            }
                            val fg = if (state.focused) Palette.OnFocus else Palette.Label
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(bg)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BasicText(
                                    group.name,
                                    style = Type.Body.copy(color = fg, fontSize = 13.sp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                BasicText(
                                    group.channels.size.toString(),
                                    style = Type.Caption.copy(color = if (state.focused) Palette.OnFocus.copy(alpha = 0.7f) else Palette.SecondaryLabel),
                                )
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DrawerActionRow(
                    label = stringResource(R.string.livetv_block_host),
                    onClick = onBlockHost,
                )
                if (blockedCount > 0) {
                    DrawerActionRow(
                        label = stringResource(R.string.livetv_clear_blocked, blockedCount),
                        onClick = onClearBlocked,
                    )
                }
                DrawerActionRow(
                    label = stringResource(if (aspectMode == AspectMode.Fit) R.string.livetv_aspect_fit else R.string.livetv_aspect_fill),
                    onClick = onToggleAspect,
                )
                DrawerActionRow(
                    label = stringResource(R.string.livetv_preset_switch, presetLabel),
                    onClick = onCyclePreset,
                )
                DrawerActionRow(
                    label = if (refreshing) stringResource(R.string.livetv_loading) else stringResource(R.string.livetv_refresh),
                    onClick = onRefresh,
                )
            }
        }

        // Subtle vertical separator.
        Box(
            Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(Palette.Hairline),
        )

        // Right column: channels in the selected group.
        if (channels.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                BasicText(
                    stringResource(R.string.livetv_no_channels),
                    style = Type.Body.copy(color = Palette.SecondaryLabel),
                )
            }
        } else {
            LazyColumn(
                state = channelListState,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(channels, key = { idx, ch -> "${ch.group}|${ch.name}|$idx" }) { idx, ch ->
                    val isCurrent = ch.name == currentChannel?.name && ch.group == currentChannel?.group
                    val req = when {
                        isCurrent -> activeChannelFocus
                        idx == 0 -> firstChannelFocus
                        else -> null
                    }
                    Pressable(
                        onClick = { onSelectChannel(ch) },
                        focusRequester = req,
                        focusedScale = 1.02f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusProperties {
                                left = groupRequesters.getOrNull(selectedGroupIndex) ?: FocusRequester.Default
                            },
                    ) { state ->
                        val bg = when {
                            state.focused -> Palette.Focus
                            isCurrent -> Palette.FillStrong
                            else -> Color.Transparent
                        }
                        val fg = if (state.focused) Palette.OnFocus else Palette.Label
                        val subFg = if (state.focused) Palette.OnFocus.copy(alpha = 0.72f) else Palette.SecondaryLabel
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(bg)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (isCurrent) {
                                Box(Modifier.size(7.dp).clip(CircleShape).background(if (state.focused) Palette.OnFocus else Palette.Green))
                            }
                            BasicText(
                                ch.name,
                                style = Type.Body.copy(color = fg, fontSize = 14.sp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (ch.urls.size > 1) {
                                BasicText("${ch.urls.size}路", style = Type.Caption.copy(color = subFg))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerActionRow(label: String, onClick: () -> Unit) {
    Pressable(
        onClick = onClick,
        focusedScale = 1.02f,
        modifier = Modifier.fillMaxWidth(),
    ) { state ->
        val bg = if (state.focused) Palette.Focus else Palette.Fill
        val fg = if (state.focused) Palette.OnFocus else Palette.Label
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(bg)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            BasicText(
                label,
                style = Type.Caption.copy(color = fg),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun applyAspectMatrix(view: TextureView, videoW: Int, videoH: Int, mode: AspectMode) {
    val viewW = view.width.toFloat()
    val viewH = view.height.toFloat()
    if (viewW <= 0f || viewH <= 0f || videoW <= 0 || videoH <= 0) {
        view.setTransform(null)
        return
    }
    if (mode == AspectMode.Fill) {
        view.setTransform(null)
        return
    }
    val videoAspect = videoW.toFloat() / videoH.toFloat()
    val viewAspect = viewW / viewH
    val scaleX: Float
    val scaleY: Float
    if (videoAspect > viewAspect) {
        scaleX = 1f
        scaleY = viewAspect / videoAspect
    } else {
        scaleX = videoAspect / viewAspect
        scaleY = 1f
    }
    val matrix = Matrix()
    matrix.setScale(scaleX, scaleY, viewW / 2f, viewH / 2f)
    view.setTransform(matrix)
}
