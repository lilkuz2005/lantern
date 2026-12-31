package app.lantern.printer

import org.json.JSONObject
import kotlin.math.roundToInt

data class PrinterConfig(val host: String, val accessCode: String, val serial: String = "")

sealed interface Link {
    data object Off : Link
    data class Connecting(val step: String) : Link
    data object Online : Link
    /** Will try again by itself. */
    data class Retrying(val reason: String) : Link
    /** Needs the user to change something, e.g. the access code. */
    data class Blocked(val reason: String) : Link
}

enum class Phase { Idle, Active, Paused, Finished, Stopped, Busy }

data class PrinterStatus(
    val phase: Phase,
    val stateLabel: String,
    val fileName: String,
    val progress: Int,
    val layer: Int?,
    val totalLayers: Int?,
    val elapsedSec: Int?,
    val remainingSec: Int?,
    val nozzle: Double?, val nozzleTarget: Double?,
    val bed: Double?, val bedTarget: Double?,
    val chamber: Double?,
    val fans: List<Pair<String, Int>>,
    val lightOn: Boolean?,
    /** 0 silent, 1 balanced, 2 sport, 3 ludicrous. */
    val speedMode: Int?,
    val errorCodes: List<Int>,
) {
    val jobActive get() = phase == Phase.Active || phase == Phase.Paused
    val canStart get() = phase == Phase.Idle || phase == Phase.Finished || phase == Phase.Stopped
}

data class PrinterInfo(val name: String, val model: String, val firmware: String)
data class Tray(val canvasId: Int, val trayId: Int, val slot: Int, val color: String, val type: String, val name: String, val loaded: Boolean, val active: Boolean)
/** One color used by a file. [tool] is the T number in the G-code, not a Canvas slot. */
data class FileColor(val tool: Int, val color: String, val material: String)
data class PrintFile(val name: String, val size: Long, val layers: Int?, val printSec: Int?, val grams: Double?, val created: Long, val colors: List<FileColor>)
data class PastPrint(val id: String, val name: String, val begin: Long, val end: Long, val result: Int, val videoState: Int, val videoUrl: String) {
    val seconds get() = (end - begin).takeIf { begin > 0 && it in 1..2_000_000 }?.toInt()
}
data class Disk(val total: Long, val used: Long) {
    /** A Centauri Carbon 2 has answered with a small, nearly empty disk while its files took far more. That's some other part of its memory, not where prints go. */
    fun holds(files: Long) = used + used / 20 >= files
}

/** Turns the printer's JSON into the models above. Field names vary by firmware, so both spellings are read. */
object Parse {
    private fun JSONObject.obj(vararg names: String): JSONObject = names.firstNotNullOfOrNull { optJSONObject(it) } ?: JSONObject()
    private fun JSONObject.dbl(n: String): Double? = optDouble(n).takeUnless { it.isNaN() }
    private fun JSONObject.int(n: String): Int? = dbl(n)?.roundToInt()
    private fun JSONObject.str(n: String): String = if (isNull(n)) "" else optString(n)

    /** Merge a partial update into the last full status. */
    fun merge(base: JSONObject, patch: JSONObject) {
        for (k in patch.keys()) {
            val v = patch.get(k)
            val old = base.opt(k)
            if (v is JSONObject && old is JSONObject) merge(old, v) else base.put(k, v)
        }
    }

    fun status(r: JSONObject): PrinterStatus {
        val m = r.obj("machine_status")
        val p = r.obj("print_status")
        val ext = r.obj("extruder")
        val bed = r.obj("heater_bed")
        val fans = r.obj("fans")
        val code = m.optInt("status", -1)
        val sub = m.optInt("sub_status", 0)
        val file = p.str("filename").substringAfterLast('/')
        val fanList = listOf("fan" to "Part", "aux_fan" to "Aux", "box_fan" to "Chamber").mapNotNull { (k, label) ->
            fans.optJSONObject(k)?.int("speed")?.let { label to (it * 100.0 / 255).roundToInt().coerceIn(0, 100) }
        }
        val errs = m.optJSONArray("exception_status")
        return PrinterStatus(
            phase = phase(code, sub, file),
            stateLabel = label(code, sub),
            fileName = file,
            progress = (m.int("progress") ?: p.int("progress") ?: 0).coerceIn(0, 100),
            layer = p.int("current_layer"),
            totalLayers = p.int("total_layer")?.takeIf { it > 0 },
            elapsedSec = p.int("print_duration"),
            remainingSec = p.int("remaining_time_sec"),
            nozzle = ext.dbl("temperature"), nozzleTarget = ext.dbl("target"),
            bed = bed.dbl("temperature"), bedTarget = bed.dbl("target"),
            chamber = r.obj("ztemperature_sensor", "chamber").dbl("temperature"),
            fans = fanList,
            lightOn = r.optJSONObject("led")?.int("status")?.let { it > 0 },
            speedMode = r.obj("gcode_move_inf", "gcode_move").int("speed_mode")?.takeIf { it in 0..3 },
            errorCodes = (0 until (errs?.length() ?: 0)).mapNotNull { errs!!.optInt(it).takeIf { c -> c != 0 } },
        )
    }

    /** The speed arrives in mm per minute. */
    fun motion(r: JSONObject, at: Long): Motion { val g = r.obj("gcode_move_inf", "gcode_move"); return Motion(at, g.dbl("speed")?.takeIf { it >= 0 }?.div(60), g.dbl("e") ?: g.dbl("extruder"), g.dbl("z")) }

