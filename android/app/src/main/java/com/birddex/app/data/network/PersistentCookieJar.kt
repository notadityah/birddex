package com.birddex.app.data.network

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * OkHttp cookie jar that survives app restarts. This is how the app stays signed in:
 * better-auth's session cookie is saved here on sign-in and sent on every API call.
 *
 * Cookies live in memory and are written through to [dataStore] whenever the persistent
 * cookie set changes. Persistent cookies (with Max-Age/Expires) are saved; session-only
 * cookies stay in memory. OkHttp calls this on its own background threads, so the blocking
 * DataStore reads/writes here never run on the main thread. Call [clear] off the main thread too.
 */
class PersistentCookieJar(
    private val dataStore: DataStore<Preferences>,
    private val now: () -> Long = System::currentTimeMillis,
) : CookieJar {

    private val lock = Any()
    private val diskLock = Any()
    private var cookies: MutableList<Cookie>? = null // loaded from disk on first use
    private var lastPersistedEncoded: String? = null

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        ensureLoaded()
        val needsFlush = synchronized(lock) {
            val current = this.cookies!!
            val time = now()
            for (cookie in cookies) {
                current.removeAll { it.sameIdentity(cookie) }
                // A cookie that arrives already expired is the server deleting it.
                if (cookie.expiresAt > time) current += cookie
            }
            encodePersistent(current) != lastPersistedEncoded
        }
        if (needsFlush) flushToDisk()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        ensureLoaded()
        val (matched, needsFlush) = synchronized(lock) {
            val current = cookies!!
            val time = now()
            val removed = current.removeAll { it.expiresAt <= time }
            val matches = current.filter { it.matches(url) }
            matches to (removed && encodePersistent(current) != lastPersistedEncoded)
        }
        if (needsFlush) flushToDisk()
        return matched
    }

    /** True if any unexpired cookie matches [predicate]. Local only, no network. */
    fun hasCookie(predicate: (Cookie) -> Boolean): Boolean {
        ensureLoaded()
        return synchronized(lock) {
            val time = now()
            cookies!!.any { it.expiresAt > time && predicate(it) }
        }
    }

    /** Forgets every cookie, e.g. on sign-out. */
    fun clear() {
        val needsFlush = synchronized(lock) {
            cookies = mutableListOf()
            encodePersistent(emptyList()) != lastPersistedEncoded
        }
        if (needsFlush) flushToDisk()
    }

    /** Loads persisted cookies once without holding [lock] during disk I/O. */
    private fun ensureLoaded() {
        synchronized(lock) { if (cookies != null) return }
        synchronized(diskLock) {
            synchronized(lock) { if (cookies != null) return }
            val (loaded, rawStored) = runBlocking { read() }
            synchronized(lock) {
                // Re-check in case clear() ran while we were reading from disk.
                if (cookies != null) return
                cookies = loaded.toMutableList()
                lastPersistedEncoded = rawStored ?: encodePersistent(emptyList())
            }
        }
    }

    /**
     * Persists the latest persistent-cookie snapshot outside [lock], serialized by [diskLock]
     * so concurrent mutations never land out of order (e.g. a stale save overwriting a clear).
     */
    private fun flushToDisk() {
        synchronized(diskLock) {
            while (true) {
                val encoded = synchronized(lock) {
                    val current = cookies ?: return
                    val desired = encodePersistent(current)
                    if (desired == lastPersistedEncoded) return
                    desired
                }
                if (!writeEncoded(encoded)) return
                synchronized(lock) {
                    lastPersistedEncoded = encoded
                    val current = cookies ?: return
                    if (encodePersistent(current) == encoded) return
                }
            }
        }
    }

    private fun encodePersistent(cookies: List<Cookie>): String =
        json.encodeToString(cookies.filter { it.persistent }.map(StoredCookie::from))

    // Unreadable data means "signed out", never a crash.
    private suspend fun read(): Pair<List<Cookie>, String?> {
        val stored = try {
            dataStore.data.first()[KEY]
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't read cookies from disk", e)
            return emptyList<Cookie>() to null
        } ?: return emptyList<Cookie>() to null
        val time = now()
        val parsed = runCatching { json.decodeFromString<List<StoredCookie>>(stored) }
            .getOrDefault(emptyList())
            .mapNotNull { runCatching { it.toCookie() }.getOrNull() }
            .filter { it.expiresAt > time }
        return parsed to stored
    }

    // A failed disk write keeps the cookies in memory for this run instead of failing the request.
    private fun writeEncoded(encoded: String): Boolean = try {
        runBlocking { dataStore.edit { it[KEY] = encoded } }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't save cookies to disk", e)
        false
    }

    private fun Cookie.sameIdentity(other: Cookie) =
        name == other.name && domain == other.domain && path == other.path

    @Serializable
    private data class StoredCookie(
        val name: String,
        val value: String,
        val expiresAt: Long,
        val domain: String,
        val path: String,
        val secure: Boolean,
        val httpOnly: Boolean,
        val hostOnly: Boolean,
    ) {
        fun toCookie(): Cookie {
            require(name.isNotEmpty()) { "Cookie name cannot be empty" }
            return Cookie.Builder()
                .name(name)
                .value(value)
                .expiresAt(expiresAt)
                .apply { if (hostOnly) hostOnlyDomain(domain) else domain(domain) }
                .path(path)
                .apply { if (secure) secure() }
                .apply { if (httpOnly) httpOnly() }
                .build()
        }

        companion object {
            fun from(c: Cookie) = StoredCookie(
                c.name, c.value, c.expiresAt, c.domain, c.path, c.secure, c.httpOnly, c.hostOnly,
            )
        }
    }

    companion object {
        private const val TAG = "PersistentCookieJar"
        private val KEY = stringPreferencesKey("cookies")
        private val json = Json { ignoreUnknownKeys = true }

        /** The DataStore this jar expects: a corrupt file is replaced with an empty one. */
        fun createStore(scope: CoroutineScope, file: () -> File): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
                produceFile = file,
            )
    }
}
