package app.lantern.printer

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** The failure detector: Obico's model (AGPL-3.0, github.com/TheSpaghettiDetective/obico-server), stored with 8-bit numbers. Fetched only when somebody turns the feature on. */
object WatchModel {
    const val NAME = "watch-1.onnx"
    const val SIZE = 50781382L
    const val SHA = "c079d9ae90e6acd38e11c31a0698f1c5b95b93ad547b9d7cd433f0e30369064b"
    const val LINK = "https://github.com/lilkuz2005/lantern/releases/download/watch-1/watch-1.onnx"

    /** Saves [url] as [to]. The file only appears once every byte has been checked. */
    fun download(url: String, to: File, size: Long, sha: String, onProgress: (Float) -> Unit, active: () -> Boolean = { true }) {
        val part = File(to.path + ".part"); val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            if (c.responseCode != 200) throw IOException("The download isn't available right now (${c.responseCode}).")
            val md = MessageDigest.getInstance("SHA-256"); var got = 0L
            c.inputStream.use { i -> part.outputStream().use { o ->
                val b = ByteArray(64 * 1024)
                while (true) {
                    if (!active()) throw CancellationException()
                    val n = i.read(b); if (n < 0) break
                    got += n; if (got > size) break
                    o.write(b, 0, n); md.update(b, 0, n); onProgress(got.toFloat() / size)
                }
            } }
            if (got != size || md.digest().joinToString("") { "%02x".format(it) } != sha) throw IOException("The download didn't arrive in one piece. Try again.")
            if (!part.renameTo(to)) throw IOException("Couldn't save the download.")
        } finally { part.delete(); c.disconnect() }
    }
}

/** How sure one check has to be, and how many bad checks in a row it takes. */
enum class Sensitivity(val id: String, val label: String, val score: Float, val need: Int) {
    Low("low", "Low", .55f, 5), Medium("medium", "Medium", .45f, 4), High("high", "High", .35f, 3);
    companion object { fun of(id: String) = entries.find { it.id == id } ?: Medium }
}

/** Turns single checks into an alert. A good check takes one bad one back, so a passing shadow doesn't add up; after an alert it stays quiet until things look normal again. */
class Judge {
    private var bad = 0; private var told = false
    fun add(score: Float, s: Sensitivity): Boolean {
        bad = if (score >= s.score) minOf(bad + 1, s.need) else maxOf(bad - 1, 0)
        if (bad == 0) told = false
        return (bad >= s.need && !told).also { if (it) told = true }
    }
}

/** The whole picture, then two closer looks at the plate: small tangles are easier to spot zoomed in. Left, top, width, height. */
fun looks(w: Int, h: Int): List<IntArray> {
    val top = (h * .35f).toInt(); val cw = (w * .6f).toInt()
    return listOf(intArrayOf(0, 0, w, h), intArrayOf(0, top, cw, h - top), intArrayOf(w - cw, top, cw, h - top))
}

class Detector(model: File) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use { o -> o.setIntraOpNumThreads(2); env.createSession(model.path, o) }
    private val px = IntArray(N * N)
    private val buf = ByteBuffer.allocateDirect(3 * N * N * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    /** 0 to 1: how much the worst part of the picture looks like a failed print. */
    fun score(b: Bitmap): Float = looks(b.width, b.height).maxOf { (x, y, w, h) ->
        val m = Matrix().apply { setScale(N / w.toFloat(), N / h.toFloat()) }
        val s = Bitmap.createBitmap(b, x, y, w, h, m, true); s.getPixels(px, 0, N, 0, 0, N, N); if (s !== b) s.recycle()
        for (c in 0..2) { val shift = 16 - 8 * c; for (i in px.indices) buf.put(c * N * N + i, ((px[i] shr shift) and 255) / 255f) }
        buf.rewind()
        OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, N.toLong(), N.toLong())).use { t ->
            session.run(mapOf("input" to t), setOf("confs")).use { r -> val f = (r[0] as OnnxTensor).floatBuffer; var top = 0f; while (f.hasRemaining()) top = maxOf(top, f.get()); top }
        }
    }
    override fun close() = session.close()
    private companion object { const val N = 416 }
}

data class WatchState(
    val ready: Boolean = false, val getting: Float? = null, val error: String? = null,
    val on: Boolean = false, val last: Float? = null, val dark: Boolean = false, val blind: Boolean = false,
    val alert: Boolean = false, val pausedIt: Boolean = false, val muted: Boolean = false, val checking: Boolean = false,
)

/** Looks at the camera every few seconds while a print runs. Pictures never leave the phone. */
class Watch(private val app: Context, private val hub: Hub, private val scope: CoroutineScope) {
    private val file = File(app.noBackupFilesDir, WatchModel.NAME)
    private val bundled = app.assets.list("")?.contains(WatchModel.NAME) == true
    private val _state = MutableStateFlow(WatchState(ready = bundled || file.length() == WatchModel.SIZE))
    val state: StateFlow<WatchState> = _state.asStateFlow()
    val removable get() = !bundled && _state.value.ready
    private var job: Job? = null

    fun get() {
        if (_state.value.ready || job?.isActive == true) return
        _state.update { it.copy(getting = 0f, error = null) }
        job = scope.launch {
            try {
                withContext(Dispatchers.IO) { WatchModel.download(WatchModel.LINK, file, WatchModel.SIZE, WatchModel.SHA, { p -> _state.update { if (it.getting != null && p - it.getting < .01f && p < 1f) it else it.copy(getting = p) } }) { isActive } }
                _state.update { it.copy(ready = true, getting = null) }
            } catch (e: CancellationException) { _state.update { it.copy(getting = null) }; throw e
            } catch (e: Exception) { hub.note("Watch download: ${e.javaClass.simpleName}: ${e.message}"); _state.update { it.copy(getting = null, error = if (e is java.net.UnknownHostException) "No internet connection." else e.message ?: "The download failed.") } }
        }
    }
    fun cancel() { job?.cancel() }
    fun remove() { if (removable && !_state.value.on) { file.delete(); _state.update { WatchState() } } }

