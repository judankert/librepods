package me.kavishdevar.librepods.utils

import android.annotation.SuppressLint
import android.bluetooth.BluetoothHeadset
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import me.kavishdevar.librepods.BuildConfig
import me.kavishdevar.librepods.bluetooth.BluetoothConnectionManager

/** Passive debug-only observations. Never sets routes, policies, audio mode or SCO. */
class BluetoothDiagnosticMonitor(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false
    private var devicesRegistered = false
    private var modeRegistered = false
    private var communicationRegistered = false
    private val modeListener = AudioManager.OnModeChangedListener { snapshot("mode=$it") }
    private val communicationListener = AudioManager.OnCommunicationDeviceChangedListener {
        snapshot("communication-device=${it?.type}:${it?.id}")
    }
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(devices: Array<out AudioDeviceInfo>) {
            snapshot("audio-devices-added=${devices.map { it.type }}")
        }
        override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) {
            snapshot("audio-devices-removed=${devices.map { it.type }}")
        }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent ?: return
            snapshot("broadcast=${intent.action} state=${intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)} " +
                "previous=${intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_PREVIOUS_STATE, -1)} " +
                "headsetAudio=${intent.getIntExtra(BluetoothHeadset.EXTRA_STATE, -1)}")
        }
    }
    private fun observe(label: String, block: () -> Unit) {
        try { block() } catch (e: RuntimeException) {
            Log.w(TAG, "t=${SystemClock.elapsedRealtime()} observer-$label ${e.javaClass.simpleName}")
        }
    }
    fun start() {
        if (!BuildConfig.DEBUG) return
        Log.d(TAG, "t=${SystemClock.elapsedRealtime()} build=${BuildConfig.VERSION_NAME} monitor=passive")
        observe("mode-register") {
            audio.addOnModeChangedListener(context.mainExecutor, modeListener)
            modeRegistered = true
        }
        observe("communication-register") {
            audio.addOnCommunicationDeviceChangedListener(context.mainExecutor, communicationListener)
            communicationRegistered = true
        }
        observe("devices-register") {
            audio.registerAudioDeviceCallback(deviceCallback, handler)
            devicesRegistered = true
        }
        observe("receiver-register") {
            val filter = IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED).apply {
                addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED)
            }
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            receiverRegistered = true
        }
        snapshot("service-start")
    }
    @SuppressLint("MissingPermission")
    fun snapshot(reason: String) = observe("snapshot") {
        val aacp = BluetoothConnectionManager.aacpSocket
        val att = BluetoothConnectionManager.attSocket
        Log.d(TAG, "t=${SystemClock.elapsedRealtime()} reason=$reason mode=${audio.mode} " +
            "communication=${audio.communicationDevice?.let { "${it.type}:${it.id}" }} " +
            "sco=${audio.isBluetoothScoOn} music=${audio.isMusicActive} " +
            "aacp=${aacp?.let { System.identityHashCode(it) }}:${aacp?.isConnected} " +
            "att=${att?.let { System.identityHashCode(it) }}:${att?.isConnected}")
    }
    fun stop() {
        snapshot("service-stop")
        if (receiverRegistered) observe("receiver-remove") { context.unregisterReceiver(receiver) }
        if (devicesRegistered) observe("devices-remove") { audio.unregisterAudioDeviceCallback(deviceCallback) }
        if (modeRegistered) observe("mode-remove") { audio.removeOnModeChangedListener(modeListener) }
        if (communicationRegistered) observe("communication-remove") {
            audio.removeOnCommunicationDeviceChangedListener(communicationListener)
        }
        receiverRegistered = false
        devicesRegistered = false
        modeRegistered = false
        communicationRegistered = false
    }
    companion object { private const val TAG = "LP-DIAG-AUDIO" }
}
