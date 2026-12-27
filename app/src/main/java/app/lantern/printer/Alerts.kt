package app.lantern.printer

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

object Alerts {
    const val PROGRESS = "progress"
    private const val EVENTS = "events"

    fun channels(ctx: Context) = (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).apply {
        createNotificationChannel(NotificationChannel(PROGRESS, "Print progress", NotificationManager.IMPORTANCE_LOW))
        createNotificationChannel(NotificationChannel(EVENTS, "Print finished or needs attention", NotificationManager.IMPORTANCE_HIGH))
    }
    fun open(ctx: Context): PendingIntent = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    fun post(ctx: Context, title: String, text: String) {
        channels(ctx).notify(2, Notification.Builder(ctx, EVENTS).setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text)
            .setContentIntent(open(ctx)).setAutoCancel(true).build())
    }
}

/** Keeps the connection open while a print runs, shows its progress, and ends by itself when the print does. */
class PrintMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lock: PowerManager.WakeLock? = null
    private var running = false
    private val hub get() = (application as LanternApplication).hub

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Alerts.channels(this)
        startForeground(1, current(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (running) return START_NOT_STICKY
        running = true
        hub.monitoring = true
        hub.connect()
        // Long enough for any single print; released in onDestroy.
        lock = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lantern:print").apply { setReferenceCounted(false); acquire(72 * 3600_000L) }
        scope.launch {
            var shown = ""
            combine(hub.client.status, hub.client.link, hub.settings) { s, l, set -> Triple(s, l, set) }.collect { (s, l, set) ->
                if (!set.alerts || l is Link.Blocked || (s != null && l is Link.Online && !s.jobActive && s.phase != Phase.Busy)) { stopSelf(); return@collect }
                if (s == null) return@collect
                val key = describe(s, l).toString()
                if (key != shown) { shown = key; (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(1, current()) }
            }
        }
        scope.launch {
            var offline = 0
            while (isActive) {
                delay(30_000)
                offline = if (hub.client.link.value is Link.Online) 0 else offline + 1
                if (offline == 6) Alerts.post(this@PrintMonitorService, "Lost contact with the printer", "It hasn't answered for 3 minutes. The print may still be running.")
            }
        }
        return START_NOT_STICKY
    }

    private fun describe(s: PrinterStatus, l: Link) = "${s.fileName.removeSuffix(".gcode").ifBlank { "Print" }}, ${s.progress}%" to
        if (l !is Link.Online) "Reconnecting to the printer" else listOfNotNull(s.stateLabel, timeLeft(s.remainingSec, s.progress)?.let { if (s.remainingSec!! > 0) "$it left" else "almost done" }).joinToString(", ")

    private fun current(): Notification {
        val s = hub.client.status.value ?: return build("Watching your print", "", null)
        val (title, text) = describe(s, hub.client.link.value)
        return build(title, text, s.progress)
    }

    private fun build(title: String, text: String, progress: Int?): Notification =
        Notification.Builder(this, Alerts.PROGRESS).setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text)
            .setContentIntent(Alerts.open(this)).setOngoing(true).setOnlyAlertOnce(true).apply { progress?.let { setProgress(100, it, false) } }.build()

    override fun onDestroy() {
        scope.cancel()
        lock?.release()
        hub.monitoring = false
        if (!hub.visible) hub.releaseIfUnused()
        super.onDestroy()
    }
}
