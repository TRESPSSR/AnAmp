// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.content.Context
import java.io.IOException
import java.time.Duration
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import nl.mattix.alpaca.core.model.Track
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal const val MICROG_TYPE = "app.revanced"
private const val SCOPE = "oauth2:https://www.googleapis.com/auth/youtube.readonly"

internal data class LibraryList(val id: String, val title: String, val count: Int, val image: String)
internal data class MusicLibrary(val channel: String, val playlists: List<LibraryList>, val likes: List<Track>)
internal class LibraryError(val status: Int, val reason: String = "") : IOException()

// Some authenticators flatten all server errors to IOException. Keep the phase, but never
// propagate a raw account name, token or provider message to the UI or logs.
internal fun authorizationFailure(failure: Exception): Exception {
    if (failure is LibraryError || failure is android.accounts.OperationCanceledException ||
        failure is kotlinx.coroutines.CancellationException) return failure
    val reason = generateSequence<Throwable>(failure) { it.cause }.take(6).map { cause ->
        val message = cause.message.orEmpty()
        when {
            message.contains("UNREGISTERED_ON_API_CONSOLE", ignoreCase = true) ||
                message.contains("DEVELOPER_ERROR", ignoreCase = true) -> "registration"
            cause is java.net.UnknownHostException || cause is java.net.SocketTimeoutException ||
                cause is java.net.ConnectException -> "network"
            cause is SecurityException -> "permission"
            else -> null
        }
    }.filterNotNull().firstOrNull() ?: "provider"
    return LibraryError(0, reason)
}

/** Only use authenticators registered with Android, and only after a system picker choice. */
internal fun musicProviders(context: Context): List<String> {
    val installed = AccountManager.get(context).authenticatorTypes.associate { it.type to it.packageName }
    return listOf(MICROG_TYPE, "com.mgoogle", "com.google").filter { installed[it] == "$it.android.gms" }
}

/** Android owns consent and token storage. No passwords, account cookies or refresh tokens in AnAmp. */
internal class YouTubeLibrary(private val context: Context) {
    private val accounts = AccountManager.get(context)
    private val file = java.io.File(context.noBackupFilesDir, "yt-library-account")
    fun saved(): Account? = runCatching {
        val (type, name) = file.readLines()
        if (type in musicProviders(context) && name.isNotBlank()) Account(name, type) else null
    }.getOrNull()

    fun rememberChoice(account: Account) {
        require(account.type in musicProviders(context) && !account.name.contains('\n'))
        file.writeText(account.type + "\n" + account.name)
    }

    fun forget() { file.delete() }

    private suspend fun token(account: Account, activity: Activity?): String = try {
        suspendCancellableCoroutine { continuation ->
            val callback = android.accounts.AccountManagerCallback<android.os.Bundle> { result ->
                if (!continuation.isActive) return@AccountManagerCallback
                try {
                    val answer = result.result
                    val value = answer.getString(AccountManager.KEY_AUTHTOKEN)
                    if (value.isNullOrBlank() || answer.getString(AccountManager.KEY_ACCOUNT_NAME) != account.name ||
                        answer.getString(AccountManager.KEY_ACCOUNT_TYPE) != account.type) throw LibraryError(401)
                    continuation.resume(value)
                } catch (failure: Exception) {
                    continuation.resumeWithException(failure)
                }
            }
            val future = if (activity == null) {
                accounts.getAuthToken(account, SCOPE, null, false, callback, null)
            } else {
                accounts.getAuthToken(account, SCOPE, null, activity, callback, null)
            }
            continuation.invokeOnCancellation { future.cancel(true) }
        }
    } catch (failure: Exception) {
        throw authorizationFailure(failure)
    }

    private suspend fun <T> authorized(account: Account, activity: Activity?, action: suspend (LibraryApi) -> T): T {
        if (account.type !in musicProviders(context)) throw LibraryError(401)
        val bearer = token(account, activity)
        return try {
            action(LibraryApi(bearer))
        } catch (failure: LibraryError) {
            if (failure.status != 401) throw failure
            withContext(Dispatchers.IO) { accounts.invalidateAuthToken(account.type, bearer) }
            action(LibraryApi(token(account, null)))
        }
    }

    suspend fun load(account: Account, activity: Activity?): MusicLibrary =
        authorized(account, activity) { it.library() }

    suspend fun playlist(account: Account, id: String): List<Track> =
        authorized(account, null) { it.tracks(id) }
}

