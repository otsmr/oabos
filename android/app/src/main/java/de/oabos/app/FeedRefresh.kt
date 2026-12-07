package de.oabos.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal enum class ChannelRefreshState(val label: String) {
    WAITING("Waiting"), UPDATING("Updating"), UPDATED("Updated"), FAILED("Could not update"),
}

internal data class ChannelRefresh(val channel: Channel, val state: ChannelRefreshState = ChannelRefreshState.WAITING)

internal data class FeedRefresh(
    val channels: List<ChannelRefresh> = emptyList(),
    val newVideos: Int = 0,
    val running: Boolean = true,
) {
    val updated get() = channels.count { it.state == ChannelRefreshState.UPDATED }
    val failed get() = channels.count { it.state == ChannelRefreshState.FAILED }

    fun update(id: String, state: ChannelRefreshState, added: Int = 0) = copy(
        channels = channels.map { if (it.channel.id == id) it.copy(state = state) else it },
        newVideos = newVideos + added,
    )
}

internal class FeedSession {
    private val knownIds = mutableSetOf<String>()

    fun observe(videos: List<Video>, highlight: Boolean): Set<String> = buildSet {
        for (video in videos) if (knownIds.add(video.id) && highlight) add(video.id)
    }
}

@Composable
internal fun FeedRefreshBanner(
    refresh: FeedRefresh, server: String, showDetails: Boolean, setShowDetails: (Boolean) -> Unit,
    dismiss: () -> Unit, modifier: Modifier = Modifier,
) {
    val total = refresh.channels.size
    val updated = refresh.updated
    val failed = refresh.failed
    val title = when {
        refresh.running && total == 0 -> "Checking feed…"
        refresh.running -> "Updating feeds · ${updated + failed}/$total checked"
        total == 0 -> "Feed refreshed"
        else -> "$updated of $total feeds updated"
    }
    val summary = listOfNotNull(
        "$updated updated".takeIf { refresh.running && total > 0 },
        "$failed failed".takeIf { failed > 0 },
        (if (refresh.newVideos == 1) "1 new video" else "${refresh.newVideos} new videos").takeIf { refresh.newVideos > 0 },
    ).joinToString(" · ")
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 3.dp) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(title, style = MaterialTheme.typography.labelLarge)
                    if (summary.isNotEmpty()) Text(summary, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium)
                }
                if (total > 0) ActionButton(onClick = { setShowDetails(true) }) { Text("Details") }
                if (!refresh.running) ToolButton(onClick = dismiss) { Icon(Icons.Default.Close, "Dismiss feed update") }
            }
            if (refresh.running) {
                val bar = Modifier.fillMaxWidth().padding(top = 3.dp, end = 8.dp)
                if (total == 0) LinearProgressIndicator(bar)
                else LinearProgressIndicator(progress = { (updated + failed).toFloat() / total }, modifier = bar)
            }
        }
    }
    if (showDetails) AlertDialog(
        onDismissRequest = { setShowDetails(false) },
        title = { Text("Feed updates") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item { Text(title, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.titleSmall) }
                items(refresh.channels, key = { it.channel.id }) { (channel, state) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ChannelPicture(channel.name, channel.avatar, server, 34.dp)
                        Column {
                            Text(channel.name, style = MaterialTheme.typography.bodyMedium)
                            Text(state.label, style = MaterialTheme.typography.bodySmall,
                                color = if (state == ChannelRefreshState.FAILED) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { ActionButton(onClick = { setShowDetails(false) }) { Text("Close") } },
    )
}
