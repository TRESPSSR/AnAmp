// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.state

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import nl.mattix.alpaca.core.shared.BuiltinDescriptor
import nl.mattix.alpaca.core.shared.BuiltinSources
import java.io.File

/**
 * Process-wide registry of built-in Rust music sources added by the listener.
 *
 * Mirrors [PackSources]: built-in sources stay hidden until added through Preferences > Music
 * sources, so a fresh install shows only This Phone (keeping [NamesNoServiceTest] and desktop
 * behaviour aligned). Persisted added ids live in private app preferences; each source keeps its
 * own data under `filesDir/source-data/<id>`.
 */
object BuiltinSourceRegistry {
    private const val PREFS_NAME = "builtin_sources"
    private const val KEY_ADDED = "added_ids"

    private var app: Context? = null

    /** Descriptors compiled into `libalpaca_android`, read once on attach. */
    var available by mutableStateOf(emptyList<BuiltinDescriptor>())
        private set

    /** Built-in sources the listener has added, as snapshot state. */
    var added by mutableStateOf(emptyList<BuiltinExtraSource>())
        private set

    /** Built-in sources compiled in that the listener has not added yet. */
    val addable: List<BuiltinDescriptor>
        get() {
            val present = added.map { it.descriptor.id }.toSet()
            return available.filter { it.id !in present }
        }

    /** Every source beyond the phone: installed packs followed by added built-in sources. */
    fun allExtras(): List<ExtraSource> = (PackSources.found + added + catalogs).distinctBy { it.source }

    private var catalogs by mutableStateOf(emptyList<OnlineSource>())

    fun attachCatalogs() { catalogs = OnlineMusic.sources }

    /**
     * Attaches to the application context and restores any built-in sources the listener added
     * previously. Safe to call more than once; in JVM tests without the native library, leaves
     * [available] empty.
     */
    @Synchronized
    fun attach(context: Context) {
        val here = context.applicationContext
        if (app === here) return
        if (app != null) forget()
        app = here
        available =
            try {
                BuiltinSources.available()
            } catch (_: UnsatisfiedLinkError) {
                emptyList()
            }
        val saved = savedIds(here)
        added =
            available
                .filter { it.id in saved }
                .mapNotNull { openExtra(here, it) }
        Snapshot.sendApplyNotifications()
    }

    /**
     * Adds a built-in source by [id], persists the choice, and returns its [MusicSource] (or
     * null if [id] is unknown or could not be opened).
     */
    @Synchronized
    fun add(id: String): MusicSource? {
        val here = app ?: return null
        added.firstOrNull { it.descriptor.id == id }?.let { return it.source }
        val extra = available.firstOrNull { it.id == id }?.let { openExtra(here, it) }
        if (extra != null) {
            val next = added + extra
            added = next
            saveIds(here, next.map { it.descriptor.id }.toSet())
            Snapshot.sendApplyNotifications()
        }
        return extra?.source
    }

    /** Removes an added built-in source, signing out and closing its native handle. */
    @Synchronized
    fun remove(id: String) {
        val here = app ?: return
        val existing = added.firstOrNull { it.descriptor.id == id } ?: return
        runCatching { existing.signOut() }
        existing.close()
        Libraries.clear(existing.source)
        PlaybackRoot.signedOut(existing.source)
        val next = added.filterNot { it.descriptor.id == id }
        added = next
        saveIds(here, next.map { it.descriptor.id }.toSet())
        Snapshot.sendApplyNotifications()
    }

    /** Tears down state between tests. */
    @Synchronized
    internal fun forget() {
        added.forEach(BuiltinExtraSource::close)
        added = emptyList()
        available = emptyList()
        catalogs = emptyList()
        app = null
    }

    private fun openExtra(
        context: Context,
        desc: BuiltinDescriptor,
    ): BuiltinExtraSource? {
        val dataDir = File(File(context.filesDir, "source-data"), desc.id)
        dataDir.mkdirs()
        val native =
            try {
                BuiltinSources.open(desc.id, dataDir.absolutePath)
            } catch (_: UnsatisfiedLinkError) {
                return null
            } catch (_: java.io.IOException) {
                return null
            }
        val extra = BuiltinExtraSource(desc, native) { remove(desc.id) }
        // Read cached account state if credentials already exist on disk.
        runCatching { extra.signedIn(context) }
        return extra
    }

    private fun savedIds(context: Context): Set<String> =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_ADDED, emptySet())
            .orEmpty()

    private fun saveIds(
        context: Context,
        ids: Set<String>,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_ADDED, ids)
            .apply()
    }
}
