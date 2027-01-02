package app.lantern.printer

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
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

    private fun toService(ctx: Context, action: String) = PendingIntent.getService(ctx, action.hashCode(), Intent(ctx, PrintMonitorService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)
    /** The watcher thinks the print failed. Shows what it saw, with buttons that work without opening the app. */
    fun failure(ctx: Context, picture: Bitmap, paused: Boolean, failed: Boolean, canPause: Boolean) {
        val text = if (paused) "Lantern paused it. Take a look." else if (failed) "Lantern couldn't pause it. Take a look now." else "The camera shows what looks like loose plastic. Take a look."
        channels(ctx).notify(3, Notification.Builder(ctx, EVENTS).setSmallIcon(R.drawable.ic_stat).setContentTitle("This print may have failed").setContentText(text).setContentIntent(open(ctx)).setAutoCancel(true)
            .picture(picture, text)
            .apply { if (!paused && canPause) addAction(Notification.Action.Builder(null, "Pause print", toService(ctx, PAUSE)).build()) }
            .addAction(Notification.Action.Builder(null, if (paused) "Not a problem, resume" else "Not a problem", toService(ctx, FINE)).build()).build())
    }
    /** Stays up while a print is waiting to start by itself. */
    fun timer(ctx: Context, t: TimedPrint) = channels(ctx).notify(5, Notification.Builder(ctx, PROGRESS).setSmallIcon(R.drawable.ic_stat).setContentTitle("${niceName(t.name)} starts around ${clock(t.at)}").setContentText("Keep this phone on and on your Wi-Fi.")
        .setContentIntent(open(ctx)).setOngoing(true).setOnlyAlertOnce(true).addAction(Notification.Action.Builder(null, "Cancel", TimerReceiver.cancelIntent(ctx)).build()).build())
    fun clearTimer(ctx: Context) = (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(5)
    fun clearFailure(ctx: Context) = (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(3)
    const val PAUSE = "app.lantern.printer.PAUSE"; const val FINE = "app.lantern.printer.FINE"

    private fun Notification.Builder.picture(b: Bitmap, text: String): Notification.Builder {
        val small = Bitmap.createScaledBitmap(b, 640, 640 * b.height / b.width, true)
        return setLargeIcon(small).setStyle(Notification.BigPictureStyle().bigPicture(small).bigLargeIcon(null as Bitmap?).setSummaryText(text))
    }
    /** The same alert can be posted again with a [picture] once the camera answers; it won't make a second sound. */
    fun post(ctx: Context, title: String, text: String, picture: Bitmap? = null) {
        channels(ctx).notify(2, Notification.Builder(ctx, EVENTS).setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text)
            .setContentIntent(open(ctx)).setAutoCancel(true).apply { if (picture != null) picture(picture, text).setOnlyAlertOnce(true) }.build())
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
        when (intent?.action) { Alerts.PAUSE -> hub.watch.pause(); Alerts.FINE -> hub.watch.dismiss() }
        // A button on an old alert, after the print ended: nothing left to watch.
        val timer = intent?.action == TimerReceiver.FIRE; if (timer) hub.timing.value = true
        if (intent?.action != null && !running && !timer) { stopSelf(); return START_NOT_STICKY }
        Alerts.channels(this)
        startForeground(1, current(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (timer) scope.launch { hub.runTimer() }
        if (running) return START_NOT_STICKY
        running = true
        hub.monitoring = true
        hub.connect()
        // Long enough for any single print; released in onDestroy.
        lock = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lantern:print").apply { setReferenceCounted(false); acquire(72 * 3600_000L) }
        scope.launch {
            var shown = ""
            combine(hub.client.status, hub.client.link, hub.settings, hub.timing) { s, l, set, t -> Triple(s, l, set) to t }.collect { (now, t) -> val (s, l, set) = now
                if (!t && (!set.alerts || l is Link.Blocked || (s != null && l is Link.Online && !s.jobActive && s.phase != Phase.Busy))) { stopSelf(); return@collect }
                if (s == null) return@collect
                val key = describe(s, l).toString()
                if (key != shown) { shown = key; (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(1, current()) }
            }
        }
        scope.launch { hub.watch.run() }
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

    private fun describe(s: PrinterStatus, l: Link) = "${niceName(s.fileName).ifBlank { "Print" }}, ${s.progress}%" to
        if (l !is Link.Online) "Reconnecting to the printer" else listOfNotNull(s.stateLabel, timeLeft(s.remainingSec, s.progress)?.let { if (s.remainingSec!! > 0) "$it left" else "almost done" }).joinToString(", ")

    private fun current(): Notification {
        val s = hub.client.status.value ?: return build(if (hub.timing.value) "Starting your timed print" else "Watching your print", "", null)
        if (hub.timing.value) return build("Starting your timed print", "", null)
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
