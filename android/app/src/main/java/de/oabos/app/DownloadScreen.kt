package de.oabos.app

import android.content.ClipboardManager
import android.net.ConnectivityManager
import android.text.format.Formatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.request.CachePolicy
import coil.request.ImageRequest

private enum class DownloadFilter(val label: String) {
    ALL("All"), QUEUED("Queued"), DOWNLOADED("Downloaded"),
}

@Composable
internal fun DownloadScreen(app: AppController, account: Account, canEdit: Boolean, downloadLink: (Video) -> Unit) {
    val context = LocalContext.current
    val connectivity = remember(context) { context.getSystemService(ConnectivityManager::class.java) }
    val activeWifi by remember(connectivity) { connectivity.wifiChanges() }
        .collectAsStateWithLifecycle(initialValue = connectivity.activeWifi())
    var filter by rememberSaveable { mutableStateOf(DownloadFilter.ALL) }
    var removing by remember { mutableStateOf<Download?>(null) }
    var addingLink by rememberSaveable { mutableStateOf(false) }
    val queued = app.items.count { it.state == DownloadState.QUEUED }
    val running = app.items.count { it.state == DownloadState.RUNNING }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        PrimaryButton(onClick = { addingLink = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Add YouTube link")
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DownloadFilter.entries.forEach { choice ->
                ChoiceChip(filter == choice, { filter = choice }, choice.label)
            }
        }
        if (queued + running > 0 && filter != DownloadFilter.DOWNLOADED) {
            Text(
                listOfNotNull(
                    "$running active".takeIf { running > 0 },
                    "$queued queued".takeIf { queued > 0 },
                ).joinToString(" · "),
                Modifier.padding(start = 4.dp, bottom = 10.dp),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedContent(
            targetState = filter, modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(120)) }, label = "Download filter",
        ) { selected ->
            val items = app.items.filter {
                when (selected) {
                    DownloadFilter.ALL -> true
                    DownloadFilter.QUEUED -> it.state.active
                    DownloadFilter.DOWNLOADED -> app.downloads.media(account.key, it) != null
                }
            }
            LazyVerticalGrid(
                GridCells.Adaptive(278.dp), Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(24.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                if (items.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(R.drawable.ic_download, when (selected) {
                        DownloadFilter.QUEUED -> "Nothing queued"
                        else -> "No downloads"
                    })
                }
                items(items, key = Download::id) { item ->
                    val ready = app.downloads.media(account.key, item) != null
                    val preview = app.downloads.preview(account.key, item)
                    val thumbnail = remember(preview, item.video.thumbnail, activeWifi != null) {
                        ImageRequest.Builder(context).data(preview ?: item.video.thumbnail)
                            .networkCachePolicy(if (activeWifi == null) CachePolicy.DISABLED else CachePolicy.ENABLED)
                            .build()
                    }
                    DownloadCard(
                        item, ready, activeWifi != null, thumbnail, app, canEdit,
                        play = { app.playDownloaded(item) }, remove = { removing = item },
                        modifier = Modifier.animateItem(fadeInSpec = tween(220), fadeOutSpec = tween(150)),
                    )
                }
            }
        }
    }
    if (addingLink) YouTubeLinkDialog(app.downloadQuality, { addingLink = false }) { video ->
        downloadLink(video)
        addingLink = false
        if (filter == DownloadFilter.DOWNLOADED) filter = DownloadFilter.ALL
    }
    removing?.let { item ->
        val active = item.state.active
        val action = if (active) "Cancel download" else "Remove"
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(if (active) "Cancel download?" else "Remove download?") },
            text = { Text(item.video.title) },
            confirmButton = {
                ActionButton(onClick = {
                    if (active) app.cancelDownload(item) else app.removeDownload(item)
                    removing = null
                }) { Text(action) }
            },
            dismissButton = { ActionButton(onClick = { removing = null }) { Text("Keep") } },
        )
    }
}

