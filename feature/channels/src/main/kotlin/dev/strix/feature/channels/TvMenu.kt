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
internal fun TvMenu(vm: ChannelsViewModel, onClose: () -> Unit, onGuide: () -> Unit, onSource: () -> Unit, onPlay: () -> Unit, onSync: () -> Unit, openStreams: Boolean = false) {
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
    var page by remember { mutableStateOf(if (openStreams) "Streams" else "Menu") }
    var selected by remember { mutableStateOf<Channel?>(if (openStreams) vm.focused() else null) }
    var search by remember { mutableStateOf("") }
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
        if (page == "Menu" || (openStreams && page == "Streams")) onClose()
        else if (page == "Channel" || page == "Streams") { page = "Addons"; selected = null }
        else page = "Menu"
    }
    fun choose(channel: Channel) { selected = channel; page = "Channel" }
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
                item { GlassButton("Search addon catalogues", { page = "Addons" }) }
                item { GlassButton("Manage addons", { page = "Manage addons" }) }
                item { GlassButton("Library (${library.size})", { page = "Library" }) }
                item { GlassButton("Toggle favourite: ${vm.focused()?.label.orEmpty()}", { vm.toggleFavourite() }) }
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
                        GlassButton("${channel.label} · ${channel.group.orEmpty()}", { choose(channel) })
                    }
                }
            }
            "Channel" -> selected?.let { channel ->
                Text(channel.label, color = StrixPalette.OnBackground, fontSize = 20.sp)
                GlassButton("Play", { play(channel) })
                GlassButton("Playback sources", { page = "Streams"; vm.loadStreams(channel) })
                GlassButton("Save to Library", { vm.saveAddon(channel, false) })
                GlassButton(if (channel.id.value in favourites) "Saved in Favourites" else "Add to Favourites", { vm.saveAddon(channel, true) })
                if (library.any { it.id == channel.id }) GlassButton("Remove from Library", { vm.removeAddon(channel); page = "Library" })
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
