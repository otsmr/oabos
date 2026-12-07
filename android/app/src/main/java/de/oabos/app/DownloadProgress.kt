package de.oabos.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.json.JSONObject

internal class DownloadSlots(initialLimit: Int) {
    private data class Slots(val limit: Int, val active: Int = 0)
    private val state = MutableStateFlow(Slots(initialLimit))

    fun setLimit(limit: Int) {
        state.update { it.copy(limit = limit) }
    }

    suspend fun <T> use(block: suspend () -> T): T {
        while (true) {
            val available = state.first { it.active < it.limit }
            if (state.compareAndSet(available, available.copy(active = available.active + 1))) break
        }
        try {
            return block()
        } finally {
            state.update { it.copy(active = it.active - 1) }
        }
    }
}

enum class TransferStage(val label: String) {
    PREPARING("Preparing download"), MEDIA("Downloading"), VIDEO("Downloading video"),
    AUDIO("Downloading audio"), FINISHING("Finalizing"),
}

data class TransferProgress(
    val stage: TransferStage,
    val bytes: Long = 0,
    val total: Long = 0,
    val speed: Long = 0,
    val eta: Long = -1,
) {
    val percent: Int? get() = if (total > 0) (100.0 * bytes / total).toInt().coerceIn(0, 100) else null

    fun json() = JSONObject().put("stage", stage.name).put("bytes", bytes).put("total", total)
        .put("speed", speed).put("eta", eta)

    companion object {
        const val TEMPLATE =
            "download:OABOS_TRANSFER|%(progress.downloaded_bytes)s|%(progress.total_bytes,progress.total_bytes_estimate)s|" +
                "%(progress.speed)s|%(progress.eta)s|%(info.vcodec)s|%(info.acodec)s"
        const val POSTPROCESS_TEMPLATE = "postprocess:OABOS_FINALIZING|%(progress.status)s"

        fun read(value: JSONObject) = TransferProgress(
            TransferStage.valueOf(value.getString("stage")), value.optLong("bytes"), value.optLong("total"),
            value.optLong("speed"), value.optLong("eta", -1),
        )

        fun parse(line: String): TransferProgress? {
            if (line.startsWith("OABOS_FINALIZING|")) return TransferProgress(TransferStage.FINISHING)
            if (!line.startsWith("OABOS_TRANSFER|")) return null
            val fields = line.split('|')
            if (fields.size != 7) return null
            val stage = when {
                fields[5] == "none" -> TransferStage.AUDIO
                fields[6] == "none" -> TransferStage.VIDEO
                else -> TransferStage.MEDIA
            }
            fun number(index: Int, fallback: Long = 0) = fields[index].toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0 }?.toLong() ?: fallback
            return TransferProgress(stage, number(1), number(2), number(3), number(4, -1))
        }
    }
}
