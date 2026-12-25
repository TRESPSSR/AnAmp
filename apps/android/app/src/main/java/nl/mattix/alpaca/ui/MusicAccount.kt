// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nl.mattix.alpaca.R
import nl.mattix.alpaca.state.*

internal class LibrarySession(private val app: Context, private val scope: CoroutineScope) {
    private val client = YouTubeLibrary(app)
    var showAccount by mutableStateOf(false)
    var account by mutableStateOf<Account?>(null)
        private set
    var data by mutableStateOf<MusicLibrary?>(null)
        private set
    var busy by mutableStateOf(true)
        private set
    var error by mutableIntStateOf(0)
    var installed by mutableStateOf(false)
        private set

    // Keep a pending disk write ordered with a screen recreation or a profile switch.
    private companion object { val lock = Mutex() }

    fun resume() {
        installed = hasMicroG(app)
        load(null, restore = true)
    }

    fun load(chosen: Account?, restore: Boolean = false) {
        scope.launch {
            lock.withLock {
                busy = true
                try {
                    val (selected, library) = withContext(Dispatchers.IO) {
                        val profile = if (restore) {
                            val visible = if (installed) AccountManager.get(app).getAccountsByType(MICROG_TYPE).toList()
                                else emptyList()
                            client.restore(visible)
                        } else chosen
                        val saved = client.load(profile)
                        if (!restore) client.select(profile)
                        profile to saved
                    }
                    account = selected
                    data = library
                    if (!restore) error = 0
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    data = null
                    account = null
                    error = R.string.account_storage
                } finally {
                    busy = false
                }
            }
        }
    }

    fun update(change: (MusicLibrary) -> MusicLibrary) {
        val owner = account
        scope.launch {
            lock.withLock {
                if (owner != account) return@withLock
                val next = change(data ?: return@withLock)
                try {
                    withContext(Dispatchers.IO) { client.save(owner, next) }
                    data = next
                    error = 0
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    error = R.string.account_storage
                    showAccount = true
                }
            }
        }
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
internal fun MusicAccountButton(session: LibrarySession, onLibrary: () -> Unit) {
    val context = LocalContext.current
    var awaitingChoice by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val expected = awaitingChoice
        awaitingChoice = false
        session.showAccount = true
        if (expected && result.resultCode == Activity.RESULT_OK) {
            val chosen = microGChoice(result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME),
                result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE), hasMicroG(context))
            if (chosen != null) session.load(chosen) else session.error = R.string.account_picker_failed
        }
    }
    IconButton(onClick = { session.showAccount = true }) {
        Icon(Icons.Default.AccountCircle, stringResource(R.string.account_title), tint = MaterialTheme.colorScheme.primary)
    }
    if (!session.showAccount && !awaitingChoice) return
    ModalBottomSheet(onDismissRequest = { session.showAccount = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val account = session.account
            Text(stringResource(R.string.account_title), style = MaterialTheme.typography.headlineSmall)
            if (account != null) Text(account.name, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.account_local))
            if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (session.error != 0) Text(stringResource(session.error), color = MaterialTheme.colorScheme.error)
            if (session.installed) {
                Button(onClick = {
                    awaitingChoice = true
                    session.error = 0
                    try {
                        picker.launch(microGPicker())
                    } catch (_: Exception) {
                        awaitingChoice = false
                        session.error = R.string.account_picker_failed
                    }
                }, modifier = Modifier.fillMaxWidth(), enabled = !session.busy && !awaitingChoice) {
                    Text(stringResource(if (account == null) R.string.account_choose else R.string.account_switch))
                }
            } else {
                Text(stringResource(R.string.account_missing))
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/MorpheApp/MicroG-RE/releases")))
                    }.onFailure { session.error = R.string.anamp_no_browser }
                }) { Text(stringResource(R.string.account_get_microg)) }
            }
            FilledTonalButton(onClick = { session.showAccount = false; onLibrary() }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.account_library))
            }
            if (account != null) TextButton(enabled = !session.busy, onClick = { session.load(null) }) {
                Text(stringResource(R.string.account_signout))
            }
        }
    }
}
