package app.lantern.printer

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** A print that starts by itself later. [known] is every print in the printer's history when it was set; any other one later means the plate may not be empty. */
data class TimedPrint(val storage: String, val name: String, val size: Long, val seconds: Int?, val at: Long, val slots: Map<Int, Tray>?, val leveling: Boolean, val timelapse: Boolean, val known: Set<String>) {
    val end get() = seconds?.let { at + (it + Plan.prep(leveling)) * 1000L }
    fun json(): String = JSONObject().put("storage", storage).put("name", name).put("size", size).putOpt("seconds", seconds).put("at", at).put("leveling", leveling).put("timelapse", timelapse).put("known", JSONArray(known.toList()))
        .putOpt("slots", slots?.let { m -> JSONArray(m.map { (t, x) -> JSONObject().put("t", t).put("canvas", x.canvasId).put("tray", x.trayId).put("slot", x.slot).put("color", x.color).put("type", x.type).put("name", x.name) }) }).toString()
    companion object {
        fun read(s: String?): TimedPrint? = runCatching { val j = JSONObject(s ?: return null)
            TimedPrint(j.getString("storage"), j.getString("name"), j.getLong("size"), if (j.has("seconds")) j.getInt("seconds") else null, j.getLong("at"), j.optJSONArray("slots")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.associate { o ->
                o.getInt("t") to Tray(o.getInt("canvas"), o.getInt("tray"), o.getInt("slot"), o.getString("color"), o.getString("type"), o.getString("name"), true, false) } }, j.getBoolean("leveling"), j.getBoolean("timelapse"), j.getJSONArray("known").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }) }.getOrNull()
    }
}

/** When to start. [later] means the time asked for was too soon today, so this is for the day after. */
class Plan(val start: Long, val end: Long?, val later: Boolean) {
    companion object {
        /** Rough time before the first layer: heating up, and leveling when that's on. */
        fun prep(leveling: Boolean) = if (leveling) 8 * 60 else 4 * 60
        /** [finish] aims for the print to end at the given time instead of starting then. */
        fun of(now: Long, hour: Int, minute: Int, finish: Boolean, seconds: Int?, leveling: Boolean, zone: ZoneId = ZoneId.systemDefault()): Plan {
            val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate(); val whole = (seconds ?: 0) + prep(leveling)
            fun at(n: Long) = day.plusDays(n).atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()
            val next = if (at(0) > now) 0L else 1L; var n = next
            if (finish) while (at(n) - whole * 1000L < now + 60_000) n++
            val start = if (finish) at(n) - whole * 1000L else at(n)
            return Plan(start, seconds?.let { start + whole * 1000L }, n > next)
        }
    }
}

/** Why a timed print must not start now, or null when everything is as it was. When something can't be confirmed, the answer is no. */
fun TimedPrint.refusal(now: Long, s: PrinterStatus?, trays: List<Tray>, files: List<PrintFile>, history: List<PastPrint>, locked: Boolean): String? = when {
    now > at + 30 * 60_000 -> "Your phone was more than half an hour late, so Lantern left it alone."
    locked -> "Controls are locked in Lantern's settings."
    s == null || !s.canStart -> "The printer was busy or not ready."
    s.errorCodes.isNotEmpty() -> "The printer shows an error. Check its screen."
    history.any { it.id !in known } -> "Something else was printed after you set the timer, so the plate may not be empty."
    files.none { it.name == name && (size <= 0 || it.size == size) } -> "The file isn't on the printer anymore, or it was replaced."
    slots != null && slots.values.any { w -> trays.none { it.canvasId == w.canvasId && it.trayId == w.trayId && it.loaded && it.color.equals(w.color, true) && it.type == w.type } } -> "The filament in the Canvas changed since you set the timer."
    else -> null
}

class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val hub = (ctx.applicationContext as LanternApplication).hub
        when (i.action) {
            FIRE -> try { ctx.startForegroundService(Intent(ctx, PrintMonitorService::class.java).setAction(FIRE)) }
                catch (e: Exception) { hub.note("Timer: ${e.message}"); hub.missTimer("Android didn't let Lantern start it.") }
            CANCEL -> hub.cancelTimer()
            else -> hub.rearm() // the phone restarted or Lantern was updated, which clears alarms
        }
    }
    companion object {
        const val FIRE = "app.lantern.printer.TIMER"; const val CANCEL = "app.lantern.printer.TIMER_CANCEL"
        private fun intent(c: Context, a: String) = PendingIntent.getBroadcast(c, a.hashCode(), Intent(c, TimerReceiver::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun cancelIntent(c: Context) = intent(c, CANCEL)
        private fun alarms(c: Context) = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        fun allowed(c: Context) = Build.VERSION.SDK_INT < 31 || alarms(c).canScheduleExactAlarms()
        /** An alarm-clock alarm is the one kind Android never delays, even when the phone has been asleep for hours. */
        fun set(c: Context, at: Long) = alarms(c).setAlarmClock(AlarmManager.AlarmClockInfo(at, Alerts.open(c)), intent(c, FIRE))
        fun clear(c: Context) = alarms(c).cancel(intent(c, FIRE))
    }
}

/** "3:10 AM", with "tomorrow" or the weekday when it isn't today. */
fun clock(at: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    val d = Instant.ofEpochMilli(at).atZone(zone); val days = java.time.temporal.ChronoUnit.DAYS.between(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), d.toLocalDate())
    val t = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).apply { timeZone = java.util.TimeZone.getTimeZone(zone) }.format(java.util.Date(at))
    return when (days) { 0L -> t; 1L -> "$t tomorrow"; else -> "$t on ${d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault())}" }
}
