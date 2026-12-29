package app.lantern.printer

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** The native slicing engine (ElegooSlicer's, built for Android). Only ever loaded in the :slicer process. */
object Engine {
    interface Progress { fun onProgress(percent: Int, text: ByteArray) }
    init { System.loadLibrary("lanternslice") }
    external fun slice(job: ByteArray, cb: Progress): ByteArray
    external fun prepare(job: ByteArray, cb: Progress): ByteArray
    external fun orient(job: ByteArray, cb: Progress): ByteArray
    external fun cancel()
}

/**
 * Runs one slicing job in its own process. If the engine crashes or runs out of memory, Android ends only this
 * process; Lantern, its printer connection and print alerts carry on.
 */
class SliceService : Service() {
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { m ->
        when (m.what) {
            RUN -> run(m.data.getString("job")!!, m.data.getString("kind")!!, m.replyTo)
            CANCEL -> Engine.cancel()
        }
        true
    })
    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun run(job: String, kind: String, reply: Messenger) {
        fun send(what: Int, number: Int, text: String) { try { reply.send(Message.obtain(null, what, number, 0).apply { data = Bundle().apply { putString("text", text) } }) } catch (_: RemoteException) {} }
        var lastAt = 0L
        val cb = object : Engine.Progress {
            override fun onProgress(percent: Int, text: ByteArray) {
                val now = SystemClock.elapsedRealtime()
                synchronized(this) { if (now - lastAt < 200) return; lastAt = now }
                send(PROGRESS, percent, String(text))
            }
        }
        // The engine recurses deeply on complex shapes, so it gets a desktop-sized stack.
        Thread(null, {
            send(DONE, 0, try { String(when (kind) { "prepare" -> Engine.prepare(job.toByteArray(), cb); "orient" -> Engine.orient(job.toByteArray(), cb); else -> Engine.slice(job.toByteArray(), cb) }) }
                catch (e: Throwable) { JSONObject().put("ok", false).put("error", "The slicer couldn't start on this phone. ${e.message}").toString() })
        }, "slicer", 32L * 1024 * 1024).start()
    }

    /** Give all the engine's memory back at once. */
    override fun onDestroy() { super.onDestroy(); android.os.Process.killProcess(android.os.Process.myPid()) }

    companion object { const val RUN = 1; const val CANCEL = 2; const val PROGRESS = 3; const val DONE = 4 }
}

/** Keeps Lantern awake with a progress notification while it slices, so switching apps doesn't stall the job. */
class SliceNotice : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Alerts.channels(this)
        try { startForeground(3, build(this, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) } catch (_: Exception) { stopSelf() }
        if (!wanted) stopSelf()
        return START_NOT_STICKY
    }
    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }
    companion object {
        private var wanted = false
        private fun build(c: Context, p: Int) = Notification.Builder(c, Alerts.PROGRESS).setSmallIcon(R.drawable.ic_stat).setContentTitle("Slicing your model").setContentIntent(Alerts.open(c))
            .setOngoing(true).setOnlyAlertOnce(true).setProgress(100, p, false).build()
        fun start(c: Context) { wanted = true; runCatching { c.startForegroundService(Intent(c, SliceNotice::class.java)) } }
        fun progress(c: Context, p: Int) { if (wanted) runCatching { (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(3, build(c, p)) } }
        // Stopping before Android has delivered the start would crash the app, so onStartCommand also checks [wanted].
        fun stop(c: Context) { wanted = false; Handler(Looper.getMainLooper()).postDelayed({ if (!wanted) { c.stopService(Intent(c, SliceNotice::class.java)); (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(3) } }, 1500) }
    }
}

/** Runs a job in [SliceService] and waits for it. Cancelling the coroutine stops the engine. */
suspend fun runEngine(ctx: Context, job: JSONObject, kind: String, onProgress: (Int, String) -> Unit): JSONObject = withContext(Dispatchers.Main) {
    val answer = CompletableDeferred<String>()
    var service: Messenger? = null
    val replies = Messenger(Handler(Looper.getMainLooper()) { m ->
        when (m.what) {
            SliceService.PROGRESS -> if (!answer.isCompleted) onProgress(m.arg1, m.data.getString("text").orEmpty())
            SliceService.DONE -> answer.complete(m.data.getString("text")!!)
        }
        true
    })
    val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (service != null || answer.isCompleted) return // Android restarts a crashed service; don't run the job twice
            service = Messenger(binder)
            try { service!!.send(Message.obtain(null, SliceService.RUN).apply { replyTo = replies; data = Bundle().apply { putString("job", job.toString()); putString("kind", kind) } }) }
            catch (e: RemoteException) { answer.completeExceptionally(IOException("The slicer stopped unexpectedly.")) }
        }
        override fun onServiceDisconnected(name: ComponentName?) { answer.completeExceptionally(IOException("The slicer stopped unexpectedly. The model may be damaged or too complex.")) }
    }
    try {
        if (!ctx.bindService(Intent(ctx, SliceService::class.java), conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)) throw IOException("The slicer couldn't start.")
        val r = JSONObject(answer.await())
        if (!r.optBoolean("ok")) throw IOException(r.optString("error").ifBlank { "The slicer failed." })
        r
    } finally {
        if (!answer.isCompleted) runCatching { service?.send(Message.obtain(null, SliceService.CANCEL)) }
        runCatching { ctx.unbindService(conn) }
    }
}

