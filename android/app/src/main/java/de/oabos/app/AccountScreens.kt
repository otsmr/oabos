package de.oabos.app

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.util.UUID

private enum class Edit { SUBSCRIBE, GROUP, REMOVE_GROUP, MOVE, REMOVE_CHANNEL, PASSWORD, PASSKEY, RESET, SIGN_OUT, PAIR_TV }

@Composable
internal fun Settings(
    app: AppController, account: Account, canEdit: Boolean, openUrl: (String) -> Unit, signedOut: () -> Unit,
) {
    val current = app.feed
    var edit by remember { mutableStateOf<Edit?>(null) }
    var group by remember { mutableStateOf<ChannelGroup?>(null) }
    var channel by remember { mutableStateOf<Channel?>(null) }
    var passkey by remember { mutableStateOf<AccountItem?>(null) }
    var resetLink by remember { mutableStateOf("") }
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    var showChannels by rememberSaveable { mutableStateOf(false) }
    var showGroups by rememberSaveable { mutableStateOf(false) }
    var showPasskeys by rememberSaveable { mutableStateOf(false) }
    var choosingQuality by rememberSaveable { mutableStateOf(false) }
    val channels = current?.channels.orEmpty()
    val passkeys = current?.passkeys.orEmpty()

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { AppUpdateCard() }
            item {
                SettingsCard("Account") {
                    ListItem(
                        headlineContent = { Text(account.username, style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text(account.server) },
                        leadingContent = { BrandMark(42.dp) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    SettingsDivider()
                    if (current?.modern == true) {
                        SettingsAction("Change password", enabled = canEdit) { edit = Edit.PASSWORD }
                    }
                    SettingsAction("Add a passkey on the website") { openUrl(account.server) }
                    if (passkeys.isNotEmpty()) {
                        SettingsAction(if (showPasskeys) "Hide passkeys" else "Manage passkeys",
                            supporting = "${passkeys.size} saved") { showPasskeys = !showPasskeys }
                    }
                    if (current?.resetAccounts?.isNotEmpty() == true) {
                        SettingsAction("Create password reset link", enabled = canEdit) { edit = Edit.RESET }
                    }
                    SettingsDivider()
                    SettingsAction("Connect a TV", supporting = "Enter the code shown on your TV", enabled = canEdit) { edit = Edit.PAIR_TV }
                    SettingsDivider()
                    SettingsAction("Sign out", enabled = !app.busy, destructive = true) { edit = Edit.SIGN_OUT }
                }
            }
            if (showPasskeys) items(passkeys, key = { "passkey:${it.id}" }) { item ->
                Surface(Modifier.animateItem(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
                    ListItem(headlineContent = { Text(item.name) }, trailingContent = {
                        ActionButton(enabled = canEdit, onClick = { passkey = item; edit = Edit.PASSKEY }) { Text("Remove") }
                    }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                }
            }
            item {
                SettingsCard("Downloads") {
                    SettingsAction("Download quality", supporting = app.downloadQuality.label) { choosingQuality = true }
                    SettingsDivider()
                    ParallelDownloadsRow(app.parallelDownloads, app::setParallelLimit)
                    SettingsDivider()
                    ListItem(
                        headlineContent = { Text("Wi-Fi only") },
                        supportingContent = { Text("Downloads pause without Wi-Fi and retry automatically.") },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
            item {
                SettingsCard("Playback") {
                    ListItem(
                        headlineContent = { Text("SponsorBlock") },
                        supportingContent = { Text("Skip sponsored segments using the SponsorBlock service.") },
                        trailingContent = { Switch(app.sponsorBlockEnabled, app::updateSponsorBlock) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
            if (current?.modern == true) item {
                SettingsCard("Privacy") {
                    ListItem(
                        headlineContent = { Text("Public subscriptions") },
                        supportingContent = { Text("Let other OAbos users discover your channels") },
                        trailingContent = { Switch(current.publicSubscriptions, app::setPublic, enabled = canEdit) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
            item {
                SettingsCard("Subscriptions") {
                    SettingsAction("Add channel", enabled = canEdit) { edit = Edit.SUBSCRIBE }
                    if (channels.isNotEmpty()) {
                        SettingsDivider()
                        SettingsAction(if (showChannels) "Hide channels" else "Manage channels",
                            supporting = "${channels.size} subscribed") { showChannels = !showChannels }
                    }
                    if (current?.modern == true) {
                        SettingsDivider()
                        SettingsAction("New channel group", enabled = canEdit) { group = null; edit = Edit.GROUP }
                        if (current.groups.isNotEmpty()) {
                            SettingsAction(if (showGroups) "Hide groups" else "Manage groups",
                                supporting = "${current.groups.size} groups") { showGroups = !showGroups }
                        }
                    }
                }
            }
            if (showChannels) items(channels, key = { "channel:${it.id}" }) { item ->
                val name = current?.groups?.firstOrNull { item.id in it.channels }?.name
                Surface(Modifier.animateItem(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
                    ListItem(headlineContent = { Text(item.name) },
                        leadingContent = { ChannelPicture(item.name, item.avatar, account.server, 40.dp) },
                        supportingContent = name?.let { { Text(it) } }, trailingContent = {
                            Row {
                                if (current?.modern == true && current.groups.isNotEmpty()) {
                                    ActionButton(enabled = canEdit, onClick = { channel = item; edit = Edit.MOVE }) { Text("Move") }
                                }
                                ActionButton(enabled = canEdit, onClick = { channel = item; edit = Edit.REMOVE_CHANNEL }) {
                                    Text("Remove")
                                }
                            }
                        }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                }
            }
            if (showGroups) items(current?.groups.orEmpty(), key = { "group:${it.id}" }) { item ->
                Surface(Modifier.animateItem(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
                    ListItem(headlineContent = { Text(item.name) },
                        supportingContent = { Text("${item.channels.size} channels") },
                        trailingContent = {
                            Row {
                                ActionButton(enabled = canEdit, onClick = { group = item; edit = Edit.GROUP }) { Text("Rename") }
                                ActionButton(enabled = canEdit, onClick = { group = item; edit = Edit.REMOVE_GROUP }) { Text("Remove") }
                            }
                        }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                }
            }
        }
    }

    if (choosingQuality) AlertDialog(
        onDismissRequest = { choosingQuality = false },
        title = { Text("Download quality") },
        text = {
            Column {
                Quality.entries.forEach { quality ->
                    Row(Modifier.fillMaxWidth().oabosClickable {
                        app.updateDownloadQuality(quality)
                        choosingQuality = false
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = quality == app.downloadQuality, onClick = null, modifier = Modifier.padding(12.dp))
                        Text(quality.label)
                    }
                }
            }
        },
        confirmButton = { ActionButton(onClick = { choosingQuality = false }) { Text("Cancel") } },
    )

    val dismiss = { edit = null }
    val groups = current?.groups.orEmpty()
    when (edit) {
        Edit.PAIR_TV -> TextDialog("Connect a TV", "TV code (ABCD-EFGH)", "", dismiss, submitLabel = "Connect") { code ->
            app.approveTv(code, dismiss)
        }
        Edit.SUBSCRIBE -> TextDialog("Add a channel", "YouTube channel or video URL", "", dismiss) { url ->
            app.subscribe(url)
            dismiss()
        }
        Edit.GROUP -> TextDialog(if (group == null) "New channel group" else "Rename group", "Group name",
            group?.name.orEmpty(), dismiss) { name ->
            val target = group
            val changed = if (target == null) {
                groups + ChannelGroup("g" + UUID.randomUUID().toString().replace("-", ""), name, emptyList())
            } else groups.map { if (it.id == target.id) it.copy(name = name) else it }
            app.groups(changed)
            dismiss()
        }
        Edit.REMOVE_GROUP -> Confirm("Remove group?", group?.name.orEmpty(), "Remove", dismiss) {
            app.groups(groups.filterNot { it.id == group?.id })
            dismiss()
        }
        Edit.REMOVE_CHANNEL -> Confirm("Unsubscribe?", channel?.name.orEmpty(), "Unsubscribe", dismiss) {
            channel?.let(app::unsubscribe)
            dismiss()
        }
        Edit.MOVE -> {
            val target = channel
            if (target != null) AlertDialog(onDismissRequest = dismiss, title = { Text("Move ${target.name}") }, text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    (listOf(null) + groups).forEach { destination ->
                        ActionButton(onClick = {
                            app.groups(groups.map {
                                val ids = it.channels - target.id
                                it.copy(channels = if (it.id == destination?.id) ids + target.id else ids)
                            })
                            dismiss()
                        }) { Text(destination?.name ?: "No group") }
                    }
                }
            }, confirmButton = { ActionButton(onClick = dismiss) { Text("Cancel") } })
        }
        Edit.PASSWORD -> PasswordDialog(app, dismiss)
        Edit.PASSKEY -> Confirm("Remove passkey?", passkey?.name.orEmpty(), "Remove", dismiss) {
            passkey?.let(app::removePasskey)
            dismiss()
        }
        Edit.RESET -> AlertDialog(onDismissRequest = dismiss, title = { Text("Choose an account") }, text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                current?.resetAccounts.orEmpty().forEach { user ->
                    ActionButton(enabled = !app.busy, onClick = {
                        app.createResetLink(user) { resetLink = it }
                        dismiss()
                    }) { Text(user.name) }
                }
            }
        }, confirmButton = { ActionButton(onClick = dismiss) { Text("Cancel") } })
        Edit.SIGN_OUT -> Confirm("Sign out?", account.username, "Sign out", dismiss) {
            app.signOut()
            dismiss()
            signedOut()
        }
        null -> Unit
    }
    if (resetLink.isNotEmpty()) AlertDialog(onDismissRequest = { resetLink = "" }, title = { Text("Password reset link") },
        text = { Text("Copy the link for the account owner.") }, confirmButton = {
            ActionButton(onClick = {
                val clip = ClipData.newPlainText("Password reset link", resetLink)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                clipboard.setPrimaryClip(clip)
                resetLink = ""
            }) { Text("Copy link") }
        }, dismissButton = { ActionButton(onClick = { resetLink = "" }) { Text("Close") } })
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedCard(shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface), content = content)
    }
}

@Composable
private fun SettingsAction(
    title: String, supporting: String? = null, enabled: Boolean = true,
    destructive: Boolean = false, onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    ListItem(
        headlineContent = { Text(title, color = when {
            !enabled -> scheme.onSurfaceVariant.copy(alpha = .55f)
            destructive -> scheme.error
            else -> scheme.onSurface
        }) },
        modifier = Modifier.oabosClickable(enabled = enabled, onClick = onClick),
        supportingContent = supporting?.let { { Text(it) } },
        trailingContent = {
            if (enabled) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = scheme.onSurfaceVariant)
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun TextDialog(title: String, label: String, initial: String, dismiss: () -> Unit,
    submitLabel: String = "Save", submit: (String) -> Unit,
) {
    var value by remember(initial) { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        OutlinedTextField(value, { value = it }, label = { Text(label) }, singleLine = true)
    }, confirmButton = {
        ActionButton(onClick = { submit(value.trim()) }, enabled = value.isNotBlank()) { Text(submitLabel) }
    }, dismissButton = { ActionButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
internal fun Confirm(title: String, label: String, action: String, dismiss: () -> Unit, submit: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(label) },
        confirmButton = { ActionButton(onClick = submit) { Text(action) } },
        dismissButton = { ActionButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
private fun PasswordDialog(app: AppController, dismiss: () -> Unit) {
    var current by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Change password") }, text = {
        Column {
            if (app.issue.isNotBlank()) Text(app.issue, color = MaterialTheme.colorScheme.error)
            PasswordField(current, { current = it }, "Current password")
            PasswordField(password, { password = it }, "New password")
            PasswordField(confirm, { confirm = it }, "Confirm new password")
        }
    }, confirmButton = {
        ActionButton(enabled = !app.busy && current.isNotBlank() && password.isNotBlank() && password == confirm,
            onClick = { app.changePassword(current, password, confirm, dismiss) }) { Text("Save") }
    }, dismissButton = { ActionButton(onClick = dismiss) { Text("Cancel") } })
}
