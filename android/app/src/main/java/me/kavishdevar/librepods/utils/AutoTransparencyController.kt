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

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import me.kavishdevar.librepods.data.NoiseControlMode

class AutoTransparencyController internal constructor(
    private val settings: AutoTransparencySettings,
    private val sendListeningMode: (Int) -> Boolean,
    private val isListeningModeAvailable: (Int) -> Boolean,
    private val scheduler: AutoTransparencyScheduler,
    private val logger: AutoTransparencyLogger
) {
    constructor(
        sharedPreferences: SharedPreferences,
        sendListeningMode: (Int) -> Boolean,
        isListeningModeAvailable: (Int) -> Boolean
    ) : this(
        settings = SharedPreferencesAutoTransparencySettings(sharedPreferences),
        sendListeningMode = sendListeningMode,
        isListeningModeAvailable = isListeningModeAvailable,
        scheduler = HandlerAutoTransparencyScheduler(),
        logger = AndroidAutoTransparencyLogger
    )

    private var enabled = false
    private var learnFromManualChanges = false
    private var preferredMode = MODE_NOISE_CANCELLATION
    private var currentMode: Int? = null
    private var playbackActive: Boolean? = null
    private var conversationalAwarenessActive = false
    private var pendingAutomatedMode: Int? = null
    private var lastPlayingBecameTrueAtMs: Long? = null
    private var expectedAirPodsPauseUntilMs = 0L
    private var expectedAirPodsPlayUntilMs = 0L
    private var trackSkipSuppressionUntilMs = 0L
    private var transportBaselineUntilMs = 0L

    init {
        loadSettings()
    }

    fun onSettingsChanged(key: String) {
        if (key !in SETTINGS_KEYS) return

        val wasEnabled = enabled
        loadSettings()
        logger.d("[DEBUG-ATCA] settings changed key=$key wasEnabled=$wasEnabled ${debugState()}")

        if (!wasEnabled && enabled) {
            initializePreferredModeFromCurrentModeIfNeeded()
            applyForCurrentPlayback(reason = "enabled", immediatePause = true, force = false)
        } else if (wasEnabled && !enabled) {
            cancelPlaybackTimers()
            pendingAutomatedMode = null
        } else if (enabled && key == KEY_PREFERRED_MODE) {
            applyForCurrentPlayback(reason = "preferred_changed", immediatePause = true, force = false)
        }
    }

    fun onAirPodsPlayPausePressed(isPlaybackCurrentlyActive: Boolean) {
        val now = scheduler.nowMs()
        logger.d("[DEBUG-ATCA] airpods play/pause pressed active=$isPlaybackCurrentlyActive now=$now ${debugState()}")
        if (isPlaybackCurrentlyActive) {
            expectedAirPodsPauseUntilMs = now + AIRPODS_INTENTIONAL_PAUSE_WINDOW_MS
            expectedAirPodsPlayUntilMs = 0L
            logger.d("Armed AirPods intentional pause window")
        } else {
            expectedAirPodsPlayUntilMs = now + AIRPODS_INTENTIONAL_PLAY_WINDOW_MS
            expectedAirPodsPauseUntilMs = 0L
            logger.d("Armed AirPods intentional play window")
        }
    }

    fun onAirPodsTrackSkipPressed() {
        val now = scheduler.nowMs()
        logger.d("[DEBUG-ATCA] airpods track skip pressed now=$now ${debugState()}")
        trackSkipSuppressionUntilMs = now + AIRPODS_TRACK_SKIP_SUPPRESSION_MS
        scheduler.cancel(PAUSE_TOKEN)
        scheduler.cancel(TRACK_SKIP_TOKEN)
        scheduler.postDelayed(TRACK_SKIP_TOKEN, AIRPODS_TRACK_SKIP_SUPPRESSION_MS) {
            if (playbackActive == false && scheduler.nowMs() >= trackSkipSuppressionUntilMs) {
                schedulePauseEnforce(reason = "track_skip_suppression_finished")
            }
        }
        logger.d("Armed track-skip pause suppression")
    }

    fun onPlaybackStateChanged(isPlaying: Boolean) {
        val previousPlaybackActive = playbackActive
        val now = scheduler.nowMs()
        playbackActive = isPlaying
        logger.d(
            "[DEBUG-ATCA] playback changed prev=$previousPlaybackActive new=$isPlaying now=$now " +
                "enabled=$enabled ca=$conversationalAwarenessActive ${debugState()}"
        )

        if (isPlaying) {
            lastPlayingBecameTrueAtMs = now
        } else {
            lastPlayingBecameTrueAtMs = null
        }

        if (!enabled || conversationalAwarenessActive) {
            logger.d("[DEBUG-ATCA] playback policy skipped enabled=$enabled ca=$conversationalAwarenessActive ${debugState()}")
            return
        }
        if (previousPlaybackActive == isPlaying) {
            logger.d("[DEBUG-ATCA] playback duplicate ignored isPlaying=$isPlaying ${debugState()}")
            return
        }

        if (isPlaying) {
            scheduler.cancel(PAUSE_TOKEN)
            scheduler.cancel(TRACK_SKIP_TOKEN)
            schedulePlayEnforce(reason = "playback_started")
            return
        }

        scheduler.cancel(PLAY_TOKEN)

        if (now <= expectedAirPodsPauseUntilMs) {
            expectedAirPodsPauseUntilMs = 0L
            applyModeForPlayback(isPlaying = false, reason = "airpods_intentional_pause", force = false)
            return
        }

        if (now <= trackSkipSuppressionUntilMs) {
            logger.d("Suppressing pause enforcement during track skip")
            scheduler.cancel(PAUSE_TOKEN)
            scheduler.cancel(TRACK_SKIP_TOKEN)
            scheduler.postDelayed(TRACK_SKIP_TOKEN, trackSkipSuppressionUntilMs - now) {
                if (playbackActive == false && scheduler.nowMs() >= trackSkipSuppressionUntilMs) {
                    schedulePauseEnforce(reason = "track_skip_suppression_finished")
                }
            }
            return
        }

        schedulePauseEnforce(reason = "playback_paused")
    }

    fun onListeningModeChanged(mode: Int) {
        if (!isValidMode(mode)) return

        currentMode = mode
        logger.d("[DEBUG-ATCA] listening mode changed mode=$mode pendingAuto=$pendingAutomatedMode ${debugState()}")

        if (pendingAutomatedMode == mode) {
            pendingAutomatedMode = null
            logger.d("[DEBUG-ATCA] listening mode echo consumed mode=$mode ${debugState()}")
            return
        }

        if (canLearnMode(mode)) {
            learnPreferredMode(mode)
        }
    }

    fun onConversationalAwarenessChanged(status: Byte) {
        val wasActive = conversationalAwarenessActive
        conversationalAwarenessActive = when (status) {
            1.toByte(), 2.toByte() -> true
            6.toByte(), 8.toByte(), 9.toByte(), 0.toByte() -> false
            else -> conversationalAwarenessActive
        }
        logger.d(
            "[DEBUG-ATCA] CA status=$status wasActive=$wasActive nowActive=$conversationalAwarenessActive " +
                "${debugState()}"
        )

        if (!enabled) {
            logger.d("[DEBUG-ATCA] CA policy skipped because disabled status=$status")
            return
        }

        if (conversationalAwarenessActive) {
            cancelPlaybackTimers()
            logger.d("[DEBUG-ATCA] CA active -> canceled playback timers status=$status ${debugState()}")
            return
        }

        if (wasActive) {
            applyForCurrentPlayback(
                reason = "conversational_awareness_finished",
                immediatePause = true,
                force = false
            )
        }

        if (status == 9.toByte() && playbackActive == true) {
            logger.d("[DEBUG-ATCA] final CA end -> force playing-mode reapply ${debugState()}")
            applyForCurrentPlayback(
                reason = "conversational_awareness_finalized",
                immediatePause = true,
                force = true
            )
        }
    }

    fun onPlaybackResumedDuringConversationalAwareness(): Boolean {
        if (!enabled) {
            logger.d("[DEBUG-ATCA] user play CA override skipped because disabled ${debugState()}")
            return false
        }

        if (!conversationalAwarenessActive) {
            logger.d("[DEBUG-ATCA] user play CA override skipped because CA inactive ${debugState()}")
            return false
        }

        val now = scheduler.nowMs()
        playbackActive = true
        lastPlayingBecameTrueAtMs = now
        conversationalAwarenessActive = false
        cancelPlaybackTimers()
        logger.d("[DEBUG-ATCA] user play CA override forcing local CA end now=$now ${debugState()}")
        applyForCurrentPlayback(
            reason = "user_play_during_conversation_awareness",
            immediatePause = true,
            force = true
        )
        return true
    }

    fun onControlChannelReady(isPlaying: Boolean? = playbackActive) {
        val now = scheduler.nowMs()
        transportBaselineUntilMs = now + TRANSPORT_BASELINE_WINDOW_MS
        logger.d("[DEBUG-ATCA] control channel ready inputPlaying=$isPlaying now=$now ${debugState()}")
        if (isPlaying != null) {
            playbackActive = isPlaying
            if (isPlaying) {
                lastPlayingBecameTrueAtMs = now
            }
        }

        cancelPlaybackTimers()
        applyForCurrentPlayback(reason = "control_channel_ready", immediatePause = true, force = true)

        scheduler.cancel(TRANSPORT_READY_TOKEN)
        scheduler.postDelayed(TRANSPORT_READY_TOKEN, TRANSPORT_BASELINE_WINDOW_MS) {
            applyForCurrentPlayback(
                reason = "control_channel_ready_baseline",
                immediatePause = true,
                force = true
            )
        }
    }

    fun shutdown() {
        cancelPlaybackTimers()
        scheduler.cancel(TRACK_SKIP_TOKEN)
        scheduler.cancel(TRANSPORT_READY_TOKEN)
        pendingAutomatedMode = null
    }

    private fun loadSettings() {
        enabled = settings.enabled
        learnFromManualChanges = settings.learnFromManualChanges
        preferredMode = settings.preferredMode
            .takeIf(::isValidMode)
            ?: MODE_NOISE_CANCELLATION
    }

    private fun initializePreferredModeFromCurrentModeIfNeeded() {
        if (settings.preferredModeInitialized) return
        if (playbackActive != true) return

        currentMode?.takeIf(::isValidMode)?.let { mode ->
            preferredMode = mode
            settings.setPreferredMode(mode)
            logger.d("Initialized preferred mode from current mode: $mode")
        }
    }

    private fun applyForCurrentPlayback(reason: String, immediatePause: Boolean, force: Boolean) {
        if (!enabled || conversationalAwarenessActive) {
            logger.d(
                "[DEBUG-ATCA] apply current skipped reason=$reason immediatePause=$immediatePause force=$force " +
                    "enabled=$enabled ca=$conversationalAwarenessActive ${debugState()}"
            )
            return
        }
        logger.d(
            "[DEBUG-ATCA] apply current reason=$reason immediatePause=$immediatePause force=$force " +
                "${debugState()}"
        )

        when (playbackActive) {
            true -> {
                scheduler.cancel(PAUSE_TOKEN)
                applyModeForPlayback(isPlaying = true, reason = reason, force = force)
            }
            false -> {
                scheduler.cancel(PLAY_TOKEN)
                if (immediatePause) {
                    applyModeForPlayback(isPlaying = false, reason = reason, force = force)
                } else {
                    schedulePauseEnforce(reason = reason)
                }
            }
            null -> Unit
        }
    }

    private fun applyModeForPlayback(isPlaying: Boolean, reason: String, force: Boolean) {
        if (!enabled || conversationalAwarenessActive) {
            logger.d(
                "[DEBUG-ATCA] apply mode skipped reason=$reason isPlaying=$isPlaying force=$force " +
                    "enabled=$enabled ca=$conversationalAwarenessActive ${debugState()}"
            )
            return
        }

        val targetMode = if (isPlaying) {
            resolvePreferredMode()
        } else {
            resolvePausedMode()
        }
        logger.d(
            "[DEBUG-ATCA] apply mode reason=$reason isPlaying=$isPlaying force=$force " +
                "target=$targetMode current=$currentMode ${debugState()}"
        )
        if (targetMode == null) return

        if (!force && currentMode == targetMode) {
            logger.d("[DEBUG-ATCA] apply mode no-op target already current reason=$reason target=$targetMode")
            return
        }

        logger.d("Applying listening mode $targetMode for $reason")
        if (sendListeningMode(targetMode)) {
            pendingAutomatedMode = targetMode
        } else {
            pendingAutomatedMode = null
            logger.w("Failed to send listening mode $targetMode for $reason")
        }
    }

    private fun schedulePauseEnforce(reason: String) {
        scheduler.cancel(PAUSE_TOKEN)
        logger.d("[DEBUG-ATCA] schedule pause enforce reason=$reason delay=$AMBIGUOUS_PAUSE_GRACE_MS ${debugState()}")
        scheduler.postDelayed(PAUSE_TOKEN, AMBIGUOUS_PAUSE_GRACE_MS) {
            logger.d("[DEBUG-ATCA] pause enforce fired reason=$reason ${debugState()}")
            if (playbackActive == false && scheduler.nowMs() >= trackSkipSuppressionUntilMs) {
                applyModeForPlayback(isPlaying = false, reason = "${reason}_delay", force = false)
            } else {
                logger.d("[DEBUG-ATCA] pause enforce skipped reason=$reason ${debugState()}")
            }
        }
    }

    private fun schedulePlayEnforce(reason: String) {
        scheduler.cancel(PLAY_TOKEN)
        logger.d("[DEBUG-ATCA] schedule play enforce reason=$reason delay=$PLAY_ENFORCE_DELAY_MS ${debugState()}")
        scheduler.postDelayed(PLAY_TOKEN, PLAY_ENFORCE_DELAY_MS) {
            logger.d("[DEBUG-ATCA] play enforce fired reason=$reason ${debugState()}")
            if (playbackActive == true) {
                applyModeForPlayback(isPlaying = true, reason = "${reason}_delay", force = false)
            } else {
                logger.d("[DEBUG-ATCA] play enforce skipped reason=$reason ${debugState()}")
            }
        }
    }

    private fun resolvePreferredMode(): Int? {
        if (isListeningModeAvailable(preferredMode)) return preferredMode

        return listOf(
            MODE_NOISE_CANCELLATION,
            MODE_ADAPTIVE,
            MODE_TRANSPARENCY,
            MODE_OFF
        ).firstOrNull(isListeningModeAvailable)
    }

    private fun resolvePausedMode(): Int? {
        return listOf(
            MODE_TRANSPARENCY,
            MODE_NOISE_CANCELLATION,
            MODE_ADAPTIVE,
            MODE_OFF
        ).firstOrNull(isListeningModeAvailable)
    }

    private fun canLearnMode(mode: Int): Boolean {
        if (!enabled || !learnFromManualChanges) return false
        if (playbackActive != true || conversationalAwarenessActive) return false
        if (!isListeningModeAvailable(mode)) return false

        val now = scheduler.nowMs()
        if (now < transportBaselineUntilMs) return false
        if (now < trackSkipSuppressionUntilMs) return false

        val playingSince = lastPlayingBecameTrueAtMs ?: return false
        return now - playingSince >= LEARN_STABLE_PLAYBACK_MS
    }

    private fun learnPreferredMode(mode: Int) {
        if (mode == preferredMode) return

        preferredMode = mode
        settings.setPreferredMode(mode)
        logger.d("Learned preferred listening mode: $mode")
    }

    private fun cancelPlaybackTimers() {
        scheduler.cancel(PAUSE_TOKEN)
        scheduler.cancel(PLAY_TOKEN)
    }

    private fun debugState(): String {
        val now = scheduler.nowMs()
        return "state{enabled=$enabled learn=$learnFromManualChanges preferred=$preferredMode current=$currentMode " +
            "playing=$playbackActive ca=$conversationalAwarenessActive pendingAuto=$pendingAutomatedMode " +
            "playingSince=$lastPlayingBecameTrueAtMs expectedPauseUntil=$expectedAirPodsPauseUntilMs " +
            "expectedPlayUntil=$expectedAirPodsPlayUntilMs trackSkipUntil=$trackSkipSuppressionUntilMs " +
            "transportUntil=$transportBaselineUntilMs now=$now}"
    }

    companion object {
        internal const val TAG = "AutoTransparency"
        internal const val AMBIGUOUS_PAUSE_GRACE_MS = 500L
        internal const val PLAY_ENFORCE_DELAY_MS = 120L
        internal const val AIRPODS_INTENTIONAL_PAUSE_WINDOW_MS = 1_000L
        internal const val AIRPODS_INTENTIONAL_PLAY_WINDOW_MS = 1_000L
        internal const val AIRPODS_TRACK_SKIP_SUPPRESSION_MS = 1_500L
        internal const val TRANSPORT_BASELINE_WINDOW_MS = 3_000L
        internal const val LEARN_STABLE_PLAYBACK_MS = 500L

        private val PAUSE_TOKEN = Any()
        private val PLAY_TOKEN = Any()
        private val TRACK_SKIP_TOKEN = Any()
        private val TRANSPORT_READY_TOKEN = Any()

        const val KEY_ENABLED = "auto_transparency_enabled"
        const val KEY_PREFERRED_MODE = "auto_transparency_preferred_mode"
        const val KEY_LEARN_FROM_MANUAL_CHANGES = "auto_transparency_learn_from_manual_changes"
        const val KEY_PREFERRED_MODE_INITIALIZED = "auto_transparency_preferred_mode_initialized"

        val SETTINGS_KEYS = setOf(
            KEY_ENABLED,
            KEY_PREFERRED_MODE,
            KEY_LEARN_FROM_MANUAL_CHANGES
        )

        val MODE_OFF = NoiseControlMode.OFF.ordinal + 1
        val MODE_NOISE_CANCELLATION = NoiseControlMode.NOISE_CANCELLATION.ordinal + 1
        val MODE_TRANSPARENCY = NoiseControlMode.TRANSPARENCY.ordinal + 1
        val MODE_ADAPTIVE = NoiseControlMode.ADAPTIVE.ordinal + 1

        fun isValidMode(mode: Int): Boolean {
            return mode in MODE_OFF..MODE_ADAPTIVE
        }
    }
}