    private suspend fun open(): Detector = withContext(Dispatchers.IO) {
        if (bundled && file.length() != WatchModel.SIZE) { val t = File(file.path + ".part"); app.assets.open(WatchModel.NAME).use { i -> t.outputStream().use { i.copyTo(it) } }; t.renameTo(file) }
        Detector(file)
    }
    /** A picture taken now. The camera flow keeps its last one, which may be old. */
    suspend fun picture(wait: Long = 20_000): Bitmap? {
        val old = hub.camera.value
        val f = withTimeoutOrNull(wait) { hub.camera.first { it is Cam.Frame && it !== old } } as? Cam.Frame ?: return null
        return if (hub.settings.value.flipCamera) f.bitmap.let { Bitmap.createBitmap(it, 0, 0, it.width, it.height, Matrix().apply { setRotate(180f) }, true) } else f.bitmap
    }
    /** A picture worth showing in an alert, or null when it is too dark to see anything. */
    suspend fun snapshot(): Bitmap? = picture(10_000)?.takeIf { light(it) >= 14 }
    private fun light(b: Bitmap): Int { val s = Bitmap.createScaledBitmap(b, 32, 18, true); val p = IntArray(32 * 18); s.getPixels(p, 0, 32, 0, 0, 32, 18); return p.sumOf { ((it shr 16) and 255) + ((it shr 8) and 255) + (it and 255) } / (3 * p.size) }

    /** Runs for as long as the print watcher does. */
    suspend fun run() {
        try {
            combine(hub.settings.map { it.watch }, _state.map { it.ready }) { a, b -> a && b }.distinctUntilChanged().collectLatest { on ->
                _state.update { WatchState(ready = it.ready, getting = it.getting, on = on) }
                if (!on) return@collectLatest
                val judge = Judge(); val d = open()
                try {
                    hub.note("Watching for failures"); var misses = 0
                    while (true) {
                        val s = hub.client.status.value
                        if (s?.phase == Phase.Active && (s.layer ?: 1) >= 1 && hub.client.link.value is Link.Online && !_state.value.muted) {
                            val b = picture()
                            misses = if (b == null) misses + 1 else 0
                            if (b == null) { if (misses > 2) _state.update { it.copy(blind = true) } }
                            else if (light(b) < 14) _state.update { it.copy(dark = true, blind = false) }
                            else {
                                val p = withContext(Dispatchers.Default) { d.score(b) }; val set = hub.settings.value
                                _state.update { it.copy(last = p, dark = false, blind = false) }
                                if (judge.add(p, Sensitivity.of(set.watchLevel)) && !_state.value.muted) raise(b, p, set)
                            }
                        }
                        delay(10_000)
                    }
                } finally { withContext(NonCancellable + Dispatchers.Default) { d.close() } }
            }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { hub.note("Watch stopped: ${e.javaClass.simpleName}: ${e.message}"); _state.update { it.copy(on = false, error = "Watching stopped because of an error.") }
        } finally { _state.update { WatchState(ready = it.ready, getting = it.getting, error = it.error) } }
    }

    private suspend fun raise(b: Bitmap, p: Float, set: Settings) {
        var paused = false
        if (set.watchPause) try { hub.client.pause(); paused = true } catch (e: CancellationException) { throw e } catch (e: Exception) { hub.note("Watch couldn't pause: ${e.message}") }
        hub.note("Possible failure, ${(p * 100).toInt()} of 100${if (paused) ", paused" else ""}")
        _state.update { it.copy(alert = true, pausedIt = paused) }
        Alerts.failure(app, b, paused, failed = set.watchPause && !paused, canPause = !set.locked)
    }

    /** "Not a problem": quiet for the rest of this print, and back to printing if the watcher had paused it. */
    fun dismiss() {
        val resume = _state.value.pausedIt && hub.client.status.value?.phase == Phase.Paused
        _state.update { it.copy(alert = false, muted = true, pausedIt = false) }; Alerts.clearFailure(app)
        if (resume) hub.act("job", "Print resumed") { hub.client.resume() }
    }
    fun pause() { _state.update { it.copy(alert = false, pausedIt = false) }; Alerts.clearFailure(app); hub.act("job", "Print paused") { hub.client.pause() } }

    /** One check on request, printing or not. */
    fun checkNow() {
        if (_state.value.checking) return
        _state.update { it.copy(checking = true) }
        scope.launch {
            try {
                val b = picture() ?: throw IOException("No camera picture.")
                if (light(b) < 14) { hub.say("Too dark to see. Turn on the printer's light."); return@launch }
                val p = open().use { d -> withContext(Dispatchers.Default) { d.score(b) } }; val n = (p * 100).toInt()
                hub.note("Manual check: $n of 100"); hub.say(if (p >= Sensitivity.of(hub.settings.value.watchLevel).score) "This might be a failed print ($n of 100)" else "Looks fine ($n of 100)")
            } catch (e: CancellationException) { throw e } catch (e: Exception) { hub.note("Manual check: ${e.javaClass.simpleName}: ${e.message}"); hub.say(e.message ?: "That didn't work.") }
            finally { _state.update { it.copy(checking = false) } }
        }
    }
}
