package de.oabos.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

@Composable
internal fun CccScreen(
    ccc: CccLibrary, conferenceState: LazyGridState, onOpen: (Conference) -> Unit, onBack: () -> Unit,
    talkList: @Composable (List<Video>) -> Unit,
) {
    LaunchedEffect(ccc) { ccc.enter() }
    val conference = ccc.conference
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (conference == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(!ccc.allEvents, { ccc.showAllEvents(false) }, "Congress")
                ChoiceChip(ccc.allEvents, { ccc.showAllEvents(true) }, "All events")
            }
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            ToolButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(conference.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (ccc.issue.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ccc.issue, Modifier.weight(1f), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                ActionButton(onClick = ccc::refresh) { Text("Try again") }
            }
        }
        Spacer(Modifier.height(10.dp))
        val empty = if (conference == null) ccc.shownConferences.isEmpty() else ccc.talks.isEmpty()
        when {
            empty && ccc.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingPulse(MaterialTheme.colorScheme.primary)
            }
            empty && ccc.issue.isNotBlank() -> Unit
            conference != null -> talkList(ccc.talks)
            else -> LazyVerticalGrid(
                GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), conferenceState,
                contentPadding = PaddingValues(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(ccc.shownConferences, key = Conference::acronym) { item ->
                    Surface(Modifier.fillMaxWidth().oabosClickable { onOpen(item) }, shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer) { ConferenceContent(item) }
                }
            }
        }
    }
}

@Composable
private fun ConferenceContent(conference: Conference) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Some logos are black, others white; both are readable on this grey.
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(
            if (conference.logo.isBlank()) Color.Transparent else Color(0xFF85888C), RoundedCornerShape(8.dp),
        ).padding(8.dp), contentAlignment = Alignment.Center) {
            if (conference.logo.isBlank()) {
                Text(conference.acronym, style = MaterialTheme.typography.titleLarge, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else AsyncImage(conference.logo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
        Text(conference.title, style = MaterialTheme.typography.titleMedium, minLines = 2, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
    }
}

/** Shown instead of the video until the address of a talk's recording is known. */
@Composable
internal fun BoxScope.TalkLoading(issue: String) {
    if (issue.isBlank()) CircularProgressIndicator(Modifier.align(Alignment.Center))
    else Text(issue, Modifier.align(Alignment.Center).padding(16.dp), color = Color.White)
}

@Composable
internal fun TalkTags(video: Video, modifier: Modifier = Modifier, maxLines: Int = 1) {
    val tags = video.talk?.tags.orEmpty()
    if (tags.isNotEmpty()) Text(tags.joinToString(" · "), modifier, style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun TvCcc(
    app: AppController, grid: TvGridState, conferenceState: LazyGridState, lastConference: String?,
    onOpen: (Conference) -> Unit, onBack: () -> Unit,
) {
    val ccc = app.ccc
    LaunchedEffect(ccc) { ccc.enter() }
    val conference = ccc.conference
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (conference == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvButton("Congress", selected = !ccc.allEvents) { ccc.showAllEvents(false) }
            TvButton("All events", selected = ccc.allEvents) { ccc.showAllEvents(true) }
        } else Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            val back = remember { FocusRequester() }
            // The card that opened the conference is gone; the first talk takes the focus once the list is there.
            LaunchedEffect(conference.acronym) { if (ccc.talks.isEmpty()) back.requestFocus() }
            TvButton("All conferences", modifier = Modifier.focusRequester(back), onClick = onBack)
            Text(conference.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (conference == null) TvConferences(ccc.shownConferences, conferenceState, lastConference, onOpen)
        else TvVideoGrid(ccc.talks, app, grid, onVideo = { app.playFrom(it, ccc.talks) })
    }
}

@Composable
private fun TvConferences(
    conferences: List<Conference>, state: LazyGridState, last: String?, onOpen: (Conference) -> Unit,
) {
    var restoring by remember { mutableStateOf(last != null) }
    val target = if (restoring) conferences.indexOfFirst { it.acronym == last } else -1
    LaunchedEffect(target) {
        if (target >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == target }) state.scrollToItem(target)
    }
    LazyVerticalGrid(
        GridCells.Adaptive(200.dp), Modifier.fillMaxWidth(), state, contentPadding = PaddingValues(4.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(conferences, key = { _, item -> item.acronym }) { index, item ->
            val focus = remember { FocusRequester() }
            if (index == target) LaunchedEffect(focus) {
                focus.requestFocus()
                restoring = false
            }
            var focused by remember { mutableStateOf(false) }
            val colors = MaterialTheme.colorScheme
            Surface(
                onClick = { onOpen(item) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { focused = it.isFocused },
                shape = RoundedCornerShape(14.dp),
                color = if (focused) colors.primaryContainer else colors.surfaceContainer,
                border = BorderStroke(3.dp, if (focused) colors.primary else Color.Transparent),
            ) { ConferenceContent(item) }
        }
    }
}

@Composable
internal fun TvTalkDetails(video: Video, views: Long?, description: String, close: () -> Unit) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Dialog(onDismissRequest = close) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 440.dp).focusRequester(focus)
                    .onPreviewKeyEvent { event ->
                        val step = when (event.key) {
                            Key.DirectionDown -> 160f
                            Key.DirectionUp -> -160f
                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                if (event.type == KeyEventType.KeyUp) close()
                                return@onPreviewKeyEvent true
                            }
                            else -> return@onPreviewKeyEvent false
                        }
                        if (event.type == KeyEventType.KeyDown) scope.launch { scroll.animateScrollBy(step) }
                        true
                    }.focusable().semantics { contentDescription = "Description" }
                    .verticalScroll(scroll).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(video.title, style = MaterialTheme.typography.titleLarge)
                VideoByline(video, views, style = MaterialTheme.typography.bodyMedium)
                TalkTags(video, maxLines = 3)
                if (description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
