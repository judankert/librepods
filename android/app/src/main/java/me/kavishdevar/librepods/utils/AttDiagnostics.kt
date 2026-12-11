package me.kavishdevar.librepods.utils

import android.util.EventLog
import android.util.Log
import me.kavishdevar.librepods.BuildConfig

/** Metadata only; the events buffer remains observable on OEMs that suppress main-buffer app logs. */
internal object AttDiagnostics {
    private const val EVENT_TAG = 0x4C5041

    fun record(tag: String, message: String, cause: Throwable? = null) {
        if (!BuildConfig.DEBUG) return
        if (cause == null) Log.d(tag, message) else Log.e(tag, message, cause)
        val detail = cause?.let { " cause=${it.javaClass.simpleName}:${it.message}" } ?: ""
        runCatching { EventLog.writeEvent(EVENT_TAG, "$tag $message$detail".take(1800)) }
    }
}
