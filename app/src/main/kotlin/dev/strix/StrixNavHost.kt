package dev.strix

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.strix.core.designsystem.theme.StrixTheme
import dev.strix.feature.channels.ChannelsRoute
import dev.strix.feature.channels.ChannelsViewModel
import dev.strix.feature.epg.EpgTimelineRoute
import dev.strix.feature.onboarding.OnboardingScreen
import dev.strix.feature.onboarding.SyncScreen
import kotlinx.coroutines.flow.StateFlow

/** App navigation: onboarding (first run) -> channel home (which hosts its own player). */
@Composable
fun StrixNavHost(startRoute: StateFlow<String?>) {
    StrixTheme {
        val route by startRoute.collectAsStateWithLifecycle()

        // Wait until we know whether the user has onboarded before building the graph.
        val start = route ?: return@StrixTheme Box(Modifier.fillMaxSize())

        val navController = rememberNavController()
        // Instant switches: the default crossfade composes two full screens over live video
        // for its whole duration, which a 2-core TV box feels.
        NavHost(
            navController = navController,
            startDestination = start,
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
        ) {
            composable(Routes.ONBOARDING) {
                OnboardingScreen(
                    onSync = { navController.navigate("sync") },
                    onDone = {
                        navController.navigate(Routes.CHANNELS) {
                            val previous = navController.previousBackStackEntry?.destination?.route
                            popUpTo(if (previous == Routes.CHANNELS) Routes.CHANNELS else Routes.ONBOARDING) {
                                inclusive = true
                            }
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(Routes.CHANNELS) {
                ChannelsRoute(
                    onChangeSource = { navController.navigate(Routes.ONBOARDING) },
                    onOpenGuide = {
                        if (navController.currentDestination?.route == Routes.CHANNELS) {
                            navController.navigate(Routes.EPG)
                        }
                    },
                    onSync = { navController.navigate("sync") },
                )
            }
            composable("sync") {
                SyncScreen(onBack = { navController.popBackStack() }, onApplied = {
                    navController.navigate(Routes.CHANNELS) {
                        popUpTo(navController.graph.startDestinationId) { inclusive = true }
                        launchSingleTop = true
                    }
                })
            }
            composable(Routes.EPG) { guideEntry ->
                val channelsEntry = remember(guideEntry) { navController.getBackStackEntry(Routes.CHANNELS) }
                val channelsViewModel: ChannelsViewModel = hiltViewModel(channelsEntry)
                val playing = remember(guideEntry) { channelsViewModel.playingChannel() }
                EpgTimelineRoute(
                    playingChannel = playing,
                    onBack = { navController.popBackStack() },
                    onTuneChannel = { channel ->
                        if (navController.currentDestination?.route == Routes.EPG && navController.popBackStack()) {
                            channelsViewModel.tuneFromGuide(channel)
                        }
                    },
                )
            }
        }
    }
}
