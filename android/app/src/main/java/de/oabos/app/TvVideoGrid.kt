package de.oabos.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// Keep the scroll position and selection while the full-screen player replaces the browser.
internal class TvGridState(val scroll: LazyGridState, val selectedId: MutableState<String?>, val index: MutableIntState)

@Composable
internal fun rememberTvGridState() = TvGridState(
    rememberLazyGridState(),
    rememberSaveable { mutableStateOf<String?>(null) },
    rememberSaveable { mutableIntStateOf(0) },
)

@Composable
internal fun TvVideoGrid(
    videos: List<Video>, app: AppController, state: TvGridState, modifier: Modifier = Modifier,
    highlightNew: Boolean = false, onVideo: (Video) -> Unit, footer: (@Composable () -> Unit)? = null,
) {
    // Restore once on entry. Polling and pagination must never pull focus off the remote's selection.
    var entering by remember { mutableStateOf(true) }
    val target = if (entering && videos.isNotEmpty()) {
        videos.indexOfFirst { it.storageId == state.selectedId.value }.takeIf { it >= 0 }
            ?: state.index.intValue.coerceAtMost(videos.lastIndex)
    } else null
    LaunchedEffect(target) {
        if (target != null && state.scroll.layoutInfo.visibleItemsInfo.none { it.index == target }) {
            state.scroll.scrollToItem(target)
        }
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(240.dp), modifier = modifier.fillMaxWidth(), state = state.scroll,
        contentPadding = PaddingValues(4.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        itemsIndexed(videos, key = { _, video -> video.storageId }) { index, video ->
            val focus = remember { FocusRequester() }
            if (index == target) LaunchedEffect(focus) {
                focus.requestFocus()
                entering = false
            }
            TvVideoCard(video, app, highlightNew && video.id in app.newVideoIds, Modifier.focusRequester(focus)) {
                state.index.intValue = index
                onVideo(video)
            }
        }
        if (footer != null) item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { footer() }
        }
    }
}

@Composable
private fun TvVideoCard(
    video: Video, app: AppController, isNew: Boolean, modifier: Modifier, play: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = play,
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = "Play ${video.title}" },
        shape = RoundedCornerShape(14.dp),
        color = if (focused) colors.primaryContainer else colors.surfaceContainer,
        border = BorderStroke(3.dp, if (focused) colors.primary else Color.Transparent),
    ) {
        Column(Modifier.padding(3.dp)) {
            VideoArtwork(video, app, video.thumbnail, app.history[video.storageId]?.local?.fraction ?: 0f,
                actionDescription = null, play = null, isNew = isNew)
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(video.title, style = MaterialTheme.typography.titleMedium, minLines = 2, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                VideoByline(video, style = MaterialTheme.typography.bodyMedium,
                    color = if (focused) colors.onPrimaryContainer else colors.onSurfaceVariant)
                TalkTags(video)
            }
        }
    }
}