// --- choices offered on the slicing screen ---

data class Quality(val preset: String, val name: String, val detail: String)
/** One color to print with: which filament preset and what it looks like. */
data class Ink(val filament: String, val color: String) { val material get() = Presets.types[filament] ?: Regex("PLA|PETG|TPU|ABS|ASA|PCTG|PC|PA|PVA|PET").find(filament)?.value ?: "" }
/** From [z] mm up, everything prints in [ink]. */
data class Change(val z: Float, val ink: Ink)
/** Colors for the parts of a two-color file: the slot closest to what the file asks for, else the next slot nobody uses yet. */
fun partInks(asked: List<String>, first: Ink, slots: List<Ink>): List<Ink> {
    val out = ArrayList<Ink>(); val spare = listOf("#F2F2F2", "#9AA7B2", "#D94A3A", "#3A7BD9")
    asked.forEachIndexed { i, c ->
        val free = slots.filter { it !in out }
        out += if (c.length >= 7) free.minByOrNull { colorDistance(it.color, c) } ?: Ink(first.filament, c.take(7))
            else if (i == 0) first else free.firstOrNull { it != first } ?: spare.map { Ink(first.filament, it) }.first { it !in out }
    }
    return out
}

/** [set] holds only what differs from Elegoo's presets, by the engine's own setting names. */
data class SliceOptions(val quality: String, val filament: String, val color: String, val set: Map<String, String> = emptyMap()) {
    /** Layer height in mm: what was typed, or the number the quality preset starts with. */
    val layer get() = (set["layer_height"] ?: quality.substringBefore("mm")).toFloatOrNull() ?: 0.2f
}
/** Choices saved under a name to use again. */
data class Profile(val name: String, val quality: String, val filament: String, val set: Map<String, String>)

