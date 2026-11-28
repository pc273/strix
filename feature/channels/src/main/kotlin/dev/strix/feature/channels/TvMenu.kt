package dev.strix.feature.channels

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import dev.strix.core.data.StorageStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
        "Channels: $channels · EPG entries: $programmes\nDatabase + journal: ${StorageStats.format(StorageStats.catalogueBytes(context))}\nImage disk cache: ${StorageStats.format(disk?.size ?: 0L)} / ${StorageStats.format(disk?.maxSize ?: 0L)}"
    }
    fun maintenance(action: suspend () -> Unit = {}) {
        if (storageBusy) return
        storageBusy = true
        maintenanceScope.launch {
            try { action(); storageText = storageSummary() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { storageText = "Storage operation failed. Try again." }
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

    var epg by remember { mutableStateOf(vm.preferences.epgUrl) }
    var auto by remember { mutableStateOf(vm.preferences.autoStream) }
    var lastWorking by remember { mutableStateOf(vm.preferences.preferLastWorking) }
    var fullscreen by remember { mutableStateOf(vm.preferences.startupFullscreen) }
    var startFav by remember { mutableStateOf(vm.preferences.startFavourites) }
    var disabled by remember { mutableStateOf(vm.preferences.disabledAddons) }
    var installed by remember { mutableStateOf(emptyList<Pair<String,String>>()) }
    LaunchedEffect(page) { if (page == "Manage addons") installed = vm.addonSettings(); if (page == "Storage") { storageConfirm = ""; maintenance() } }
    val cycle by vm.cycle.collectAsStateWithLifecycle()
    val homeLists by vm.homeListVisibility.collectAsStateWithLifecycle()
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

    fun play(channel: Channel) {
        if (auto) {
            vm.playAuto(channel)
            onPlay()
        } else {
            selected = channel
            page = "Sources"
        }
    }
    BackHandler { goBack() }
    LaunchedEffect(page, backupTarget) { runCatching { back.requestFocus() } }
    Column(
        Modifier.fillMaxSize().background(StrixPalette.Background).padding(horizontal = 40.dp, vertical = 28.dp)
            .wrapContentWidth().widthIn(max = 720.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val title = when (page) {
                "Addons" -> "Discover live TV"
                "Channel" -> "Channel options"
                "Storage" -> "Storage management"
                else -> page
            }
            Text(title, modifier = Modifier.weight(1f), color = StrixPalette.OnBackground, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            GlassButton("Back", { goBack() }, Modifier.focusRequester(back))
        }
        when (page) {
            "Menu" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { TvMenuRow("TV guide", onGuide) }
                item { TvMenuRow("Discover live TV", { page = "Addons" }) }
                item { TvMenuRow("Library (${library.size})", { page = "Library" }) }
                vm.focused()?.let { channel -> item { TvMenuRow("Channel options", { choose(channel) }) } }
                item { TvMenuRow("Settings", { page = "Settings" }) }
            }
            "Settings" -> {
                val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                    item { TvSettingsHeading("Playback") }
                    item { TvMenuRow("Direct fullscreen startup", { fullscreen = !fullscreen; vm.preferences.startupFullscreen = fullscreen }, fullscreen) }
                    item { TvMenuRow("Start in favourites", { startFav = !startFav; vm.preferences.startFavourites = startFav }, startFav) }
                    item { TvMenuRow("Cycle channel navigation", { vm.setCycle(!cycle) }, cycle) }
                    item { TvMenuRow("Auto-play first working addon stream", { auto = !auto; vm.preferences.autoStream = auto }, auto) }
                    item { TvMenuRow("Prefer last working source", { lastWorking = !lastWorking; vm.preferences.preferLastWorking = lastWorking }, lastWorking) }
                    item { TvSettingsHeading("Home lists") }
                    item { TvMenuRow("Show All channels", { vm.setHomeListVisibility(homeLists.copy(allChannels = !homeLists.allChannels)) }, homeLists.allChannels) }
                    item { TvMenuRow("Show Favourites", { vm.setHomeListVisibility(homeLists.copy(favourites = !homeLists.favourites)) }, homeLists.favourites) }
                    item { TvSettingsHeading("Programme guide") }
                    item { TvMenuRow("Enable programme guide", { vm.setEpgEnabled(!epgEnabled) }, epgEnabled) }
                    item { Text("Custom XMLTV URL", color = StrixPalette.OnBackground) }
                    item { MenuField(epg, { epg = it }, { hideKeyboard() }) }
                    item { GlassButton(if (epgEnabled) "Save and refresh EPG" else "Save XMLTV URL", { if (epg.isBlank() || epg.startsWith("https://") || epg.startsWith("http://")) { vm.refreshEpg(epg); hideKeyboard() } }) }
                    item { TvSettingsHeading("Sources and storage") }
                    item { TvMenuRow("Change sources", onSource) }
                    item { TvMenuRow("Manage addons", { page = "Manage addons" }) }
                    item { TvMenuRow("Refresh channels", { vm.refreshCurrent(); onClose() }) }
                    item { TvMenuRow("Pair and sync with phone", onSync) }
                    item { TvMenuRow("Storage management", { page = "Storage" }) }
                    item { Text("Strix Live TV · v$version", color = StrixPalette.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp)) }
                }
            }
            "Storage" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(if (storageBusy) "Working…" else storageText, color = StrixPalette.OnBackground) }
                item { Text("Clearing caches preserves sources, channel numbers, groups and favourites. Database space may be reused rather than immediately released.", color = StrixPalette.Muted) }
                item { GlassButton("Refresh storage info", { maintenance() }) }
                item { GlassButton("Clear image cache", { if (!storageBusy) storageConfirm = "images" }) }
                item { GlassButton("Clear EPG cache", { if (!storageBusy) storageConfirm = "guide" }) }
                if (storageConfirm.isNotEmpty()) {
                    item { Text("Clear ${if (storageConfirm == "images") "downloaded logos" else "downloaded programme guide"}?", color = StrixPalette.OnBackground) }
                    item { GlassButton("Confirm clear", {
                        val target = storageConfirm; storageConfirm = ""
                        maintenance {
                            if (target == "images") {
                                val loader = SingletonImageLoader.get(context)
                                loader.memoryCache?.clear()
                                withContext(Dispatchers.IO) { loader.diskCache?.clear() }
                            } else vm.clearGuideCache()
                        }
                    }) }
                    item { GlassButton("Cancel", { storageConfirm = "" }) }
                }
            }
            "Manage addons" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (installed.isEmpty()) item { Text("No addons configured. Add a manifest under Change sources.", color = StrixPalette.Muted) }
                items(installed, key = { it.first }) { (key, label) ->
                    GlassButton("$label: ${if (key in disabled) "Disabled" else "Enabled"}", {
                        vm.setAddonEnabled(key, key in disabled); disabled = vm.preferences.disabledAddons
                    })
                }
            }
            "Addons", "Library" -> {
                if (page == "Addons") {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.weight(1f)) { MenuField(search, { search = it }, { hideKeyboard(); vm.searchAddons(search) }) }
                        GlassButton("Search", { hideKeyboard(); vm.searchAddons(search) })
                    }
                    Text(message, color = StrixPalette.Muted)
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(if (page == "Addons") results else library, key = { it.id.value }) { channel ->
                        GlassButton("${if(channel.id.value in favourites) "★ " else ""}${channel.label} · ${channel.group.orEmpty()}", { choose(channel) })
                    }
                }
            }
            "Channel" -> selected?.let { channel ->
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(channel.label, color = StrixPalette.OnBackground, fontSize = 20.sp) }
                    item { Text(message, color = StrixPalette.Muted) }
                    item { GlassButton("Play", { play(channel) }) }
                    item { GlassButton("Sources", { page = "Sources" }) }
                    item { GlassButton(if (channel.id.value in favourites) "★ Remove from Favourites" else "Add to Favourites", { vm.toggleChannelFavourite(channel) }) }
                    item { GlassButton("Add / remove groups", { page = "Groups" }) }
                    item { GlassButton("Change channel number", { numberText = vm.preferences.numbered(channel).remoteNumber.takeIf { it > 0 }?.toString().orEmpty(); page = "Number" }) }
                    if (channel.id.value.startsWith("addon:")) {
                        item { GlassButton(if(library.any { it.id == channel.id }) "Saved in Library" else "Save to Library", { vm.saveAddon(channel, false) }) }
                        if (library.any { it.id == channel.id }) item { GlassButton("Remove from Library", { vm.removeAddon(channel); page = "Library" }) }
                    }
                }
            }
            "Groups" -> selected?.let { channel ->
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(message, color = StrixPalette.Muted) }
                    items(groups, key = { it.key }) { group -> GlassButton("${if(channel.id.value in group.ids) "✓ " else "+ "}${group.name}", { vm.toggleGroup(channel,group.key) }) }
                    item { MenuField(groupName, { groupName = it }, { hideKeyboard() }) }
                    item { GlassButton("Create group", { if(vm.createGroup(groupName)) groupName = ""; hideKeyboard() }) }
                }
            }
            "Number" -> selected?.let { channel ->
                Text(
                    "This number applies in All channels. Saved groups use their own order.",
                    color = StrixPalette.Muted,
                )
                Text(message, color = StrixPalette.Muted)
                MenuField(numberText, { numberText = it }, { hideKeyboard() })
                GlassButton("Save number", { if(vm.setChannelNumber(channel,numberText)) { hideKeyboard(); page = "Channel" } })
                GlassButton("Reset number", { if(vm.setChannelNumber(channel,"")) page = "Channel" })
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
                        item { Text(channel.label, color = StrixPalette.OnBackground, fontSize = 20.sp) }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                GlassButton("Add backup", { addBackup(channel) })
                                GlassButton("Auto-play first working stream", {
                                    vm.playAuto(channel)
                                    onPlay()
                                })
                            }
                        }
                        if (lastWorking || savedSources.isNotEmpty()) {
                            item {
                                val orderHint =
                                    if (lastWorking) {
                                        "Strix may start with the last working source."
                                    } else {
                                        "Sources are tried in the order shown."
                                    }
                                Text(orderHint, color = StrixPalette.Muted)
                            }
                        }
                        if (sources.isEmpty()) item { Text(message, color = StrixPalette.Muted) }
                        items(sources.size) { index ->
                            val source = sources[index]
                            TvMenuRow("${index + 1}. ${source.label}", {
                                chosenReference = source.reference
                                page = "Streams"
                                vm.loadStreams(channel, source.reference)
                            })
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
                        Text("Add ${target.name} as a backup for ${channel.name}?", color = StrixPalette.OnBackground)
                        Text("Check the language and picture quality before adding.", color = StrixPalette.Muted)
                        if (message.isNotBlank()) Text(message, color = StrixPalette.Muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GlassButton("Confirm backup", {
                                if (vm.mergeChannels(channel, target)) {
                                    vm.stopAddonBrowse()
                                    backupTarget = null
                                    page = "Sources"
                                }
                            })
                            GlassButton("Cancel", { backupTarget = null })
                        }
                    } else {
                        Text(channel.label, color = StrixPalette.OnBackground, fontSize = 20.sp)
                        MenuField(pickQuery, { pickQuery = it }, {
                            hideKeyboard()
                            localQuery = pickQuery
                        })
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GlassButton("Search saved channels", {
                                hideKeyboard()
                                localQuery = pickQuery
                            })
                            GlassButton("Search addons", {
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
                        if (candidates.isEmpty() && !busy) Text("No more matching sources.", color = StrixPalette.Muted)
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
                    GlassButton("Play selected source", {
                        vm.playSource(channel, reference)
                        onPlay()
                    })
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(choices.size) { index ->
                        val option = choices[index]
                        GlassButton(option.title ?: "Stream ${index + 1}", {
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
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (index > 0) GlassButton("Move earlier", { edit(-1, false) })
        if (index < order.lastIndex) GlassButton("Move later", { edit(1, false) })
        if (!source.isAnchor) GlassButton("Remove backup", { edit(null, true) })
    }
}

@Composable
private fun TvSettingsHeading(label: String) {
    Text(label, color = StrixPalette.Primary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun TvMenuRow(label: String, onClick: () -> Unit, checked: Boolean? = null) {
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = StrixPalette.Surface,
            focusedContainerColor = StrixPalette.SurfaceVariant,
            pressedContainerColor = StrixPalette.SurfaceVariant,
        ),
        modifier = Modifier.fillMaxWidth().focusRing(width = 2.dp, cornerRadius = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 50.dp).padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(label, modifier = Modifier.weight(1f), color = StrixPalette.OnBackground, fontSize = 16.sp)
            if (checked != null) {
                Text(if (checked) "On" else "Off", color = if (checked) StrixPalette.Primary else StrixPalette.Muted, fontSize = 14.sp)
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
private fun MenuField(value: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    TvTextField(
        value,
        onChange,
        modifier = Modifier.fillMaxWidth().focusRing(width = 2.dp, cornerRadius = 10.dp)
            .background(StrixPalette.BackgroundElevated, shape).border(1.dp, StrixPalette.Border, shape).padding(12.dp),
        onDone = onDone,
    )
}
