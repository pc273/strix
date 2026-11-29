package dev.strix.feature.epg

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.strix.core.data.ChannelPagingRepository
import dev.strix.core.domain.epg.EpgRepository
import dev.strix.core.model.Channel
import dev.strix.core.model.epg.EpgProgramme
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Drives the program guide. Channels page vertically (the proven keyset source); each
 * row asks for its programmes over the shared time window.
 */
@HiltViewModel
class EpgTimelineViewModel
    @Inject
    constructor(
        pagingRepository: ChannelPagingRepository,
        private val epgRepository: EpgRepository,
    ) : ViewModel() {
        val clock: Flow<Long> = epgTimelineClock()

        val channels: Flow<PagingData<Channel>> =
            pagingRepository.pagedChannels(query = null, category = null).cachedIn(viewModelScope)

        /** Programmes for [channel] within the guide window (empty if no EPG). */
        internal suspend fun timeline(
            channel: Channel,
            window: EpgTimelineWindow,
        ): List<EpgProgramme> = epgRepository.timeline(channel, window.startSec, window.endSec)
    }
