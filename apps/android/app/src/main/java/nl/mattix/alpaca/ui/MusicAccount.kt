// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui

import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.OperationCanceledException
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import nl.mattix.alpaca.R
import nl.mattix.alpaca.state.*

internal fun libraryMessage(error: LibraryError): Int = when {
    error.reason in setOf("registration", "accessNotConfigured", "SERVICE_DISABLED") -> R.string.account_registration
    error.reason == "provider" -> R.string.account_provider_failed
    error.reason == "network" -> R.string.account_network
    error.reason in setOf("quotaExceeded", "dailyLimitExceeded") || error.status == 429 -> R.string.account_quota
    error.reason == "youtubeSignupRequired" -> R.string.account_channel_required
    error.reason == "permission" || error.status == 401 || error.status == 403 -> R.string.account_denied
    else -> R.string.account_unavailable
}

internal class LibrarySession(private val app: Context, private val scope: CoroutineScope) {
    private val client = YouTubeLibrary(app)
    var showAccount by mutableStateOf(false)
    var account by mutableStateOf<Account?>(null)
        private set
    var data by mutableStateOf<MusicLibrary?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableIntStateOf(0)
    var providers by mutableStateOf(emptyList<String>())
        private set
    private var job: Job? = null
    private var restored = false
    private var revision = 0L

    fun resume() {
        providers = musicProviders(app)
        if (!restored) {
            restored = true
            client.saved()?.let { connect(it, null) }
        } else if (account != null && account?.type !in providers) {
            disconnect()
        }
    }

    fun connect(chosen: Account, activity: Activity?) {
        val request = ++revision
        job?.cancel()
        error = 0
        busy = true
        if (chosen != account) {
            data = null
            account = null
            client.forget()
        }
        job = scope.launch {
            try {
                val library = client.load(chosen, activity)
                if (request != revision) return@launch
                client.rememberChoice(chosen)
                account = chosen
                data = library
            } catch (e: CancellationException) {
                throw e
            } catch (_: OperationCanceledException) {
                if (request == revision) error = R.string.account_cancelled
            } catch (e: LibraryError) {
                if (request != revision) return@launch
                error = libraryMessage(e)
                if (error == R.string.account_denied || error == R.string.account_registration) disconnect()
            } catch (_: java.io.IOException) {
                if (request == revision) error = R.string.account_network
            } catch (_: Exception) {
                if (request == revision) error = R.string.account_unavailable
            } finally {
                if (request == revision) busy = false
            }
        }
    }

    suspend fun songs(id: String): List<nl.mattix.alpaca.core.model.Track> {
        val selected = account ?: throw LibraryError(401)
        return if (id == "likes") data?.likes.orEmpty() else client.playlist(selected, id)
    }

    fun disconnect() {
        revision++
        job?.cancel()
        busy = false
        data = null
        account = null
        client.forget()
    }
}

@Composable
internal fun rememberLibrarySession(): LibrarySession {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val session = remember(context, scope) { LibrarySession(context, scope) }
    LaunchedEffect(OnlineMusic.showAccount) {
        if (OnlineMusic.showAccount) {
            session.showAccount = true
            OnlineMusic.showAccount = false
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { session.resume() }
    return session
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicAccountButton(session: LibrarySession, onLibrary: () -> Unit, onDisconnected: () -> Unit) {
    val context = LocalContext.current
    var awaitingChoice by rememberSaveable { mutableStateOf(false) }
    val open = session.showAccount || awaitingChoice
    var requested by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        awaitingChoice = false
        session.showAccount = true
        val name = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        val type = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
        if (result.resultCode == Activity.RESULT_OK && !name.isNullOrBlank() && type == requested && type in musicProviders(context)) {
            session.connect(Account(name, requested), context as? Activity)
        } else session.error = R.string.account_cancelled
        requested = ""
    }
    fun choose(type: String) {
        requested = type
        awaitingChoice = true
        session.error = 0
        try {
            picker.launch(AccountManager.newChooseAccountIntent(null, null, arrayOf(type), null, null, null, null))
        } catch (_: Exception) {
            awaitingChoice = false
            session.error = R.string.account_picker_failed
        }
    }
    IconButton(onClick = { session.showAccount = true }) {
        if (session.busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        else Icon(if (session.data == null) Icons.Default.AccountCircle else Icons.Default.VerifiedUser,
            stringResource(R.string.account_title), tint = MaterialTheme.colorScheme.primary)
    }
    if (!open) return
    ModalBottomSheet(onDismissRequest = { session.showAccount = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val account = session.account
            Text(stringResource(R.string.account_title), style = MaterialTheme.typography.headlineSmall)
            if (account != null) {
                Text(session.data?.channel?.ifBlank { account.name } ?: account.name, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.account_connected, if (account.type == "com.google") "Google" else "microG"))
                Button(onClick = { session.showAccount = false; onLibrary() }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.account_library))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = !session.busy, onClick = { session.connect(account, context as? Activity) }) {
                        Text(stringResource(R.string.account_refresh))
                    }
                    TextButton(onClick = { session.disconnect(); session.error = 0; onDisconnected() }) {
                        Text(stringResource(R.string.account_signout))
                    }
                }
                Text(stringResource(R.string.account_local), style = MaterialTheme.typography.bodySmall)
            } else Text(stringResource(R.string.account_guest), style = MaterialTheme.typography.bodyMedium)
            if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (session.error != 0) Text(stringResource(session.error), color = MaterialTheme.colorScheme.error)
            session.providers.forEach { type ->
                val name = when (type) {
                    MICROG_TYPE -> "MicroG RE"
                    "com.mgoogle" -> "Vanced microG"
                    else -> "Google"
                }
                FilledTonalButton(onClick = { choose(type) }, modifier = Modifier.fillMaxWidth(), enabled = !session.busy) {
                    Text(stringResource(if (account == null) R.string.account_choose else R.string.account_switch, name))
                }
            }
            if (session.providers.isEmpty()) Text(stringResource(R.string.account_missing))
            if (MICROG_TYPE !in session.providers) {
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/MorpheApp/MicroG-RE/releases")))
                    }.onFailure { session.error = R.string.anamp_no_browser }
                }) { Text(stringResource(R.string.account_get_microg)) }
            }
        }
    }
}
