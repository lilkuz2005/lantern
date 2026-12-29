package app.lantern.printer

import android.content.SharedPreferences
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class Release(val version: String, val notes: String, val page: String, val apk: String) {
    fun json(): String = JSONObject().put("version", version).put("notes", notes).put("page", page).put("apk", apk).toString()
    companion object { fun of(s: String?): Release? = try { s?.let { JSONObject(it) }?.let { Release(it.getString("version"), it.getString("notes"), it.getString("page"), it.getString("apk")) } } catch (_: Exception) { null } }
}

/** "0.7.0-test" is older than "0.7.0", which is older than "0.10.0". Anything that isn't a version gives null. */
fun newer(a: String, b: String): Boolean? {
    fun parts(s: String) = Regex("""v?(\d{1,6})\.(\d{1,6})(?:\.(\d{1,6}))?(-.+)?""").matchEntire(s.trim())?.groupValues?.let { g -> listOf(g[1].toInt(), g[2].toInt(), g[3].toIntOrNull() ?: 0, if (g[4].isEmpty()) 1 else 0) }
    val x = parts(a) ?: return null; val y = parts(b) ?: return null
    return x.zip(y).firstOrNull { it.first != it.second }?.let { it.first > it.second } ?: false
}

/** Picks the newest finished app release out of GitHub's list, skipping drafts, tests and downloads that aren't the app. */
fun newestRelease(list: String): Release? {
    val a = JSONArray(list); var best: Release? = null
    for (i in 0 until a.length()) {
        val r = a.getJSONObject(i); val tag = r.optString("tag_name")
        if (r.optBoolean("draft") || r.optBoolean("prerelease") || '-' in tag || newer(tag, best?.version ?: "0.0") != true) continue
        val files = r.optJSONArray("assets") ?: continue
        val apk = (0 until files.length()).map { files.getJSONObject(it).optString("browser_download_url") }.firstOrNull { it.endsWith(".apk") } ?: continue
        val page = r.optString("html_url")
        if (!apk.startsWith(Updates.HOME) || !page.startsWith(Updates.HOME)) continue // never send anyone to another site
        val notes = r.optString("body").lines().map { it.trim().trimStart('#').replace("**", "").replace("`", "").trim() }.filter { it.isNotEmpty() }.joinToString("\n") { if (it.startsWith("- ") || it.startsWith("* ")) "• " + it.drop(2) else it }
        best = Release(tag.removePrefix("v"), if (notes.length > 320) notes.take(320).substringBeforeLast(' ') + "…" else notes, page, apk)
    }
    return best
}

data class UpdateState(val found: Release? = null, val skipped: String? = null, val checking: Boolean = false, val result: String? = null) { val notice get() = found?.takeIf { it.version != skipped } }

/** Asks GitHub whether a newer Lantern is out. Nothing about the printer or the phone is sent, and nothing is installed by itself. */
class Updates(private val prefs: SharedPreferences, private val scope: CoroutineScope, private val log: (String) -> Unit) {
    private val _state = MutableStateFlow(UpdateState(Release.of(prefs.getString("newest", null))?.takeIf { newer(it.version, BuildConfig.VERSION_NAME) == true }, prefs.getString("skipped", null)))
    val state = _state.asStateFlow()

    /** Runs whenever the app comes on screen, but asks GitHub only every few hours. */
    fun opened() { if (System.currentTimeMillis() - prefs.getLong("checked", 0) !in 0..EVERY) check(false) }
    fun check(asked: Boolean) {
        if (_state.value.checking) return
        _state.update { it.copy(checking = true, result = null) }
        scope.launch {
            val text = try {
                val r = withContext(Dispatchers.IO) { newestRelease(get(LIST)) }?.takeIf { newer(it.version, BuildConfig.VERSION_NAME) == true }
                prefs.edit().putLong("checked", System.currentTimeMillis()).putString("newest", r?.json()).apply()
                _state.update { it.copy(found = r) }; if (r == null) "You have the newest version." else null
            } catch (e: CancellationException) { throw e } catch (e: Exception) { log("Update check: ${e.message}"); "Couldn't reach GitHub. Check that your phone is online." }
            _state.update { it.copy(checking = false, result = text.takeIf { asked }) }
        }
    }
    fun skip() { _state.value.found?.let { r -> prefs.edit().putString("skipped", r.version).apply(); _state.update { it.copy(skipped = r.version) } } }

    companion object {
        const val HOME = "https://github.com/lilkuz2005/lantern/releases/"
        const val LIST = "https://api.github.com/repos/lilkuz2005/lantern/releases?per_page=20"
        const val EVERY = 6 * 3600_000L
        fun get(url: String): String {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000; c.readTimeout = 10_000; c.setRequestProperty("Accept", "application/vnd.github+json"); c.setRequestProperty("User-Agent", "Lantern")
                if (c.responseCode != 200) throw IOException("GitHub answered ${c.responseCode}")
                val out = ByteArrayOutputStream(); c.inputStream.use { i -> val b = ByteArray(16384); while (true) { val n = i.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > 2_000_000) throw IOException("The answer was too long") } }
                return out.toString("UTF-8")
            } finally { c.disconnect() }
        }
    }
}
