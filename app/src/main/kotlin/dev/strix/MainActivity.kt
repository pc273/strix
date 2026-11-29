package dev.strix

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import dagger.hilt.android.AndroidEntryPoint

/** Single activity hosting the Compose navigation graph (onboarding -> channel home). */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val rootViewModel: RootViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Start the provider check while Compose prepares the first TV frame.
        val startRoute = rootViewModel.startRoute
        setContent { StrixNavHost(startRoute) }
    }
}
