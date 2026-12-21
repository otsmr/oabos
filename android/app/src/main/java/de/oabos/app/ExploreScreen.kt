package de.oabos.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

// Keep this effect at the tab level so returning from playback preserves loaded pages.
@Composable
internal fun RefreshExploreOnEntry(app: AppController) {
    LaunchedEffect(app.account?.key) {
        snapshotFlow { app.busy }.first { !it }
        if (!app.expired) app.explore()
    }
}

@Composable
internal fun Explore(
    app: AppController,
    profile: JSONObject?,
    channel: Channel?,
    canEdit: Boolean,
    onProfile: (Int) -> Unit,
    onChannel: (Channel) -> Unit,
    onBack: () -> Unit,
    showProfiles: Boolean,
    onShowProfiles: (Boolean) -> Unit,
    television: Boolean = false,
    videoList: @Composable (videos: List<Video>, feed: Boolean) -> Unit,
) {
    val server = app.account?.server.orEmpty()
    val subscribed = app.feed?.channels.orEmpty().map(Channel::youtubeId).toSet()
    if (profile == null && channel == null) {
        Row(
            Modifier.padding(horizontal = if (television) 0.dp else 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (television) {
                TvButton("Videos", selected = !showProfiles) { onShowProfiles(false) }
                TvButton("Profiles", selected = showProfiles) { onShowProfiles(true) }
            } else {
                ChoiceChip(!showProfiles, { onShowProfiles(false) }, "Videos")
                ChoiceChip(showProfiles, { onShowProfiles(true) }, "Profiles")
            }
        }
        if (!showProfiles) {
            val videos = app.exploreFeed.filterNot { it.youtubeId in subscribed || app.isWatched(it) }
            Column(Modifier.fillMaxSize().padding(horizontal = if (television) 0.dp else 16.dp)) {
                if (!television) Spacer(Modifier.height(10.dp))
                if (television && videos.isEmpty() && !app.busy) Text("No videos to discover yet.")
                videoList(videos, true)
            }
            return
        }
    }
    AnimatedContent(
        targetState = profile to channel,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(130)) },
        label = "Explore level",
    ) { (shownProfile, shownChannel) ->
        when {
            shownProfile == null && shownChannel == null -> ExploreProfiles(app.profiles, server, subscribed,
                app.busy, app.profiles != null, onProfile)
            shownChannel != null -> Column(
                Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ExploreHeading(shownChannel.name, shownChannel.avatar, server, onBack) {
                    SubscribeButton(shownChannel, shownChannel.youtubeId in subscribed, canEdit, app::subscribe)
                }
                videoList(app.exploreVideos.filterNot(app::isWatched), false)
            }
            shownProfile != null -> ExploreChannels(shownProfile, server, subscribed, canEdit, onBack, onChannel, app::subscribe)
        }
    }
}

@Composable
private fun ExploreProfiles(
    profiles: JSONArray?, server: String, subscribed: Set<String>, busy: Boolean, loaded: Boolean,
    onProfile: (Int) -> Unit,
) {
    val entries = (0 until (profiles?.length() ?: 0)).mapNotNull { index ->
        profiles?.optJSONObject(index)?.let { index to it }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(280.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Public subscriptions", Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.headlineSmall)
        }
        if (entries.isEmpty() && !busy) item(span = { GridItemSpan(maxLineSpan) }) {
            EmptyState(R.drawable.ic_explore, if (loaded) "No public profiles" else "Connect to load public subscriptions")
        }
        items(entries, key = { it.first }) { (index, profile) ->
            val channels = profile.optJSONArray("channels").objects().map(Channel::read)
            val shared = channels.count { it.youtubeId in subscribed }
            val channelCount = if (channels.size == 1) "1 channel" else "${channels.size} channels"
            ExploreCard(Modifier.animateItem().oabosClickable { onProfile(index) }) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ChannelPicture(profile.text("name"), profile.text("avatar"), server, 48.dp)
                        Column(Modifier.weight(1f)) {
                            Text(profile.text("name"), style = MaterialTheme.typography.titleLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (shared > 0) "$channelCount · $shared shared" else channelCount,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (channels.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        channels.take(6).forEach { channel ->
                            ChannelPicture(channel.name, channel.avatar, server, 32.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExploreChannels(
    profile: JSONObject, server: String, subscribed: Set<String>, canEdit: Boolean,
    onBack: () -> Unit, open: (Channel) -> Unit, subscribe: (String) -> Unit,
) {
    val grouped = publicChannelGroups(profile)
    LazyVerticalGrid(
        columns = GridCells.Adaptive(270.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            ExploreHeading(profile.text("name"), profile.text("avatar"), server, onBack)
        }
        grouped.filter { it.second.isNotEmpty() }.forEach { (name, entries) ->
            if (name.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
                Text(name, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
            }
            items(entries.sortedBy { it.name.lowercase() }) { channel ->
                ExploreCard(Modifier.animateItem()) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f).oabosClickable(enabled = channel.youtubeId.isNotBlank()) { open(channel) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ChannelPicture(channel.name, channel.avatar, server, 42.dp)
                            Text(channel.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        SubscribeButton(channel, channel.youtubeId in subscribed, canEdit, subscribe)
                    }
                }
            }
        }
    }
}

internal fun publicChannelGroups(profile: JSONObject): List<Pair<String, List<Channel>>> {
    val channels = profile.optJSONArray("channels").objects().map(Channel::read)
    val groups = profile.optJSONArray("groups").objects().map { group ->
        val members = group.optJSONArray("channels").strings().toSet()
        group.text("name") to channels.filter { it.youtubeId in members || it.id in members }
    }
    val assigned = groups.flatMap { it.second }.toSet()
    return groups + ((if (groups.isEmpty()) "" else "Ungrouped") to channels.filterNot { it in assigned })
}

@Composable
private fun ExploreHeading(
    name: String, avatar: String, server: String, back: () -> Unit, actions: @Composable () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ToolButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        ChannelPicture(name, avatar, server, 46.dp)
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
internal fun ChannelPicture(name: String, avatar: String, server: String, size: Dp) {
    val url = avatar.takeIf { it.isNotBlank() }
        ?.let { server.toHttpUrlOrNull()?.resolve(it) ?: it.toHttpUrlOrNull() }
        ?.takeIf { it.isHttps }
    Surface(Modifier.size(size).clip(CircleShape), color = MaterialTheme.colorScheme.surfaceVariant) {
        Box(contentAlignment = Alignment.Center) {
            Text(name.trim().take(1).uppercase(), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (url != null) AsyncImage(url.toString(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
private fun SubscribeButton(channel: Channel, subscribed: Boolean, canEdit: Boolean, subscribe: (String) -> Unit) {
    ActionButton(enabled = canEdit && !subscribed && channel.youtubeId.isNotBlank(), onClick = {
        subscribe("https://www.youtube.com/channel/${channel.youtubeId}")
    }) { Text(if (subscribed) "Subscribed" else "Subscribe") }
}

@Composable
private fun ExploreCard(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface), content = content)
}
