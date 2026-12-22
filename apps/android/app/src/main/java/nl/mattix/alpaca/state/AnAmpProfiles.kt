// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.state

import android.content.Context
import nl.mattix.alpaca.R
import org.json.JSONArray
import org.json.JSONObject

/** Named player profiles, independent of the current playback queue. */
internal class AnAmpProfiles(
    context: Context,
    private val vm: WinampViewModel,
) {
    private val prefs = context.getSharedPreferences("anamp-profiles", Context.MODE_PRIVATE)
    private val state get() = vm.state

    fun items(): List<AmpMenuItem> =
        listOf(AmpMenuItem.Action(vm.words.get(R.string.anamp_save_profile), needsTheApp = true, onClick = ::prompt)) +
            prefs.all.keys.sortedWith(String.CASE_INSENSITIVE_ORDER).map { name ->
                AmpMenuItem.Action(name, needsTheApp = true) { load(name) }
            }

    private fun prompt() {
        state.namePrompt =
            NamePrompt(vm.words.get(R.string.anamp_save_profile), confirmLabel = vm.words.get(R.string.prompt_save)) { typed ->
                state.namePrompt = null
                val name = typed.trim().take(64)
                if (name.isNotEmpty()) {
                    if (prefs.contains(name)) {
                        state.prompt =
                            AmpPrompt(
                                vm.words.get(R.string.anamp_save_profile),
                                vm.words.get(R.string.anamp_replace_profile, name),
                                vm.words.get(R.string.prompt_save),
                                vm.words.get(R.string.menu_cancel),
                            ) {
                                state.prompt = null
                                save(name)
                            }
                    } else {
                        save(name)
                    }
                }
            }
    }

    private fun save(name: String) {
        val settings =
            JSONObject()
                .put("skin", vm.skinOps.currentId)
                .put("preamp", state.preamp)
                .put("bands", JSONArray(state.eqBands.toList()))
                .put("eq", state.eqOn)
                .put("balance", state.balance)
                .put("visualizer", state.visPlugin.name)
        prefs.edit().putString(name, settings.toString()).apply()
    }

    private fun load(name: String) {
        val raw = prefs.getString(name, null) ?: return
        val settings = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val bands = settings.optJSONArray("bands")
        if (bands != null && bands.length() == state.eqBands.size) {
            vm.eqOps.applyPreset(EqPreset(name, settings.optInt("preamp", EqOps.CENTER).coerceIn(0, 63), List(bands.length()) {
                bands.optInt(it, EqOps.CENTER)
            }))
        }
        if (settings.optBoolean("eq", state.eqOn) != state.eqOn) vm.eqOps.toggleOn()
        vm.setBalance(settings.optInt("balance", state.balance))
        VisPlugin.entries.firstOrNull { it.name == settings.optString("visualizer") }?.let(vm.presetOps::selectPlugin)
        state.skinEntries.firstOrNull { it.id == settings.optString("skin") }?.let { vm.skinOps.apply(it.id) }
    }
}
