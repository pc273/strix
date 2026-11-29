package dev.strix

import android.app.Application
import android.os.SystemClock
import android.util.Log
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import dagger.hilt.android.HiltAndroidApp
import dev.strix.core.common.perf.PerfMarks
import dev.strix.core.designsystem.image.strixImageLoader

/**
 * Application entry point. Hilt's object graph is rooted here, and the app-wide Coil 3
 * singleton is installed via [SingletonImageLoader.Factory] so every `AsyncImage`
 * shares one heap-sized memory + disk cache instead of building its own.
 */
@HiltAndroidApp
class StrixApplication :
    Application(),
    SingletonImageLoader.Factory {
    override fun onCreate() {
        // Uptime matches KeyEvent.eventTime, so key-to-frame latency needs no host clock.
        if (BuildConfig.BENCH) {
            PerfMarks.sink =
                PerfMarks.Sink { event, detail ->
                    Log.i("StrixPerf", "${SystemClock.uptimeMillis()} $event $detail")
                }
        }
        super.onCreate()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = strixImageLoader(this)
}
