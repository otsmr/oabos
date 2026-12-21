package de.oabos.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs

/** Keep the remote's intended position until the asynchronous player catches up. */
internal class RemoteSeek {
    class Request(val seconds: Double) {
        var sentAt: Long? = null
    }

    var pending by mutableStateOf<Request?>(null)
        private set

    fun move(position: Double, delta: Double, duration: Double): Double {
        val limit = duration.takeIf { it > 0 } ?: Double.MAX_VALUE
        val next = ((pending?.seconds ?: position) + delta).coerceIn(0.0, limit)
        if (next != pending?.seconds) pending = Request(next)
        return next
    }

    fun accept(position: Double, duration: Double, now: Long): Boolean {
        val requested = pending ?: return true
        val sent = requested.sentAt ?: return false
        // Ignore stale samples, but recover if a live stream or an error prevents the seek.
        if (abs(position - minOf(requested.seconds, duration)) > 2 && now - sent < 5000) return false
        pending = null
        return true
    }
}