/** Never forward an account token to artwork, the public stream resolver, or redirects. */
internal class LibraryApi(
    private val bearer: String,
    private val fetch: ((Request) -> JSONObject)? = null,
) {
    private companion object {
        val http by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(18, java.util.concurrent.TimeUnit.SECONDS).build() }
    }

    private fun get(path: String, params: Map<String, String>, page: String = ""): JSONObject {
        val url = "https://www.googleapis.com/youtube/v3/".toHttpUrl().newBuilder().addPathSegment(path)
        params.forEach { (key, value) -> url.addQueryParameter(key, value) }
        if (page.isNotEmpty()) url.addQueryParameter("pageToken", page)
        val request = Request.Builder().url(url.build()).header("Authorization", "Bearer $bearer").build()
        fetch?.let { return it(request) }
        return http.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                val reason = runCatching { JSONObject(body).getJSONObject("error").getJSONArray("errors")
                    .getJSONObject(0).optString("reason") }.getOrDefault("")
                throw LibraryError(response.code, reason)
            }
            JSONObject(body)
        }
    }

    private suspend fun pages(path: String, params: Map<String, String>, limit: Int, accept: (JSONObject) -> Unit) {
        val seen = mutableSetOf<String>()
        var page = ""
        do {
            currentCoroutineContext().ensureActive()
            val data = get(path, params + ("maxResults" to "50"), page)
            val items = data.getJSONArray("items")
            for (i in 0 until items.length()) accept(items.getJSONObject(i))
            page = data.optString("nextPageToken")
        } while (page.isNotBlank() && seen.add(page) && seen.size < limit)
    }

    suspend fun library(): MusicLibrary = withContext(Dispatchers.IO) {
        val channel = get("channels", mapOf("mine" to "true", "part" to "snippet", "fields" to "items(snippet/title)"))
            .optJSONArray("items")?.optJSONObject(0)?.optJSONObject("snippet")?.optString("title").orEmpty()
        val lists = mutableListOf<LibraryList>()
        pages("playlists", mapOf("mine" to "true", "part" to "snippet,contentDetails",
            "fields" to "nextPageToken,items(id,snippet(title,thumbnails),contentDetails/itemCount)"), 100) { row ->
            val id = row.optString("id")
            val snippet = row.optJSONObject("snippet") ?: return@pages
            if (id.matches(Regex("[a-zA-Z0-9_-]{2,128}"))) {
                val thumb = snippet.optJSONObject("thumbnails")?.optJSONObject("medium")?.optString("url").orEmpty()
                lists.add(LibraryList(id, snippet.optString("title"), row.optJSONObject("contentDetails")?.optInt("itemCount") ?: 0,
                    thumb.takeIf { it.startsWith("https://i.ytimg.com/") } ?: ""))
            }
        }
        val likes = mutableListOf<Track>()
        pages("videos", mapOf("myRating" to "like", "part" to "snippet,contentDetails",
            "fields" to "nextPageToken,items(id,snippet(title,channelTitle,categoryId),contentDetails/duration)"), 20) {
            val snippet = it.optJSONObject("snippet") ?: return@pages
            if (snippet.optString("categoryId") == "10") {
                val length = runCatching { Duration.parse(it.getJSONObject("contentDetails").getString("duration")).toMillis() }.getOrDefault(0)
                track(it.optString("id"), snippet, length)?.let(likes::add)
            }
        }
        MusicLibrary(channel, lists, likes)
    }

    suspend fun tracks(id: String): List<Track> = withContext(Dispatchers.IO) {
        require(id.matches(Regex("[a-zA-Z0-9_-]{2,128}")))
        val out = mutableListOf<Track>()
        pages("playlistItems", mapOf("playlistId" to id, "part" to "snippet,status",
            "fields" to "nextPageToken,items(snippet(title,videoOwnerChannelTitle,resourceId/videoId),status/privacyStatus)"), 200) {
            val snippet = it.optJSONObject("snippet") ?: return@pages
            if (it.optJSONObject("status")?.optString("privacyStatus") == "private") return@pages
            track(snippet.optJSONObject("resourceId")?.optString("videoId").orEmpty(), snippet, 0)?.let(out::add)
        }
        out
    }

    private fun track(id: String, snippet: JSONObject, ms: Long): Track? {
        val uri = "youtube:$id"
        val title = snippet.optString("title").trim()
        if (!OnlineService.YOUTUBE.address.matches(uri) || title.isBlank() || title in listOf("Deleted video", "Private video")) return null
        val artist = snippet.optString("videoOwnerChannelTitle", snippet.optString("channelTitle")).removeSuffix(" - Topic")
        return Track(uri, artist, title, ms, uri = uri)
    }
}
