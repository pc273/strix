package dev.strix.core.player.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.strix.core.model.PlaybackOption
import dev.strix.core.model.PlaybackReferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
@UnstableApi
@OptIn(ExperimentalCoroutinesApi::class)
class StreamPlaybackControllerTest {
    @Test
    fun lookupAndPlaybackFailuresShareTheDeadline() =
        testPlayback { controller, player ->
            val resolved = mutableListOf<String>()
            var lookupCancelled = false
            controller.play("channel", { PlaybackReferences(listOf("a", "b", "c", "d")) }, { source ->
                resolved += source
                when (source) {
                    "a" -> {
                        delay(10_000)
                        throw IOException("Lookup failed")
                    }
                    "c" ->
                        try {
                            awaitCancellation()
                        } finally {
                            lookupCancelled = true
                        }
                    else -> listOf(option(source))
                }
            })

            advanceTimeBy(21_000)
            assertEquals(listOf("a", "b"), resolved)
            assertEquals(1, player.prepares)
            player.fail()
            advanceTimeBy(8_999)
            assertEquals(listOf("a", "b", "c"), resolved)
            assertEquals(StreamPlaybackController.Picture.Connecting, controller.picture.value)

            advanceTimeBy(1)
            runCurrent()
            assertTrue(lookupCancelled)
            assertEquals(StreamPlaybackController.Picture.Unavailable, controller.picture.value)
            assertNotNull(controller.nextRetryAtMs.value)
            assertEquals(listOf("a", "b", "c"), resolved)

            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(listOf("a", "b", "c", "a"), resolved)
            assertEquals(StreamPlaybackController.Picture.Connecting, controller.picture.value)
        }

    @Test
    fun aWorkingBackupFinishesTheAttempt() =
        testPlayback { controller, player ->
            val resolved = mutableListOf<String>()
            controller.play("channel", { PlaybackReferences(listOf("a")) { listOf("b", "c", "d") } }, { source ->
                resolved += source
                if (source == "a") throw IOException("Lookup failed")
                listOf(option(source))
            })

            runCurrent()
            assertEquals(listOf("a", "b"), resolved)
            player.fail()
            advanceTimeBy(101)
            assertEquals(listOf("a", "b", "c"), resolved)
            player.showFirstFrame()

            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(StreamPlaybackController.Picture.Playing, controller.picture.value)
            assertTrue(controller.firstFrame.value)
        }

    @Test
    fun changingChannelsStartsAFreshDeadline() =
        testPlayback { controller, _ ->
            controller.play("old", { awaitCancellation() }, { emptyList() })
            advanceTimeBy(25_000)
            controller.play("new", { awaitCancellation() }, { emptyList() })

            advanceTimeBy(29_999)
            runCurrent()
            assertEquals(StreamPlaybackController.Picture.Connecting, controller.picture.value)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(StreamPlaybackController.Picture.Unavailable, controller.picture.value)
        }

    @Test
    fun aFailureAfterPlaybackStartsGetsItsOwnDeadline() =
        testPlayback { controller, player ->
            controller.play("channel", { PlaybackReferences(listOf("a", "b")) }, { source ->
                listOf(option(source))
            })
            runCurrent()
            player.showFirstFrame()
            advanceTimeBy(40_000)

            player.fail()
            advanceTimeBy(29_999)
            runCurrent()
            assertEquals(2, player.prepares)
            assertEquals(StreamPlaybackController.Picture.Connecting, controller.picture.value)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(StreamPlaybackController.Picture.Unavailable, controller.picture.value)
        }

    @Test
    fun returningFromBackgroundGivesTheInterruptedTuneAFreshDeadline() =
        testPlayback { controller, _ ->
            var lookups = 0
            controller.play("channel", {
                lookups++
                awaitCancellation()
            }, { emptyList() })
            advanceTimeBy(25_000)
            controller.pause()

            advanceTimeBy(30_000)
            assertEquals(1, lookups)
            assertEquals(StreamPlaybackController.Picture.Connecting, controller.picture.value)

            controller.resume()
            advanceTimeBy(29_999)
            assertEquals(2, lookups)
            assertEquals(StreamPlaybackController.Picture.Connecting, controller.picture.value)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(StreamPlaybackController.Picture.Unavailable, controller.picture.value)
        }

    @Test
    fun leftAndRightStepThroughSourcesAndWrapAround() =
        testPlayback { controller, player ->
            var backupLookups = 0
            controller.play("channel", {
                PlaybackReferences(listOf("a")) {
                    backupLookups++
                    listOf("b", "c")
                }
            }, { source -> listOf(option(source)) })
            runCurrent()
            player.showFirstFrame()
            // A healthy first source never looks up its backups.
            assertEquals(0, backupLookups)
            assertEquals(StreamPlaybackController.CurrentSource("a", 1, null, null), controller.currentSource.value)

            controller.switchSource(forward = true)
            runCurrent()
            assertEquals(1, backupLookups)
            assertEquals(StreamPlaybackController.CurrentSource("b", 2, 3, null), controller.currentSource.value)

            controller.switchSource(forward = false)
            runCurrent()
            assertEquals("a", controller.currentSource.value?.reference)
            controller.switchSource(forward = false)
            runCurrent()
            assertEquals("c", controller.currentSource.value?.reference)
            assertEquals(null, controller.sourceAttempt.value)
        }

    @Test
    fun aSingleSourceReconnectsOnLeftOrRight() =
        testPlayback { controller, player ->
            controller.play("channel", { PlaybackReferences(listOf("a")) { emptyList() } }, { source ->
                listOf(option(source))
            })
            runCurrent()
            player.showFirstFrame()
            assertEquals(1, player.prepares)

            controller.switchSource(forward = true)
            runCurrent()
            assertEquals(2, player.prepares)
            assertEquals(StreamPlaybackController.CurrentSource("a", 1, 1, null), controller.currentSource.value)
        }

    private fun testPlayback(block: suspend TestScope.(StreamPlaybackController, TestPlayer) -> Unit) =
        runTest {
            val player = TestPlayer()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val mediaSources = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context))
            val controller =
                StreamPlaybackController(player.exoPlayer, backgroundScope, { stream, _, _ ->
                    mediaSources.createMediaSource(MediaItem.fromUri(stream.url))
                })
            try {
                block(controller, player)
            } finally {
                controller.release()
            }
        }

    private fun option(source: String) = PlaybackOption("https://example.com/$source")

    /** Supplies player events without a decoder or network while the controller's coroutines use virtual time. */
    private class TestPlayer {
        private lateinit var listener: Player.Listener
        var prepares = 0
            private set

        val exoPlayer: ExoPlayer =
            Proxy.newProxyInstance(
                ExoPlayer::class.java.classLoader,
                arrayOf(ExoPlayer::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "addListener" -> {
                        listener = args!![0] as Player.Listener
                        null
                    }
                    "prepare" -> {
                        prepares++
                        null
                    }
                    "getPlaybackState" -> Player.STATE_BUFFERING
                    "getCurrentPosition" -> 0L
                    "stop", "pause", "release", "removeListener", "setMediaSource", "setPlayWhenReady" -> null
                    else -> error("Unexpected player call ${method.name}")
                }
            } as ExoPlayer

        fun fail() {
            val error = PlaybackException("Bad stream", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
            listener.onPlayerError(error)
        }

        fun showFirstFrame() {
            listener.onPlaybackStateChanged(Player.STATE_READY)
            listener.onRenderedFirstFrame()
        }
    }
}