@Composable
private fun YouTubeLinkDialog(quality: Quality, dismiss: () -> Unit, download: (Video) -> Unit) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    var link by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Add YouTube link") },
        text = {
            Column {
                OutlinedTextField(link, { link = it; invalid = false }, Modifier.fillMaxWidth(),
                    label = { Text("YouTube video URL") }, singleLine = true, isError = invalid,
                    supportingText = if (invalid) { { Text("Enter a link to a YouTube video.") } } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                ActionButton(onClick = {
                    val clip = clipboard.primaryClip
                    if (clip != null && clip.itemCount > 0) {
                        link = clip.getItemAt(0).coerceToText(context).toString()
                        invalid = false
                    }
                }) { Text("Paste link") }
                Text("${quality.label} · Wi-Fi only", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            ActionButton(enabled = link.isNotBlank(), onClick = {
                val video = videoFromYouTubeLink(link)
                if (video == null) invalid = true else download(video)
            }) { Text("Download") }
        },
        dismissButton = { ActionButton(onClick = dismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun ParallelDownloadsRow(value: Int, onChange: (Int) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text("Parallel downloads") },
        supportingContent = { Text(if (value == 1) "1 at a time" else "$value at a time") },
        leadingContent = { Icon(painterResource(R.drawable.ic_download), null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { ActionButton(onClick = { choosing = true }) { Text("Change") } },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Parallel downloads") },
            text = {
                Column {
                    parallelDownloadRange.forEach { limit ->
                        Row(
                            Modifier.fillMaxWidth().oabosClickable {
                                onChange(limit)
                                choosing = false
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = limit == value, onClick = null, modifier = Modifier.padding(12.dp))
                            Text(if (limit == 1) "1 download at a time" else "$limit downloads at a time")
                        }
                    }
                }
            },
            confirmButton = { ActionButton(onClick = { choosing = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun DownloadCard(
    item: Download, ready: Boolean, onWifi: Boolean, thumbnail: ImageRequest, app: AppController, canEdit: Boolean,
    play: () -> Unit, remove: () -> Unit, modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val video = item.video
    val status = when (item.state) {
        DownloadState.QUEUED -> when {
            !onWifi -> "Waiting for Wi-Fi"
            item.error.isNotBlank() -> "Retry scheduled"
            else -> "Queued"
        }
        DownloadState.RUNNING -> ""
        DownloadState.READY -> if (ready) "Ready offline" else "File missing"
        DownloadState.FAILED -> "Scheduling failed"
        DownloadState.CANCELED -> "Canceled"
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        VideoArtwork(video, app, thumbnail, app.history[video.storageId]?.local?.fraction ?: 0f,
            "Play ${video.title}".takeIf { ready }, play.takeIf { ready }) {
            VideoQuickActions(video, app, canEdit)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).oabosClickable(enabled = ready, onClick = play).padding(vertical = 3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium)
                VideoByline(video)
                TalkTags(video)
            }
            ActionButton(onClick = remove) { Text(if (item.state.active) "Cancel" else "Remove") }
        }
        Text(listOf(item.quality.label, status).filter(String::isNotBlank).joinToString(" · "),
            style = MaterialTheme.typography.labelMedium,
            color = if (ready) scheme.primary else scheme.onSurfaceVariant)
        if (item.state == DownloadState.RUNNING) {
            TransferDetails(item, Modifier.fillMaxWidth())
        }
        if (item.error.isNotEmpty()) {
            Text(item.error, style = MaterialTheme.typography.bodySmall, color = scheme.error)
        }
        if (!ready) ActionButton(onClick = { app.retryDownload(item) }) { Text("Retry now") }
    }
}

@Composable
private fun TransferDetails(item: Download, modifier: Modifier = Modifier) {
    val transfer = item.transfer
    val percent = transfer?.percent ?: item.progress.takeIf { transfer == null && it > 0 }
    val context = LocalContext.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(transfer?.stage?.label ?: "Downloading", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            if (percent != null) Text("$percent%", style = MaterialTheme.typography.labelMedium)
        }
        if (percent != null) {
            val progress by animateFloatAsState(percent / 100f, spring(), label = "Download progress")
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (transfer != null) {
            val details = buildList {
                if (transfer.total > 0) {
                    add("${Formatter.formatShortFileSize(context, transfer.bytes)} / ${Formatter.formatShortFileSize(context, transfer.total)}")
                } else if (transfer.bytes > 0) add(Formatter.formatShortFileSize(context, transfer.bytes))
                if (transfer.speed > 0) add("${Formatter.formatShortFileSize(context, transfer.speed)}/s")
                if (transfer.eta > 0) {
                    val remaining = if (transfer.eta < 60) "${transfer.eta}s"
                        else "${(transfer.eta + 59) / 60} min"
                    add("$remaining left")
                }
            }
            if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
