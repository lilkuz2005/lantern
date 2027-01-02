package app.lantern.printer

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.*

class LanternApplication : Application() { val hub by lazy { Hub(this) } }

data class FilesState(val storage: String = "local", val loading: Boolean = false, val files: List<PrintFile>? = null, val disk: Disk? = null, val noDisk: Boolean = false, val error: String? = null)
data class HistoryState(val loading: Boolean = false, val items: List<PastPrint>? = null, val error: String? = null)
data class Upload(val name: String, val progress: Float)
data class Incoming(val uri: Uri, val name: String)

enum class Step { Preparing, Ready, Slicing, Done }
/** One model on the plate. [matrix] is its turn, size and mirroring together; [shape] is measured with it applied. */
data class Item(val id: Int, val name: String, val mesh: Mesh, val shape: Shape, val matrix: FloatArray = M3.identity, val copies: Int = 1, val original: Int = 0, val openEdges: Int = 0, val inks: List<Ink> = emptyList(),
    /** What the engine found when the file holds several loose pieces. */ val pieces: List<JSONObject> = emptyList()) {
    val size get() = shape.box.let { b -> (0..2).map { b[it + 3] - b[it] } }
    /** Percent of the original, or null when it's stretched more one way than another. */
    val percent: Float? get() {
        val l = (0..2).map { c -> kotlin.math.sqrt(matrix[c] * matrix[c] + matrix[c + 3] * matrix[c + 3] + matrix[c + 6] * matrix[c + 6]) }
        return if (l.max() - l.min() < 0.002f * l.max()) l.average().toFloat() * 100 else null
    }
    val fits get() = size.all { it <= 256f }
    val hangs get() = shape.overhang > 25
    fun file(dir: File) = File(dir, "clean-$id.stl")
    fun delete(dir: File) { dir.listFiles { f -> f.name.startsWith("clean-$id.stl") }?.forEach { it.delete() } }
}
/** Everything on the plate. Settings are shared; [picked] is the model that turning, sizing and copies apply to. */
data class SliceState(
    val name: String, val step: Step, val options: SliceOptions, val progress: Int = 0, val text: String = "", val error: String? = null,
    val items: List<Item> = emptyList(), val picked: Int = 0, val laying: Boolean = false, val busy: String? = null, val adding: Boolean = false, val times: Map<String, Double> = emptyMap(),
    val seconds: Int = 0, val grams: Double = 0.0, val meters: Double = 0.0, val supports: Boolean = false, val notes: List<String> = emptyList(), val preview: Preview? = null,
    val changes: List<Change> = emptyList(), val swaps: Int = 0, val swapSeconds: Int = 0, val flushed: Double = 0.0, val usedGrams: List<Double> = emptyList(),
    /** Where things were put by hand, by [Stand.key], or null while Lantern lines them up. */ val hand: Map<Int, FloatArray>? = null, val moving: Boolean = false,
) {
    /** The one color everything starts in, or null. Changing color at a height only works then. */
    val solo get() = items.flatMap { it.inks }.distinct().singleOrNull()
    val used get() = if (solo != null) changes else emptyList()
    /** Every color the print needs, in the order the engine numbers them. */
    val inks by lazy { (items.flatMap { it.inks } + used.map { it.ink }).distinct() }
    private val room get() = if (inks.size > 1) towerRoom(inks.size, items.maxOf { it.size[2] }, options.layer) else null
    /** Middle of the color-change tower, from the plate's middle, and its size. */
    val tower get() = room?.let { arranged.at.last() }
    val towerBox get() = room?.let { r -> tower!!.let { floatArrayOf(it[0], it[1], r.w, r.d) } }
    val mixed get() = inks.map { it.material }.filter { it.isNotEmpty() }.distinct()
    val item get() = items.find { it.id == picked } ?: items.firstOrNull()
    val title get() = if (items.size > 1) "${items.size} models" else items.firstOrNull()?.name ?: name
    val fileName get() = (items.firstOrNull()?.name ?: name) + if (items.size > 1) " and ${items.size - 1} more" else ""
    /** Tree supports spread sideways, so models that need them get more room. */
    val stands: List<Stand> by lazy { items.flatMap { i ->
        val b = i.shape.box; val x = (b[0] + b[3]) / 2; val y = (b[1] + b[4]) / 2; val hull = i.shape.hull.map { floatArrayOf(it[0] - x, it[1] - y) }
        val foot = Foot(i.size[0], i.size[1], if (i.hangs && options.set["enable_support"] == "1") 17.5f else 4f); List(i.copies) { Stand(Stand.key(i.id, it), foot, hull) } } + listOfNotNull(room?.let { Stand.box(Stand.TOWER, it) }) }
    private val arranged: Arranged by lazy { hand?.let { h -> byHand!!.let { Arranged(it.at, it.fits) } } ?: arrange(stands.map { it.foot }) }
    val byHand: Placed? by lazy { hand?.let { place(stands, it) } }
    /** Names of the models with the given keys, for messages. */
    fun named(keys: Set<Int>) = keys.map { k -> if (k == Stand.TOWER) "the tower" else items.find { it.id == k / 100 }?.name ?: "a model" }.distinct()
    /** Everything where it stands now, so moving one thing leaves the rest alone. */
    fun held(): Map<Int, FloatArray> = stands.mapIndexed { n, s -> s.key to arranged.at[n] }.toMap()
    fun spots(i: Item): List<FloatArray> { val from = items.takeWhile { it.id != i.id }.sumOf { it.copies }; return arranged.at.subList(from, from + i.copies) }
    val placed get() = items.isNotEmpty() && arranged.fits
    val fits get() = items.isNotEmpty() && items.all { it.fits } && inks.size <= 4 && placed
}
/** Several models in one zip: [answer] gets the ones to open. */
class ZipPick(val names: List<String>, val answer: CompletableDeferred<List<Int>>)

fun redactSecrets(text: String, secrets: List<String>): String =
    secrets.filter { it.isNotBlank() }.fold(text) { t, x -> t.replace(x, "[hidden]") }.replace(Regex("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}"), "[mac]")

private val MODELS = listOf("stl", "obj", "3mf")
private val KNOWN = MODELS + listOf("zip", "gcode")

