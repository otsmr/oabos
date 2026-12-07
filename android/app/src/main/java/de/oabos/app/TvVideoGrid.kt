package de.oabos.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun TvVideoGrid(
    videos: List<Video>, app: AppController, canEdit: Boolean, modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(), highlightNew: Boolean = false,
    onVideo: (Video) -> Unit, onRemove: ((Video) -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(240.dp), modifier = modifier.fillMaxWidth(), state = state,
        contentPadding = PaddingValues(4.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        items(videos, key = Video::storageId) { video ->
            TvVideoCard(video, app, canEdit, highlightNew && video.id in app.newVideoIds,
                { onVideo(video) }, onRemove?.let { { it(video) } })
        }
        if (footer != null) item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { footer() }
        }
    }
}

@Composable
private fun TvVideoCard(
    video: Video, app: AppController, canEdit: Boolean, isNew: Boolean,
    play: () -> Unit, remove: (() -> Unit)?,
) {
    val download = app.downloadedVideo(video)
    val artwork = app.account?.key?.let { key -> download?.let { app.downloads.preview(key, it) } }
        ?: video.thumbnail
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().focusGroup()) {
        Surface(
            onClick = play,
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = "Play ${video.title}" },
            shape = RoundedCornerShape(14.dp),
            color = if (focused) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(3.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent),
        ) {
            Column(Modifier.padding(3.dp)) {
                VideoArtwork(video, app, artwork, app.history[video.storageId]?.local?.fraction ?: 0f,
                    actionDescription = null, play = null, isNew = isNew)
                Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(video.title, style = MaterialTheme.typography.titleMedium, minLines = 2, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    VideoByline(video)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!video.localOnly) {
                val favorite = app.feed?.favorites?.any { it.id == video.id } == true
                val queued = app.feed?.queue?.any { it.id == video.id } == true
                val onTv = app.feed?.tvQueue?.any { it.id == video.id } == true
                TvVideoAction(if (favorite) "Remove favorite" else "Add to favorites", canEdit, favorite, { app.favorite(video) }) {
                    Icon(Icons.Default.Favorite, null, Modifier.size(20.dp))
                }
                TvVideoAction(if (queued) "Remove from autoplay" else "Add to autoplay", canEdit, queued, { app.toggleQueue(video) }) {
                    Icon(painterResource(R.drawable.ic_library), null, Modifier.size(20.dp))
                }
                TvVideoAction(if (onTv) "Remove from TV watch list" else "Add to TV watch list", canEdit, onTv,
                    { if (remove != null) remove() else app.toggleTvQueue(video) }) {
                    Icon(painterResource(R.drawable.ic_tv), null, Modifier.size(20.dp))
                }
            }
            if (download == null) TvVideoAction("Download", canEdit, false, { app.queueDownloads(listOf(video)) {} }) {
                Icon(painterResource(R.drawable.ic_download), null, Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun TvVideoAction(
    label: String, enabled: Boolean, active: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    OutlinedIconButton(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.size(40.dp).onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label },
        border = BorderStroke(if (focused) 3.dp else 1.dp,
            if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        colors = IconButtonDefaults.outlinedIconButtonColors(
            containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
            contentColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        content = icon,
    )
}
