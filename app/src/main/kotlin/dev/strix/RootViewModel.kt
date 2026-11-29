package dev.strix

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.strix.core.data.TvPreferences
import dev.strix.core.domain.onboarding.CredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Decides the start screen: onboarding when no source is stored, else channels. */
@HiltViewModel
class RootViewModel
    @Inject
    constructor(
        credentialStore: Lazy<CredentialStore>,
        preferences: TvPreferences,
    ) : ViewModel() {
        private val mutableStartRoute = MutableStateFlow<String?>(null)

        /** Null until resolved, then [Routes.CHANNELS] or [Routes.ONBOARDING]. */
        val startRoute: StateFlow<String?> = mutableStartRoute.asStateFlow()

        init {
            viewModelScope.launch(Dispatchers.IO) {
                preferences.migratePlaylistIds()
                mutableStartRoute.value =
                    if (credentialStore.get().current() != null) Routes.CHANNELS else Routes.ONBOARDING
            }
        }
    }