    fun phase(code: Int, sub: Int, file: String): Phase = when {
        code == 2 && sub == 2077 -> Phase.Finished
        code == 2 && sub == 2504 -> Phase.Stopped
        code == 2 && (sub == 2502 || sub == 2505) -> Phase.Paused
        code == 2 -> Phase.Active
        code == 1 -> Phase.Idle
        // Filament swaps, leveling and homing in the middle of a job show up as their own machine states.
        code in setOf(3, 4, 5, 10, 13) && file.isNotBlank() -> Phase.Active
        else -> Phase.Busy
    }

    fun label(code: Int, sub: Int): String = when (code) {
        0 -> "Starting up"
        1 -> "Ready"
        2 -> when (sub) {
            1045, 1096 -> "Heating nozzle"
            1405, 1906 -> "Heating bed"
            2077 -> "Print finished"
            2401 -> "Resuming"
            2501 -> "Pausing"
            2502, 2505 -> "Paused"
            2503 -> "Stopping"
            2504 -> "Print stopped"
            2801 -> "Homing"
            2901 -> "Leveling bed"
            else -> "Printing"
        }
        3, 4 -> when (sub) { 1143, 1144, 1145 -> "Unloading filament"; else -> "Loading filament" }
        5 -> "Leveling bed"
        6 -> "Calibrating heaters"
        7 -> "Testing vibration"
        8 -> "Self-check"
        9 -> "Updating firmware"
        10 -> "Homing"
        11 -> "Receiving file"
        12 -> "Making timelapse"
        13 -> "Working on extruder"
        14 -> "Emergency stop"
        15 -> "Recovering from power loss"
        else -> "Unknown state $code/$sub"
    }

    fun info(r: JSONObject) = PrinterInfo(
        name = r.str("hostname").ifBlank { "Printer" },
        model = r.str("machine_model"),
        firmware = r.obj("software_version").str("ota_version"),
    )

    fun trays(r: JSONObject): List<Tray> {
        val info = r.optJSONObject("canvas_info") ?: return emptyList()
        val list = info.optJSONArray("canvas_list") ?: return emptyList()
        val out = mutableListOf<Tray>()
        for (c in 0 until list.length()) {
            val canvas = list.optJSONObject(c) ?: continue
            if (canvas.optInt("connected", 1) == 0) continue
            val trays = canvas.optJSONArray("tray_list") ?: continue
            for (i in 0 until trays.length()) {
                val t = trays.optJSONObject(i) ?: continue
                val st = t.optInt("status")
                out += Tray(canvas.optInt("canvas_id", c), t.optInt("tray_id", i), out.size + 1, t.str("filament_color"), t.str("filament_type"), t.str("filament_name"), st != 0, st == 2)
            }
        }
        return out
    }

    fun files(r: JSONObject): List<PrintFile> {
        val a = r.optJSONArray("file_list") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .filter { it.str("type").lowercase() !in setOf("dir", "directory", "folder") && it.str("filename").isNotBlank() }
            .map { f ->
                val cm = f.optJSONArray("color_map")
                PrintFile(
                    f.str("filename"), f.optLong("size"),
                    f.int("layer")?.takeIf { it > 0 }, f.int("print_time")?.takeIf { it > 0 },
                    f.dbl("total_filament_used")?.takeIf { it > 0 },
                    f.optLong("create_time"),
                    (0 until (cm?.length() ?: 0)).mapNotNull { i -> cm!!.optJSONObject(i)?.let { FileColor(it.optInt("t", i), it.str("color"), it.str("name")) } },
                )
            }
    }

    fun history(r: JSONObject): List<PastPrint> {
        val a = r.optJSONArray("history_task_list") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
            PastPrint(it.str("task_id"), it.str("task_name").substringAfterLast('/'), it.optLong("begin_time"), it.optLong("end_time"),
                it.optInt("task_status"), it.optInt("time_lapse_video_status"), it.str("time_lapse_video_url"))
        }.sortedByDescending { it.begin }
    }

    /** Firmware versions may name these differently, so the total is matched loosely and either used or free is enough. Anything unclear gives null, never a guess. */
    fun disk(r: JSONObject): Disk? {
        val n = LinkedHashMap<String, Long>()
        fun walk(o: JSONObject, deep: Boolean) { for (k in o.keys()) when (val v = o.opt(k)) { is JSONObject -> if (deep) walk(v, false); is Number -> n.putIfAbsent(k.lowercase(), v.toLong()); is String -> v.toLongOrNull()?.let { n.putIfAbsent(k.lowercase(), it) } } }
        walk(r, true)
        fun find(vararg words: String) = n.entries.firstOrNull { e -> words.any { it in e.key } }?.value
        val total = find("total")?.takeIf { it >= 1L shl 26 } ?: return null // smaller than 64 MB means it isn't counted in bytes
        val free = find("free", "avail", "remain") ?: find("used")?.let { total - it } ?: return null
        return if (free in 0..total) Disk(total, total - free) else null
    }
}

/** The printer's own countdown. It can reach zero with layers still to go, and also says zero while it warms up. */
fun timeLeft(seconds: Int?, progress: Int): String? = if (seconds != null && seconds > 0) duration(seconds) else if (seconds != null && progress >= 95) "Almost done" else null
