package dev.strix.feature.channels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.paging.PagingData
import androidx.paging.cachedIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.strix.core.common.result.StrixResult
import dev.strix.core.data.ChannelPagingRepository
import dev.strix.core.data.TvPreferences
import dev.strix.core.data.ChannelSources
import dev.strix.core.data.ChannelNumbers
import dev.strix.core.data.ChannelGroup
import dev.strix.core.data.ChannelGroupRules
import dev.strix.core.data.HomeListVisibility
import dev.strix.core.model.ChannelId
import kotlinx.coroutines.Job
import dev.strix.core.domain.epg.EpgRepository
import dev.strix.core.domain.onboarding.CredentialStore
import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelCategory
import dev.strix.core.model.StreamSourceConfig
import dev.strix.core.model.PlaybackReferences
import dev.strix.core.model.PlaybackOption
import dev.strix.core.network.addon.AddonClient
import dev.strix.core.model.epg.NowNext
import dev.strix.core.player.StrixPlayerFactory
import dev.strix.core.player.playback.StreamPlaybackController
import dev.strix.feature.channels.state.ChannelsIntent
import dev.strix.feature.channels.state.ChannelsUiState
import dev.strix.feature.channels.state.PendingLanding
import dev.strix.feature.channels.state.ScreenMode
import dev.strix.feature.channels.zap.KeypadZapController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Single source of truth for the channels screen.
 *
 * Everything that the old screen scattered across composable-local `mutableStateOf` +
 * `LaunchedEffect`s — the player, the preview/fullscreen mode, the zap commit, the
 * "unavailable" timeout — lives here as explicit, sequenced state, so behaviour is
 * deterministic (no self-cancelling effects, no stale callbacks flipping UI state).
 *
 * - Search is debounced before it re-queries FTS.
 * - The paged list is `cachedIn(viewModelScope)` so it survives recomposition.
 * - One [StreamPlaybackController] owns the single ExoPlayer (preview *and* fullscreen
 *   are the same surface) and exposes an explicit [StreamPlaybackController.Picture].
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class, UnstableApi::class)
@HiltViewModel
class ChannelsViewModel
    @Inject
    constructor(
        private val pagingRepository: ChannelPagingRepository,
        private val channelRepository: ChannelRepository,
        private val epgRepository: EpgRepository,
        playerFactory: StrixPlayerFactory,
        private val credentialStore: CredentialStore,
        private val addonClient: AddonClient,
        val preferences: TvPreferences,
    ) : ViewModel() {
        private val controller = StreamPlaybackController(
            playerFactory.createPreview(smoothStartup = true),
            viewModelScope,
            playerFactory::mediaSource,
        )

        /** The single ExoPlayer instance the UI binds its PlayerView to. */
        val player: ExoPlayer get() = controller.player

        /** Explicit playback picture state (Connecting / Playing / Unavailable). */
        val picture: StateFlow<StreamPlaybackController.Picture> = controller.picture

        /** Whether the current stream is actively playing. */
        val isPlaying: StateFlow<Boolean> = controller.isPlaying

        /** Deterministic keypad entry; commits straight to [zap] on the VM scope. */
        val keypad = KeypadZapController(viewModelScope, onCommit = ::zap)

        /** The channel a typed-but-uncommitted keypad number points at, for the OSD hint. */
        val keypadPreview: StateFlow<String?> =
            keypad.input
                .debounce(KEYPAD_PREVIEW_DEBOUNCE_MS)
                .flatMapLatest { text ->
                    val number = text.toIntOrNull()
                    if (number == null) {
                        flowOf<String?>(null)
                    } else {
                        flow {
                            val channel =
                                savedChannelByNumber(selectedCategory.value, number)
                                    ?: channelRepository.channelByNumber(number)
                            emit(channel?.label)
                        }
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        private val query = MutableStateFlow("")
        private val selectedCategory = MutableStateFlow<String?>(null)
        private val favouriteIds = MutableStateFlow(preferences.favourites)
        private val catalogueRevision = MutableStateFlow(0)
        val favourites = favouriteIds.asStateFlow()
        val starting = MutableStateFlow(true)
        val cycle = MutableStateFlow(preferences.cycle)
        private val playingId = MutableStateFlow<ChannelId?>(null)
        val playingChannelId = playingId.asStateFlow()
        private var addonJob: Job? = null
        private var addonGeneration = 0
        val addonResults = MutableStateFlow<List<Channel>>(emptyList())
        val streamChoices = MutableStateFlow<List<PlaybackOption>>(emptyList())
        val playbackSources = MutableStateFlow<List<ChannelSources.Source>>(emptyList())
        val sourceCounts = catalogueRevision.map { preferences.sourceGroups.values.flatMap { ids -> ids.map { it to ids.size } }.toMap() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyMap())
        val addonBusy = MutableStateFlow(false)
        val addonMessage = MutableStateFlow("")

        val library = MutableStateFlow(preferences.library)
        private suspend fun lookup(id: String): Channel? = library.value.firstOrNull { it.id.value == id } ?: channelRepository.channelById(ChannelId(id))
        private var customGroups = preferences.groups
        val groups = MutableStateFlow(customGroups)
        private val hideImportedCategories = preferences.hideImportedCategories
        private val mutableHomeListVisibility = MutableStateFlow(preferences.homeListVisibility)
        val homeListVisibility = mutableHomeListVisibility.asStateFlow()
        private fun isCustom(category: String?) = customGroups.any { it.key == category }
        private fun isSavedGroup(category: String?) = category == FAVOURITES || isCustom(category)

        private fun defaultHomeCategory(visibility: HomeListVisibility): String? {
            if (visibility.allChannels) return null
            val populatedFavourite = FAVOURITES.takeIf { visibility.favourites && favouriteIds.value.isNotEmpty() }
            return populatedFavourite ?: customGroups.firstOrNull { it.ids.isNotEmpty() }?.key
                ?: customGroups.firstOrNull()?.key ?: FAVOURITES.takeIf { visibility.favourites }
        }

        fun setHomeListVisibility(visibility: HomeListVisibility) {
            preferences.homeListVisibility = visibility
            mutableHomeListVisibility.value = visibility
            val category = selectedCategory.value
            if ((category == null && !visibility.allChannels) || (category == FAVOURITES && !visibility.favourites)) {
                selectedCategory.value = defaultHomeCategory(visibility)
                query.value = ""
                mutableLanding.value = null
            }
        }
        // One active group only; invalidate on catalogue refresh, membership or library change.
        private data class GroupCache(val ids: List<String>, val revision: Int, val library: List<Channel>, val rows: List<Channel>)
        private var groupCache: GroupCache? = null
        private suspend fun savedChannels(category: String?): List<Channel> {
            val ids = if (category == FAVOURITES) favouriteIds.value else customGroups.firstOrNull { it.key == category }?.ids.orEmpty()
            val revision = catalogueRevision.value
            val saved = library.value
            groupCache?.takeIf { it.ids == ids && it.revision == revision && it.library === saved }?.let { return it.rows }
            val indexed = saved.associateBy { it.id }
            val requested = ids.map(::ChannelId)
            val imported = channelRepository.channelsByIds(requested.filterNot(indexed::containsKey))
            val members = requested.asSequence().mapNotNull { id -> indexed[id] ?: imported[id] }.distinctBy { it.id }
            val rows = ChannelNumbers.forGroup(members)
            groupCache = GroupCache(ids, revision, saved, rows)
            return rows
        }

        private suspend fun savedChannelByNumber(
            category: String?,
            number: Int,
        ): Channel? =
            if (category != null && isSavedGroup(category)) savedChannels(category).getOrNull(number - 1) else null

        fun saveAddon(channel: Channel, favourite: Boolean): Boolean {
            if (channel.streamUrl.startsWith("addon:")) {
                val next = (library.value + channel).distinctBy { it.id }
                if (next.size > 500) { addonMessage.value = "Addon library is full"; return false }
                preferences.library = next
                library.value = next
            }
            if (favourite && channel.id.value !in favouriteIds.value) {
                if (favouriteIds.value.size >= 5000) { addonMessage.value = "Favourites are full"; return false }
                val next = favouriteIds.value + channel.id.value
                preferences.favourites = next; favouriteIds.value = next
            }
            addonMessage.value = "Saved"
            return true
        }
        fun toggleChannelFavourite(channel: Channel) {
            val id = channel.id.value
            if (id in favouriteIds.value) {
                val next = favouriteIds.value - id
                preferences.favourites = next; favouriteIds.value = next
                addonMessage.value = "Removed from Favourites"
            } else saveAddon(channel, true)
        }
        private fun saveGroups(next: List<ChannelGroup>) {
            ChannelGroupRules.validate(next)
            preferences.groups = next; customGroups = next; groups.value = next; catalogueRevision.value++
            if (selectedCategory.value == null) selectedCategory.value = defaultHomeCategory(homeListVisibility.value)
        }
        fun createGroup(name: String): Boolean = runCatching {
            saveGroups(customGroups + ChannelGroup(name.trim(), emptyList()))
        }.onFailure { addonMessage.value = "Invalid or duplicate group name" }.isSuccess
        fun toggleGroup(channel: Channel, key: String) {
            val group = customGroups.firstOrNull { it.key == key } ?: return
            val id = channel.id.value
            val next = customGroups.map { if (it.key != key) it else it.copy(ids = if(id in group.ids) group.ids - id else group.ids + id) }
            if (runCatching { ChannelGroupRules.validate(next) }.isFailure) { addonMessage.value = "Group limit reached"; return }
            if (id !in group.ids && !saveAddon(channel, false)) return
            saveGroups(next); addonMessage.value = "Group updated"
        }
        fun setChannelNumber(channel: Channel, text: String): Boolean {
            val key = ChannelNumbers.key(channel)
            val next = runCatching { if(text.isBlank()) preferences.channelNumbers - key else ChannelNumbers.assign(preferences.channelNumbers,key,text.toInt()) }
                .getOrElse { addonMessage.value = "Enter an unused number from 1 to 99999"; return false }
            if (!saveAddon(channel,false)) return false
            preferences.channelNumbers = next; catalogueRevision.value++; addonMessage.value = "Number saved"; return true
        }
        suspend fun findLocalChannels(text: String): List<Channel> {
            if(text.isBlank()) return emptyList()
            val saved = library.value.filter { it.label.contains(text,true) }
            return (channelRepository.searchChannels(text.trim(), 100) + saved).distinctBy { it.id }.take(150)
        }
        fun mergeChannels(anchor: Channel, other: Channel): Boolean {
            val old = preferences.sourceGroups
            val a = anchor.id.value
            val incoming = ChannelSources.owner(other.id.value, old)
            if (ChannelSources.owner(a,old) != a || incoming == a) { addonMessage.value = "Already merged or choose the primary channel"; return false }
            val replaced = ChannelSources.members(incoming,old)
            val updated = (old - incoming) + (a to (ChannelSources.members(a,old) + replaced).distinct())
            val saved = (library.value + listOf(anchor,other).filter { it.id.value.startsWith("addon:") }).distinctBy { it.id }
            fun remap(ids: List<String>) = ids.map { if(it in replaced) a else it }.distinct()
            val nextGroups = customGroups.map { it.copy(ids = remap(it.ids)) }
            if(runCatching { ChannelSources.validate(updated); ChannelGroupRules.validate(nextGroups); require(saved.size <= 500) }.isFailure) { addonMessage.value = "Merge limit reached"; return false }
            val numbers = preferences.channelNumbers
            // Preserve the anchor number; remove the explicitly selected alternate's assignment.
            val keys = (listOf(ChannelNumbers.key(other)) + replaced.filter { it.startsWith("addon:") }.map { "i:$it" }).toSet() - ChannelNumbers.key(anchor)
            preferences.saveSourcesAndLibrary(updated,saved); library.value = saved
            preferences.channelNumbers = numbers - keys
            val fav = remap(favouriteIds.value); preferences.favourites = fav; favouriteIds.value = fav
            saveGroups(nextGroups)
            if(preferences.lastId?.let { it in replaced } == true) preferences.lastId = a
            catalogueRevision.value++; addonMessage.value = "Sources merged"; return true
        }

        internal data class SavedSourceRow(
            val id: String,
            val label: String,
            val reference: String?,
            val isAnchor: Boolean,
        )

        internal suspend fun savedSourceRows(channel: Channel): List<SavedSourceRow> {
            val groups = preferences.sourceGroups
            val anchor = ChannelSources.owner(channel.id.value, groups)
            val ids = groups[anchor] ?: return emptyList()
            return ids.map { id ->
                val member = if (id == channel.id.value) channel else lookup(id)
                SavedSourceRow(id, member?.name ?: "Unavailable source", member?.streamUrl, id == anchor)
            }
        }
        fun editSourceOrder(channel: Channel, id: String, delta: Int?, remove: Boolean = false): Boolean {
            val old = preferences.sourceGroups
            val anchor = ChannelSources.owner(channel.id.value, old)
            val ids = ChannelSources.members(anchor, old).toMutableList()
            val index = ids.indexOf(id)
            if (index < 0 || (remove && id == anchor)) return false
            if (remove) ids.removeAt(index) else {
                val target = index + (delta ?: return false)
                if (target !in ids.indices) return false
                java.util.Collections.swap(ids,index,target)
            }
            val updated = if (ids.size < 2) old - anchor else old + (anchor to ids.toList())
            if (runCatching { ChannelSources.validate(updated) }.isFailure) return false
            preferences.sourceGroups = updated; catalogueRevision.value++
            addonMessage.value = "Playback sources updated"; return true
        }
        fun removeAddon(channel: Channel) {
            if (preferences.lastId == channel.id.value) preferences.lastId = null
            library.value = library.value.filterNot { it.id == channel.id }
            preferences.library = library.value
            favouriteIds.value = favouriteIds.value - channel.id.value
            preferences.favourites = favouriteIds.value
            customGroups = customGroups.map { it.copy(ids = it.ids - channel.id.value) }
            preferences.groups = customGroups; groups.value = customGroups
            preferences.sourceGroups = (preferences.sourceGroups - channel.id.value).mapValues { (_, ids) -> ids - channel.id.value }.filterValues { it.size >= 2 }
            catalogueRevision.value++
        }
        fun playAuto(channel: Channel) {
            stopAddonBrowse()
            openFullscreen(channel, 0)
            mutableLanding.value = null
        }
        fun toggleFavourite() {
            val channel = focusedChannel.value ?: return
            toggleChannelFavourite(channel)
        }
        fun setCycle(value: Boolean) { preferences.cycle = value; cycle.value = value }
        fun clearSearch() { query.value = "" }
        suspend fun storageCounts(): Pair<Int, Int> = channelRepository.channelCount() to epgRepository.cachedProgrammeCount()
        suspend fun clearGuideCache() = epgRepository.clearCache()
        private val mutableEpgEnabled = MutableStateFlow(preferences.epgEnabled)
        val epgEnabled = mutableEpgEnabled.asStateFlow()
        private val guideRevision = MutableStateFlow(0)
        private val foreground = MutableStateFlow(false)

        fun setEpgEnabled(enabled: Boolean) {
            preferences.epgEnabled = enabled
            mutableEpgEnabled.value = enabled
        }

        fun refreshEpg(url: String) {
            preferences.epgUrl = url.trim()
            if (!preferences.epgEnabled) return
            viewModelScope.launch {
                epgRepository.refresh()
                guideRevision.value++
            }
        }
        fun searchAddons(text: String) {
            if (text.isBlank()) return
            addonJob?.cancel()
            val generation = ++addonGeneration
            addonResults.value = emptyList()
            streamChoices.value = emptyList()
            addonBusy.value = true
            addonMessage.value = "Searching…"
            addonJob = viewModelScope.launch {
                try {
                    val config = credentialStore.current() as? StreamSourceConfig.Combined
                    val found = linkedMapOf<ChannelId, Channel>()
                    val gate = Semaphore(2)
                    coroutineScope {
                        config?.addonUrls.orEmpty().forEachIndexed { index, url -> if (ChannelSources.enabled(url,preferences.disabledAddons,addonClient)) launch {
                            val result = gate.withPermit {
                                try {
                                    withTimeoutOrNull(ADDON_SEARCH_TIMEOUT_MS) {
                                        addonClient.search(url, index, text.trim(), cacheManifest = true)
                                    }.orEmpty()
                                }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { emptyList() }
                            }
                            ensureActive()
                            if (generation == addonGeneration) {
                                result.forEach { found[it.id] = it }
                                addonResults.value = found.values.toList()
                                if (found.isNotEmpty()) addonMessage.value = "Choose a channel · searching remaining addons"
                            }
                        } }
                    }
                    if (generation == addonGeneration) addonMessage.value = if (found.isEmpty()) "No matching live catalogue items" else "Choose a channel"
                } finally { if (generation == addonGeneration) addonBusy.value = false }
            }
        }
        suspend fun addonSettings(): List<Pair<String,String>> = (credentialStore.current() as? StreamSourceConfig.Combined)?.addonUrls.orEmpty().mapIndexed { i, url ->
            addonClient.providerKey(url) to "Addon ${i+1} · ${runCatching { java.net.URI(url).host }.getOrNull().orEmpty()}"
        }
        fun setAddonEnabled(key: String, enabled: Boolean) {
            preferences.disabledAddons = if (enabled) preferences.disabledAddons - key else preferences.disabledAddons + key
        }
        fun loadStreams(
            channel: Channel,
            reference: String? = null,
            keepSourceList: Boolean = false,
        ) {
            addonJob?.cancel()
            val generation = ++addonGeneration
            streamChoices.value = emptyList()
            if (reference == null && !keepSourceList) playbackSources.value = emptyList()
            addonBusy.value = true
            addonMessage.value = if(reference==null) "Loading sources…" else "Loading streams…"
            addonJob = viewModelScope.launch {
                try {
                    val config = credentialStore.current() as? StreamSourceConfig.Combined
                    if(reference==null){
                        playbackSources.value = ChannelSources.sources(channel,preferences.sourceGroups,library.value,channelRepository,config?.addonUrls.orEmpty(),preferences.disabledAddons,addonClient)
                        addonMessage.value = "${playbackSources.value.size} sources · choose one"
                        return@launch
                    }
                    val refs = listOf(reference)
                    val found = linkedMapOf<Pair<String,Map<String,String>>,PlaybackOption>()
                    for (ref in refs) {
                        val options = if (ref.startsWith("addon:")) {
                            try { addonClient.streams(ref, config?.addonUrls.orEmpty()).map { o -> o.copy(title = "${runCatching { java.net.URI(addonClient.referenceProvider(ref,config?.addonUrls.orEmpty()).orEmpty()).host }.getOrNull().orEmpty()} · ${o.title ?: "Stream"}") } }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) { emptyList() }
                        } else listOf(PlaybackOption(ref, title = "IPTV · ${runCatching { java.net.URI(ref).host }.getOrNull().orEmpty()}"))
                        ensureActive()
                        if (generation != addonGeneration) return@launch
                        options.forEach { if (found.size < 120) found.putIfAbsent(it.url to it.headers,it) }
                        streamChoices.value = found.values.toList()
                        addonMessage.value = "${found.size} streams · loading remaining sources"
                    }
                    addonMessage.value = if (streamChoices.value.isEmpty()) "No compatible direct HTTP streams" else "Choose a stream"
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    addonMessage.value = "Could not load streams"
                } finally { if (generation == addonGeneration) addonBusy.value = false }
            }
        }
        fun stopAddonBrowse() { addonGeneration++; addonJob?.cancel(); addonBusy.value = false }
        fun focused(): Channel? = focusedChannel.value
        fun playSource(channel: Channel, reference: String) {
            stopAddonBrowse()
            focusedChannel.value = channel
            playingId.value = channel.id
            if (channel.channelNumber > 0 || library.value.any { it.id == channel.id }) preferences.lastId = channel.id.value
            mutableLanding.value = null
            mutableMode.value = ScreenMode.Fullscreen
            controller.play("source:${channel.id.value}:${reference.hashCode()}", {
                val config = credentialStore.current() as? StreamSourceConfig.Combined
                controller.configureBuffer(config?.bufferSeconds ?: 10, config?.lowRam ?: true)
                PlaybackReferences(listOf(reference))
            }, { ref ->
                val config = credentialStore.current() as? StreamSourceConfig.Combined
                if(ref.startsWith("addon:")) {
                    if(ChannelSources.allowed(ref,config?.addonUrls.orEmpty(),preferences.disabledAddons,addonClient)) addonClient.streams(ref,config?.addonUrls.orEmpty()) else emptyList()
                } else listOf(PlaybackOption(ref))
            }, onWorking = { preferences.remember(channel,it) })
        }
        fun playChoice(channel: Channel, option: PlaybackOption) {
            stopAddonBrowse()
            focusedChannel.value = channel
            playingId.value = channel.id
            if (channel.channelNumber > 0 || library.value.any { it.id == channel.id }) preferences.lastId = channel.id.value
            mutableLanding.value = null
            mutableMode.value = ScreenMode.Fullscreen
            controller.play("manual:${channel.id.value}:${option.hashCode()}", { PlaybackReferences(listOf(option.url)) }, { listOf(option) })
        }
        fun cycleChannel(forward: Boolean) {
            viewModelScope.launch {
                val current = focusedChannel.value ?: return@launch
                val fav = if (isSavedGroup(selectedCategory.value)) savedChannels(selectedCategory.value) else emptyList()
                val target = if (fav.isNotEmpty()) {
                    val pos = fav.indexOfFirst { it.id == current.id }
                    val next = pos + if (forward) 1 else -1
                    fav.getOrNull(next) ?: if (cycle.value) (if (forward) fav.first() else fav.last()) else null
                } else {
                    val next = if (forward) channelRepository.nextChannel(current.id) else channelRepository.previousChannel(current.id)
                    next ?: if (cycle.value) {
                        if (forward) pagingRepository.firstChannel() else pagingRepository.lastChannel()
                    } else null
                } ?: return@launch
                val currentCategory = selectedCategory.value
                val index = when {
                    fav.isNotEmpty() -> fav.indexOfFirst { it.id == target.id }
                    homeListVisibility.value.allChannels -> {
                        selectedCategory.value = null
                        target.channelNumber - 1
                    }
                    currentCategory != null && currentCategory == target.category -> channelRepository.positionInCategory(currentCategory, target.id)
                    else -> -1
                }
                query.value = ""
                openFullscreen(target, index.coerceAtLeast(0))
                if (index < 0) mutableLanding.value = null
            }
        }
        private val refreshing = MutableStateFlow(false)

        // Holds a @StringRes id (resolved by the screen) so the VM stays free of Context.
        private val errorRes = MutableStateFlow<Int?>(null)
        private val focusedChannel = MutableStateFlow<Channel?>(null)

        private val mutableMode = MutableStateFlow(ScreenMode.Browsing)
        val mode: StateFlow<ScreenMode> = mutableMode.asStateFlow()

        private val mutableLanding = MutableStateFlow<PendingLanding?>(null)

        /** Set after a zap/open; the screen scrolls + focuses the row, then [consumeLanding]. */
        val pendingLanding: StateFlow<PendingLanding?> = mutableLanding.asStateFlow()

        @Volatile
        private var highestNumber = 0

        val uiState: StateFlow<ChannelsUiState> =
            combine(query, selectedCategory, refreshing, errorRes) { query, category, refreshing, errorRes ->
                ChannelsUiState(
                    query = query,
                    selectedCategory = category,
                    isRefreshing = refreshing,
                    errorRes = errorRes,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ChannelsUiState())

        val categories: StateFlow<List<String>> =
            combine(pagingRepository.categories(), groups, homeListVisibility) { labels, savedGroups, visibility ->
                listOfNotNull(FAVOURITES.takeIf { visibility.favourites }) + savedGroups.map { it.key } +
                    (if (hideImportedCategories) emptyList() else labels.sortedBy { categoryOrder[it] ?: Int.MAX_VALUE })
            }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

        val pagedChannels: Flow<PagingData<Channel>> =
            combine(
                query.debounce(SEARCH_DEBOUNCE_MS).distinctUntilChanged(),
                selectedCategory, favouriteIds, catalogueRevision, library,
            ) { query, category, _, _, _ -> query to category }
                .combine(homeListVisibility) { (text, category), visibility -> Triple(text, category, visibility) }
                .flatMapLatest { (query, category, visibility) ->
                    when {
                        category == null && !visibility.allChannels -> flowOf(PagingData.empty())
                        category == FAVOURITES && !visibility.favourites -> flowOf(PagingData.empty())
                        isSavedGroup(category) -> flow { emit(PagingData.from(savedChannels(category).filter { it.label.contains(query, ignoreCase = true) })) }
                        else -> pagingRepository.pagedChannels(query.ifBlank { null }, category)
                    }
                }.cachedIn(viewModelScope)

        private val previewSource = focusedChannel.debounce(PREVIEW_DEBOUNCE_MS).distinctUntilChanged()

        /** The settled browse focus, or the current fullscreen channel immediately. */
        val previewChannel: StateFlow<Channel?> =
            mode.flatMapLatest { if (it == ScreenMode.Fullscreen) focusedChannel else previewSource }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        private val canLoadPreviewEpg =
            combine(mode, picture) { mode, picture ->
                mode == ScreenMode.Browsing || picture == StreamPlaybackController.Picture.Playing
            }.distinctUntilChanged()

        /** Now/Next for settled browse focus or after the fullscreen player is ready. */
        val previewEpg: StateFlow<NowNext?> =
            combine(
                previewChannel,
                epgEnabled,
                guideRevision,
                canLoadPreviewEpg,
            ) { channel, enabled, _, canLoad ->
                channel.takeIf { enabled && canLoad }
            }.flatMapLatest { channel ->
                if (channel == null) {
                    flowOf<NowNext?>(null)
                } else {
                    flow {
                        emit(null)
                        if (mode.value == ScreenMode.Fullscreen) delay(FULLSCREEN_EPG_DELAY_MS)
                        emit(epgRepository.nowNext(channel))
                    }
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        init {
            viewModelScope.launch {
                try {
                    highestNumber = channelRepository.channelCount()
                    if (highestNumber == 0) credentialStore.current()?.let { refresh(it) }
                    val visibility = homeListVisibility.value
                    val startup = preferences.startupGroup?.takeIf { isCustom(it) }
                        ?: FAVOURITES.takeIf { preferences.startFavourites && visibility.favourites }
                    val startupRows = if (startup != null) savedChannels(startup) else emptyList()
                    val category = startup.takeIf { startupRows.isNotEmpty() } ?: defaultHomeCategory(visibility)
                    selectedCategory.value = category
                    if (preferences.startupFullscreen) {
                        val group = if (category == startup) startupRows else if (category != null) savedChannels(category) else emptyList()
                        val saved = preferences.lastId?.let { lookup(it) }
                        val target = if (group.isNotEmpty()) group.firstOrNull { it.id == saved?.id } ?: group.first()
                            else saved ?: pagingRepository.firstChannel()
                        if (target != null) {
                            val index = if (group.isNotEmpty()) group.indexOf(target) else target.channelNumber - 1
                            openFullscreen(target, index.coerceAtLeast(0), startupTune = true)
                            if (group.isEmpty() && !visibility.allChannels) mutableLanding.value = null
                        }
                    }
                } finally { starting.value = false }
            }
            // Drive the side-preview stream from the settled focus, but only while
            // browsing — in fullscreen the same player is already showing the channel.
            viewModelScope.launch {
                combine(previewChannel, mode, starting) { channel, mode, starting ->
                    channel.takeIf { mode == ScreenMode.Browsing && !starting }
                }.collectLatest { channel ->
                    if (channel == null || channel.id == playingId.value) return@collectLatest
                    if (channel.streamUrl.startsWith("addon:")) {
                        playingId.value = null
                        controller.stop()
                    } else playChannel(channel)
                }
            }
        }

        private fun playChannel(channel: Channel, explicitTune: Boolean = false, startupTune: Boolean = false) {
            playingId.value = channel.id
            controller.play(channel.id.value,
                references = {
                    val config = credentialStore.current() as? StreamSourceConfig.Combined
                    controller.configureBuffer(config?.bufferSeconds ?: 10, config?.lowRam ?: true)
                    // Primary first, then alternate variants. Resolve addon URLs only if needed.
                    withContext(Dispatchers.IO) {
                        ChannelSources.playback(channel, preferences, library.value, channelRepository, config?.addonUrls.orEmpty(), addonClient)
                    }
                },
                resolve = { reference ->
                    if (reference.startsWith("addon:")) {
                        val source = credentialStore.current() as? StreamSourceConfig.Combined
                        if (ChannelSources.allowed(reference,source?.addonUrls.orEmpty(),preferences.disabledAddons,addonClient)) addonClient.streams(reference, source?.addonUrls.orEmpty()) else emptyList()
                    } else listOf(PlaybackOption(reference))
                },
                onWorking = { preferences.remember(channel, it) },
                explicitTune = explicitTune,
                startupTune = startupTune,
            )
        }

        fun onIntent(intent: ChannelsIntent) {
            when (intent) {
                is ChannelsIntent.SearchChanged -> {
                    query.value = intent.query
                    if (intent.query.isNotBlank() && homeListVisibility.value.allChannels && !isSavedGroup(selectedCategory.value)) selectedCategory.value = null
                }
                is ChannelsIntent.CategorySelected -> {
                    selectedCategory.value = intent.category
                    query.value = ""
                }
                is ChannelsIntent.ChannelFocused -> if (mode.value == ScreenMode.Browsing) {
                    focusedChannel.value = intent.channel
                }
                is ChannelsIntent.Refresh -> refresh(intent.source)
            }
        }

        /** Opens [channel] fullscreen from a focused row at [listIndex] (for return landing). */
        fun openFullscreen(
            channel: Channel,
            listIndex: Int,
            startupTune: Boolean = false,
        ) {
            focusedChannel.value = channel
            if (channel.channelNumber > 0 || library.value.any { it.id == channel.id }) preferences.lastId = channel.id.value
            mutableLanding.value = PendingLanding(listIndex, channel.id.value)
            playChannel(channel, explicitTune = true, startupTune = startupTune)
            mutableMode.value = ScreenMode.Fullscreen
        }

        /** Returns to the list; the preview keeps playing the focused channel. */
        fun exitFullscreen() {
            mutableMode.value = ScreenMode.Browsing
        }

        /** The screen calls this once it has landed focus after a return/zap. */
        fun consumeLanding() {
            mutableLanding.value = null
        }

        fun togglePlayPause() = controller.togglePlayPause()

        fun retryPlayback() = controller.retry()

        fun onAppPaused() {
            foreground.value = false
            controller.pause()
        }

        fun onAppResumed() {
            controller.resume()
            foreground.value = true
        }

        /**
         * Tune by position in an active saved group, then fall back to catalogue numbering.
         * Keep the target's row position so Back can restore focus from fullscreen.
         */
        fun zap(number: Int) {
            viewModelScope.launch {
                val current = selectedCategory.value
                val saved = savedChannelByNumber(current, number)
                if (saved != null) {
                    query.value = ""
                    openFullscreen(saved, number - 1)
                    return@launch
                }
                val target = channelRepository.channelByNumber(number) ?: return@launch
                if (target.channelNumber <= 0) {
                    val group = if (homeListVisibility.value.favourites && target.id.value in favouriteIds.value) FAVOURITES
                        else customGroups.firstOrNull { target.id.value in it.ids }?.key
                    if (group != null) {
                        selectedCategory.value = group
                        query.value = ""
                        val rows = savedChannels(group)
                        val index = rows.indexOfFirst { it.id == target.id }
                        openFullscreen(rows.getOrNull(index) ?: target, index.coerceAtLeast(0))
                    } else {
                        openFullscreen(target, 0)
                        mutableLanding.value = null
                    }
                    return@launch
                }
                val fav = if (isSavedGroup(current)) savedChannels(current) else emptyList()
                val leaveCategory = current != null && if (isSavedGroup(current)) fav.none { it.id == target.id } else target.category != current
                if (!homeListVisibility.value.allChannels && (current == null || leaveCategory)) {
                    query.value = ""
                    openFullscreen(target, 0)
                    mutableLanding.value = null
                    return@launch
                }
                val newCategory = if (leaveCategory) null else current
                val index =
                    if (newCategory == null) {
                        (target.channelNumber - 1).coerceAtLeast(0)
                    } else if (isSavedGroup(newCategory)) {
                        fav.indexOfFirst { it.id == target.id }.coerceAtLeast(0)
                    } else {
                        channelRepository.positionInCategory(newCategory, target.id)
                    }
                if (newCategory != current) selectedCategory.value = newCategory
                query.value = ""
                val numbered = if (isSavedGroup(newCategory)) fav.getOrNull(index) ?: target else target
                openFullscreen(numbered, index)
            }
        }

        fun refreshCurrent() {
            if (refreshing.value) return
            viewModelScope.launch { credentialStore.current()?.let { refresh(it) } }
        }

        private fun refresh(source: StreamSourceConfig) {
            if (refreshing.value) return
            viewModelScope.launch {
                refreshing.value = true
                errorRes.value = null
                when (channelRepository.refreshFrom(source)) {
                    is StrixResult.Success -> {
                        highestNumber = channelRepository.channelCount()
                        catalogueRevision.value++
                        if (epgEnabled.value) launch { refreshGuideAfterImport() }
                    }
                    is StrixResult.Failure -> errorRes.value = R.string.channels_refresh_failed
                }
                refreshing.value = false
            }
        }

        private suspend fun refreshGuideAfterImport() {
            // Restart the wait if the channel changes, fullscreen stops playing,
            // or the app goes into the background before the download starts.
            val readyToDownload =
                combine(foreground, mode, isPlaying) { active, screen, playing ->
                    active && (screen == ScreenMode.Browsing || playing)
                }.distinctUntilChanged()
            val request =
                combine(epgEnabled, readyToDownload, playingId, ::Triple)
                    .debounce { (enabled, ready) -> if (enabled && ready) EPG_INGEST_DELAY_MS else 0L }
                    .first { (enabled, ready) -> !enabled || ready }
            if (request.first) {
                epgRepository.refresh()
                guideRevision.value++
            }
        }

        override fun onCleared() {
            controller.release()
        }

        companion object {
            const val FAVOURITES = "★ Favourites"
            val categoryOrder: Map<String, Int> =
                ChannelCategory.entries.withIndex().associate { it.value.label to it.index }

            const val SEARCH_DEBOUNCE_MS = 300L
            const val PREVIEW_DEBOUNCE_MS = 350L
            const val KEYPAD_PREVIEW_DEBOUNCE_MS = 150L
            const val STOP_TIMEOUT_MS = 5_000L
            const val ADDON_SEARCH_TIMEOUT_MS = 12_000L

            const val FULLSCREEN_EPG_DELAY_MS = 750L
            const val EPG_INGEST_DELAY_MS = 25_000L
        }
    }
