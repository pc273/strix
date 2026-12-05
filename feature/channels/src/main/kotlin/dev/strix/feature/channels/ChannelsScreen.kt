package dev.strix.feature.channels

import android.view.KeyEvent.KEYCODE_GUIDE
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.player.playback.StreamPlaybackController
import dev.strix.feature.channels.R
import dev.strix.feature.channels.components.CategoryRail
import dev.strix.feature.channels.components.CenterMessage
import dev.strix.feature.channels.components.ErrorBanner
import dev.strix.feature.channels.components.ChannelListDefaults
import dev.strix.feature.channels.components.ChannelRow
import dev.strix.feature.channels.components.ChannelRowSkeleton
import dev.strix.feature.channels.components.ChannelsHeader
import dev.strix.feature.channels.components.PreviewPanel
import dev.strix.feature.channels.playback.FullscreenPlayerScene
import dev.strix.feature.channels.state.ChannelsIntent
import dev.strix.feature.channels.state.ScreenMode
import dev.strix.feature.channels.zap.KeypadOverlay
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The channel browser. A pure layout over [ChannelsViewModel]: it collects the VM's
 * state slices and hands stable parameters to the decomposed components, so strong
 * skipping keeps the header, rail and rows from recomposing on focus/scroll. The
 * per-frame morph lives inside [FullscreenPlayerScene]; the keypad OSD inside
 * [KeypadOverlay]; both recompose in isolation.
 */
