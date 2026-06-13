/*
    LibrePods - AirPods liberated from Apple's ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

package me.kavishdevar.librepods.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTransparencyControllerTest {
    @Test
    fun ambiguousPauseAppliesTransparencyAfterGrace() {
        val fixture = Fixture()
        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(AutoTransparencyController.PLAY_ENFORCE_DELAY_MS)
        fixture.sentModes.clear()

        fixture.controller.onPlaybackStateChanged(false)
        fixture.scheduler.advanceBy(AutoTransparencyController.AMBIGUOUS_PAUSE_GRACE_MS - 1)
        assertTrue(fixture.sentModes.isEmpty())

        fixture.scheduler.advanceBy(1)
        assertEquals(listOf(AutoTransparencyController.MODE_TRANSPARENCY), fixture.sentModes)
    }

    @Test
    fun resumeBeforePauseGraceCancelsTransparency() {
        val fixture = Fixture()
        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(AutoTransparencyController.PLAY_ENFORCE_DELAY_MS)
        fixture.sentModes.clear()

        fixture.controller.onPlaybackStateChanged(false)
        fixture.scheduler.advanceBy(AutoTransparencyController.AMBIGUOUS_PAUSE_GRACE_MS - 100)
        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(200)

        assertEquals(listOf(AutoTransparencyController.MODE_NOISE_CANCELLATION), fixture.sentModes)
    }

    @Test
    fun airPodsIntentionalPauseAppliesTransparencyImmediatelyOnPauseCallback() {
        val fixture = Fixture()
        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(AutoTransparencyController.PLAY_ENFORCE_DELAY_MS)
        fixture.sentModes.clear()

        fixture.controller.onAirPodsPlayPausePressed(isPlaybackCurrentlyActive = true)
        fixture.scheduler.advanceBy(50)
        fixture.controller.onPlaybackStateChanged(false)

        assertEquals(listOf(AutoTransparencyController.MODE_TRANSPARENCY), fixture.sentModes)
    }

    @Test
    fun trackSkipSuppressesPauseAndReappliesPreferredModeOnResume() {
        val fixture = Fixture()
        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(AutoTransparencyController.PLAY_ENFORCE_DELAY_MS)
        fixture.sentModes.clear()

        fixture.controller.onAirPodsTrackSkipPressed()
        fixture.controller.onPlaybackStateChanged(false)
        fixture.scheduler.advanceBy(800)
        assertTrue(fixture.sentModes.isEmpty())

        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(AutoTransparencyController.PLAY_ENFORCE_DELAY_MS)

        assertEquals(listOf(AutoTransparencyController.MODE_NOISE_CANCELLATION), fixture.sentModes)
    }

    @Test
    fun transportReadyForcesImmediateAndDelayedReapply() {
        val fixture = Fixture()
        fixture.controller.onListeningModeChanged(AutoTransparencyController.MODE_NOISE_CANCELLATION)
        fixture.controller.onControlChannelReady(isPlaying = true)

        assertEquals(listOf(AutoTransparencyController.MODE_NOISE_CANCELLATION), fixture.sentModes)

        fixture.scheduler.advanceBy(AutoTransparencyController.TRANSPORT_BASELINE_WINDOW_MS)

        assertEquals(
            listOf(
                AutoTransparencyController.MODE_NOISE_CANCELLATION,
                AutoTransparencyController.MODE_NOISE_CANCELLATION
            ),
            fixture.sentModes
        )
    }

    @Test
    fun playbackResumeDuringConversationAwarenessForcesPreferredMode() {
        val fixture = Fixture()
        fixture.controller.onConversationalAwarenessChanged(1)

        val forced = fixture.controller.onPlaybackResumedDuringConversationalAwareness()

        assertTrue(forced)
        assertEquals(listOf(AutoTransparencyController.MODE_NOISE_CANCELLATION), fixture.sentModes)
        fixture.sentModes.clear()

        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(AutoTransparencyController.PLAY_ENFORCE_DELAY_MS)

        assertTrue(fixture.sentModes.isEmpty())
    }

    @Test
    fun finalConversationAwarenessEndForcesPreferredModeWhilePlaying() {
        val fixture = Fixture()
        fixture.controller.onListeningModeChanged(AutoTransparencyController.MODE_NOISE_CANCELLATION)
        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(AutoTransparencyController.PLAY_ENFORCE_DELAY_MS)
        fixture.sentModes.clear()

        fixture.controller.onConversationalAwarenessChanged(1)
        fixture.controller.onConversationalAwarenessChanged(8)
        assertTrue(fixture.sentModes.isEmpty())

        fixture.controller.onConversationalAwarenessChanged(9)

        assertEquals(listOf(AutoTransparencyController.MODE_NOISE_CANCELLATION), fixture.sentModes)
    }

    @Test
    fun learningIgnoresAutomationEcho() {
        val fixture = Fixture()
        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(AutoTransparencyController.PLAY_ENFORCE_DELAY_MS)

        fixture.controller.onListeningModeChanged(AutoTransparencyController.MODE_NOISE_CANCELLATION)

        assertEquals(AutoTransparencyController.MODE_NOISE_CANCELLATION, fixture.settings.preferredMode)
    }

    @Test
    fun learningWaitsForStablePlaybackAndAllowsTransparency() {
        val fixture = Fixture()
        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(AutoTransparencyController.LEARN_STABLE_PLAYBACK_MS - 1)
        fixture.controller.onListeningModeChanged(AutoTransparencyController.MODE_TRANSPARENCY)
        assertEquals(AutoTransparencyController.MODE_NOISE_CANCELLATION, fixture.settings.preferredMode)

        fixture.scheduler.advanceBy(1)
        fixture.controller.onListeningModeChanged(AutoTransparencyController.MODE_TRANSPARENCY)

        assertEquals(AutoTransparencyController.MODE_TRANSPARENCY, fixture.settings.preferredMode)
    }

    @Test
    fun unavailableOffFallsBackWithoutOverwritingSavedPreference() {
        val fixture = Fixture(
            settings = FakeSettings(
                storedPreferredMode = AutoTransparencyController.MODE_OFF,
                learnFromManualChanges = false
            ),
            availableModes = setOf(
                AutoTransparencyController.MODE_NOISE_CANCELLATION,
                AutoTransparencyController.MODE_ADAPTIVE,
                AutoTransparencyController.MODE_TRANSPARENCY
            )
        )

        fixture.controller.onPlaybackStateChanged(true)
        fixture.scheduler.advanceBy(AutoTransparencyController.PLAY_ENFORCE_DELAY_MS)

        assertEquals(listOf(AutoTransparencyController.MODE_NOISE_CANCELLATION), fixture.sentModes)
        assertEquals(AutoTransparencyController.MODE_OFF, fixture.settings.preferredMode)
    }

    private class Fixture(
        val settings: FakeSettings = FakeSettings(),
        availableModes: Set<Int> = setOf(
            AutoTransparencyController.MODE_OFF,
            AutoTransparencyController.MODE_NOISE_CANCELLATION,
            AutoTransparencyController.MODE_TRANSPARENCY,
            AutoTransparencyController.MODE_ADAPTIVE
        )
    ) {
        val scheduler = FakeScheduler()
        val sentModes = mutableListOf<Int>()
        val controller = AutoTransparencyController(
            settings = settings,
            sendListeningMode = { mode ->
                sentModes += mode
                true
            },
            isListeningModeAvailable = availableModes::contains,
            scheduler = scheduler,
            logger = NoopLogger
        )
    }

    private data class FakeSettings(
        override var enabled: Boolean = true,
        var storedPreferredMode: Int = AutoTransparencyController.MODE_NOISE_CANCELLATION,
        override var learnFromManualChanges: Boolean = true,
        override var preferredModeInitialized: Boolean = true
    ) : AutoTransparencySettings {
        override val preferredMode: Int
            get() = storedPreferredMode

        override fun setPreferredMode(mode: Int) {
            storedPreferredMode = mode
            preferredModeInitialized = true
        }
    }

    private class FakeScheduler : AutoTransparencyScheduler {
        private data class ScheduledTask(
            val token: Any,
            val runAtMs: Long,
            val sequence: Long,
            val block: () -> Unit
        )

        private var now = 0L
        private var sequence = 0L
        private val tasks = mutableListOf<ScheduledTask>()

        override fun nowMs(): Long = now

        override fun postDelayed(token: Any, delayMs: Long, block: () -> Unit) {
            cancel(token)
            tasks += ScheduledTask(
                token = token,
                runAtMs = now + delayMs.coerceAtLeast(0L),
                sequence = sequence++,
                block = block
            )
        }

        override fun cancel(token: Any) {
            tasks.removeAll { it.token === token }
        }

        fun advanceBy(deltaMs: Long) {
            val target = now + deltaMs
            while (true) {
                val next = tasks
                    .filter { it.runAtMs <= target }
                    .minWithOrNull(compareBy<ScheduledTask> { it.runAtMs }.thenBy { it.sequence })
                    ?: break
                tasks.remove(next)
                now = next.runAtMs
                next.block()
            }
            now = target
        }
    }

    private object NoopLogger : AutoTransparencyLogger {
        override fun d(message: String) = Unit
        override fun w(message: String) = Unit
    }
}
