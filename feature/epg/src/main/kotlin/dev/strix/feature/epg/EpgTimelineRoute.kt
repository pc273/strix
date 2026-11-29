package dev.strix.feature.epg

import androidx.compose.runtime.Composable
import androidx.hilt.navigation.compose.hiltViewModel
import dev.strix.core.model.Channel

/** Entry point for the program guide; hoists the ViewModel for the stateless screen. */
@Composable
fun EpgTimelineRoute(
    onBack: () -> Unit,
    onTuneChannel: (Channel) -> Unit,
    playingChannel: Channel? = null,
    viewModel: EpgTimelineViewModel = hiltViewModel(),
) {
    EpgTimelineScreen(
        viewModel = viewModel,
        onBack = onBack,
        onTuneChannel = onTuneChannel,
        playingChannel = playingChannel,
    )
}