class Setting(val key: String, val label: String, val tip: String, val unit: String, val type: String, val mode: Int, val min: Double?, val max: Double?, val values: List<String>, val labels: List<String>, val default: String, val page: String, val group: String) {
    fun show(v: String): String = when (type) { "bool" -> if (v == "1") "On" else "Off"; "choice" -> labels.getOrNull(values.indexOf(v)) ?: v; else -> if (unit.isBlank() || v.endsWith("%") || unit == "%") v else if (unit == "°") "$v°" else "$v ${unit.substringBefore(" or ")}" }
    /** The engine's spelling of what was typed, or null when it isn't allowed. */
    fun parse(text: String): String? {
        val t = text.trim().replace(',', '.'); val pct = t.endsWith("%"); val n = t.removeSuffix("%").trim().toDoubleOrNull() ?: return null
        if (!n.isFinite() || (pct && type != "percent" && type != "mixed") || (type == "int" && n % 1 != 0.0)) return null
        if (!(pct && type == "mixed") && ((min != null && n < min) || (max != null && n > max))) return null
        if (type == "mixed" && n < 0) return null
        val s = java.math.BigDecimal(n).setScale(5, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        return if (type == "percent" || pct) "$s%" else s
    }
    val range get() = when { min != null && max != null -> "From ${num(min)} to ${num(max)}"; min != null -> "${num(min)} or more"; max != null -> "Up to ${num(max)}"; else -> null }
    private fun num(d: Double) = if (d % 1 == 0.0) d.toLong().toString() else "%.2f".format(d)
}
class Group(val name: String, val settings: List<Setting>)
class Page(val name: String, val groups: List<Group>)

/** ElegooSlicer's settings, with what each of Elegoo's presets sets them to. Built by engine/make_settings.py. */
class Catalog(json: String) {
    val pages: List<Page>; val all: Map<String, Setting>; val filamentKeys: Set<String>
    private val process: JSONObject; private val filament: JSONObject
    init {
        val j = JSONObject(json); val d = j.getJSONObject("defs"); process = j.getJSONObject("process"); filament = j.getJSONObject("filament")
        fun JSONArray.strings() = (0 until length()).map { getString(it) }
        val fil = HashSet<String>()
        pages = j.getJSONArray("pages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map { p ->
            Page(p.getString("name"), p.getJSONArray("groups").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map { g ->
                Group(g.getString("name"), g.getJSONArray("keys").strings().map { k ->
                    if (p.optBoolean("filament")) fil += k
                    val o = d.getJSONObject(k)
                    Setting(k, o.getString("label"), o.getString("tip"), o.getString("unit"), o.getString("type"), o.getInt("mode"), if (o.has("min")) o.getDouble("min") else null, if (o.has("max")) o.getDouble("max") else null,
                        o.optJSONArray("values")?.strings().orEmpty(), o.optJSONArray("labels")?.strings().orEmpty(), o.optString("default"), p.getString("name"), g.getString("name"))
                })
            })
        }
        all = pages.flatMap { it.groups }.flatMap { it.settings }.associateBy { it.key }; filamentKeys = fil
    }
    fun preset(o: SliceOptions, key: String): String = (if (key in filamentKeys) filament.optJSONObject(o.filament) else process.optJSONObject(o.quality))?.optString(key)?.ifEmpty { null } ?: all.getValue(key).default
    fun value(o: SliceOptions, key: String) = o.set[key] ?: preset(o, key)
    fun with(o: SliceOptions, key: String, value: String): SliceOptions {
        val set = o.set.toMutableMap()
        if (value == preset(o, key)) set -= key else set[key] = value
        // A spiral vase is one thin wall with nothing inside; the engine insists on these.
        if (key == "spiral_mode" && value == "1") { set -= listOf("alternate_extra_wall"); set += mapOf("wall_loops" to "1", "top_shell_layers" to "0", "sparse_infill_density" to "0%", "enable_support" to "0") }
        if (key == "spiral_mode" && value == "0") set -= listOf("wall_loops", "top_shell_layers", "sparse_infill_density")
        return o.copy(set = set)
    }
}

fun profileJson(l: List<Profile>) = JSONArray(l.map { JSONObject().put("name", it.name).put("quality", it.quality).put("filament", it.filament).put("set", JSONObject(it.set)) }).toString()
fun profiles(s: String?): List<Profile> = runCatching { val a = JSONArray(s ?: "[]"); (0 until a.length()).map { a.getJSONObject(it) }.map { o -> val m = o.getJSONObject("set"); Profile(o.getString("name"), o.getString("quality"), o.getString("filament"), m.keys().asSequence().associateWith { m.getString(it) }) } }.getOrDefault(emptyList())

/** A filament preset: what it's made of, and which nozzle sizes it's offered for. */
class Filament(val preset: String, val type: String, val nozzles: List<String>) {
    val name = preset.substringBefore(" @")
    /** Polymaker sells under several names; everyone else puts the brand first. */
    val brand = name.substringBefore(' ').let { if (it in listOf("PolyLite", "PolyTerra", "Panchroma", "Fiberon")) "Polymaker" else if (it == "Eolas") "Eolas Prints" else it }
}
/** What counts as the same plastic when colors are mixed: PLA-CF and PLA do, PLA and PETG don't. */
fun material(type: String) = Regex("PLA|PETG|PCTG|TPU|TPE|ABS|ASA|PPA|PVA|PHA|PC|PA|PET|PP|PE").find(type)?.value ?: type
/** The nozzle size a quality preset was made for: "0.30mm Standard @Elegoo CC2 0.6 nozzle" is for 0.6. */
fun nozzleOf(quality: String) = Regex("""(\d\.\d) nozzle$""").find(quality)?.groupValues?.get(1) ?: "0.4"

/** Elegoo's own presets and the filament library ElegooSlicer shares between printers, read from the bundled lists so the names always match the engine's. */
class Presets(index: String, library: String) {
    constructor(ctx: Context) : this(ctx.assets.open("engine/profiles/Elegoo.json").bufferedReader().use { it.readText() }, ctx.assets.open("engine/filaments.json").bufferedReader().use { it.readText() })
    val qualities: List<Quality>
    val filaments: List<Filament>
    init {
        val names = JSONObject(index).getJSONArray("process_list").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("name") } }.filter { it.endsWith(" nozzle") }
        qualities = names.sorted().map { n ->
            val short = n.substringBefore(" @"); val mm = short.substringBefore(' ')
            Quality(n, when (short.substringAfter(' ')) { "Extra Fine" -> "Finest"; "Fine" -> "Fine"; "Optimal" -> "Detailed"; "Standard" -> "Standard"; "Strength" -> "Strong"; "Draft" -> "Fast"; else -> "Fastest" }, mm.replace("mm", " mm"))
        }
        val a = JSONArray(library)
        filaments = (0 until a.length()).map { a.getJSONObject(it) }.map { o -> Filament(o.getString("name"), o.getString("type"), o.getJSONArray("nozzles").let { z -> (0 until z.length()).map(z::getString) }) }
            .sortedWith(compareBy({ when (it.brand) { "Elegoo" -> 0; "Generic" -> 1; else -> 2 } }, { it.brand.lowercase() }, { it.name.lowercase() }))
        types = filaments.associate { it.preset to material(it.type) }
    }
    val nozzles = qualities.map { nozzleOf(it.preset) }.distinct().sorted()
    fun qualities(nozzle: String) = qualities.filter { nozzleOf(it.preset) == nozzle }
    fun filaments(nozzle: String) = filaments.filter { nozzle in it.nozzles }
    /** The same filament for another nozzle size, or plain PLA when there's nothing like it. */
    fun fit(preset: String, nozzle: String): String {
        val l = filaments(nozzle); val name = preset.substringBefore(" @")
        return (l.find { it.preset == preset } ?: l.find { it.name == name } ?: l.first { it.preset == PLA }).preset
    }
    /** The preset for what a Canvas slot reports, or null when nothing really fits. */
    fun forTray(t: Tray, nozzle: String): String? {
        fun clean(s: String) = s.lowercase().replace("elegoo", "").trim()
        val l = filaments(nozzle); val name = clean(t.name); val type = clean(t.type)
        return (l.find { name.isNotEmpty() && clean(it.name) == name } ?: l.find { type.isNotEmpty() && clean(it.name) == type } ?: l.find { type.isNotEmpty() && it.name.lowercase() == "generic $type" })?.preset
    }
    companion object {
        const val PLA = "Elegoo PLA @ECC2"
        /** Filled in once the list is read; names say it too, for anything not on the list. */
        @Volatile var types: Map<String, String> = emptyMap()
    }
}
/** Every word typed has to be somewhere in the name, brand or type. */
fun List<Filament>.search(text: String): List<Filament> { val w = text.lowercase().split(' ').filter { it.isNotEmpty() }; return filter { f -> val all = "${f.brand} ${f.name} ${f.type}".lowercase(); w.all { it in all } } }

