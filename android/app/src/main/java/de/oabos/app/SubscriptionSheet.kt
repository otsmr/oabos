package de.oabos.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubscriptionSheet(app: AppController, server: String, selected: String, canEdit: Boolean,
    close: () -> Unit, navigate: (String) -> Unit,
) {
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Channel?>(null) }
    val feed = app.feed
    val channels = remember(feed?.channels) { feed?.channels.orEmpty().distinctBy(Channel::id).sortedBy { it.name.lowercase() } }
    ModalBottomSheet(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Subscriptions", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                PrimaryButton(onClick = { adding = true }, enabled = canEdit) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add channel")
                }
            }
            if (app.issue.isNotEmpty()) Text(app.issue, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            LazyColumn(Modifier.heightIn(max = 480.dp), contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item { SubscriptionFilter("All subscriptions", selected.isEmpty()) { navigate("") } }
                items(feed?.groups.orEmpty().distinctBy(ChannelGroup::id), key = { "group:${it.id}" }) { group ->
                    SubscriptionFilter(group.name, selected == "group:${group.id}") { navigate("group:${group.id}") }
                }
                if (channels.isNotEmpty()) item {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                }
                items(channels, key = { "channel:${it.id}" }) { channel ->
                    val active = selected == "channel:${channel.id}"
                    val scheme = MaterialTheme.colorScheme
                    Surface(Modifier.animateItem(), shape = RoundedCornerShape(12.dp),
                        color = if (active) scheme.primaryContainer else scheme.surfaceContainerLow) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).oabosClickable { navigate("channel:${channel.id}") }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                ChannelPicture(channel.name, channel.avatar, server, 42.dp)
                                Text(channel.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    color = if (active) scheme.onPrimaryContainer else scheme.onSurface)
                            }
                            ToolButton(onClick = { removing = channel }, enabled = canEdit) {
                                Icon(Icons.Default.Delete, "Remove ${channel.name}")
                            }
                        }
                    }
                }
            }
        }
    }
    if (adding) TextDialog("Add a channel", "YouTube channel or video URL", "", { adding = false }, submitLabel = "Add") {
        app.subscribe(it)
        adding = false
    }
    removing?.let { channel ->
        Confirm("Unsubscribe?", channel.name, "Unsubscribe", { removing = null }) {
            app.unsubscribe(channel)
            removing = null
        }
    }
}

@Composable
private fun SubscriptionFilter(name: String, selected: Boolean, navigate: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(12.dp), color = if (selected) scheme.primaryContainer else scheme.surface) {
        Text(name, Modifier.fillMaxWidth().oabosClickable(onClick = navigate).padding(horizontal = 12.dp, vertical = 11.dp),
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface)
    }
}
