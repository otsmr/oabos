package de.oabos.app

import android.media.MediaMetadataRetriever
import java.io.File
import kotlin.math.roundToLong

internal fun formatVideoDuration(seconds: Long): String {
    if (seconds <= 0) return ""
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    val rest = (seconds % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$rest" else "$minutes:$rest"
}

internal fun File.videoDurationSeconds(): Long? = runCatching {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(absolutePath)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            ?.takeIf { it > 0 }?.let { (it / 1000.0).roundToLong().coerceAtLeast(1) }
    } finally {
        retriever.release()
    }
}.getOrNull()