@OptIn(UnstableApi::class)
@Composable
fun ChannelsScreen(
    viewModel: ChannelsViewModel,
    onChangeSource: () -> Unit,
    onOpenGuide: () -> Unit,
    modifier: Modifier = Modifier,
    onSync: () -> Unit = onChangeSource,
) {
    val starting by viewModel.starting.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var sourceMenu by remember { mutableStateOf(false) }
    var restoreFocus by remember { mutableIntStateOf(0) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val homeLists by viewModel.homeListVisibility.collectAsStateWithLifecycle()
    val previewChannel by viewModel.previewChannel.collectAsStateWithLifecycle()
    val playingChannelId by viewModel.playingChannelId.collectAsStateWithLifecycle()
    val previewEpg by viewModel.previewEpg.collectAsStateWithLifecycle()
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    val picture by viewModel.picture.collectAsStateWithLifecycle()
    val firstFrame by viewModel.firstFrame.collectAsStateWithLifecycle()
    val buffering by viewModel.buffering.collectAsStateWithLifecycle()
    val nextRetryAt by viewModel.nextRetryAtMs.collectAsStateWithLifecycle()
    val sourceAttempt by viewModel.sourceAttempt.collectAsStateWithLifecycle()
    val currentSource by viewModel.currentSource.collectAsStateWithLifecycle()
    val playbackLab by viewModel.playbackLab.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val landing by viewModel.pendingLanding.collectAsStateWithLifecycle()
    val keypadInput by viewModel.keypad.input.collectAsStateWithLifecycle()
    val keypadTuning by viewModel.keypadPreview.collectAsStateWithLifecycle()
    val browsing = !starting && mode == ScreenMode.Browsing && !menu
    val canWarmCatalogue = !starting && !menu && mode == ScreenMode.Fullscreen && isPlaying
    var catalogueEnabled by remember { mutableStateOf(false) }
    val warmupSeconds by viewModel.listWarmupSeconds.collectAsStateWithLifecycle()
    LaunchedEffect(browsing, canWarmCatalogue) {
        if (catalogueEnabled) return@LaunchedEffect
        when {
            browsing -> catalogueEnabled = true
            canWarmCatalogue -> {
                // Prepared after settled playback (Settings > Experimental, default 15 s).
                delay(warmupSeconds * 1_000L)
                catalogueEnabled = true
            }
        }
    }
    val channels = if (browsing || catalogueEnabled) viewModel.pagedChannels.collectAsLazyPagingItems() else null

    val searchFocus = remember { FocusRequester() }
    val categoryFocus = remember { FocusRequester() }
    val menuFocus = remember { FocusRequester() }
    val firstRowFocus = remember { FocusRequester() }
    val landingFocus = remember { FocusRequester() }
    val fullscreenFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val density = LocalDensity.current

    var searchFocused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var keypadConsumedKey by remember { mutableStateOf<Key?>(null) }
    var channelMenu by remember { mutableStateOf(false) }
    var menuRowId by remember { mutableStateOf<String?>(null) }
    val menuRowFocus = remember { FocusRequester() }
    var returnToMenu by remember { mutableStateOf(false) }
    var returnToSearch by remember { mutableStateOf(false) }
    var slotRect by remember { mutableStateOf(Rect.Zero) }
    var rootWidth by remember { mutableIntStateOf(0) }
    var rootHeight by remember { mutableIntStateOf(0) }
    var initialFocusDone by remember { mutableStateOf(false) }
    var landedRowId by remember { mutableStateOf<String?>(null) }

    fun exitSearch(toSearch: Boolean = false) {
        menuRowId = null
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        searchFocused = false
        editing = false
        returnToSearch = toSearch
        restoreFocus++
    }

    fun openMenu(fromChannelRow: Boolean) {
        if (editing) exitSearch()
        menuRowId = if (fromChannelRow) viewModel.focused()?.id?.value else null
        returnToMenu = !fromChannelRow
        sourceMenu = false
        channelMenu = false
        menu = true
    }

    BackHandler(enabled = editing && !menu && mode == ScreenMode.Browsing) { exitSearch(true) }
    BackHandler(enabled = keypadInput.isNotEmpty() && !editing && !menu && !starting) {
        viewModel.keypad.backspace()
    }
    LaunchedEffect(restoreFocus, channels?.itemCount, mode, menu) {
        if (restoreFocus > 0 && !menu && mode == ScreenMode.Browsing) {
            if (returnToMenu || returnToSearch) {
                val target = if (returnToMenu) menuFocus else searchFocus
                if (runCatching { target.requestFocus() }.getOrDefault(false)) { returnToMenu = false; returnToSearch = false; restoreFocus = 0; return@LaunchedEffect }
            }
            if (menuRowId != null) {
                repeat(4) {
                    withFrameNanos { }
                    if (runCatching { menuRowFocus.requestFocus() }.getOrDefault(false)) {
                        landedRowId = menuRowId
                        menuRowId = null
                        restoreFocus = 0
                        return@LaunchedEffect
                    }
                }
                menuRowId = null
            }
            if (channels != null && channels.itemCount > 0) {
                runCatching { listState.scrollToItem(0) }
                delay(50)
                if (runCatching { firstRowFocus.requestFocus() }.getOrDefault(false)) { restoreFocus = 0; return@LaunchedEffect }
            }
            if (runCatching { searchFocus.requestFocus() }.getOrDefault(false)) restoreFocus = 0
        }
    }
    // Pause the player when leaving the app; resume on return (keeps preview audio).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> viewModel.onAppPaused()
                    Lifecycle.Event.ON_RESUME -> viewModel.onAppResumed()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Land focus on the first row once the catalogue first loads.
    LaunchedEffect(channels?.itemCount, starting, mode, menu) {
        if (!starting && !menu && mode == ScreenMode.Browsing && !initialFocusDone && landing == null && channels != null && channels.itemCount > 0) {
            initialFocusDone = runCatching { firstRowFocus.requestFocus() }.getOrDefault(false)
        }
    }

    LaunchedEffect(landing, mode, picture) {
        val target = landing ?: return@LaunchedEffect
        if (target.index == null &&
            (mode == ScreenMode.Browsing || picture == StreamPlaybackController.Picture.Playing)
        ) {
            viewModel.resolveGroupLanding(target)
        }
    }

    // After returning from fullscreen (or a zap), scroll the target into view and focus
    // it — event-driven, replacing the old fixed retry loop.
    LaunchedEffect(landing, mode, menu, channels) {
        val target = landing ?: return@LaunchedEffect
        if (mode != ScreenMode.Browsing || menu || channels == null) return@LaunchedEffect
        val index = target.index ?: return@LaunchedEffect
        val rowPx = with(density) { (ChannelListDefaults.ROW_HEIGHT + ChannelListDefaults.ROW_SPACING).dp.roundToPx() }
        val landed = withTimeoutOrNull(LANDING_TIMEOUT_MS) {
            snapshotFlow { channels.itemCount }.first { it > index }
            listState.scrollToItem(index)
            snapshotFlow {
                index < channels.itemCount && channels.peek(index)?.id?.value == target.channelId
            }.first { it }
            // Loading replaces placeholder keys and may move the viewport. Position the
            // real row again after its key is available, then wait for its focus node.
            val centerOffset = -((listState.layoutInfo.viewportSize.height - rowPx).coerceAtLeast(0) / 2)
            listState.scrollToItem(index, centerOffset)
            repeat(4) {
                withFrameNanos { }
                if (runCatching { landingFocus.requestFocus() }.getOrDefault(false)) return@withTimeoutOrNull true
            }
            false
        }
        if (landed == true) {
            initialFocusDone = true
            landedRowId = target.channelId
        } else {
            runCatching { menuFocus.requestFocus() }
        }
        viewModel.consumeLanding()
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .onGloballyPositioned {
                    rootWidth = it.size.width
                    rootHeight = it.size.height
                }
                // Remote keypad: digits anywhere (except while typing a search) buffer a
                // channel number; OK commits it, Back/Del edits it.
                .onPreviewKeyEvent { event ->
                    if (event.nativeKeyEvent.keyCode == KEYCODE_GUIDE) {
                        if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                            keyboard?.hide()
                            viewModel.keypad.clear()
                            if (menu) viewModel.stopAddonBrowse()
                            menu = false
                            onOpenGuide()
                        }
                        return@onPreviewKeyEvent true
                    }
                    // Consume the release even if the press cleared the last digit.
                    if (event.key == keypadConsumedKey) {
                        if (event.type == KeyEventType.KeyUp) keypadConsumedKey = null
                        return@onPreviewKeyEvent true
                    }
                    if (event.type != KeyEventType.KeyDown || menu) return@onPreviewKeyEvent false
                    if (editing && (event.key == Key.Back || event.key == Key.Escape)) { exitSearch(true); return@onPreviewKeyEvent true }
                    if (editing && event.key == Key.DirectionDown) { exitSearch(); return@onPreviewKeyEvent true }
                    if (editing) return@onPreviewKeyEvent false
                    val digit = event.key.digitChar()
                    when {
                        digit != null -> {
                            viewModel.keypad.append(digit)
                            true
                        }
                        viewModel.keypad.input.value.isEmpty() -> false
                        event.key == Key.Back -> {
                            keypadConsumedKey = event.key
                            viewModel.keypad.backspace()
                            true
                        }
                        event.key == Key.Backspace || event.key == Key.Delete -> {
                            viewModel.keypad.backspace()
                            true
                        }
                        event.key == Key.DirectionCenter || event.key == Key.Enter -> {
                            keypadConsumedKey = event.key
                            viewModel.keypad.commitNow()
                            true
                        }
                        else -> false
                    }
                },
    ) {
        if (channels != null && browsing) Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(StrixPalette.Background)
                    .padding(horizontal = 40.dp, vertical = 28.dp),
        ) {
            val rowNow by viewModel.rowNow.collectAsStateWithLifecycle()
            val minuteClock = viewModel.minuteClock.collectAsStateWithLifecycle()
            // Look up Now for the rows on screen once scrolling settles.
            LaunchedEffect(listState, channels) {
                snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }
                    .distinctUntilChanged()
                    .debounce(ROW_NOW_SETTLE_MS)
                    .collect { indices -> viewModel.loadRowNow(indices.mapNotNull { channels.peek(it) }) }
            }
            val favouriteIds by viewModel.favourites.collectAsStateWithLifecycle()
            val favouriteSet = remember(favouriteIds) { favouriteIds.toHashSet() }
            val categories by viewModel.categories.collectAsStateWithLifecycle()
            val sourceCounts by viewModel.sourceCounts.collectAsStateWithLifecycle()
            ChannelsHeader(
                query = state.query,
                channelCount = channels.itemCount,
                searchFocus = searchFocus,
                onQueryChange = { viewModel.onIntent(ChannelsIntent.SearchChanged(it)) },
                onSearchFocusChanged = { searchFocused = it },
                onChangeSource = onChangeSource,
                onOpenGuide = onOpenGuide,
                onRefresh = viewModel::refreshCurrent,
                isRefreshing = state.isRefreshing,
                menuFocus = menuFocus,
                onMenu = { openMenu(fromChannelRow = false) },
                onSearchDone = { exitSearch() },
                editing = editing, onStartSearch = { editing = true }, onBrowseDown = {
                    if (!runCatching { categoryFocus.requestFocus() }.getOrDefault(false)) exitSearch()
                },
            )
            if (homeLists.allChannels || categories.isNotEmpty()) {
                CategoryRail(
                    categories = categories,
                    selected = state.selectedCategory,
                    onSelect = { viewModel.onIntent(ChannelsIntent.CategorySelected(it)) },
                    showAll = homeLists.allChannels,
                    activeFocus = categoryFocus,
                )
            }
            state.errorRes?.let { res -> ErrorBanner(stringResource(res), onRetry = viewModel::refreshCurrent) }

            val refreshing = channels.loadState.refresh is LoadState.Loading
            Row(modifier = Modifier.fillMaxSize().padding(top = 20.dp)) {
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (event.key) {
                                    Key.DirectionLeft -> runCatching { searchFocus.requestFocus() }.getOrDefault(false)
                                    Key.DirectionRight -> {
                                        openMenu(fromChannelRow = true)
                                        true
                                    }
                                    else -> false
                                }
                            },
                ) {
                    when {
                        channels.itemCount == 0 && refreshing ->
                            CenterMessage(stringResource(R.string.channels_loading), loading = true)
                        channels.itemCount == 0 && !homeLists.allChannels && state.selectedCategory == null ->
                            CenterMessage(stringResource(R.string.channels_no_home_list))
                        channels.itemCount == 0 && state.query.isNotBlank() ->
                            CenterMessage(stringResource(R.string.channels_empty_search))
                        channels.itemCount == 0 && state.selectedCategory != null ->
                            CenterMessage(stringResource(R.string.channels_empty_group))
                        channels.itemCount == 0 ->
                            CenterMessage(stringResource(R.string.channels_empty))
                        else ->
                            LazyColumn(
                                state = listState,
                                verticalArrangement = Arrangement.spacedBy(ChannelListDefaults.ROW_SPACING.dp),
                                contentPadding = PaddingValues(bottom = 56.dp),
                            ) {
                                items(
                                    count = channels.itemCount,
                                    key = channels.itemKey { it.id.value },
                                    contentType = { "channel" },
                                ) { index ->
                                    val channel = channels[index]
                                    if (channel == null) {
                                        ChannelRowSkeleton()
                                    } else {
                                        val rowFocus =
                                            when {
                                                channel.id.value == menuRowId -> menuRowFocus
                                                channel.id.value == (landing?.channelId ?: landedRowId) -> landingFocus
                                                index == 0 -> firstRowFocus
                                                else -> null
                                            }
                                        ChannelRow(
                                            channel = channel,
                                            now = rowNow[channel.id],
                                            clock = minuteClock,
                                            sourceCount = sourceCounts[channel.id.value] ?: 1,
                                            favourite = channel.id.value in favouriteSet,
                                            onLongClick = {
                                                menuRowId = channel.id.value
                                                channelMenu = true
                                                sourceMenu = false
                                                menu = true
                                            },
                                            modifier = if (index == 0) Modifier.onPreviewKeyEvent { event ->
                                                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                                                    if (!runCatching { categoryFocus.requestFocus() }.getOrDefault(false)) searchFocus.requestFocus()
                                                    true
                                                } else false
                                            } else Modifier,
                                            focusRequester = rowFocus,
                                            onFocused = { viewModel.onIntent(ChannelsIntent.ChannelFocused(channel)) },
                                            onClick = { viewModel.openFullscreen(channel, index) },
                                        )
                                    }
                                }
                            }
                    }
                }
                AnimatedVisibility(
                    visible = previewChannel != null,
                    enter = slideInHorizontally(tween(PREVIEW_ANIM_MS)) { it / 3 } + fadeIn(tween(PREVIEW_ANIM_MS)),
                    exit = slideOutHorizontally(tween(PREVIEW_EXIT_MS)) { it / 3 } + fadeOut(tween(PREVIEW_EXIT_MS)),
                ) {
                    PreviewPanel(
                        channel = previewChannel,
                        epg = previewEpg,
                        onSlotBounds = { slotRect = it },
                        modifier = Modifier.width(PREVIEW_WIDTH.dp).fillMaxHeight().padding(start = 28.dp),
                    )
                }
            }
        }

        if (!starting) FullscreenPlayerScene(
            player = viewModel.player,
            expanded = mode == ScreenMode.Fullscreen,
            hasPreview = previewChannel != null,
            previewHasVideo = previewChannel?.id == playingChannelId,
            menuOpen = menu,
            picture = picture,
            firstFrame = firstFrame,
            buffering = buffering,
            nextRetryAtMs = nextRetryAt,
            sourceAttempt = sourceAttempt,
            surfaceView = playbackLab.surfaceView,
            statsOverlay = playbackLab.statsOverlay,
            channel = previewChannel,
            epg = previewEpg,
            slotRect = slotRect,
            rootWidth = rootWidth,
            rootHeight = rootHeight,
            focus = fullscreenFocus,
            onBack = {
                // Start the first browse layout at the tuned row, including when Paging
                // already warmed a distant page while the list was off screen.
                landing?.index?.let { listState.requestScrollToItem(it) }
                viewModel.exitFullscreen()
                if (landing == null) restoreFocus++
            },
            onPlayPause = viewModel::togglePlayPause,
            onRetry = viewModel::retryPlayback,
            onProgrammeInfo = viewModel::onProgrammeInfo,
            onChannelStep = viewModel::cycleChannel,
            onSourceStep = viewModel::switchSource,
            currentSource = currentSource,
            onOptions = {
                if (viewModel.focused() != null) {
                    sourceMenu = true
                    channelMenu = false
                    menu = true
                }
            },
            onConsumeRelease = { keypadConsumedKey = it },
        )

        if (menu) {
            TvMenu(
                vm = viewModel,
                onClose = {
                    menu = false
                    restoreFocus++
                },
                onGuide = {
                    menu = false
                    onOpenGuide()
                },
                onSource = {
                    menu = false
                    onChangeSource()
                },
                onPlay = {
                    menuRowId = null
                    menu = false
                },
                onSync = {
                    menu = false
                    onSync()
                },
                openSources = sourceMenu,
                openChannel = channelMenu,
            )
        }
        if (starting) Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black))
        if (!menu) KeypadOverlay(input = keypadInput, tuning = keypadTuning)
    }
}

/** Maps a D-pad/keypad digit key (top row or num-pad) to its character, else null. */
private fun Key.digitChar(): Char? =
    when (this) {
        Key.Zero, Key.NumPad0 -> '0'
        Key.One, Key.NumPad1 -> '1'
        Key.Two, Key.NumPad2 -> '2'
        Key.Three, Key.NumPad3 -> '3'
        Key.Four, Key.NumPad4 -> '4'
        Key.Five, Key.NumPad5 -> '5'
        Key.Six, Key.NumPad6 -> '6'
        Key.Seven, Key.NumPad7 -> '7'
        Key.Eight, Key.NumPad8 -> '8'
        Key.Nine, Key.NumPad9 -> '9'
        else -> null
    }

private const val PREVIEW_WIDTH = 380
private const val PREVIEW_ANIM_MS = 280
private const val PREVIEW_EXIT_MS = 220

// Generous budget so a cold far jump (paging load + compose) still lands focus.
private const val LANDING_TIMEOUT_MS = 3_000L
private const val ROW_NOW_SETTLE_MS = 400L
