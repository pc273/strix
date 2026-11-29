package dev.strix

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import dagger.hilt.android.AndroidEntryPoint
import dev.strix.core.common.perf.PerfMarks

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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (BuildConfig.BENCH && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            PerfMarks.mark("key", "${event.keyCode} ${event.eventTime}")
        }
        return super.dispatchKeyEvent(event)
    }
}