/** Everything that outlives one screen: the connection, settings and transfers. Shared by the activity and the alert service. */
@OptIn(ExperimentalCoroutinesApi::class)
class Hub(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = app.getSharedPreferences("printer", Context.MODE_PRIVATE)
    private val ports = PrinterClient.Ports()
    private val _config = MutableStateFlow(load())
    val config: StateFlow<PrinterConfig?> = _config.asStateFlow()
    private val _settings = MutableStateFlow(Settings.load(prefs))
    val settings: StateFlow<Settings> = _settings.asStateFlow()
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()
    val client = PrinterClient(::note, ports)

    private val _files = MutableStateFlow(FilesState())
    val files: StateFlow<FilesState> = _files.asStateFlow()
    private val _history = MutableStateFlow(HistoryState())
    val history: StateFlow<HistoryState> = _history.asStateFlow()
    private val _upload = MutableStateFlow<Upload?>(null)
    val upload: StateFlow<Upload?> = _upload.asStateFlow()
    /** A shared file waiting for the user to say yes. */
    val incoming = MutableStateFlow<Incoming?>(null)
    /** File whose print sheet is open. */
    val openFile = MutableStateFlow<PrintFile?>(null)
    val thumbs = mutableStateMapOf<String, Bitmap?>()
    /** Names of actions in progress, so buttons can't be pressed twice. */
    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    val busy: StateFlow<Set<String>> = _busy.asStateFlow()
    // A channel, so a message sent while the screen is still opening waits instead of getting lost.
    private val outbox = Channel<String>(8, BufferOverflow.DROP_OLDEST)
    val messages = outbox.receiveAsFlow()
    val keys = Keys()
    private val _slice = MutableStateFlow<SliceState?>(null)
    val slice: StateFlow<SliceState?> = _slice.asStateFlow()
    val presets by lazy { Presets(app) }
    val catalog by lazy { Catalog(app.assets.open("settings.json").bufferedReader().readText()) }
    private val profilePrefs = app.getSharedPreferences("profiles", Context.MODE_PRIVATE)
    private val _profiles = MutableStateFlow(profiles(profilePrefs.getString("list", null)))
    val profiles: StateFlow<List<Profile>> = _profiles.asStateFlow()
    private fun keep(l: List<Profile>) { _profiles.value = l; profilePrefs.edit().putString("list", profileJson(l)).apply() }
    fun saveProfile(name: String) { val o = _slice.value?.options ?: return; keep((_profiles.value.filter { it.name != name } + Profile(name, o.quality, o.filament, o.set)).sortedBy { it.name.lowercase() }); say("Saved") }
    fun deleteProfile(p: Profile) = keep(_profiles.value - p)
    fun useProfile(p: Profile) {
        val ok = presets.qualities.any { it.preset == p.quality } && presets.filaments.any { it.preset == p.filament }
        if (!ok) { say("That was saved for a preset Lantern no longer has."); return }
        options { it.copy(quality = p.quality, filament = p.filament, set = p.set.filterKeys(catalog.all::containsKey)) }
        _slice.update { it?.fitted() }
    }
    private var sliceJob: Job? = null
    private var measureJob: Job? = null
    private val sliceDir get() = File(app.cacheDir, "slice")
    val sliced get() = File(sliceDir, "sliced.gcode")

    /** Speed chosen in the app. The printer's own value flickers during moves, so this wins until the print ends. */
    val chosenSpeed = MutableStateFlow<Int?>(null)

    val camera: StateFlow<Cam> = _config.flatMapLatest { c ->
        if (c == null) flowOf<Cam>(Cam.Loading) else flow<Cam> {
            emit(Cam.Loading)
            // Ask the printer to switch its stream on once we're connected; the stream itself needs no login.
            withTimeoutOrNull(8000) { client.link.first { it is Link.Online } }?.let {
                try { client.request(PrinterClient.VIDEO, JSONObject().put("enable", true), 4000) }
                catch (e: CancellationException) { throw e } catch (e: Exception) { note("Video request: ${e.message}") }
            }
            emitAll(cameraFlow(c.host, 8080, ::note))
        }
    }.stateIn(scope, SharingStarted.WhileSubscribed(1000), Cam.Loading)

    /** What the head is doing, only while something is really printing. */
    val stats = MutableStateFlow<LiveStats?>(null)
    val sent = Sent(File(app.filesDir, "sent"))
    private val _layers = MutableStateFlow(LayersState())
    val layers: StateFlow<LayersState> = _layers.asStateFlow()
    private val bookPrefs = app.getSharedPreferences("books", Context.MODE_PRIVATE)
    private val _books = MutableStateFlow(Books.load(bookPrefs))
    val books: StateFlow<Books> = _books.asStateFlow()
    private val timerPrefs = app.getSharedPreferences("timer", Context.MODE_PRIVATE)
    private val _timer = MutableStateFlow(TimedPrint.read(timerPrefs.getString("job", null)))
    /** The print waiting to start by itself. */
    val timer: StateFlow<TimedPrint?> = _timer.asStateFlow()
    /** True while a timed print is being started. */
    val timing = MutableStateFlow(false)
    val watch = Watch(app, this, scope)
    val updates = Updates(app.getSharedPreferences("updates", Context.MODE_PRIVATE), scope, ::note)

    private var linkJob: Job? = null
    private var stopJob: Job? = null
    private var filesJob: Job? = null
    private var uploadJob: Job? = null
    var visible = false; private set
    var monitoring = false
    private var prev: PrinterStatus? = null

    init {
        scope.launch {
            client.status.filterNotNull().collect { s ->
                printEvent(prev, s)?.let { (title, text) ->
                    note("$title. $text")
                    if (visible) say(title)
                    else if (settings.value.alerts && !(watch.state.value.pausedIt && s.phase == Phase.Paused)) { // the watcher's own alert already says so
                        Alerts.post(app, title, text)
                        scope.launch { watch.snapshot()?.let { b -> Alerts.post(app, title, text, b) } }
                    }
                }
                if (prev?.jobActive == true && !s.jobActive) chosenSpeed.value = null
                if (s.jobActive) { ends[s.fileName] = s.progress / 100f; client.trays.value.find { it.active }?.let { lastSlot = it.slot } }
                else if (prev?.jobActive == true) settle(s.fileName)
                prev = s
                maybeMonitor()
            }
        }
    }

    init {
        val meter = FlowMeter()
        scope.launch { client.motion.collect { m -> if (client.status.value?.phase == Phase.Active) stats.value = meter.add(m) else if (stats.value != null) { meter.clear(); stats.value = null } } }
        scope.launch { client.link.collect { if (it !is Link.Online) stats.value = null else settle(null) } }
    }

    private fun load(): PrinterConfig? {
        val host = prefs.getString("host", null) ?: return null
        return PrinterConfig(host, prefs.getString("code", "")!!, prefs.getString("serial", "")!!)
    }

    fun save(c: PrinterConfig) {
        prefs.edit().putString("host", c.host).putString("code", c.accessCode).putString("serial", c.serial).apply()
        _config.value = c
        _files.value = FilesState(); _history.value = HistoryState(); thumbs.clear(); prev = null
        linkJob?.cancel(); linkJob = null
        connect()
    }

    fun update(f: (Settings) -> Settings) { _settings.update(f); _settings.value.save(prefs); maybeMonitor() }

    // --- connection lifetime ---

    fun start() { visible = true; connect(); rearm(); maybeMonitor(); if (settings.value.updates) updates.opened() }
    fun connect() {
        stopJob?.cancel()
        val c = _config.value ?: return
        if (linkJob?.isActive == true) return
        linkJob = scope.launch { client.run(c) }
    }

    /** The printer accepts only about four clients, so a slot is held only while on screen or watching a print. */
    fun stop() { visible = false; releaseIfUnused() }
    fun releaseIfUnused() {
        stopJob?.cancel()
        stopJob = scope.launch {
            delay(3000)
            _upload.first { it == null }; settleJob?.join()
            if (visible || monitoring) return@launch
            linkJob?.cancelAndJoin(); linkJob = null; prev = null
        }
    }

    /** Android only lets us start the watcher while the app is on screen, so it starts as soon as a job is seen. */
    private fun maybeMonitor() {
        if (!settings.value.alerts || !visible || monitoring || client.status.value?.jobActive != true || client.link.value !is Link.Online) return
        try { app.startForegroundService(Intent(app, PrintMonitorService::class.java)); monitoring = true } catch (e: Exception) { note("Alerts couldn't start: ${e.message}") }
    }

    // --- controls ---

    fun say(text: String) { outbox.trySend(text) }

    /** Runs one control at a time per [key] and reports the outcome. */
    fun act(key: String, ok: String? = null, block: suspend () -> Unit) {
        if (key in _busy.value) return
        if (settings.value.locked) { say("Controls are locked in Settings."); return }
        _busy.update { it + key }
        scope.launch {
            try {
                block()
                ok?.let(::say)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                note("$key: ${e.message}")
                say(e.message ?: "That didn't work.")
            } finally { _busy.update { it - key } }
            try { delay(600); client.request(PrinterClient.STATUS) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
    }

    fun setSpeed(mode: Int) = act("speed") { client.speed(mode); chosenSpeed.value = mode }

    fun print(storage: String, file: PrintFile, slots: Map<Int, Tray>?) = act("start", "Print started") {
        if (client.status.value?.canStart != true) throw IOException("The printer isn't ready to start a print.")
        val s = settings.value
        begun(file, slots)
        client.startPrint(storage, file.name, s.leveling, s.timelapse, slots)
        openFile.value = null
        if (_timer.value != null) { cancelTimer(); say("Print started. Your print timer is off, because the plate won't be empty.") }
    }

    // --- spools ---

    private val ends = HashMap<String, Float>(); private var lastSlot: Int? = null; private var settleJob: Job? = null
    private fun books(f: (Books) -> Books) { _books.update(f); _books.value.save(bookPrefs) }
    fun saveSpool(s: Spool) { books { it.put(s) }; settle(null) }
    fun dropSpool(s: Spool) = books { it.drop(s.id) }
    fun saveBill(b: Bill) = books { it.rewrite(b) }
    /** How many grams each color of a file needs, when that's known. */
    fun split(f: PrintFile): List<Double>? = sent.find(f.name, f.size)?.grams?.takeIf { it.isNotEmpty() } ?: f.grams?.takeIf { f.colors.map { c -> c.tool }.distinct().size <= 1 }?.let(::listOf)
    /** Written down as a print starts, because the printer's history only keeps its name and times. */
    private fun begun(f: PrintFile, slots: Map<Int, Tray>?) = books { b -> b.copy(begun = (listOf(Begun(f.name, split(f).orEmpty(), slots?.mapValues { it.value.slot }.orEmpty())) + b.begun.filter { !Books.same(it.name, f.name) }).take(30)) }
    /** Takes finished prints off the rolls, going by the printer's own history. That way prints Lantern never saw still count. After a print, [wait] is its name: the printer needs a moment to write it down. */
    private fun settle(wait: String?) {
        if (_books.value.spools.isEmpty() || (wait == null && settleJob?.isActive == true)) return
        settleJob?.cancel(); settleJob = scope.launch {
            for (pause in if (wait == null) listOf(1500L) else listOf(4000L, 12_000L, 30_000L)) {
                delay(pause)
                try {
                    val h = client.history(); _history.update { HistoryState(items = h) }; val b = _books.value; val new = h.filter { b.seen != null && it.result in 1..3 && it.id !in b.seen }
                    val files = if (new.isEmpty()) emptyList() else client.listFiles("local")
                    books { it.settle(h, files, ends.toMap(), lastSlot) }
                    if (wait == null || new.any { Books.same(it.name, wait) }) break
                } catch (e: CancellationException) { throw e } catch (e: Exception) { note("Spools: ${e.message}") }
            }
        }
    }

    // --- layers ---

    private var layersJob: Job? = null
    private fun sizeOf(name: String) = _files.value.files?.find { Books.same(it.name, name) }?.size
    /** Opens the layers of the print that's running, if they're on the phone. */
    fun openLayers(name: String) {
        if (Books.same(_layers.value.name, name) && (_layers.value.preview != null || layersJob?.isActive == true)) return
        _layers.value = LayersState(name, busy = "Reading the layers"); layersJob?.cancel()
        layersJob = scope.launch {
            try {
                val size = sizeOf(name) ?: try { client.listFiles("local").find { Books.same(it.name, name) }?.size } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                val s = withContext(Dispatchers.IO) { sent.find(name, size) }
                if (s == null) { _layers.value = LayersState(name, ask = size ?: 0); return@launch }
                show(s)
            } catch (e: CancellationException) { throw e } catch (e: Throwable) { layersFailed(name, e) }
        }
    }
    private suspend fun show(s: SentFile) { val p = withContext(Dispatchers.IO) { sent.read(s) }; _layers.value = LayersState(s.name, preview = p, colors = s.colors) }
    private fun layersFailed(name: String, e: Throwable) { note("Layers: ${e.message}"); _layers.value = LayersState(name, error = if (e is OutOfMemoryError) "This print is too detailed to show on this phone." else e.message ?: "Couldn't show the layers.") }
    /** Copies the file from the printer, for prints that weren't sent from this phone. */
    fun copyLayers() {
        val name = _layers.value.name; val size = _layers.value.ask ?: return; val c = _config.value ?: return; _layers.value = LayersState(name, busy = "Copying from the printer")
        layersJob = scope.launch {
            val tmp = File(app.cacheDir, "layers.gcode")
            try {
                val f = (_files.value.takeIf { it.storage == "local" }?.files ?: client.listFiles("local")).find { Books.same(it.name, name) } ?: throw IOException("This file isn't in the printer's own storage, so its layers can't be shown.")
                withContext(Dispatchers.IO) { var n = 0L; var shown = 0L
                    tmp.outputStream().buffered(1 shl 16).use { o -> downloadFile(c.host, ports.http, c.accessCode, f.name, object : OutputStream() {
                        override fun write(b: Int) { o.write(b); n++ }
                        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); n += len; if (size > 0 && n - shown > size / 50) { shown = n; _layers.update { it.copy(busy = "Copying from the printer, ${(n * 100 / size).coerceAtMost(100)}%") } } }
                    }) }
                    if (f.size > 0 && n != f.size) throw IOException("The copy came out incomplete. Try again.")
                }
                _layers.update { it.copy(busy = "Reading the layers") }
                show(withContext(Dispatchers.IO) { sent.keep(f.name, f.colors.sortedBy { it.tool }.map { it.color }, emptyList(), tmp) } ?: throw IOException("Your phone is out of space."))
            } catch (e: CancellationException) { throw e } catch (e: Throwable) { layersFailed(name, e) } finally { tmp.delete() }
        }
    }
    /** Lets go of the drawing, which can take a lot of memory. */
    fun closeLayers() { layersJob?.cancel(); _layers.value = LayersState() }

    // --- print timer ---

    val timerAllowed get() = TimerReceiver.allowed(app)
    fun setTimer(storage: String, file: PrintFile, slots: Map<Int, Tray>?, plan: Plan, done: () -> Unit) = act("timer") {
        val s = settings.value
        if (client.status.value?.canStart != true) throw IOException("Wait until the printer is done, then set the timer.")
        val known = client.history().map { it.id }.toSet() // without this, Lantern couldn't tell whether the plate is still empty
        val t = TimedPrint(storage, file.name, file.size, file.printSec, plan.start, slots, s.leveling, s.timelapse, known)
        if (!timerAllowed) throw IOException("Allow alarms for Lantern first.")
        TimerReceiver.set(app, t.at); keepTimer(t); done(); openFile.value = null
        say("Starts around ${clock(t.at)}")
    }
    private fun keepTimer(t: TimedPrint?) { _timer.value = t; timerPrefs.edit().putString("job", t?.json()).commit(); if (t == null) Alerts.clearTimer(app) else Alerts.timer(app, t) }
    fun cancelTimer() { TimerReceiver.clear(app); keepTimer(null) }
    fun missTimer(why: String) { val t = _timer.value ?: return; cancelTimer(); note("Timer: $why"); Alerts.post(app, "${niceName(t.name)} didn't start", why) }
    /** Sets the alarm again, in case the phone was restarted. */
    fun rearm() {
        val t = _timer.value ?: return; if (timing.value) return
        val now = System.currentTimeMillis()
        if (now > t.at + 120_000) missTimer("Your phone was off or Android stopped Lantern at that time.") else if (now < t.at) try { TimerReceiver.set(app, t.at); Alerts.timer(app, t) } catch (e: SecurityException) { missTimer("Lantern isn't allowed to set alarms anymore.") }
    }
    /** Starts the timed print, or says why not. The timer is used up first, so nothing can ever start it twice. */
    suspend fun runTimer() {
        val t = _timer.value; if (t == null) { timing.value = false; return }
        keepTimer(null); note("Timer: starting ${t.name}")
        try {
            connect()
            withTimeoutOrNull(180_000) { client.link.first { it is Link.Online || it is Link.Blocked } }.let { if (it !is Link.Online) throw IOException("Lantern couldn't reach the printer.") }
            client.request(PrinterClient.STATUS); if (t.slots != null) withTimeoutOrNull(15_000) { client.trays.first { it.isNotEmpty() } }
            val files = client.listFiles(t.storage); val why = t.refusal(System.currentTimeMillis(), client.status.value, client.trays.value, files, client.history(), settings.value.locked)
            if (why != null) throw IOException(why)
            val f = files.first { it.name == t.name }; begun(f, t.slots)
            try { client.startPrint(t.storage, t.name, t.leveling, t.timelapse, t.slots) } catch (e: NoAnswerException) { note("Timer: no answer") } // the status below is the real proof
            withTimeoutOrNull(60_000) { client.status.first { it?.jobActive == true } } ?: throw IOException("The printer didn't confirm that it started. Check on it.")
            Alerts.post(app, "${niceName(t.name)} is starting", "Your print timer started it. Check that the first layer sticks."); if (visible) say("Your timed print is starting")
            scope.launch { watch.snapshot()?.let { Alerts.post(app, "${niceName(t.name)} is starting", "Your print timer started it. Check that the first layer sticks.", it) } }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            note("Timer: ${e.message}"); Alerts.post(app, "${niceName(t.name)} didn't start", e.message ?: "Something went wrong."); if (visible) say("The timed print didn't start. ${e.message}")
        } finally { timing.value = false }
    }

    fun delete(storage: String, file: PrintFile) = act("delete") {
        val st = client.status.value
        if (st?.jobActive == true && st.fileName == file.name.substringAfterLast('/')) throw IOException("That file is printing right now.")
        val gone = client.delete(storage, file.name)
        openFile.value = null
        say(if (gone) "File deleted" else "The printer still lists that file.")
        loadFiles(storage)
    }

    /** How far a delete of several files has got, as done and total. */
    val deleting = MutableStateFlow<Pair<Int, Int>?>(null)

    /** One file per message, each sent once. What's gone is judged by the printer's list afterward, not by its replies. */
    fun deleteMany(storage: String, names: List<String>) = act("delete") {
        try {
            var silent = 0; var i = 0
            while (i < names.size && silent < 2) {
                deleting.value = i to names.size
                val st = client.status.value
                if (st?.jobActive == true && st.fileName == names[i].substringAfterLast('/')) { i++; continue }
                try { client.remove(storage, names[i]); silent = 0 } catch (e: PrinterReplyException) { note("Delete: ${e.message}"); silent = 0 } catch (e: NoAnswerException) { note("Delete: no answer"); silent++ }
                i++
            }
            val left = client.listFiles(storage).map { it.name }.toSet(); val kept = names.count { it in left }; val gone = names.size - kept
            say(if (kept == 0) "$gone ${if (gone == 1) "file" else "files"} deleted" else "$gone of ${names.size} files deleted. The printer still lists $kept.")
        } finally {
            deleting.value = null
            if (_files.value.storage == storage) loadFiles(storage)
        }
    }

    // --- files ---

    fun loadFiles(storage: String = _files.value.storage) {
        filesJob?.cancel()
        _files.update { if (it.storage == storage) it.copy(loading = true, error = null) else FilesState(storage, loading = true) }
        filesJob = scope.launch {
            try {
                val list = client.listFiles(storage)
                _files.update { it.copy(loading = false, files = list) }
                val d = try { client.disk(storage) } catch (e: CancellationException) { throw e } catch (e: Exception) { note("Free space ($storage): ${e.message}"); null }?.takeIf { it.holds(list.sumOf { f -> f.size }) }
                note("Files ($storage): ${list.size}, dates ${list.minOfOrNull { it.created }} to ${list.maxOfOrNull { it.created }}")
                _files.update { it.copy(disk = d, noDisk = d == null) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                note("File list ($storage): ${e.message}")
                _files.update { it.copy(loading = false, error = if (storage == "u-disk") "Couldn't read a USB drive. Is one plugged into the printer?" else "Couldn't load the files. ${e.message}") }
            }
        }
    }

    suspend fun loadThumb(storage: String, name: String) {
        val key = "$storage/$name"
        if (key in thumbs) return
        try {
            val b64 = client.thumbnail(storage, name)
            thumbs[key] = b64?.let { withContext(Dispatchers.Default) { val b = Base64.decode(it, Base64.DEFAULT); BitmapFactory.decodeByteArray(b, 0, b.size)?.let { p ->
                val px = IntArray(p.width * p.height); p.getPixels(px, 0, p.width, 0, 0, p.width, p.height); lighten(px); Bitmap.createBitmap(px, p.width, p.height, Bitmap.Config.ARGB_8888) } } }
        } catch (e: CancellationException) { throw e } catch (e: PrinterReplyException) { thumbs[key] = null } catch (e: Exception) { note("Preview: ${e.message}") }
    }

    /** Looks at a picked or shared file and asks before anything is sent. */
    fun offer(uri: Uri) {
        if (_config.value == null) { say("Connect to your printer first."); return }
        scope.launch {
            val (name, type) = withContext(Dispatchers.IO) {
                val name = runCatching {
                    app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrElse { note("Shared file: ${it.message}"); null } ?: uri.lastPathSegment.orEmpty()
                val ext = name.substringAfterLast('.', "").lowercase()
                // Phones sometimes save downloads as Share.data and the like, so an unknown name is settled by looking inside.
                name to if (ext in KNOWN) ext else runCatching { look(uri) }.getOrElse { note("Shared file: ${it.message}"); null }
            }
            when (type) {
                null -> say("That isn't a 3D model or print file Lantern can open.")
                "gcode" -> takeGcode(uri, if (name.endsWith(".gcode", true)) name else name.substringBeforeLast('.').ifBlank { "print" })
                else -> openModel(uri, name, type)
            }
        }
    }
    private fun look(uri: Uri): String? {
        val head = ByteArray(65536); var n = 0; var length = 0L
        (app.contentResolver.openInputStream(uri) ?: return null).use { i ->
            while (n < head.size) { val k = i.read(head, n, head.size - n); if (k < 0) break; n += k }
            length = n.toLong(); val rest = ByteArray(65536); while (n == head.size) { val k = i.read(rest); if (k < 0) break; length += k }
        }
        return sniff(head.copyOf(n), length)
    }
    private fun takeGcode(uri: Uri, name: String) {
        incoming.value = Incoming(uri, safeName(name))
    }

    // --- slicing ---

    private var nextId = 1
    val zipPick = MutableStateFlow<ZipPick?>(null)

    /** Starts a new plate, or adds to the one that's open. */
    fun openModel(uri: Uri, name: String, type: String) {
        val now = _slice.value
        if (now?.step == Step.Slicing) { say("Wait until the plate is sliced, or cancel it."); return }
        if (now != null && (now.step == Step.Preparing || now.busy != null)) { say("Wait until the other model has loaded."); return }
        val title = name.substringBeforeLast('.').ifBlank { "model" }
        if (now == null) {
            val tray = client.trays.value.let { l -> l.find { it.loaded && it.active } ?: l.firstOrNull { it.loaded } }
            val s = settings.value
            val q = presets.qualities.find { it.preset == s.quality } ?: presets.qualities("0.4").first { it.name == "Standard" }
            val filament = tray?.let { presets.forTray(it, nozzleOf(q.preset)) } ?: presets.fit(s.filament, nozzleOf(q.preset))
            _slice.value = SliceState(title, Step.Preparing, SliceOptions(q.preset, filament, hex(tray?.color)), text = "Reading the model")
        } else { editSlice(); _slice.update { it?.copy(busy = "Reading $title", adding = true, laying = false) } }
        val before = sliceJob; before?.cancel()
        sliceJob = scope.launch {
            before?.join()
            fun fail(why: String) { note("Model: $why"); say(why); if (now == null) _slice.value = null }
            try {
                val new = load(uri, title, type, now == null)
                if (new.any { it.inks.size > 1 }) say("This file has ${new.maxOf { it.inks.size }} colors. Check that each one uses the slot you want.")
                _slice.update { s -> s ?: return@update null
                    val off = catalog.value(s.options, "enable_support") != "1"; val hangs = new.filter { it.hangs }
                    if (now != null && off && hangs.isNotEmpty()) say("Supports turned on for ${hangs[0].name}.")
                    s.copy(step = Step.Ready, items = s.items + new, picked = new.last().id, error = null, options = if (off && hangs.isNotEmpty()) catalog.with(s.options, "enable_support", "1") else s.options).settle()
                }
            } catch (e: CancellationException) { throw e } catch (e: OutOfMemoryError) { fail("That model is too big for this device.") } catch (e: Exception) { fail(e.message ?: "Couldn't open that model.") }
            finally { zipPick.value = null; if (now != null) _slice.update { it?.copy(busy = null, adding = false) } }
        }
    }
    fun cancelAdding() { if (_slice.value?.adding == true) sliceJob?.cancel() }

    /** Makes each loose piece a model of its own, turned, sized and colored like the whole was. */
    private fun apart(i: Item, plates: List<String> = emptyList()): List<Item> = i.pieces.mapIndexed { n, r ->
        val id = nextId++; val from = "clean-${i.id}.stl.g${n + 1}.stl"
        sliceDir.listFiles { f -> f.name.startsWith(from) }?.forEach { it.renameTo(File(sliceDir, "clean-$id.stl" + it.name.removePrefix(from))) }
        val parts = r.optJSONArray("parts")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getInt("triangles") } }.orEmpty()
        val m = Mesh.readStl(File(sliceDir, "clean-$id.stl"), parts); val whole = i.pieces.sumOf { it.getInt("triangles") }
        val plate = r.optInt("plate", -1); val alone = plate >= 0 && i.pieces.count { it.optInt("plate", -1) == plate } == 1
        Item(id, (plates.getOrNull(plate)?.let { if (alone) it else "$it, piece ${n + 1}" } ?: "Piece ${n + 1}") + ", ${i.name}", m, m.measure(i.matrix), i.matrix, i.copies, if (i.original > 0) (i.original.toLong() * m.triangles / whole).toInt() else 0, r.optInt("openEdges"),
            r.getJSONArray("inks").let { a -> (0 until a.length()).map { i.inks.getOrElse(a.getInt(it)) { _ -> i.inks[0] } } })
    }.also { i.delete(sliceDir) }
    fun separate() {
        val s = _slice.value ?: return; val i = s.item ?: return
        if (s.step != Step.Ready || s.busy != null || measureJob?.isActive == true || i.pieces.size < 2) return
        if (s.items.sumOf { it.copies } + i.copies * (i.pieces.size - 1) > 60) { say("That would be too many models for one plate."); return }
        _slice.update { it?.copy(busy = "Separating the pieces") }
        measureJob = scope.launch {
            try { val l = withContext(Dispatchers.IO) { apart(i) }; _slice.update { n -> n?.copy(items = n.items.flatMap { if (it.id == i.id) l else listOf(it) }, picked = l[0].id, laying = false, error = null)?.settle() } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { note("Separate: ${e.message}"); say(e.message ?: "That didn't work.") }
            finally { _slice.update { it?.copy(busy = null) } }
        }
    }
    private suspend fun load(uri: Uri, title: String, type: String, fresh: Boolean): List<Item> {
        val raw = File(sliceDir, "raw"); val temp = File(sliceDir, "tmp")
        val res = withContext(Dispatchers.IO) {
            if (fresh) sliceDir.deleteRecursively(); temp.mkdirs()
            (app.contentResolver.openInputStream(uri) ?: throw IOException("Couldn't open that file.")).use { i -> raw.outputStream().use { i.copyTo(it) } }
            engineFiles(app)
        }
        try {
            val files = if (type == "zip") unzip(raw, title) else listOf(title to withContext(Dispatchers.IO) { File(sliceDir, "model.$type").also { it.delete(); raw.renameTo(it) } })
            return files.flatMapIndexed { n, (name, file) ->
                val id = nextId++; val clean = File(sliceDir, "clean-$id.stl"); val of = if (files.size > 1) "${n + 1} of ${files.size}: " else ""
                val r = runEngine(app, JSONObject().put("resources", res.path).put("temp", temp.path).put("model", file.path).put("output", clean.path), "prepare") { p, t ->
                    _slice.update { if (it?.step == Step.Preparing) it.copy(progress = p, text = of + t) else it?.copy(busy = of + t) } }
                withContext(Dispatchers.IO) {
                    file.delete(); val parts = r.optJSONArray("parts")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty(); val m = Mesh.readStl(clean, parts.map { it.getInt("triangles") })
                    if (r.optBoolean("painted")) say("$name has painted colors, which Lantern can't use yet. It will print in one color.")
                    if (r.optBoolean("dropped")) say("$name has more than 4 colors, so it will print in one.")
                    val first = _slice.value.let { s -> s?.items?.firstOrNull()?.inks?.first() ?: s!!.options.let { Ink(it.filament, it.color) } }
                    val inks = if (parts.size > 1) partInks(parts.map { it.optString("color") }, first, client.trays.value.filter { it.loaded }.map(::ink)) else listOf(first)
                    if (m.triangles + _slice.value?.items.orEmpty().sumOf { it.mesh.triangles } > 3_000_000) throw IOException("That's too much detail for one plate. Print some of these separately.")
                    note("Model: ${r.optInt("original")} triangles, using ${m.triangles}, ${r.optInt("openEdges")} open edges")
                    Item(id, name, m, m.measure(M3.identity), original = r.optInt("original"), openEdges = r.optInt("openEdges"), inks = inks, pieces = r.optJSONArray("pieces")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty())
                        .let { i ->
                            val plates = r.optJSONArray("plates")?.let { a -> (0 until a.length()).map { a.getString(it).ifBlank { "Plate ${it + 1}" } } }.orEmpty()
                            if (i.pieces.size < 2 || i.fits && plates.size < 2) listOf(i)
                            else apart(i, plates).also { say(if (plates.size > 1) "This file has ${plates.size} plates: ${plates.joinToString(", ")}. Remove what you don't want to print." else "This file has ${it.size} separate pieces, so each one is now a model of its own.") }
                        }
                }
            }
        } finally { raw.delete() }
    }

    /** The models in a zip, such as the ones Printables hands out. Asks which when there are several. A 3MF is itself a zip. */
    private suspend fun unzip(zip: File, title: String): List<Pair<String, File>> {
        val z = try { withContext(Dispatchers.IO) { java.util.zip.ZipFile(zip) } } catch (e: IOException) { throw IOException("That zip couldn't be opened.") }
        z.use {
            val all = it.entries().asSequence().filter { e -> !e.isDirectory }.toList()
            if (all.any { e -> e.name.startsWith("3D/") && e.name.endsWith(".model") }) { val f = File(sliceDir, "model.3mf"); f.delete(); zip.renameTo(f); return listOf(title to f) }
            fun base(e: java.util.zip.ZipEntry) = e.name.substringAfterLast('/')
            val models = all.filter { e -> !base(e).startsWith(".") && base(e).substringAfterLast('.').lowercase() in MODELS }.sortedBy { e -> base(e).lowercase() }
            if (models.isEmpty()) throw IOException("There's no .stl, .obj or .3mf in that zip.")
            val want = if (models.size == 1) listOf(0) else ZipPick(models.map(::base), CompletableDeferred()).also { p -> zipPick.value = p }.answer.await().also { zipPick.value = null }
            return withContext(Dispatchers.IO) { want.mapIndexed { n, i ->
                val e = models[i]; if (e.size > 1_500_000_000) throw IOException("${base(e)} is too big.")
                val out = File(sliceDir, "model-$n.${base(e).substringAfterLast('.').lowercase()}"); it.getInputStream(e).use { s -> out.outputStream().use { o -> s.copyTo(o) } }
                base(e).substringBeforeLast('.') to out
            } }
        }
    }
    fun pick(id: Int) { _slice.update { if (it?.step == Step.Ready) it.copy(picked = id, laying = false) else it } }
    fun removeItem(id: Int) { _slice.update { s -> if (s == null || s.items.size < 2 || s.busy != null) s else { s.items.find { it.id == id }?.delete(sliceDir); val left = s.items.filter { it.id != id }; s.copy(items = left, picked = if (s.picked == id) left.last().id else s.picked, laying = false, error = null).settle() } } }
    fun hex(c: String?) = c?.removePrefix("#")?.take(6)?.takeIf { it.toIntOrNull(16) != null && it.length == 6 }?.let { "#$it" } ?: "#9AA7B2"
    fun options(f: (SliceOptions) -> SliceOptions) {
        _slice.update { s -> if (s == null) null else { val o = f(s.options); s.copy(options = o, error = null).swap(Ink(s.options.filament, s.options.color), Ink(o.filament, o.color)) } }
        _slice.value?.options?.let { o -> update { it.copy(quality = o.quality, filament = o.filament) } }
    }
    /** The first color's filament is the one whose temperatures and such can be changed, so settings follow it. */
    private fun SliceState.settle(): SliceState = inks.firstOrNull()?.let { k -> if (k.filament == options.filament && k.color == options.color) this else copy(options = switchFilament(options, k.filament).copy(color = k.color)) } ?: this
    private fun SliceState.swap(old: Ink, new: Ink) = if (old == new) this else copy(items = items.map { i -> i.copy(inks = i.inks.map { if (it == old) new else it }) }, changes = changes.map { if (it.ink == old) it.copy(ink = new) else it })
    private val nozzle get() = nozzleOf(_slice.value?.options?.quality ?: settings.value.quality)
    fun ink(t: Tray) = Ink(presets.forTray(t, nozzle) ?: _slice.value?.options?.filament ?: Presets.PLA, hex(t.color))
    /** Swaps any filament that isn't offered for the chosen nozzle for the closest one that is. */
    private fun SliceState.fitted(): SliceState {
        val z = nozzleOf(options.quality); fun fit(k: Ink) = k.copy(filament = presets.fit(k.filament, z))
        return copy(items = items.map { i -> i.copy(inks = i.inks.map(::fit)) }, changes = changes.map { it.copy(ink = fit(it.ink)) }).settle()
    }
    /** Another nozzle size has its own qualities. Layer heights and line widths typed for the old one would be wrong for it. */
    fun nozzle(size: String) {
        val old = _slice.value?.options ?: return; if (nozzleOf(old.quality) == size) return
        val same = presets.qualities.find { it.preset == old.quality }?.name; val l = presets.qualities(size); val q = l.find { it.name == same } ?: l.first { it.name == "Standard" }
        options { o -> o.copy(quality = q.preset, set = o.set.filterKeys { !it.endsWith("_width") && !it.endsWith("layer_height") }) }
        _slice.update { it?.fitted() }; _slice.value?.options?.let { o -> update { it.copy(filament = o.filament) } }
    }
    /** Colors one part of the picked model, or every model when [everything] is set. */
    fun paint(ink: Ink, part: Int = 0, everything: Boolean = false) {
        _slice.update { s -> s ?: return@update null
            s.copy(error = null, items = s.items.map { i -> if (everything) i.copy(inks = List(i.inks.size) { ink }) else if (i.id == s.item?.id) i.copy(inks = i.inks.mapIndexed { n, k -> if (n == part) ink else k }) else i }).settle() }
        _slice.value?.options?.let { o -> update { it.copy(filament = o.filament) } }
    }
    fun useTray(t: Tray, part: Int = 0) { paint(ink(t), part); if (presets.forTray(t, nozzle) == null) say("Choose the filament type for slot ${t.slot}.") }
    fun addChange(z: Float, ink: Ink) { _slice.update { s -> s?.copy(changes = (s.changes.filter { kotlin.math.abs(it.z - z) > 0.01f } + Change(z, ink)).sortedBy { it.z }, error = null) } }
    fun removeChange(c: Change) { _slice.update { it?.copy(changes = it.changes - c, error = null) } }
    /** Slices again after a color change was added or removed from the preview. */
    fun again() { editSlice(); startSlicing() }
    fun set(key: String, value: String) = options { catalog.with(it, key, value) }
    fun reset(key: String) = options { it.copy(set = it.set - key) }
    /** Temperatures and other filament changes belong to the filament they were made for. */
    private fun switchFilament(o: SliceOptions, f: String) = if (f == o.filament) o else o.copy(filament = f, set = o.set - catalog.filamentKeys)
    /** Changes the type of the picked model's filament, wherever that color is used. */
    fun filament(f: String) {
        _slice.update { s -> val k = s?.item?.inks?.first(); if (s == null || k == null) s else s.copy(error = null).swap(k, k.copy(filament = f)).settle() }
        _slice.value?.options?.let { o -> update { it.copy(filament = o.filament) } }
    }
    fun copies(n: Int) { _slice.update { s -> val i = s?.item; if (i == null) s else s.with(i.copy(copies = n.coerceIn(1, 60 - s.items.sumOf { it.copies } + i.copies))) } }
    private fun SliceState.with(i: Item) = copy(items = items.map { if (it.id == i.id) i else it }, error = null)
    fun resize(x: Float, y: Float, z: Float) = reshape { M3.mul(M3.scale(x, y, z), it) }
    fun turn(axis: Int) = reshape { M3.mul(M3.turn(axis, 90), it) }
    fun mirror() = reshape { M3.mul(M3.scale(-1f, 1f, 1f), it) }
    fun reshape(f: (FloatArray) -> FloatArray) = work(null) { f(it.matrix) }
    fun laying(on: Boolean) { _slice.update { it?.copy(laying = on, moving = false) } }
    fun moving(on: Boolean) { _slice.update { if (it == null || on && it.step != Step.Ready) it else it.copy(moving = on, laying = false) } }
    /** Puts one thing down somewhere else on the plate. */
    fun move(key: Int, x: Float, y: Float) { _slice.update { s -> val t = s?.stands?.find { it.key == key }; if (s == null || t == null || s.step != Step.Ready) s else s.copy(hand = s.held() + (key to onPlate(t.foot, x, y)), picked = if (key == Stand.TOWER) s.picked else key / 100, error = null) } }
    /** Where something being dragged may stand, and 1 as the third number when it would be in the way there. */
    fun tryMove(key: Int, x: Float, y: Float): FloatArray {
        val s = _slice.value; val me = s?.stands?.find { it.key == key } ?: return floatArrayOf(x, y, 0f); val to = onPlate(me.foot, x, y); val hull = me.at(to[0], to[1]); val now = s.held()
        val hit = gap(hull, KEEP_OUT) <= 0 || s.stands.any { o -> o.key != key && now.getValue(o.key).let { p -> kotlin.math.abs(p[0] - to[0]) <= me.reach + o.reach + 1 && kotlin.math.abs(p[1] - to[1]) <= me.reach + o.reach + 1 && gap(hull, o.at(p[0], p[1])) <= 0.3f } }
        return floatArrayOf(to[0], to[1], if (hit) 1f else 0f)
    }
    /** Every copy of the picked model goes the same way. */
    fun nudge(x: Float, y: Float) { _slice.update { s -> val i = s?.item; if (s == null || i == null || s.step != Step.Ready) s else {
        val h = s.held(); s.copy(hand = h + (0 until i.copies).associate { c -> val k = Stand.key(i.id, c); k to onPlate(s.stands.first { it.key == k }.foot, h.getValue(k)[0] + x, h.getValue(k)[1] + y) }, error = null) } } }
    fun lineUp() { _slice.update { it?.copy(hand = null) } }
    /** A tap on the plate: picks a model, or puts the tapped surface of the picked one down when asked to. */
    fun tapped(from: FloatArray, dir: FloatArray) {
        val s = _slice.value ?: return
        fun look(i: Item): FloatArray? {
            val b = i.shape.box; val mid = floatArrayOf(128 - (b[0] + b[3]) / 2, 128 - (b[1] + b[4]) / 2, -b[2])
            return s.spots(i).mapNotNull { p ->
                val move = floatArrayOf(mid[0] + p[0], mid[1] + p[1], mid[2])
                if (crosses(from, dir, FloatArray(3) { b[it] + move[it] }, FloatArray(3) { b[it + 3] + move[it] })) i.mesh.facing(i.matrix, move, from, dir) else null
            }.minByOrNull { it[3] }
        }
        if (s.laying) work(null) { i -> val n = look(i); if (n == null) { say("Tap the model itself."); null } else { laying(false); M3.mul(M3.toFloor(n), i.matrix) } }
        else if (s.items.size > 1) scope.launch { withContext(Dispatchers.Default) { s.items.mapNotNull { i -> look(i)?.let { i.id to it[3] } }.minByOrNull { it.second } }?.let { pick(it.first) } }
    }
    fun autoOrient() = work("Finding the best way up") { i ->
        val r = runEngine(app, JSONObject().put("model", i.file(sliceDir).path).put("matrix", JSONArray(i.matrix.map { it.toDouble() })), "orient") { _, _ -> }
        val a = r.getJSONArray("matrix"); FloatArray(9) { a.getDouble(it).toFloat() }.also { m -> if (m.indices.all { kotlin.math.abs(m[it] - i.matrix[it]) < 1e-3f }) say("It's already the best way up.") }
    }
    private fun work(busy: String?, f: suspend (Item) -> FloatArray?) {
        val s = _slice.value ?: return; val item = s.item ?: return
        if (s.step != Step.Ready || s.busy != null || measureJob?.isActive == true) return
        if (busy != null) _slice.update { it?.copy(busy = busy) }
        measureJob = scope.launch {
            try { val r = withContext(Dispatchers.Default) { f(item)?.let { it to item.mesh.measure(it) } }; if (r != null) _slice.update { n -> val i = n?.items?.find { it.id == item.id }; if (i == null) n else n.with(i.copy(matrix = r.first, shape = r.second)) } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { note("Model: ${e.message}"); say(e.message ?: "That didn't work.") }
            finally { if (busy != null) _slice.update { it?.copy(busy = null) } }
        }
    }

    fun startSlicing() {
        val s = _slice.value ?: return
        if (s.step != Step.Ready || !s.fits || s.busy != null || measureJob?.isActive == true) return
        _slice.value = s.copy(step = Step.Slicing, laying = false, moving = false, progress = 0, text = "Starting", error = null)
        SliceNotice.start(app)
        val t0 = System.currentTimeMillis()
        sliceJob = scope.launch {
            try {
                val res = withContext(Dispatchers.IO) { engineFiles(app).also { sliced.delete() } }
                val r = runEngine(app, sliceJson(res, sliceDir, sliced, File(sliceDir, "tmp"), s), "slice") { p, t -> _slice.update { it?.copy(progress = maxOf(p, it.progress), text = t) }; SliceNotice.progress(app, p) }
                note("Sliced in ${(System.currentTimeMillis() - t0) / 1000} s: ${r.optInt("layers")} layers, ${sliced.length()} bytes")
                _slice.update { it?.copy(progress = 99, text = "Drawing the preview") }
                val preview = withContext(Dispatchers.IO) { try { Preview.read(sliced) } catch (e: OutOfMemoryError) { throw IOException("The preview is too large to show.") } }
                val n = r.optJSONArray("notes")
                _slice.update { it?.copy(step = Step.Done, preview = preview, seconds = r.optInt("seconds"), grams = r.optDouble("grams"), meters = r.optDouble("meters"), supports = r.optBoolean("supports"), swaps = if (r.has("tower")) r.optInt("changes") else 0, swapSeconds = r.optInt("changes").let { n -> (r.optDouble("changeSeconds", 0.0) * n / (n + 1)).toInt() }, flushed = r.optDouble("flushed", 0.0), usedGrams = r.optJSONArray("used")?.let { a -> (0 until a.length()).map { a.getDouble(it) } }.orEmpty(), times = r.optJSONObject("times")?.let { o -> o.keys().asSequence().associateWith { k -> o.getDouble(k) } }.orEmpty(), notes = (0 until (n?.length() ?: 0)).map { i -> n!!.getString(i) }) }
                if (!visible) Alerts.post(app, "${s.fileName} ${if (s.items.size > 1) "are" else "is"} sliced", "Check the layers, then send it to the printer.")
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                note("Slicing: ${e.message}"); _slice.update { it?.copy(step = Step.Ready, error = e.message ?: "The slicer failed.") }
                if (!visible) Alerts.post(app, "Slicing stopped", e.message ?: "The slicer failed.")
            } finally { SliceNotice.stop(app) }
        }
    }
    fun editSlice() { if (_slice.value?.step == Step.Slicing) sliceJob?.cancel(); _slice.update { it?.copy(step = Step.Ready, preview = null, progress = 0) } }
    fun closeSlice() { sliceJob?.cancel(); measureJob?.cancel(); _slice.value = null }
    fun sendSliced() { val s = _slice.value ?: return; send(Incoming(Uri.fromFile(sliced), safeName(s.fileName))) { name ->
        _slice.value = null; val from = File(app.cacheDir, "sent.gcode")
        if (sliced.renameTo(from)) withContext(Dispatchers.IO) { try { sent.keep(name, s.inks.map { it.color }, s.usedGrams.takeIf { it.size == s.inks.size } ?: if (s.inks.size == 1) listOf(s.grams) else emptyList(), from) } catch (e: IOException) { note("Keeping the layers: ${e.message}") } finally { from.delete() } }
    } }
    fun saveSliced(to: Uri) = scope.launch {
        try { withContext(Dispatchers.IO) { app.contentResolver.openOutputStream(to, "wt")!!.use { o -> sliced.inputStream().use { it.copyTo(o) } } }; say("Saved") }
        catch (e: CancellationException) { throw e } catch (e: Exception) { note("Save: ${e.message}"); say("Couldn't save the file.") }
    }.let { }

    fun send(f: Incoming, onSent: suspend (String) -> Unit = {}) {
        incoming.value = null
        val c = _config.value ?: return
        if (settings.value.locked) { say("Controls are locked in Settings."); return }
        if (uploadJob?.isActive == true) { say("Another file is still being sent."); return }
        _upload.value = Upload(f.name, 0f)
        uploadJob = scope.launch {
            val tmp = File(app.cacheDir, "upload.gcode")
            try {
                withContext(Dispatchers.IO) { (app.contentResolver.openInputStream(f.uri) ?: throw IOException("Couldn't open that file.")).use { i -> tmp.outputStream().use { i.copyTo(it) } } }
                withTimeoutOrNull(15_000) { client.link.first { it is Link.Online } } ?: throw IOException("The printer isn't connected.")
                if (client.status.value?.jobActive == true) throw IOException("Wait until the current print is done, then send the file.")
                val existing = client.listFiles("local").map { it.name }.toSet()
                val name = if (f.name !in existing) f.name else (2..999).map { f.name.removeSuffix(".gcode") + " ($it).gcode" }.first { it !in existing }
                note("Sending $name, ${tmp.length()} bytes")
                uploadGcode(c.host, ports.http, c.accessCode, name, tmp) { p -> _upload.value = Upload(name, p) }
                say("Sent to the printer")
                onSent(name)
                delay(1000) // it reads the file's details before listing it
                val list = client.listFiles("local")
                _files.update { FilesState("local", files = list, disk = it.disk) }
                if (visible) openFile.value = list.find { it.name == name }
            } catch (e: CancellationException) { note("Upload cancelled"); throw e } catch (e: Exception) {
                note("Upload: ${e.message}"); say(e.message ?: "The upload failed.")
            } finally { tmp.delete(); _upload.value = null }
        }
    }
    fun cancelUpload() { uploadJob?.cancel() }

    // --- history, timelapse, photos ---

    fun loadHistory() {
        if (_history.value.loading) return
        _history.update { it.copy(loading = true, error = null) }
        scope.launch {
            try { val l = client.history(); _history.value = HistoryState(items = l) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { note("History: ${e.message}"); _history.update { it.copy(loading = false, error = "Couldn't load the print history. ${e.message}") } }
        }
    }

    fun makeVideo(p: PastPrint) = act("video") {
        if (client.status.value?.canStart != true) throw IOException("The printer can only do that between prints.")
        client.renderTimelapse(p.videoUrl)
        say("The printer is making the video. Refresh in a minute.")
    }

    fun saveVideo(p: PastPrint) {
        if ("save" in _busy.value) return
        val c = _config.value ?: return
        _busy.update { it + "save" }
        scope.launch {
            try {
                saveMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, p.name.removeSuffix(".gcode") + ".mp4", "video/mp4", Environment.DIRECTORY_MOVIES) { downloadFile(c.host, ports.http, c.accessCode, p.videoUrl, it) }
                say("Saved to Movies/Lantern")
            } catch (e: CancellationException) { throw e } catch (e: Exception) { note("Timelapse: ${e.message}"); say(e.message ?: "Couldn't save the video.") } finally { _busy.update { it - "save" } }
        }
    }

    /** Copies a print file from the printer to wherever the phone's file picker pointed, such as a USB drive plugged into the phone. */
    fun saveFile(file: PrintFile, to: Uri) {
        if ("save" in _busy.value) return
        val c = _config.value ?: return
        _busy.update { it + "save" }
        scope.launch {
            var ok = false
            try {
                val got = withContext(Dispatchers.IO) {
                    var n = 0L
                    (app.contentResolver.openOutputStream(to, "w") ?: throw IOException("Couldn't open that place on your phone.")).use { o ->
                        downloadFile(c.host, ports.http, c.accessCode, file.name, object : OutputStream() {
                            override fun write(b: Int) { o.write(b); n++ }
                            override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); n += len }
                        })
                    }
                    n
                }
                if (got == 0L || (file.size > 0 && got != file.size)) throw IOException("The copy came out incomplete. Try again.")
                ok = true; say("Copy saved")
            } catch (e: CancellationException) { throw e } catch (e: Exception) { note("Save a copy: ${e.message}"); say(e.message ?: "Couldn't save the copy.") } finally {
                // Never leave half a print file behind that looks like a good one.
                if (!ok) runCatching { android.provider.DocumentsContract.deleteDocument(app.contentResolver, to) }
                _busy.update { it - "save" }
            }
        }
    }

    fun savePhoto() {
        val bmp = (camera.value as? Cam.Frame)?.bitmap ?: return
        scope.launch {
            try {
                val shot = if (!settings.value.flipCamera) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(180f) }, false)
                saveMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Print ${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())}.jpg", "image/jpeg", Environment.DIRECTORY_PICTURES) { shot.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                say("Saved to Pictures/Lantern")
            } catch (e: CancellationException) { throw e } catch (e: Exception) { note("Photo: ${e.message}"); say("Couldn't save the photo.") }
        }
    }

    private suspend fun saveMedia(where: Uri, name: String, mime: String, folder: String, write: suspend (OutputStream) -> Unit) = withContext(Dispatchers.IO) {
        val r = app.contentResolver
        val uri = r.insert(where, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Lantern"); put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("Couldn't create the file.")
        try {
            r.openOutputStream(uri)!!.use { write(it) }
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) { r.delete(uri, null, null); throw e }
    }

    // --- diagnostics ---

    fun note(line: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _log.update { (it + "$t  $line").takeLast(300) }
    }

    /** What to send back when something doesn't work. The access code, serial number and MAC are stripped. */
    fun report(): String = redactSecrets(buildString {
        appendLine("Lantern ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE}, ${Build.MODEL}")
        client.info.value?.let { appendLine("${it.model}, firmware ${it.firmware}") }
        appendLine("Link: ${client.link.value}")
        appendLine("\n--- Log ---"); _log.value.forEach(::appendLine)
        appendLine("\n--- Last replies ---")
        client.raw.toSortedMap().forEach { (m, j) -> appendLine("$m: ${j.take(1500)}") }
    }, listOfNotNull(_config.value?.accessCode, _config.value?.serial, client.serial.value))
}
