package de.oabos.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun AppUpdateHost(allowPrompt: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val updates = remember(context) { AppUpdates.get(context) }
    val state by updates.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { updates.checkOnResume() }
    LaunchedEffect(state.ready, state.pendingInstall, state.downloading, lifecycleState) {
        if (state.ready && state.pendingInstall && !state.downloading && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            updates.install(context, userRequested = false)
        }
    }
    content()
    val update = state.update
    if (update != null && (state.downloading || state.pendingInstall || (allowPrompt && update.versionCode != state.snoozedVersion))) {
        fun dismiss() { if (state.downloading) updates.cancelDownload(); updates.dismiss() }
        AlertDialog(onDismissRequest = ::dismiss, title = { Text("OAbos ${update.versionName} is available") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(when {
                        state.downloading -> "Downloading update: ${state.progress}%"
                        state.permissionRequired -> "Allow OAbos to install app updates in Android settings. Android will then ask you to confirm the update."
                        state.ready -> "The update is downloaded and verified. Android will ask you to confirm installation."
                        else -> "Download the update (${update.size / (1024 * 1024)} MB). Your account and saved data stay on this device."
                    })
                    if (state.downloading) LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                    if (state.error.isNotBlank()) Text(state.error, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                if (!state.downloading) PrimaryButton(enabled = !state.checking, onClick = { if (state.ready) updates.install(context) else updates.download() }) {
                    Text(if (state.permissionRequired) "Allow and install" else if (state.ready) "Install update" else "Update now")
                }
            },
            dismissButton = { ActionButton(onClick = ::dismiss) { Text(if (state.downloading) "Cancel download" else "Later") } })
    }
}

@Composable
internal fun AppUpdateCard() {
    val context = LocalContext.current
    val updates = remember(context) { AppUpdates.get(context) }
    val state by updates.state.collectAsStateWithLifecycle()
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("App updates", style = MaterialTheme.typography.titleMedium)
            Text("Installed version: ${updates.installedLabel}")
            if (state.hasToken) Text(if (state.checking) "Checking…" else state.status.ifBlank { "Checks automatically on startup and daily." })
            if (state.error.isNotBlank()) Text(state.error, color = MaterialTheme.colorScheme.error)
            if (!state.hasToken) UpdateTokenForm(updates::saveToken)
            else if (state.downloading) {
                LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                Text("Downloading: ${state.progress}%")
                ActionButton(onClick = updates::cancelDownload) { Text("Cancel download") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.update != null) PrimaryButton(enabled = !state.checking, onClick = { if (state.ready) updates.install(context) else updates.download() }) {
                        Text(if (state.ready) "Install update" else "Update now")
                    }
                    ActionButton(onClick = updates::checkNow, enabled = !state.checking) { Text("Check for updates") }
                }
                ActionButton(onClick = updates::removeToken, enabled = !state.checking) { Text("Remove token") }
            }
        }
    }
}

@Composable
private fun UpdateTokenForm(save: (String) -> Unit) {
    var token by remember { mutableStateOf("") }
    OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), label = { Text("Forgejo access token") },
        singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { save(token) }))
    PrimaryButton(enabled = token.isNotBlank(), onClick = { save(token) }) { Text("Save") }
}

class AppUpdateActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            OabosTheme {
                AppUpdateHost {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            ActionButton(onClick = ::finish) { Text("Back") }
                            Box(Modifier.widthIn(max = 640.dp).fillMaxWidth()) { AppUpdateCard() }
                        }
                    }
                }
            }
        }
    }
}