internal interface AutoTransparencySettings {
    val enabled: Boolean
    val preferredMode: Int
    val learnFromManualChanges: Boolean
    val preferredModeInitialized: Boolean
    fun setPreferredMode(mode: Int)
}

private class SharedPreferencesAutoTransparencySettings(
    private val sharedPreferences: SharedPreferences
) : AutoTransparencySettings {
    override val enabled: Boolean
        get() = sharedPreferences.getBoolean(AutoTransparencyController.KEY_ENABLED, false)
    override val preferredMode: Int
        get() = sharedPreferences.getInt(
            AutoTransparencyController.KEY_PREFERRED_MODE,
            AutoTransparencyController.MODE_NOISE_CANCELLATION
        )
    override val learnFromManualChanges: Boolean
        get() = sharedPreferences.getBoolean(
            AutoTransparencyController.KEY_LEARN_FROM_MANUAL_CHANGES,
            false
        )
    override val preferredModeInitialized: Boolean
        get() = sharedPreferences.getBoolean(
            AutoTransparencyController.KEY_PREFERRED_MODE_INITIALIZED,
            false
        )

    override fun setPreferredMode(mode: Int) {
        sharedPreferences.edit {
            putInt(AutoTransparencyController.KEY_PREFERRED_MODE, mode)
            putBoolean(AutoTransparencyController.KEY_PREFERRED_MODE_INITIALIZED, true)
        }
    }
}

internal interface AutoTransparencyScheduler {
    fun nowMs(): Long
    fun postDelayed(token: Any, delayMs: Long, block: () -> Unit)
    fun cancel(token: Any)
}

private class HandlerAutoTransparencyScheduler : AutoTransparencyScheduler {
    private val handler = Handler(Looper.getMainLooper())
    private val callbacks = mutableMapOf<Any, Runnable>()

    override fun nowMs(): Long = SystemClock.uptimeMillis()

    override fun postDelayed(token: Any, delayMs: Long, block: () -> Unit) {
        cancel(token)
        val runnable = Runnable {
            callbacks.remove(token)
            block()
        }
        callbacks[token] = runnable
        handler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    }

    override fun cancel(token: Any) {
        callbacks.remove(token)?.let(handler::removeCallbacks)
    }
}

internal interface AutoTransparencyLogger {
    fun d(message: String)
    fun w(message: String)
}

private object AndroidAutoTransparencyLogger : AutoTransparencyLogger {
    override fun d(message: String) {
        Log.d(AutoTransparencyController.TAG, message)
    }

    override fun w(message: String) {
        Log.w(AutoTransparencyController.TAG, message)
    }
}