fun sliceJson(res: File, dir: File, out: File, temp: File, s: SliceState): JSONObject = JSONObject()
    .put("resources", res.path).put("output", out.path).put("temp", temp.path)
    .put("process", s.options.quality).put("filaments", JSONArray(s.inks.map { JSONObject().put("preset", it.filament).put("color", it.color) })).put("overrides", JSONObject(s.options.set))
    .put("changes", JSONArray(s.used.map { JSONObject().put("z", it.z.toDouble()).put("tool", s.inks.indexOf(it.ink) + 1) }))
    .also { j -> s.tower?.let { t -> j.put("tower", JSONArray(t.map { it.toDouble() })) } }
    .put("items", JSONArray(s.items.map { i -> JSONObject().put("model", i.file(dir).path).put("tool", s.inks.indexOf(i.inks[0]) + 1).also { o -> if (i.inks.size > 1) o.put("parts", JSONArray(i.inks.mapIndexed { n, k -> JSONObject().put("model", i.file(dir).path + ".${n + 1}.stl").put("tool", s.inks.indexOf(k) + 1) })) }
        .put("matrix", JSONArray(i.matrix.map { it.toDouble() })).put("offsets", JSONArray(s.spots(i).map { p -> JSONArray(p.map { it.toDouble() }) })) }))

/** Copies the presets out of the app package once per version; the engine reads ordinary files. */
fun engineFiles(ctx: Context): File {
    val dir = File(ctx.filesDir, "engine-${BuildConfig.VERSION_CODE}")
    if (File(dir, "ok").exists()) return dir
    ctx.filesDir.listFiles { f -> f.name.startsWith("engine-") }?.forEach { it.deleteRecursively() }
    fun copy(path: String, to: File) {
        val kids = ctx.assets.list(path)!!
        if (kids.isEmpty()) { to.parentFile!!.mkdirs(); ctx.assets.open(path).use { i -> to.outputStream().use { i.copyTo(it) } } } else kids.forEach { copy("$path/$it", File(to, it)) }
    }
    copy("engine", dir); File(dir, "ok").createNewFile()
    return dir
}
