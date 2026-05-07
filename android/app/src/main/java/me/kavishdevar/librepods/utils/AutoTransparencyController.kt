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

class AutoTransparencyController(
    private val sharedPreferences: SharedPreferences,
    private val sendListeningMode: (Int) -> Boolean,
    private val isListeningModeAvailable: (Int) -> Boolean
) {
    private val handler = Handler(Looper.getMainLooper())
    private var enabled = false
    private var learnFromManualChanges = false
    private var preferredMode = MODE_NOISE_CANCELLATION
    private var currentMode: Int? = null
    private var playbackActive: Boolean? = null
    private var conversationalAwarenessActive = false
    private var pendingAutomatedMode: Int? = null
    private var ignoreNextModeForLearning = false
    private var lastTransitionAtMs: Long = 0L
    private var lastPlayingBecameTrueAtMs: Long? = null

    private val pauseRunnable = Runnable {
        applyModeForPlayback(isPlaying = false, reason = "pause_delay")
    }
    private val playRunnable = Runnable {
        applyModeForPlayback(isPlaying = true, reason = "play_delay")
    }

    init {
        loadSettings()
    }

    fun onSettingsChanged(key: String) {
        if (key !in SETTINGS_KEYS) return

        val wasEnabled = enabled
        loadSettings()

        if (!wasEnabled && enabled) {
            initializePreferredModeFromCurrentModeIfNeeded()
            applyForCurrentPlayback(reason = "enabled", immediatePause = true)
        } else if (wasEnabled && !enabled) {
            handler.removeCallbacks(pauseRunnable)
            handler.removeCallbacks(playRunnable)
            pendingAutomatedMode = null
        } else if (enabled && key == KEY_PREFERRED_MODE) {
            applyForCurrentPlayback(reason = "preferred_changed", immediatePause = true)
        }
    }

    fun onPlaybackStateChanged(isPlaying: Boolean) {
        val previousPlaybackActive = playbackActive
        val now = SystemClock.uptimeMillis()
        playbackActive = isPlaying
        if (!enabled || conversationalAwarenessActive) return
        if (previousPlaybackActive == isPlaying) return

        if (now - lastTransitionAtMs < TRANSITION_DEBOUNCE_MS) {
            Log.d(TAG, "Playback transition debounced: $previousPlaybackActive -> $isPlaying")
            if (isPlaying) {
                lastPlayingBecameTrueAtMs = now
                handler.removeCallbacks(pauseRunnable)
                schedulePlayEnforce()
            } else {
                handler.removeCallbacks(playRunnable)
            }
            return
        }
        lastTransitionAtMs = now

        if (isPlaying) {
            lastPlayingBecameTrueAtMs = now
            handler.removeCallbacks(pauseRunnable)
            schedulePlayEnforce()
        } else {
            lastPlayingBecameTrueAtMs = null
            handler.removeCallbacks(playRunnable)
            handler.removeCallbacks(pauseRunnable)
            handler.postDelayed(pauseRunnable, PAUSE_GRACE_MS)
        }
    }

    fun onListeningModeChanged(mode: Int) {
        if (!isValidMode(mode)) return

        currentMode = mode
        if (ignoreNextModeForLearning) {
            ignoreNextModeForLearning = false
            return
        }

        if (pendingAutomatedMode == mode) {
            pendingAutomatedMode = null
            return
        }

        if (
            enabled &&
            learnFromManualChanges &&
            playbackActive == true &&
            !conversationalAwarenessActive
        ) {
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

        if (!enabled) return

        if (conversationalAwarenessActive) {
            handler.removeCallbacks(pauseRunnable)
            handler.removeCallbacks(playRunnable)
            return
        }

        if (wasActive) {
            applyForCurrentPlayback(reason = "conversational_awareness_finished", immediatePause = true)
        }
    }

    fun onControlChannelReady() {
        ignoreNextModeForLearning = true
        applyForCurrentPlayback(reason = "control_channel_ready", immediatePause = true)
    }

    fun shutdown() {
        handler.removeCallbacks(pauseRunnable)
        handler.removeCallbacks(playRunnable)
        pendingAutomatedMode = null
    }

    private fun loadSettings() {
        enabled = sharedPreferences.getBoolean(KEY_ENABLED, false)
        learnFromManualChanges = sharedPreferences.getBoolean(KEY_LEARN_FROM_MANUAL_CHANGES, false)
        preferredMode = sharedPreferences.getInt(KEY_PREFERRED_MODE, MODE_NOISE_CANCELLATION)
            .takeIf(::isValidMode)
            ?: MODE_NOISE_CANCELLATION
    }

    private fun initializePreferredModeFromCurrentModeIfNeeded() {
        if (sharedPreferences.getBoolean(KEY_PREFERRED_MODE_INITIALIZED, false)) return
        if (playbackActive != true) return

        currentMode?.takeIf(::isValidMode)?.let { mode ->
            preferredMode = mode
            sharedPreferences.edit {
                putInt(KEY_PREFERRED_MODE, mode)
                putBoolean(KEY_PREFERRED_MODE_INITIALIZED, true)
            }
            Log.d(TAG, "Initialized preferred mode from current mode: $mode")
        }
    }

    private fun applyForCurrentPlayback(reason: String, immediatePause: Boolean) {
        if (!enabled || conversationalAwarenessActive) return

        when (val isPlaying = playbackActive) {
            true -> applyModeForPlayback(isPlaying = true, reason = reason)
            false -> {
                handler.removeCallbacks(pauseRunnable)
                if (immediatePause) {
                    applyModeForPlayback(isPlaying = false, reason = reason)
                } else {
                    handler.postDelayed(pauseRunnable, PAUSE_GRACE_MS)
                }
            }
            null -> Unit
        }
    }

    private fun applyModeForPlayback(isPlaying: Boolean, reason: String) {
        if (!enabled || conversationalAwarenessActive) return
        if (isPlaying && !hasStablePlaybackForPreferredMode()) {
            Log.d(TAG, "Delaying preferred-mode enforcement until playback is stable: $reason")
            schedulePlayEnforce()
            return
        }

        val targetMode = if (isPlaying) {
            resolvePreferredMode()
        } else {
            resolvePausedMode()
        } ?: return

        if (currentMode == targetMode) return

        Log.d(TAG, "Applying listening mode $targetMode for $reason")
        if (sendListeningMode(targetMode)) {
            pendingAutomatedMode = targetMode
        } else {
            pendingAutomatedMode = null
            Log.w(TAG, "Failed to send listening mode $targetMode for $reason")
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

    private fun learnPreferredMode(mode: Int) {
        if (mode == preferredMode) return

        preferredMode = mode
        sharedPreferences.edit {
            putInt(KEY_PREFERRED_MODE, mode)
            putBoolean(KEY_PREFERRED_MODE_INITIALIZED, true)
        }
        Log.d(TAG, "Learned preferred listening mode: $mode")
    }

    private fun schedulePlayEnforce() {
        handler.removeCallbacks(playRunnable)
        handler.postDelayed(playRunnable, PLAY_ENFORCE_DELAY_MS)
    }

    private fun hasStablePlaybackForPreferredMode(): Boolean {
        val playingSince = lastPlayingBecameTrueAtMs ?: return true
        return SystemClock.uptimeMillis() - playingSince >= PLAY_ENFORCE_DELAY_MS
    }

    companion object {
        private const val TAG = "AutoTransparency"
        private const val PAUSE_GRACE_MS = 2_000L
        private const val PLAY_ENFORCE_DELAY_MS = 120L
        private const val TRANSITION_DEBOUNCE_MS = 200L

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
