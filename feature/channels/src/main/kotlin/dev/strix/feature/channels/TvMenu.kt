package dev.strix.feature.channels

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import dev.strix.core.data.StorageStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.model.Channel
import dev.strix.feature.channels.components.GlassButton

@Composable
internal fun TvMenu(vm: ChannelsViewModel, onClose: () -> Unit, onGuide: () -> Unit, onSource: () -> Unit, onPlay: () -> Unit, onSync: () -> Unit, openStreams: Boolean = false, openChannel: Boolean = false) {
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
    var page by remember { mutableStateOf(if (openStreams) "Streams" else if (openChannel) "Channel" else "Menu") }
    var selected by remember { mutableStateOf<Channel?>(if (openStreams || openChannel) vm.focused() else null) }
    var search by remember { mutableStateOf("") }
    var channelParent by remember { mutableStateOf(if(openChannel) "Menu" else "Addons") }
    var numberText by remember { mutableStateOf("") }
    var groupName by remember { mutableStateOf("") }
    var mergeTarget by remember { mutableStateOf<Channel?>(null) }
    var localResults by remember { mutableStateOf(emptyList<Channel>()) }
    val groups by vm.groups.collectAsStateWithLifecycle()
    var pickQuery by remember { mutableStateOf("") }
    var sourceRevision by remember { mutableIntStateOf(0) }
    var savedSources by remember { mutableStateOf(emptyList<Pair<String,String>>()) }
    LaunchedEffect(page, selected, sourceRevision) { if(page == "Manage sources") savedSources = selected?.let { vm.savedSourceRows(it) }.orEmpty() }
    fun findLocal() { val text = pickQuery; maintenanceScope.launch { localResults = vm.findLocalChannels(text) } }

    var epg by remember { mutableStateOf(vm.preferences.epgUrl) }
    var auto by remember { mutableStateOf(vm.preferences.autoStream) }
    var lastWorking by remember { mutableStateOf(vm.preferences.preferLastWorking) }
    var fullscreen by remember { mutableStateOf(vm.preferences.startupFullscreen) }
    var startFav by remember { mutableStateOf(vm.preferences.startFavourites) }
    var disabled by remember { mutableStateOf(vm.preferences.disabledAddons) }
    var installed by remember { mutableStateOf(emptyList<Pair<String,String>>()) }
    LaunchedEffect(page) { if (page == "Manage addons") installed = vm.addonSettings(); if (page == "Storage") { storageConfirm = ""; maintenance() } }
    LaunchedEffect(Unit) { if (openStreams) selected?.let { vm.loadStreams(it) } }
    val cycle by vm.cycle.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val results by vm.addonResults.collectAsStateWithLifecycle()
    val choices by vm.streamChoices.collectAsStateWithLifecycle()
    val sources by vm.playbackSources.collectAsStateWithLifecycle()
    var chosenReference by remember { mutableStateOf<String?>(null) }
    val sourceSelected = chosenReference != null
    val message by vm.addonMessage.collectAsStateWithLifecycle()
    val busy by vm.addonBusy.collectAsStateWithLifecycle()
    val favourites by vm.favourites.collectAsStateWithLifecycle()
    val back = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    fun hideKeyboard() { keyboard?.hide(); focus.clearFocus(force = true); runCatching { back.requestFocus() } }
    fun goBack() {
        hideKeyboard()
        vm.stopAddonBrowse()
        if(page == "Streams" && sourceSelected){chosenReference=null;selected?.let{vm.loadStreams(it)};return}
        if (page == "Menu" || (openStreams && page == "Streams") || (openChannel && page == "Channel")) onClose()
        else if (page in listOf("Groups", "Number", "Merge", "Manage sources")) { page = "Channel"; mergeTarget = null }
        else if (page == "Streams") page = if (selected != null) "Channel" else "Menu"
        else if (page == "Channel") { page = channelParent; selected = null }
        else page = "Menu"
    }
    fun choose(channel: Channel) { channelParent = page; selected = channel; page = "Channel" }
    fun play(channel: Channel) { if (auto) { vm.playAuto(channel); onPlay() } else { selected = channel; page = "Streams"; vm.loadStreams(channel) } }
    BackHandler { goBack() }
    LaunchedEffect(page) { runCatching { back.requestFocus() } }
    Column(Modifier.fillMaxSize().background(StrixPalette.Background).padding(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            GlassButton("Back", { goBack() }, Modifier.focusRequester(back))
            Text(page, color = StrixPalette.OnBackground, fontSize = 24.sp)
        }
        when (page) {
            "Menu" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { GlassButton("Settings", { page = "Settings" }) }
                item { GlassButton("Storage management", { page = "Storage" }) }
                item { GlassButton("Discover live TV", { page = "Addons" }) }
                item { GlassButton("Manage addons", { page = "Manage addons" }) }
                item { GlassButton("Library (${library.size})", { page = "Library" }) }
                item { GlassButton("Current channel options", { vm.focused()?.let { choose(it) } }) }
                item { GlassButton("Playback sources for current channel", { vm.focused()?.let { selected = it; page = "Streams"; vm.loadStreams(it) } }) }
                item { GlassButton("TV guide", onGuide) }
                item { GlassButton("Refresh IPTV", { vm.refreshCurrent(); onClose() }) }
                item { GlassButton("Pair mobile / Sync", onSync) }
                item { GlassButton("Change source", onSource) }
            }
            "Settings" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text("Strix TV · v${context.packageManager.getPackageInfo(context.packageName, 0).versionName}", color = StrixPalette.Muted) }
                item { GlassButton("Direct fullscreen startup: ${if (fullscreen) "On" else "Off"}", { fullscreen = !fullscreen; vm.preferences.startupFullscreen = fullscreen }) }
                item { GlassButton("Start in favourites: ${if (startFav) "On" else "Off"}", { startFav = !startFav; vm.preferences.startFavourites = startFav }) }
                item { GlassButton("Cycle channel navigation: ${if (cycle) "On" else "Off"}", { vm.setCycle(!cycle) }) }
                item { GlassButton("Auto-play first working addon stream: ${if (auto) "On" else "Off"}", { auto = !auto; vm.preferences.autoStream = auto }) }
                item { GlassButton("Prefer last working source: ${if (lastWorking) "On" else "Off"}", { lastWorking = !lastWorking; vm.preferences.preferLastWorking = lastWorking }) }
                item { Text("Custom XMLTV EPG URL (XML or GZIP)", color = StrixPalette.OnBackground) }
                item { MenuField(epg, { epg = it }, { hideKeyboard() }) }
                item { GlassButton("Save and refresh EPG", { if (epg.isBlank() || epg.startsWith("https://") || epg.startsWith("http://")) { vm.refreshEpg(epg); hideKeyboard() } }) }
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
                    item { GlassButton("Playback sources", { page = "Streams"; vm.loadStreams(channel) }) }
                    item { GlassButton(if (channel.id.value in favourites) "★ Remove from Favourites" else "Add to Favourites", { vm.toggleChannelFavourite(channel) }) }
                    item { GlassButton("Add / remove groups", { page = "Groups" }) }
                    item { GlassButton("Change channel number", { numberText = vm.preferences.numbered(channel).remoteNumber.takeIf { it > 0 }?.toString().orEmpty(); page = "Number" }) }
                    item { GlassButton("Manage playback sources", { page = "Manage sources" }) }
                    item { GlassButton("Merge with another channel", { pickQuery = ""; localResults = emptyList(); vm.stopAddonBrowse(); vm.addonResults.value = emptyList(); mergeTarget = null; page = "Merge" }) }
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
                Text(message, color = StrixPalette.Muted)
                MenuField(numberText, { numberText = it }, { hideKeyboard() })
                GlassButton("Save number", { if(vm.setChannelNumber(channel,numberText)) { hideKeyboard(); page = "Channel" } })
                GlassButton("Reset number", { if(vm.setChannelNumber(channel,"")) page = "Channel" })
            }
            "Manage sources" -> selected?.let { channel ->
                Text("Saved source order · first tried first unless last-working preference applies", color = StrixPalette.Muted)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(savedSources, key = { it.first }) { (id,label) ->
                        Text(label, color = StrixPalette.OnBackground)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassButton("Move up", { if(vm.editSourceOrder(channel,id,-1)) sourceRevision++ })
                            GlassButton("Move down", { if(vm.editSourceOrder(channel,id,1)) sourceRevision++ })
                            GlassButton("Remove alternate", { if(vm.editSourceOrder(channel,id,null,true)) sourceRevision++ })
                        }
                    }
                }
            }
            "Merge" -> selected?.let { channel ->
                Text("Choose an alternate for ${channel.label}. The primary keeps its number and group entry.", color = StrixPalette.Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f)) { MenuField(pickQuery, { pickQuery = it }, { hideKeyboard(); findLocal() }) }
                    GlassButton("Search saved / IPTV", { hideKeyboard(); findLocal() })
                    GlassButton("Search addons", { hideKeyboard(); vm.searchAddons(pickQuery) })
                }
                Text(message, color = StrixPalette.Muted)
                val target = mergeTarget
                if(target != null) {
                    Text("Merge ${target.name} into ${channel.name}? Check language and quality.", color = StrixPalette.OnBackground)
                    GlassButton("Confirm merge", { if(vm.mergeChannels(channel,target)) { mergeTarget = null; page = "Channel" } })
                    GlassButton("Cancel", { mergeTarget = null })
                } else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items((localResults + results).distinctBy { it.id }.filter { it.id != channel.id }, key = { it.id.value }) { candidate ->
                        GlassButton("${candidate.name} · ${candidate.group.orEmpty()}", { mergeTarget = candidate })
                    }
                }
            }
            "Streams" -> selected?.let { channel ->
                Text(message, color = StrixPalette.Muted)
                GlassButton(if(sourceSelected) "Play selected source" else "Auto-play first working stream", { val ref=chosenReference; if(ref==null) vm.playAuto(channel) else vm.playSource(channel,ref); onPlay() })
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if(!sourceSelected) items(sources.size) { i -> val source = sources[i]; GlassButton("${i+1}. ${source.label}", { chosenReference=source.reference;vm.loadStreams(channel,source.reference) }) }
                    else items(choices.size) { i -> val option = choices[i]; GlassButton(option.title ?: "Stream ${i + 1}", { vm.playChoice(channel, option); onPlay() }) }
                }
            }
        }
    }
}

@Composable
private fun MenuField(value: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    BasicTextField(value, onChange, singleLine = true, textStyle = TextStyle(color = StrixPalette.OnBackground, fontSize = 16.sp), cursorBrush = SolidColor(StrixPalette.OnBackground), modifier = Modifier.fillMaxWidth().background(StrixPalette.BackgroundElevated).padding(12.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onDone() }))
}
