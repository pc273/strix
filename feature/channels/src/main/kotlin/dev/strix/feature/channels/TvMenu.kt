package dev.strix.feature.channels

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import dev.strix.core.common.perf.PerfMarks
import dev.strix.core.data.StorageStats
import dev.strix.core.designsystem.theme.StrixTextSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.designsystem.focus.focusRing
import dev.strix.core.designsystem.focus.TvTextField
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelQuality
import dev.strix.feature.channels.components.GlassButton

@Composable
internal fun TvMenu(
    vm: ChannelsViewModel,
    onClose: () -> Unit,
    onGuide: () -> Unit,
    onSource: () -> Unit,
    onPlay: () -> Unit,
    onSync: () -> Unit,
    openSources: Boolean = false,
    openChannel: Boolean = false,
) {
    val context = LocalContext.current
    val maintenanceScope = rememberCoroutineScope()
    var storageBusy by remember { mutableStateOf(false) }
    var storageText by remember { mutableStateOf("") }
    var storageConfirm by remember { mutableStateOf("") }
    suspend fun storageSummary(): String = withContext(Dispatchers.IO) {
        val (channels, programmes) = vm.storageCounts()
        val disk = SingletonImageLoader.get(context).diskCache
        context.getString(R.string.menu_storage_summary, channels, programmes, StorageStats.format(StorageStats.catalogueBytes(context)), StorageStats.format(disk?.size ?: 0L), StorageStats.format(disk?.maxSize ?: 0L))
    }
    fun maintenance(action: suspend () -> Unit = {}) {
        if (storageBusy) return
        storageBusy = true
        maintenanceScope.launch {
            try { action(); storageText = storageSummary() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { storageText = context.getString(R.string.menu_storage_failed) }
            finally { storageBusy = false }
        }
    }
    var page by remember {
        mutableStateOf(
            when {
                openSources -> "Sources"
                openChannel -> "Channel"
                else -> "Menu"
            },
        )
    }
    var selected by remember { mutableStateOf<Channel?>(if (openSources || openChannel) vm.focused() else null) }
    var search by remember { mutableStateOf("") }
    var channelParent by remember { mutableStateOf(if(openChannel) "Menu" else "Addons") }
    var numberText by remember { mutableStateOf("") }
    var groupName by remember { mutableStateOf("") }
    var backupTarget by remember { mutableStateOf<Channel?>(null) }
    var localResults by remember { mutableStateOf(emptyList<Channel>()) }
    val groups by vm.groups.collectAsStateWithLifecycle()
    var pickQuery by remember { mutableStateOf("") }
    var localQuery by remember { mutableStateOf("") }
    var sourceRevision by remember { mutableIntStateOf(0) }
    var savedSources by remember { mutableStateOf(emptyList<ChannelsViewModel.SavedSourceRow>()) }
    var listedChannel by remember { mutableStateOf<Channel?>(null) }
    LaunchedEffect(page, selected, sourceRevision) {
        if (page == "Sources") {
            val channel = selected ?: return@LaunchedEffect
            val sameChannel = listedChannel?.id == channel.id
            if (!sameChannel) savedSources = emptyList()
            vm.loadStreams(channel, keepSourceList = sameChannel)
            listedChannel = channel
            savedSources = vm.savedSourceRows(channel)
        }
    }
    LaunchedEffect(page, localQuery) {
        if (page == "Add backup") localResults = vm.findLocalChannels(localQuery)
    }

    val guideStatus by vm.guideStatus.collectAsStateWithLifecycle()
    var epg by remember { mutableStateOf(vm.preferences.epgUrl) }
    var lastWorking by remember { mutableStateOf(vm.preferences.preferLastWorking) }
    var fullscreen by remember { mutableStateOf(vm.preferences.startupFullscreen) }
    var startFav by remember { mutableStateOf(vm.preferences.startFavourites) }
    var disabled by remember { mutableStateOf(vm.preferences.disabledAddons) }
    var installed by remember { mutableStateOf(emptyList<Pair<String,String>>()) }
    LaunchedEffect(page) { if (page == "Manage addons") installed = vm.addonSettings(); if (page == "Storage") { storageConfirm = ""; maintenance() } }
    val cycle by vm.cycle.collectAsStateWithLifecycle()
    val homeLists by vm.homeListVisibility.collectAsStateWithLifecycle()
    val lab by vm.playbackLab.collectAsStateWithLifecycle()
    val warmupSeconds by vm.listWarmupSeconds.collectAsStateWithLifecycle()
    var warmupText by remember { mutableStateOf(vm.listWarmupSeconds.value.toString()) }
    var warmupMessage by remember { mutableStateOf<Int?>(null) }
    val current by vm.currentSource.collectAsStateWithLifecycle()
    val playingId by vm.playingChannelId.collectAsStateWithLifecycle()
    val epgEnabled by vm.epgEnabled.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val results by vm.addonResults.collectAsStateWithLifecycle()
    val choices by vm.streamChoices.collectAsStateWithLifecycle()
    val sources by vm.playbackSources.collectAsStateWithLifecycle()
    var chosenReference by remember { mutableStateOf<String?>(null) }
    val message by vm.addonMessage.collectAsStateWithLifecycle()
    val busy by vm.addonBusy.collectAsStateWithLifecycle()
    val favourites by vm.favourites.collectAsStateWithLifecycle()
    val back = remember { FocusRequester() }
    // Opening a page focuses its first row; Back returns to the row that opened the child page.
    val rowRequesters = remember { HashMap<Int, FocusRequester>() }
    val returnRow = remember { HashMap<String, Int>() }
    var restoring by remember { mutableStateOf(false) }
    val settingsList = rememberLazyListState()

    fun Modifier.menuRow(index: Int): Modifier {
        val requester = rowRequesters.getOrPut(index) { FocusRequester() }
        return focusRequester(requester).onFocusChanged { if (it.isFocused) returnRow[page] = index }
    }

    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    fun hideKeyboard() { keyboard?.hide(); focus.clearFocus(force = true); runCatching { back.requestFocus() } }

    fun editSource(
        channel: Channel,
        source: ChannelsViewModel.SavedSourceRow,
        delta: Int?,
        remove: Boolean,
    ) {
        if (vm.editSourceOrder(channel, source.id, delta, remove)) {
            sourceRevision++
            if (remove) runCatching { back.requestFocus() }
        }
    }

    fun addBackup(channel: Channel) {
        vm.stopAddonBrowse()
        vm.addonResults.value = emptyList()
        vm.addonMessage.value = ""
        backupTarget = null
        localResults = emptyList()
        pickQuery = ChannelQuality.displayName(channel.name)
        localQuery = pickQuery
        page = "Add backup"
    }

    fun goBack() {
        hideKeyboard()
        restoring = true
        if (page == "Add backup" && backupTarget != null) {
            backupTarget = null
            return
        }
        vm.stopAddonBrowse()
        when (page) {
            "Menu" -> onClose()
            "Sources" -> if (openSources) onClose() else page = "Channel"
            "Add backup", "Streams" -> {
                chosenReference = null
                page = "Sources"
            }
            "Groups", "Number" -> page = "Channel"
            "Channel" -> {
                if (openChannel) {
                    onClose()
                } else {
                    page = channelParent
                    selected = null
                }
            }
            "Storage", "Manage addons" -> page = "Settings"
            else -> page = "Menu"
        }
    }
    fun choose(channel: Channel) { channelParent = page; selected = channel; page = "Channel" }

    // TV always plays the first working stream; Sources picks one explicitly. The autoStream
    // preference stays for mobile and for backups.
    fun play(channel: Channel) {
        vm.playAuto(channel)
        onPlay()
    }
    BackHandler { goBack() }
    LaunchedEffect(page, backupTarget) {
        val target = if (restoring) returnRow[page] ?: 0 else 0
        restoring = false
        var focused = false
        repeat(FOCUS_FRAMES) {
            if (!focused) {
                withFrameNanos { }
                focused = rowRequesters[target]?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true
            }
        }
        if (!focused) runCatching { back.requestFocus() }
        PerfMarks.mark("menu_focus", if (focused) "$page row" else page)
    }
    Column(
        Modifier.fillMaxSize().background(StrixPalette.Background).padding(horizontal = 40.dp, vertical = 28.dp)
            .wrapContentWidth().widthIn(max = 720.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val title = when (page) {
                "Addons" -> stringResource(R.string.menu_discover)
                "Channel" -> stringResource(R.string.menu_channel_options)
                "Storage" -> stringResource(R.string.menu_storage)
                "Settings" -> stringResource(R.string.menu_settings)
                "Sources" -> stringResource(R.string.menu_sources)
                "Add backup" -> stringResource(R.string.menu_backup)
                "Groups" -> stringResource(R.string.menu_groups)
                "Number" -> stringResource(R.string.menu_number)
                "Streams" -> stringResource(R.string.menu_streams)
                "Library" -> stringResource(R.string.menu_library_title)
                "Menu" -> stringResource(R.string.menu_title)
                "Manage addons" -> stringResource(R.string.menu_manage_addons)
                else -> page
            }
            Text(title, modifier = Modifier.weight(1f), color = StrixPalette.OnBackground, fontSize = StrixTextSize.Title, fontWeight = FontWeight.Bold)
            GlassButton(stringResource(R.string.menu_back), { goBack() }, Modifier.focusRequester(back))
        }
        when (page) {
            "Menu" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { TvMenuRow(stringResource(R.string.menu_guide), onGuide, modifier = Modifier.menuRow(0)) }
                item { TvMenuRow(stringResource(R.string.menu_discover), { page = "Addons" }, modifier = Modifier.menuRow(1)) }
                item { TvMenuRow(stringResource(R.string.menu_library, library.size), { page = "Library" }, modifier = Modifier.menuRow(2)) }
                vm.focused()?.let { channel ->
                    item { TvMenuRow(stringResource(R.string.menu_channel_options), { choose(channel) }, modifier = Modifier.menuRow(3)) }
                }
                item { TvMenuRow(stringResource(R.string.menu_settings), { page = "Settings" }, modifier = Modifier.menuRow(4)) }
            }
            "Settings" -> {
                val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                LazyColumn(state = settingsList, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                    item { TvSettingsHeading(stringResource(R.string.menu_playback)) }
                    item { TvMenuRow(stringResource(R.string.menu_fullscreen), { fullscreen = !fullscreen; vm.preferences.startupFullscreen = fullscreen }, fullscreen, modifier = Modifier.menuRow(0)) }
                    item { TvMenuRow(stringResource(R.string.menu_start_favourites), { startFav = !startFav; vm.preferences.startFavourites = startFav }, startFav, modifier = Modifier.menuRow(1)) }
                    item { TvMenuRow(stringResource(R.string.menu_cycle), { vm.setCycle(!cycle) }, cycle, modifier = Modifier.menuRow(2)) }
                    item { TvMenuRow(stringResource(R.string.menu_prefer_last), { lastWorking = !lastWorking; vm.preferences.preferLastWorking = lastWorking }, lastWorking, modifier = Modifier.menuRow(4)) }
                    item { TvSettingsHeading(stringResource(R.string.menu_home_lists)) }
                    item { TvMenuRow(stringResource(R.string.menu_show_all), { vm.setHomeListVisibility(homeLists.copy(allChannels = !homeLists.allChannels)) }, homeLists.allChannels) }
                    item { TvMenuRow(stringResource(R.string.menu_show_favourites), { vm.setHomeListVisibility(homeLists.copy(favourites = !homeLists.favourites)) }, homeLists.favourites) }
                    item { TvSettingsHeading(stringResource(R.string.menu_programme_guide)) }
                    item { TvMenuRow(stringResource(R.string.menu_enable_guide), { vm.setEpgEnabled(!epgEnabled) }, epgEnabled) }
                    item { Text(stringResource(R.string.menu_guide_url), color = StrixPalette.OnBackground) }
                    item { MenuField(epg, stringResource(R.string.menu_guide_url), { epg = it }, { focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Down) }) }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            GlassButton(stringResource(if (epgEnabled) R.string.menu_save_guide else R.string.menu_save_url), {
                                keyboard?.hide()
                                vm.refreshEpg(epg)
                            })
                            guideStatus?.let { status ->
                                Text(stringResource(status), color = StrixPalette.OnBackground, modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                })
                            }
                        }
                    }
                    item { TvSettingsHeading(stringResource(R.string.menu_experimental)) }
                    item { TvMenuRow(stringResource(R.string.menu_lab_stats), { vm.setPlaybackLab(lab.copy(statsOverlay = !lab.statsOverlay)) }, lab.statsOverlay) }
                    item { TvMenuRow(stringResource(R.string.menu_lab_surface), { vm.setPlaybackLab(lab.copy(surfaceView = !lab.surfaceView)) }, lab.surfaceView) }
                    item { TvMenuRow(stringResource(R.string.menu_lab_cushion), { vm.setPlaybackLab(lab.copy(gentleCushion = !lab.gentleCushion)) }, lab.gentleCushion) }
                    item { Text(stringResource(R.string.menu_list_warmup, warmupSeconds), color = StrixPalette.OnBackground) }
                    item {
                        MenuField(warmupText, stringResource(R.string.menu_list_warmup_hint), { warmupText = it }) {
                            hideKeyboard()
                            warmupMessage = if (vm.setListWarmupSeconds(warmupText)) R.string.menu_list_warmup_saved else R.string.menu_list_warmup_invalid
                        }
                    }
                    warmupMessage?.let { message -> item { Text(stringResource(message), color = StrixPalette.Muted) } }
                    item { TvSettingsHeading(stringResource(R.string.menu_sources_storage)) }
                    item { TvMenuRow(stringResource(R.string.menu_change_sources), onSource) }
                    item { TvMenuRow(stringResource(R.string.menu_manage_addons), { page = "Manage addons" }, modifier = Modifier.menuRow(20)) }
                    item { TvMenuRow(stringResource(R.string.menu_refresh_channels), { vm.refreshCurrent(); onClose() }) }
                    item { TvMenuRow(stringResource(R.string.menu_sync_phone), onSync) }
                    item { TvMenuRow(stringResource(R.string.menu_storage), { page = "Storage" }, modifier = Modifier.menuRow(21)) }
                    item { Text("Strix Live TV · v$version", color = StrixPalette.Muted, fontSize = StrixTextSize.Caption, modifier = Modifier.padding(top = 12.dp)) }
                }
            }
            "Storage" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(if (storageBusy) stringResource(R.string.menu_working) else storageText, color = StrixPalette.OnBackground) }
                item { Text(stringResource(R.string.menu_cache_hint), color = StrixPalette.Muted) }
                item { GlassButton(stringResource(R.string.menu_storage_info), { maintenance() }, Modifier.menuRow(0)) }
                item { GlassButton(stringResource(R.string.menu_clear_images), { if (!storageBusy) storageConfirm = "images" }) }
                item { GlassButton(stringResource(R.string.menu_clear_guide), { if (!storageBusy) storageConfirm = "guide" }) }
                if (storageConfirm.isNotEmpty()) {
                    item { Text(stringResource(if (storageConfirm == "images") R.string.menu_delete_logos else R.string.menu_delete_epg), color = StrixPalette.OnBackground) }
                    item { GlassButton(stringResource(R.string.menu_clear_confirm), {
                        val target = storageConfirm; storageConfirm = ""
                        maintenance {
                            if (target == "images") {
                                val loader = SingletonImageLoader.get(context)
                                loader.memoryCache?.clear()
                                withContext(Dispatchers.IO) { loader.diskCache?.clear() }
                            } else vm.clearGuideCache()
                        }
                    }) }
                    item { GlassButton(stringResource(R.string.menu_cancel), { storageConfirm = "" }) }
                }
            }
            "Manage addons" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (installed.isEmpty()) item { Text(stringResource(R.string.menu_no_addons), color = StrixPalette.Muted) }
                items(installed.size, key = { installed[it].first }) { index ->
                    val (key, label) = installed[index]
                    TvMenuRow(label, checked = key !in disabled, onClick = {
                        vm.setAddonEnabled(key, key in disabled); disabled = vm.preferences.disabledAddons
                    }, modifier = Modifier.menuRow(index))
                }
            }
            "Addons", "Library" -> {
                if (page == "Addons") {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.weight(1f)) { MenuField(search, stringResource(R.string.menu_search_addons), { search = it }, { hideKeyboard(); vm.searchAddons(search) }) }
                        GlassButton(stringResource(R.string.menu_search), { hideKeyboard(); vm.searchAddons(search) })
                    }
                    Text(message, color = StrixPalette.Muted)
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val entries = if (page == "Addons") results else library
                    items(entries.size, key = { entries[it].id.value }) { index ->
                        val channel = entries[index]
                        val label = "${if (channel.id.value in favourites) "★ " else ""}${channel.label} · ${channel.group.orEmpty()}"
                        GlassButton(label, { choose(channel) }, Modifier.menuRow(index))
                    }
                }
            }
            "Channel" -> selected?.let { channel ->
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(channel.label, color = StrixPalette.OnBackground, fontSize = StrixTextSize.Body) }
                    item { Text(message, color = StrixPalette.Muted) }
                    item { GlassButton(stringResource(R.string.menu_play), { play(channel) }, Modifier.menuRow(0)) }
                    item { GlassButton(stringResource(R.string.menu_sources), { page = "Sources" }, Modifier.menuRow(1)) }
                    item { GlassButton(if (channel.id.value in favourites) stringResource(R.string.menu_remove_fav) else stringResource(R.string.menu_add_fav), { vm.toggleChannelFavourite(channel) }, Modifier.menuRow(2)) }
                    item { GlassButton(stringResource(R.string.menu_edit_groups), { page = "Groups" }, Modifier.menuRow(3)) }
                    item { GlassButton(stringResource(R.string.menu_change_number), { numberText = vm.preferences.numbered(channel).remoteNumber.takeIf { it > 0 }?.toString().orEmpty(); page = "Number" }, Modifier.menuRow(4)) }
                    if (channel.id.value.startsWith("addon:")) {
                        item { GlassButton(if(library.any { it.id == channel.id }) stringResource(R.string.menu_in_library) else stringResource(R.string.menu_save_library), { vm.saveAddon(channel, false) }) }
                        if (library.any { it.id == channel.id }) item { GlassButton(stringResource(R.string.menu_remove_library), { vm.removeAddon(channel); page = "Library" }) }
                    }
                }
            }
            "Groups" -> selected?.let { channel ->
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(message, color = StrixPalette.Muted) }
                    items(groups, key = { it.key }) { group -> GlassButton("${if(channel.id.value in group.ids) "✓ " else "+ "}${group.name}", { vm.toggleGroup(channel,group.key) }) }
                    item { MenuField(groupName, stringResource(R.string.menu_group_name), { groupName = it }, { hideKeyboard() }) }
                    item { GlassButton(stringResource(R.string.menu_create_group), { if(vm.createGroup(groupName)) groupName = ""; hideKeyboard() }) }
                }
            }
            "Number" -> selected?.let { channel ->
                Text(
                    stringResource(R.string.menu_number_help),
                    color = StrixPalette.Muted,
                )
                Text(message, color = StrixPalette.Muted)
                MenuField(numberText, stringResource(R.string.menu_number), { numberText = it }, { hideKeyboard() })
                GlassButton(stringResource(R.string.menu_save_number), { if(vm.setChannelNumber(channel,numberText)) { hideKeyboard(); page = "Channel" } })
                GlassButton(stringResource(R.string.menu_reset_number), { if(vm.setChannelNumber(channel,"")) page = "Channel" })
            }
            "Sources" ->
                selected?.let { channel ->
                    val savedByReference =
                        remember(savedSources) {
                            savedSources.asReversed().associateBy { it.reference }
                        }
                    val missingSources =
                        remember(sources, savedSources) {
                            val playableReferences = sources.mapTo(HashSet()) { it.reference }
                            savedSources.filter {
                                it.reference !in playableReferences || savedByReference[it.reference] != it
                            }
                        }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { Text(channel.label, color = StrixPalette.OnBackground, fontSize = StrixTextSize.Body) }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                GlassButton(stringResource(R.string.menu_backup), { addBackup(channel) }, Modifier.menuRow(0))
                                GlassButton(stringResource(R.string.menu_auto_first), {
                                    vm.playAuto(channel, reselectSources = true)
                                    onPlay()
                                })
                            }
                        }
                        if (lastWorking || savedSources.isNotEmpty()) {
                            item {
                                val orderHint =
                                    if (lastWorking) {
                                        stringResource(R.string.menu_prefer_hint)
                                    } else {
                                        stringResource(R.string.menu_order_hint)
                                    }
                                Text(orderHint, color = StrixPalette.Muted)
                            }
                        }
                        if (sources.isEmpty()) item { Text(message, color = StrixPalette.Muted) }
                        items(sources.size, key = { "source:${sources[it].reference}" }) { index ->
                            val source = sources[index]
                            val playing = channel.id == playingId && source.reference == current?.reference
                            val prefix = if (playing) "${stringResource(R.string.menu_now_playing)} · " else ""
                            TvMenuRow("$prefix${index + 1}. ${source.label}", {
                                chosenReference = source.reference
                                page = "Streams"
                                vm.loadStreams(channel, source.reference)
                            }, modifier = Modifier.menuRow(index + 2))
                            savedByReference[source.reference]?.let { saved ->
                                SourceOrderButtons(saved, savedSources) { delta, remove ->
                                    editSource(channel, saved, delta, remove)
                                }
                            }
                        }
                        if (!busy || sources.isNotEmpty()) {
                            items(missingSources, key = { it.id }) { saved ->
                                Text(saved.label, color = StrixPalette.Muted)
                                SourceOrderButtons(saved, savedSources) { delta, remove ->
                                    editSource(channel, saved, delta, remove)
                                }
                            }
                        }
                    }
                }
            "Add backup" ->
                selected?.let { channel ->
                    val target = backupTarget
                    if (target != null) {
                        Text(stringResource(R.string.menu_as_backup, target.name, channel.name), color = StrixPalette.OnBackground)
                        Text(stringResource(R.string.menu_backup_hint), color = StrixPalette.Muted)
                        if (message.isNotBlank()) Text(message, color = StrixPalette.Muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GlassButton(stringResource(R.string.menu_backup_confirm), {
                                if (vm.mergeChannels(channel, target)) {
                                    vm.stopAddonBrowse()
                                    backupTarget = null
                                    page = "Sources"
                                }
                            })
                            GlassButton(stringResource(R.string.menu_cancel), { backupTarget = null })
                        }
                    } else {
                        Text(channel.label, color = StrixPalette.OnBackground, fontSize = StrixTextSize.Body)
                        MenuField(pickQuery, stringResource(R.string.menu_search_saved), { pickQuery = it }, {
                            hideKeyboard()
                            localQuery = pickQuery
                        })
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GlassButton(stringResource(R.string.menu_search_saved), {
                                hideKeyboard()
                                localQuery = pickQuery
                            })
                            GlassButton(stringResource(R.string.menu_search_addons), {
                                hideKeyboard()
                                vm.searchAddons(pickQuery)
                            })
                        }
                        val candidates =
                            remember(localResults, results, savedSources, sources, channel) {
                                val linkedIds = savedSources.mapTo(HashSet()) { it.id }.apply { add(channel.id.value) }
                                val playableReferences = sources.mapTo(HashSet()) { it.reference }
                                (localResults + results).distinctBy { it.id }.filterNot {
                                    it.id.value in linkedIds || it.streamUrl in playableReferences
                                }
                            }
                        if (busy || message.isNotBlank()) Text(message, color = StrixPalette.Muted)
                        if (candidates.isEmpty() && !busy) Text(stringResource(R.string.menu_no_sources), color = StrixPalette.Muted)
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(candidates, key = { it.id.value }) { candidate ->
                                TvMenuRow("${candidate.name} · ${candidate.group.orEmpty()}", {
                                    vm.addonMessage.value = ""
                                    backupTarget = candidate
                                })
                            }
                        }
                    }
                }
            "Streams" -> selected?.let { channel ->
                Text(message, color = StrixPalette.Muted)
                chosenReference?.let { reference ->
                    GlassButton(stringResource(R.string.menu_play_selected), {
                        vm.playSource(channel, reference)
                        onPlay()
                    })
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(choices.size) { index ->
                        val option = choices[index]
                        GlassButton(option.title ?: stringResource(R.string.menu_stream_n, index + 1), {
                            vm.playChoice(channel, option)
                            onPlay()
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceOrderButtons(
    source: ChannelsViewModel.SavedSourceRow,
    order: List<ChannelsViewModel.SavedSourceRow>,
    edit: (delta: Int?, remove: Boolean) -> Unit,
) {
    val index = order.indexOf(source)
    val earlier = remember { FocusRequester() }
    val later = remember { FocusRequester() }
    var requested by remember { mutableIntStateOf(0) }
    LaunchedEffect(index) {
        if (requested != 0 && order.size > 1) {
            val focusEarlier = index > 0 && (requested < 0 || index == order.lastIndex)
            (if (focusEarlier) earlier else later).requestFocus()
            requested = 0
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (index > 0) GlassButton(stringResource(R.string.menu_move_earlier), {
            requested = -1
            edit(-1, false)
        }, Modifier.focusRequester(earlier))
        if (index < order.lastIndex) GlassButton(stringResource(R.string.menu_move_later), {
            requested = 1
            edit(1, false)
        }, Modifier.focusRequester(later))
        if (!source.isAnchor) GlassButton(stringResource(R.string.menu_remove_backup), { edit(null, true) })
    }
}

@Composable
private fun TvSettingsHeading(label: String) {
    Text(label, color = StrixPalette.Primary, fontSize = StrixTextSize.Caption, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun TvMenuRow(
    label: String,
    onClick: () -> Unit,
    checked: Boolean? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = StrixPalette.Surface,
            focusedContainerColor = StrixPalette.SurfaceVariant,
            pressedContainerColor = StrixPalette.SurfaceVariant,
        ),
        modifier = modifier.fillMaxWidth().focusRing(width = 2.dp, cornerRadius = 12.dp).semantics {
            if (checked != null) {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
            }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 50.dp).padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(label, modifier = Modifier.weight(1f), color = StrixPalette.OnBackground, fontSize = StrixTextSize.Secondary)
            if (checked != null) {
                Text(stringResource(if (checked) R.string.setting_on else R.string.setting_off), color = if (checked) StrixPalette.Primary else StrixPalette.Muted, fontSize = StrixTextSize.Caption)
            } else {
                Canvas(Modifier.size(12.dp)) {
                    val start = Offset(size.width * .32f, 0f)
                    val middle = Offset(size.width * .72f, size.height * .5f)
                    val end = Offset(start.x, size.height)
                    drawLine(StrixPalette.Muted, start, middle, 1.5.dp.toPx())
                    drawLine(StrixPalette.Muted, middle, end, 1.5.dp.toPx())
                }
            }
        }
    }
}

@Composable
private fun MenuField(value: String, label: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    TvTextField(
        value,
        onChange,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }.focusRing(width = 2.dp, cornerRadius = 10.dp)
            .background(StrixPalette.BackgroundElevated, shape).border(1.dp, StrixPalette.Border, shape).padding(12.dp),
        onDone = onDone,
    )
}

// Lazy rows appear a frame or two after a page switch.
private const val FOCUS_FRAMES = 3
