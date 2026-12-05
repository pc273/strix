package dev.strix.feature.channels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.paging.Pager
import androidx.paging.PagingConfig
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
import dev.strix.core.designsystem.image.ChannelLogos
import dev.strix.core.model.ChannelId
import dev.strix.core.model.epg.EpgProgramme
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
import dev.strix.core.player.playback.NetworkGate
import dev.strix.core.player.playback.StreamPlaybackController
import dev.strix.feature.channels.state.ChannelsIntent
import dev.strix.feature.channels.state.ChannelsUiState
import dev.strix.feature.channels.state.PendingLanding
import dev.strix.feature.channels.state.ScreenMode
import dev.strix.feature.channels.zap.ChannelStepQueue
import dev.strix.feature.channels.zap.KeypadZapController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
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
import kotlinx.coroutines.flow.filter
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
        @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    ) : ViewModel() {
        private val controller = StreamPlaybackController(
            playerFactory.createPreview(smoothStartup = true),
            viewModelScope,
            playerFactory::mediaSource,
            network = NetworkGate(context),
        )

        /** The single ExoPlayer instance the UI binds its PlayerView to. */
        val player: ExoPlayer get() = controller.player

        /** Explicit playback picture state (Connecting / Playing / Unavailable). */
        val picture: StateFlow<StreamPlaybackController.Picture> = controller.picture

        /** The current source has drawn a frame (video stays hidden on a new tune until then). */
        val firstFrame: StateFlow<Boolean> = controller.firstFrame

        /** Rebuffering or reconnecting while the last picture stays on screen. */
        val buffering: StateFlow<Boolean> = controller.buffering

        /** While unavailable: when Strix retries on its own (elapsedRealtime), or null. */
        val nextRetryAtMs: StateFlow<Long?> = controller.nextRetryAtMs

        /** The source playing now, for the banner, the Sources page and Left/Right switching. */
        val currentSource: StateFlow<StreamPlaybackController.CurrentSource?> = controller.currentSource

        /** Fullscreen Left/Right: next or previous source; a single-source channel reconnects. */
        fun switchSource(forward: Boolean) {
            if (mode.value != ScreenMode.Fullscreen || !foreground.value) return
            cancelChannelSteps()
            controller.switchSource(forward)
        }

        /** Which backup is being tried after the first source failed, for the spinner caption. */
        val sourceAttempt: StateFlow<StreamPlaybackController.SourceAttempt?> = controller.sourceAttempt

        // Current programme for the rows on screen: one batched lookup per settled scroll,
        // only while browsing with the guide on. Ended programmes drop out; bounded map.
        private val mutableRowNow = MutableStateFlow<Map<ChannelId, EpgProgramme>>(emptyMap())
        val rowNow: StateFlow<Map<ChannelId, EpgProgramme>> = mutableRowNow.asStateFlow()
        private var rowNowJob: Job? = null

        fun loadRowNow(visible: List<Channel>) {
            if (!epgEnabled.value || mode.value != ScreenMode.Browsing || visible.isEmpty()) return
            rowNowJob?.cancel()
            rowNowJob =
                viewModelScope.launch {
                    val found = LinkedHashMap(mutableRowNow.value)
                    for (channel in visible.take(MAX_ROW_NOW)) {
                        val now = epgRepository.nowNext(channel)?.current
                        if (now == null) found.remove(channel.id) else found[channel.id] = now
                    }
                    val nowSec = System.currentTimeMillis() / 1000
                    found.entries.removeAll { it.value.endEpochSec <= nowSec }
                    while (found.size > MAX_ROW_NOW_CACHE) found.remove(found.keys.first())
                    mutableRowNow.value = found
                }
        }

        /** One shared minute tick for row progress bars (read in their draw phase). */
        val minuteClock: StateFlow<Long> =
            flow {
                while (true) {
                    val now = System.currentTimeMillis()
                    emit(now / 1000)
                    delay(MINUTE_MS - now % MINUTE_MS)
                }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = System.currentTimeMillis() / 1000,
            )

        private val mutableListWarmupSeconds = MutableStateFlow(preferences.listWarmupSeconds)

        /** How long settled fullscreen playback runs before the list is prepared (Experimental). */
        val listWarmupSeconds: StateFlow<Int> = mutableListWarmupSeconds.asStateFlow()

        /** Saves a typed warm-up; false unless it is a whole number of seconds from 0 to 60. */
        fun setListWarmupSeconds(text: String): Boolean {
            val seconds = text.trim().toIntOrNull()
            if (seconds == null || seconds !in 0..TvPreferences.MAX_LIST_WARMUP_SECONDS) return false
            preferences.listWarmupSeconds = seconds
            mutableListWarmupSeconds.value = seconds
            return true
        }

        /** Playback lab switches (Settings > Experimental); defaults keep today's behaviour. */
        data class PlaybackLab(
            val statsOverlay: Boolean = false,
            val surfaceView: Boolean = false,
            val gentleCushion: Boolean = false,
        )

        private val mutablePlaybackLab =
            MutableStateFlow(
                PlaybackLab(
                    statsOverlay = preferences.labStatsOverlay,
                    surfaceView = preferences.labSurfaceView,
                    gentleCushion = preferences.labGentleCushion,
                ),
            )
        val playbackLab: StateFlow<PlaybackLab> = mutablePlaybackLab.asStateFlow()

        init {
            controller.cushionSpeed = cushionSpeedFor(mutablePlaybackLab.value)
        }

        fun setPlaybackLab(lab: PlaybackLab) {
            preferences.labStatsOverlay = lab.statsOverlay
            preferences.labSurfaceView = lab.surfaceView
            preferences.labGentleCushion = lab.gentleCushion
            controller.cushionSpeed = cushionSpeedFor(lab)
            mutablePlaybackLab.value = lab
        }

        private fun cushionSpeedFor(lab: PlaybackLab) =
            if (lab.gentleCushion) GENTLE_CUSHION_SPEED else DEFAULT_CUSHION_SPEED

        /** Whether the current stream is actively playing. */
        val isPlaying: StateFlow<Boolean> = controller.isPlaying

        private val channelSteps = ChannelStepQueue(viewModelScope, ::stepChannel)

        /** Deterministic keypad entry; commits straight to [zap] on the VM scope. */
        val keypad = KeypadZapController(viewModelScope, onEntryStarted = ::cancelChannelSteps, onCommit = ::zap)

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
                                savedChannelByNumber(navigationCategory(), number)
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
        private fun savedIds(category: String?): List<String> =
            if (category == FAVOURITES) {
                favouriteIds.value
            } else {
                customGroups.firstOrNull { it.key == category }?.ids.orEmpty()
            }

        private suspend fun loadSavedMembers(ids: List<String>): List<Channel> {
            val indexed = library.value.associateBy { it.id }
            val requested = ids.map(::ChannelId)
            val imported = channelRepository.channelsByIds(requested.filterNot(indexed::containsKey))
            return requested.mapNotNull { indexed[it] ?: imported[it] }.distinctBy { it.id }
        }

        private var catalogueOutsideHome = false

        private fun navigationCategory(): String? =
            selectedCategory.value.takeUnless { mode.value == ScreenMode.Fullscreen && catalogueOutsideHome }

        private fun openSavedMember(
            member: SavedGroupTune,
            startup: Boolean = false,
        ) {
            val index = member.index
            openFullscreen(member.channel.copy(customRemoteNumber = index?.plus(1) ?: 0), index, startupTune = startup)
        }

        suspend fun resolveGroupLanding(landing: PendingLanding) {
            val category = selectedCategory.value
            if (!isSavedGroup(category)) return
            val target = ChannelId(landing.channelId)
            val index = memberIndex(category).positionOf(target)
            if (mutableLanding.value !== landing) return
            if (index != null && focusedChannel.value?.id == target) {
                focusedChannel.value = focusedChannel.value?.copy(customRemoteNumber = index + 1)
            }
            mutableLanding.value = index?.let { landing.copy(index = it) }
        }

        private data class IndexedGroup(
            val ids: List<String>,
            val revision: Int,
            val library: List<Channel>,
            val local: Map<ChannelId, Channel>,
            val index: SavedMemberIndex,
            val search: SavedGroupSearch,
        )

        private var indexedGroup: IndexedGroup? = null

        private fun memberIndex(category: String?): SavedMemberIndex = indexedGroup(category).index

        private fun indexedGroup(category: String?): IndexedGroup {
            val ids = savedIds(category)
            val revision = catalogueRevision.value
            val saved = library.value
            indexedGroup?.let {
                if (it.ids == ids && it.revision == revision && it.library === saved) return it
            }
            val local = saved.associateBy { it.id }
            val index =
                SavedMemberIndex(ids) { batch ->
                    val (localIds, imported) = batch.map(::ChannelId).partition(local::containsKey)
                    channelRepository.resolvedChannelIds(imported) + localIds.associateWith { it }
                }
            val search = SavedGroupSearch(index, { local[it]?.label }, channelRepository::getChannelLabels)
            return IndexedGroup(ids, revision, saved, local, index, search).also { indexedGroup = it }
        }

        private suspend fun savedGroupPages(
            category: String?,
            query: String,
        ): Flow<PagingData<Channel>> {
            val group = indexedGroup(category)
            val local = group.local
            return withContext(Dispatchers.Default) {
                val members = group.index.all()
                val matches = query.takeUnless { it.isBlank() }?.let { group.search.matchingPositions(it) }
                val focusedId = focusedChannel.value?.id?.takeIf { matches == null }
                val position = focusedId?.let { group.index.positionOf(it) } ?: 0
                Pager(
                    config =
                        PagingConfig(
                            pageSize = SAVED_PAGE_SIZE,
                            initialLoadSize = SAVED_PAGE_SIZE,
                            prefetchDistance = SAVED_PAGE_SIZE / 4,
                            maxSize = SAVED_PAGE_SIZE * 4,
                            jumpThreshold = SAVED_PAGE_SIZE,
                        ),
                    initialKey = (position - SAVED_PAGE_SIZE / 2).coerceAtLeast(0),
                ) {
                    SavedGroupPagingSource(members, matches) { ids ->
                        val imported = channelRepository.channelsByIds(ids.filterNot(local::containsKey))
                        ids.mapNotNull { id -> (local[id] ?: imported[id])?.let { id to it } }.toMap()
                    }
                }.flow
            }
        }

        private suspend fun savedChannelByNumber(category: String?, number: Int): Channel? {
            if (!isSavedGroup(category) || number !in 1..savedIds(category).size) return null
            val id = memberIndex(category).at(number - 1) ?: return null
            return lookup(id.value)?.copy(customRemoteNumber = number)
        }

        fun saveAddon(channel: Channel, favourite: Boolean): Boolean {
            if (channel.streamUrl.startsWith("addon:")) {
                val next = (library.value + channel).distinctBy { it.id }
                if (next.size > 500) { addonMessage.value = context.getString(R.string.menu_library_full); return false }
                preferences.library = next
                library.value = next
            }
            if (favourite && channel.id.value !in favouriteIds.value) {
                if (favouriteIds.value.size >= 5000) { addonMessage.value = context.getString(R.string.menu_fav_full); return false }
                val next = favouriteIds.value + channel.id.value
                preferences.favourites = next; favouriteIds.value = next
            }
            addonMessage.value = context.getString(R.string.menu_saved)
            return true
        }
        fun toggleChannelFavourite(channel: Channel) {
            val id = channel.id.value
            if (id in favouriteIds.value) {
                val next = favouriteIds.value - id
                preferences.favourites = next; favouriteIds.value = next
                addonMessage.value = context.getString(R.string.menu_removed)
            } else saveAddon(channel, true)
        }
        private fun saveGroups(next: List<ChannelGroup>) {
            ChannelGroupRules.validate(next)
            preferences.groups = next; customGroups = next; groups.value = next; catalogueRevision.value++
            if (selectedCategory.value == null) selectedCategory.value = defaultHomeCategory(homeListVisibility.value)
        }
        fun createGroup(name: String): Boolean = runCatching {
            saveGroups(customGroups + ChannelGroup(name.trim(), emptyList()))
        }.onFailure { addonMessage.value = context.getString(R.string.menu_invalid_group) }.isSuccess
        fun toggleGroup(channel: Channel, key: String) {
            val group = customGroups.firstOrNull { it.key == key } ?: return
            val id = channel.id.value
            val next = customGroups.map { if (it.key != key) it else it.copy(ids = if(id in group.ids) group.ids - id else group.ids + id) }
            if (runCatching { ChannelGroupRules.validate(next) }.isFailure) { addonMessage.value = context.getString(R.string.menu_group_limit); return }
            if (id !in group.ids && !saveAddon(channel, false)) return
            saveGroups(next); addonMessage.value = context.getString(R.string.menu_group_updated)
        }
        fun setChannelNumber(channel: Channel, text: String): Boolean {
            val key = ChannelNumbers.key(channel)
            val next = runCatching { if(text.isBlank()) preferences.channelNumbers - key else ChannelNumbers.assign(preferences.channelNumbers,key,text.toInt()) }
                .getOrElse { addonMessage.value = context.getString(R.string.menu_invalid_number); return false }
            if (!saveAddon(channel,false)) return false
            preferences.channelNumbers = next; catalogueRevision.value++; addonMessage.value = context.getString(R.string.menu_number_saved); return true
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
            if (ChannelSources.owner(a,old) != a || incoming == a) { addonMessage.value = context.getString(R.string.menu_already_merged); return false }
            val replaced = ChannelSources.members(incoming,old)
            val updated = (old - incoming) + (a to (ChannelSources.members(a,old) + replaced).distinct())
            val saved = (library.value + listOf(anchor,other).filter { it.id.value.startsWith("addon:") }).distinctBy { it.id }
            fun remap(ids: List<String>) = ids.map { if(it in replaced) a else it }.distinct()
            val nextGroups = customGroups.map { it.copy(ids = remap(it.ids)) }
            if(runCatching { ChannelSources.validate(updated); ChannelGroupRules.validate(nextGroups); require(saved.size <= 500) }.isFailure) { addonMessage.value = context.getString(R.string.menu_merge_limit); return false }
            val numbers = preferences.channelNumbers
            // Preserve the anchor number; remove the explicitly selected alternate's assignment.
            val keys = (listOf(ChannelNumbers.key(other)) + replaced.filter { it.startsWith("addon:") }.map { "i:$it" }).toSet() - ChannelNumbers.key(anchor)
            preferences.saveSourcesAndLibrary(updated,saved); library.value = saved
            preferences.channelNumbers = numbers - keys
            val fav = remap(favouriteIds.value); preferences.favourites = fav; favouriteIds.value = fav
            saveGroups(nextGroups)
            if(preferences.lastId?.let { it in replaced } == true) preferences.lastId = a
            catalogueRevision.value++; addonMessage.value = context.getString(R.string.menu_sources_merged); return true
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
                SavedSourceRow(id, member?.name ?: context.getString(R.string.menu_unavailable_source), member?.streamUrl, id == anchor)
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
            addonMessage.value = context.getString(R.string.menu_sources_updated); return true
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

        fun playAuto(
            channel: Channel,
            reselectSources: Boolean = false,
        ) {
            stopAddonBrowse()
            openFullscreen(channel, 0, reselectSources = reselectSources)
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

        private val guideMessage = MutableStateFlow<Int?>(null)
        val guideStatus = guideMessage.asStateFlow()
        private var manualGuideJob: Job? = null

        fun refreshEpg(url: String) {
            val value = url.trim()
            if (value.isNotEmpty() && runCatching { dev.strix.core.data.sync.ConfigSync.validateUrl(value) }.isFailure) {
                guideMessage.value = R.string.guide_invalid_url
                return
            }
            guideRefreshJob?.cancel()
            manualGuideJob?.cancel()
            preferences.epgUrl = value
            guideMessage.value = R.string.guide_url_saved
            if (!preferences.epgEnabled) return
            val pending = preferences.pendingGuideRefresh
            manualGuideJob = viewModelScope.launch {
                guideMessage.value = R.string.guide_refreshing
                if (refreshGuide()) {
                    preferences.finishGuideRefresh(pending)
                    guideRevision.value++
                    guideMessage.value = R.string.guide_updated
                } else {
                    guideMessage.value = R.string.guide_failed
                }
            }
        }

        fun onProgrammeInfo() {
            if (!epgEnabled.value) return
            val now = System.currentTimeMillis() / 1000
            val guide = previewEpg.value
            if ((guide?.current?.endEpochSec ?: 0L) <= now) guideRevision.value++
        }
        fun searchAddons(text: String) {
            if (text.isBlank()) return
            addonJob?.cancel()
            val generation = ++addonGeneration
            addonResults.value = emptyList()
            streamChoices.value = emptyList()
            addonBusy.value = true
            addonMessage.value = context.getString(R.string.menu_searching)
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
                                if (found.isNotEmpty()) addonMessage.value = context.getString(R.string.menu_search_continues)
                            }
                        } }
                    }
                    if (generation == addonGeneration) addonMessage.value = if (found.isEmpty()) context.getString(R.string.menu_no_matches) else context.getString(R.string.menu_choose_channel)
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
            addonMessage.value = if(reference==null) context.getString(R.string.menu_loading_sources) else context.getString(R.string.menu_loading_streams)
            addonJob = viewModelScope.launch {
                try {
                    val config = credentialStore.current() as? StreamSourceConfig.Combined
                    if(reference==null){
                        playbackSources.value = ChannelSources.sources(channel,preferences.sourceGroups,library.value,channelRepository,config?.addonUrls.orEmpty(),preferences.disabledAddons,addonClient)
                        addonMessage.value = context.getString(R.string.menu_source_count, playbackSources.value.size)
                        return@launch
                    }
                    val refs = listOf(reference)
                    val found = linkedMapOf<Pair<String,Map<String,String>>,PlaybackOption>()
                    for (ref in refs) {
                        val options = if (ref.startsWith("addon:")) {
                            try { addonClient.streams(ref, config?.addonUrls.orEmpty()).map { o -> o.copy(title = "${runCatching { java.net.URI(addonClient.referenceProvider(ref,config?.addonUrls.orEmpty()).orEmpty()).host }.getOrNull().orEmpty()} · ${o.title ?: "Stream"}") } }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) { emptyList() }
                        } else listOf(ChannelSources.iptvOption(ref, channel, channelRepository, "IPTV · ${runCatching { java.net.URI(ref).host }.getOrNull().orEmpty()}"))
                        ensureActive()
                        if (generation != addonGeneration) return@launch
                        options.forEach { if (found.size < 120) found.putIfAbsent(it.url to it.headers,it) }
                        streamChoices.value = found.values.toList()
                        addonMessage.value = context.getString(R.string.menu_stream_count, found.size)
                    }
                    addonMessage.value = if (streamChoices.value.isEmpty()) context.getString(R.string.menu_no_streams) else context.getString(R.string.menu_choose_stream)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    addonMessage.value = context.getString(R.string.menu_load_failed)
                } finally { if (generation == addonGeneration) addonBusy.value = false }
            }
        }
        fun stopAddonBrowse() { addonGeneration++; addonJob?.cancel(); addonBusy.value = false }
        fun focused(): Channel? = focusedChannel.value

        /** The channel on screen when it is the one playing (fullscreen or preview), else null. */
        fun playingChannel(): Channel? = focusedChannel.value?.takeIf { it.id == playingId.value }
        fun playSource(channel: Channel, reference: String) {
            cancelChannelSteps()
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
                } else listOf(ChannelSources.iptvOption(ref, channel, channelRepository))
            }, onWorking = { preferences.remember(channel,it) })
        }
        fun playChoice(channel: Channel, option: PlaybackOption) {
            cancelChannelSteps()
            stopAddonBrowse()
            focusedChannel.value = channel
            playingId.value = channel.id
            if (channel.channelNumber > 0 || library.value.any { it.id == channel.id }) preferences.lastId = channel.id.value
            mutableLanding.value = null
            mutableMode.value = ScreenMode.Fullscreen
            controller.play("manual:${channel.id.value}:${option.hashCode()}", { PlaybackReferences(listOf(option.url)) }, { listOf(option) })
        }

        fun cycleChannel(forward: Boolean) {
            if (foreground.value && mode.value == ScreenMode.Fullscreen && keypad.input.value.isEmpty()) {
                channelSteps.enqueue(forward)
            }
        }

        private fun cancelChannelSteps() = channelSteps.cancel()

        private suspend fun nextSavedChannel(
            group: SavedMemberIndex,
            current: ChannelId,
            forward: Boolean,
        ): Channel? {
            val position = group.positionOf(current) ?: -1
            var next = position + if (forward) 1 else -1
            var id = group.at(next)
            if (id == null) {
                if (!cycle.value) return null
                next = if (forward) 0 else group.all().lastIndex
                id = group.at(next) ?: return null
            }
            return lookup(id.value)?.copy(customRemoteNumber = next + 1)
        }

        private suspend fun nextCatalogueChannel(
            current: ChannelId,
            forward: Boolean,
        ): Channel? {
            val next =
                if (forward) {
                    channelRepository.nextChannel(current)
                } else {
                    channelRepository.previousChannel(current)
                }
            if (next != null || !cycle.value) return next
            return if (forward) pagingRepository.firstChannel() else pagingRepository.lastChannel()
        }

        /** [tune] is false while more CH± presses are queued: move the selection and OSD only. */
        private suspend fun stepChannel(
            forward: Boolean,
            tune: Boolean,
        ) {
            val current = focusedChannel.value?.id ?: return
            val category = navigationCategory()
            val group = if (isSavedGroup(category)) memberIndex(category).takeIf { it.at(0) != null } else null
            val target =
                if (group != null) {
                    nextSavedChannel(group, current, forward)
                } else {
                    nextCatalogueChannel(current, forward)
                } ?: return
            val showAllChannels = group == null && homeListVisibility.value.allChannels
            val index =
                when {
                    group != null -> target.remoteNumber - 1
                    showAllChannels -> target.channelNumber - 1
                    category != null && category == target.category ->
                        channelRepository.positionInCategory(category, target.id)
                    else -> -1
                }
            currentCoroutineContext().ensureActive()
            if (showAllChannels) selectedCategory.value = null
            query.value = ""
            showFullscreen(target, index.coerceAtLeast(0), tune = tune)
            if (index < 0) {
                catalogueOutsideHome = true
                mutableLanding.value = null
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

        // Only saved groups (Favourites, custom groups) follow favourite and library edits;
        // other lists come straight from Room, so toggling a favourite keeps their position.
        private data class PagingKey(
            val query: String,
            val category: String?,
            val visibility: HomeListVisibility,
            val revision: Int,
            val savedMembers: Any?,
        )

        val pagedChannels: Flow<PagingData<Channel>> =
            combine(
                query.debounce { if (it.isEmpty()) 0L else SEARCH_DEBOUNCE_MS }.distinctUntilChanged(),
                selectedCategory, favouriteIds, catalogueRevision, library,
            ) { query, category, favourites, revision, saved ->
                PagingKey(
                    query = query,
                    category = category,
                    visibility = HomeListVisibility(),
                    revision = revision,
                    savedMembers = if (isSavedGroup(category)) favourites to saved else null,
                )
            }.combine(homeListVisibility) { key, visibility -> key.copy(visibility = visibility) }
                .distinctUntilChanged()
                .flatMapLatest { (query, category, visibility) ->
                    when {
                        category == null && !visibility.allChannels -> flowOf(PagingData.empty())
                        category == FAVOURITES && !visibility.favourites -> flowOf(PagingData.empty())
                        isSavedGroup(category) -> savedGroupPages(category, query)
                        else -> pagingRepository.pagedChannels(query.ifBlank { null }, category)
                    }
                }.cachedIn(viewModelScope)

        private val previewSource = focusedChannel.debounce(PREVIEW_DEBOUNCE_MS).distinctUntilChanged()

        /** The settled browse focus, or the current fullscreen channel immediately. */
        val previewChannel: StateFlow<Channel?> =
            mode.flatMapLatest { if (it == ScreenMode.Fullscreen) focusedChannel else previewSource }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        // Latched per channel: a rebuffer or reconnect no longer clears and re-queries Now/Next.
        private val epgReadyFor: StateFlow<ChannelId?> =
            picture
                .filter { it == StreamPlaybackController.Picture.Playing }
                .map { playingId.value }
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        private val canLoadPreviewEpg =
            combine(mode, epgReadyFor, previewChannel) { mode, ready, channel ->
                mode == ScreenMode.Browsing || (channel != null && ready == channel.id)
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
                    tuneSavedStartup()
                } finally { starting.value = false }
                if (channelRepository.channelCount() == 0) {
                    credentialStore.current()?.let { refresh(it, resumeStartup = true) }
                } else {
                    schedulePendingGuide()
                    scheduleFreshnessCheck()
                }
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

        private suspend fun tuneSavedStartup() {
            val visibility = homeListVisibility.value
            val startup = preferences.startupGroup?.takeIf { isCustom(it) }
                ?: FAVOURITES.takeIf { preferences.startFavourites && visibility.favourites }
            val lastId = preferences.lastId
            val fullscreen = preferences.startupFullscreen
            val last = if (fullscreen) lastId?.let { lookup(it) } else null
            var member = savedGroupStartup(savedIds(startup), last, lastId, ::loadSavedMembers)
            val category = startup.takeIf { member != null } ?: defaultHomeCategory(visibility)
            selectedCategory.value = category
            if (fullscreen) {
                if (member == null && category != null && category != startup) {
                    member = savedGroupStartup(savedIds(category), last, lastId, ::loadSavedMembers)
                }
                if (member != null) {
                    openSavedMember(member, startup = true)
                } else {
                    val target = last ?: pagingRepository.firstChannel()
                    if (target != null) {
                        openFullscreen(target, (target.channelNumber - 1).coerceAtLeast(0), startupTune = true)
                        if (!visibility.allChannels) mutableLanding.value = null
                    }
                }
            }
        }

        /** A provider failure throws so the controller records it; "no streams" is just empty. */
        private suspend fun addonStreams(reference: String, urls: List<String>): List<PlaybackOption> =
            when (val lookup = addonClient.lookupStreams(reference, urls)) {
                is AddonClient.StreamLookup.Found -> lookup.options
                AddonClient.StreamLookup.None -> emptyList()
                AddonClient.StreamLookup.Failed -> throw java.io.IOException("Addon stream lookup failed")
            }

        private fun playChannel(
            channel: Channel,
            explicitTune: Boolean = false,
            startupTune: Boolean = false,
            reselectSources: Boolean = false,
        ) {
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
                        if (ChannelSources.allowed(reference,source?.addonUrls.orEmpty(),preferences.disabledAddons,addonClient)) addonStreams(reference, source?.addonUrls.orEmpty()) else emptyList()
                    } else listOf(ChannelSources.iptvOption(reference, channel, channelRepository))
                },
                onWorking = { preferences.remember(channel, it) },
                explicitTune = explicitTune,
                startupTune = startupTune,
                reselectSources = reselectSources,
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
            listIndex: Int?,
            startupTune: Boolean = false,
            reselectSources: Boolean = false,
        ) {
            cancelChannelSteps()
            showFullscreen(channel, listIndex, startupTune, reselectSources)
        }

        private fun showFullscreen(
            channel: Channel,
            listIndex: Int?,
            startupTune: Boolean = false,
            reselectSources: Boolean = false,
            tune: Boolean = true,
        ) {
            catalogueOutsideHome = false
            focusedChannel.value = channel
            mutableLanding.value = PendingLanding(listIndex, channel.id.value)
            if (tune) {
                val remembered = channel.channelNumber > 0 || library.value.any { it.id == channel.id }
                if (remembered) preferences.lastId = channel.id.value
                playChannel(channel, explicitTune = true, startupTune = startupTune, reselectSources = reselectSources)
            }
            mutableMode.value = ScreenMode.Fullscreen
        }

        /** Returns to the list; the preview keeps playing the focused channel. */
        fun exitFullscreen() {
            cancelChannelSteps()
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
            cancelChannelSteps()
            controller.pause()
        }

        fun onAppResumed() {
            controller.resume()
            foreground.value = true
            if (!starting.value) scheduleFreshnessCheck()
        }

        /**
         * Tune by position in an active saved group, then fall back to catalogue numbering.
         * Keep the target's row position so Back can restore focus from fullscreen.
         */
        fun zap(number: Int) {
            cancelChannelSteps()
            viewModelScope.launch {
                val current = navigationCategory()
                val saved = savedChannelByNumber(current, number)
                if (saved != null) {
                    query.value = ""
                    openFullscreen(saved, number - 1)
                    return@launch
                }
                val target = channelRepository.channelByNumber(number) ?: return@launch
                if (target.channelNumber <= 0) {
                    val group =
                        if (homeListVisibility.value.favourites && target.id.value in favouriteIds.value) {
                            FAVOURITES
                        } else {
                            customGroups.firstOrNull { target.id.value in it.ids }?.key
                        }
                    if (group != null) {
                        selectedCategory.value = group
                        query.value = ""
                        val channel = library.value.firstOrNull { it.id == target.id } ?: target
                        val index = 0.takeIf { savedIds(group).firstOrNull() == channel.id.value }
                        openSavedMember(SavedGroupTune(channel, index))
                    } else {
                        openFullscreen(target, 0)
                        mutableLanding.value = null
                    }
                    return@launch
                }
                tuneCatalogueChannel(target, current)
            }
        }

        fun tuneFromGuide(channel: Channel) {
            cancelChannelSteps()
            stopAddonBrowse()
            viewModelScope.launch { tuneCatalogueChannel(channel, navigationCategory()) }
        }

        private suspend fun tuneCatalogueChannel(
            channel: Channel,
            category: String?,
        ) {
            query.value = ""
            if (isSavedGroup(category)) {
                val member = findSavedMember(savedIds(category), channel, null, ::loadSavedMembers)
                if (member != null) {
                    openSavedMember(member)
                    return
                }
            }
            if (category != null && channel.category == category && !isSavedGroup(category)) {
                openFullscreen(channel, channelRepository.positionInCategory(category, channel.id))
            } else if (homeListVisibility.value.allChannels) {
                selectedCategory.value = null
                openFullscreen(channel, (channel.channelNumber - 1).coerceAtLeast(0))
            } else {
                openFullscreen(channel, 0)
                catalogueOutsideHome = true
                mutableLanding.value = null
            }
        }

        fun refreshCurrent() {
            if (refreshing.value) return
            viewModelScope.launch { credentialStore.current()?.let { refresh(it) } }
        }

        private fun refresh(source: StreamSourceConfig, resumeStartup: Boolean = false) {
            if (refreshing.value) return
            viewModelScope.launch {
                refreshing.value = true
                errorRes.value = null
                when (channelRepository.refreshFrom(source)) {
                    is StrixResult.Success -> {
                        preferences.lastPlaylistCheckAt = System.currentTimeMillis()
                        catalogueRevision.value++
                        if (resumeStartup && mode.value == ScreenMode.Browsing && focusedChannel.value == null) tuneSavedStartup()
                        preferences.requestGuideRefresh()
                        schedulePendingGuide()
                    }
                    is StrixResult.Failure -> errorRes.value = R.string.channels_refresh_failed
                }
                refreshing.value = false
            }
        }

        private var guideRefreshJob: Job? = null

        private fun schedulePendingGuide() {
            val pending = preferences.pendingGuideRefresh ?: return
            guideRefreshJob?.cancel()
            guideRefreshJob = viewModelScope.launch { refreshGuideAfterImport(pending) }
        }

        private suspend fun refreshGuideAfterImport(pending: String) {
            if (awaitGuideWindow() && preferences.pendingGuideRefresh == pending && refreshGuide()) {
                preferences.finishGuideRefresh(pending)
                guideRevision.value++
            }
        }

        /**
         * Waits until playback has settled (or the list is being browsed) for
         * [EPG_INGEST_DELAY_MS]; returns false if the guide is turned off meanwhile.
         * Restarts the wait if the channel changes, fullscreen stops playing, or the app
         * goes into the background.
         */
        private suspend fun awaitGuideWindow(): Boolean {
            val readyToDownload =
                combine(foreground, mode, isPlaying) { active, screen, playing ->
                    active && (screen == ScreenMode.Browsing || playing)
                }.distinctUntilChanged()
            val request =
                combine(epgEnabled, readyToDownload, playingId, ::Triple)
                    .debounce { (enabled, ready) -> if (enabled && ready) EPG_INGEST_DELAY_MS else 0L }
                    .first { (enabled, ready) -> !enabled || ready }
            return request.first
        }

        private suspend fun refreshGuide(): Boolean {
            preferences.lastGuideAttemptAt = System.currentTimeMillis()
            val ok = epgRepository.refresh()
            if (ok) preferences.lastGuideRefreshAt = System.currentTimeMillis()
            return ok
        }

        private var freshnessJob: Job? = null

        /** On launch and return to Strix: refresh a stale guide or playlist, behind the settle gate. */
        private fun scheduleFreshnessCheck() {
            if (freshnessJob?.isActive == true) return
            freshnessJob =
                viewModelScope.launch {
                    if (awaitGuideWindow()) prefetchLogos()
                    refreshGuideIfStale()
                    refreshPlaylistIfStale()
                }
        }

        private var logosPrefetched = false

        /** Once per process, after playback settles: warm the logo cache for the first catalogue page. */
        private suspend fun prefetchLogos() {
            if (logosPrefetched) return
            logosPrefetched = true
            val page = channelRepository.catalogueWindow(query = "", offset = 0, limit = LOGO_PREFETCH)
            val urls = page.channels.mapNotNullTo(LinkedHashSet()) { it.logoUrl }
            ChannelLogos.prefetch(context, urls)
        }

        private suspend fun refreshGuideIfStale() {
            if (!preferences.epgEnabled || preferences.pendingGuideRefresh != null || !awaitGuideWindow()) return
            if (!guideIsStale(System.currentTimeMillis())) return
            preferences.requestGuideRefresh()
            val pending = preferences.pendingGuideRefresh
            if (pending != null && refreshGuide()) {
                preferences.finishGuideRefresh(pending)
                guideRevision.value++
            }
        }

        /** Older than 12 h or ending within 6 h; a missing or broken source is retried hourly at most. */
        private suspend fun guideIsStale(now: Long): Boolean {
            if (now - preferences.lastGuideAttemptAt < GUIDE_RETRY_MS) return false
            val endsSoon = epgRepository.latestStopSec()?.let { it * 1000 < now + GUIDE_AHEAD_MS } ?: true
            return endsSoon || now - preferences.lastGuideRefreshAt >= STALE_AFTER_MS
        }

        // Only during settled fullscreen playback, when the list is off screen, and only
        // writes when a playlist changed (conditional GET), so the list never visibly reloads.
        private suspend fun refreshPlaylistIfStale() {
            if (System.currentTimeMillis() - preferences.lastPlaylistCheckAt < STALE_AFTER_MS) return
            combine(foreground, mode, isPlaying) { active, screen, playing ->
                active && screen == ScreenMode.Fullscreen && playing
            }.distinctUntilChanged()
                .debounce { settled -> if (settled) EPG_INGEST_DELAY_MS else 0L }
                .first { it }
            val source = credentialStore.current() ?: return
            if (refreshing.value) return
            refreshing.value = true
            try {
                when (channelRepository.refreshIfChanged(source)) {
                    null -> preferences.lastPlaylistCheckAt = System.currentTimeMillis()
                    is StrixResult.Success -> {
                        preferences.lastPlaylistCheckAt = System.currentTimeMillis()
                        catalogueRevision.value++
                        preferences.requestGuideRefresh()
                        schedulePendingGuide()
                    }
                    is StrixResult.Failure -> Unit
                }
            } finally {
                refreshing.value = false
            }
        }

        override fun onCleared() {
            controller.release()
        }

        companion object {
            private const val SAVED_PAGE_SIZE = 32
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
            const val LOGO_PREFETCH = 60
            const val MAX_ROW_NOW = 16
            const val MAX_ROW_NOW_CACHE = 200
            const val MINUTE_MS = 60_000L
            const val DEFAULT_CUSHION_SPEED = 0.96f
            const val GENTLE_CUSHION_SPEED = 0.98f
            const val STALE_AFTER_MS = 12 * 60 * 60 * 1000L
            const val GUIDE_AHEAD_MS = 6 * 60 * 60 * 1000L
            const val GUIDE_RETRY_MS = 60 * 60 * 1000L
        }
    }
