package app.lantern.printer

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import org.eclipse.paho.client.mqttv3.*
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlin.random.Random

/** Problems that retrying can't fix. */
class BlockedException(message: String) : IOException(message)
class PrinterReplyException(val code: Int) : IOException(when (code) {
    1000 -> "The printer refused the access code."
    1003 -> "The printer didn't accept that request (code 1003)."
    1009 -> "The printer is busy. Try again when it's ready."
    1010 -> "There's no print running."
    1007 -> "The printer couldn't delete that file."
    else -> "The printer answered with error $code."
})
/** The command was sent once and may still have worked; it must not be repeated blindly. */
class NoAnswerException : IOException("The printer hasn't confirmed yet. Check its status before trying again.")

/**
 * Talks to a Centauri Carbon 2 in LAN Only mode: MQTT 3.1.1 on 1883, user "elegoo", password = access code.
 * [request] only sends [READ_METHODS] and may repeat them. Everything that changes the printer goes through the
 * named functions under "controls", which check their values and never send start, pause, stop or delete twice.
 */
class PrinterClient(private val log: (String) -> Unit, private val ports: Ports = Ports()) {
    data class Ports(val mqtt: Int = 1883, val http: Int = 80, val udp: Int = 52700)

    companion object {
        const val ATTRIBUTES = 1001
        const val STATUS = 1002
        const val VIDEO = 1042
        const val FILES = 1044
        const val THUMBNAIL = 1045
        const val DETAIL = 1046
        const val DISK = 1048
        const val CANVAS = 2005
        const val HISTORY = 1036
        val READ_METHODS = setOf(HISTORY, ATTRIBUTES, STATUS, VIDEO, FILES, THUMBNAIL, DETAIL, DISK, CANVAS)
        const val MAX_NOZZLE = 300
        const val MAX_BED = 110
        private const val SPACING_MS = 500L // the printer silently drops bursts of requests
    }

    private class Session(val mqtt: MqttAsyncClient, val base: String) {
        val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
    }

    private val _link = MutableStateFlow<Link>(Link.Off)
    val link: StateFlow<Link> = _link.asStateFlow()
    private val _status = MutableStateFlow<PrinterStatus?>(null)
    val status: StateFlow<PrinterStatus?> = _status.asStateFlow()
    private val _info = MutableStateFlow<PrinterInfo?>(null)
    val info: StateFlow<PrinterInfo?> = _info.asStateFlow()
    private val _trays = MutableStateFlow<List<Tray>>(emptyList())
    val trays: StateFlow<List<Tray>> = _trays.asStateFlow()
    private val _serial = MutableStateFlow("")
    val serial: StateFlow<String> = _serial.asStateFlow()

    /** Last raw answer per method, for the diagnostics report. */
    val raw = ConcurrentHashMap<Int, String>()

    @Volatile private var session: Session? = null
    private val sendLock = Mutex()
    private val urgent = AtomicInteger(0)
    private var lastSend = 0L
    private val ids = AtomicInteger(0)

    /** Runs until cancelled, reconnecting as needed. */
    suspend fun run(cfg: PrinterConfig) {
        var failures = 0
        try {
            while (true) {
                try {
                    connectOnce(cfg) { failures = 0 }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: BlockedException) {
                    log("Stopped: ${e.message}")
                    _link.value = Link.Blocked(e.message!!)
                    awaitCancellation()
                } catch (e: Exception) {
                    failures++
                    val why = explain(e)
                    log("Connection problem: ${e.javaClass.simpleName}: ${e.message}")
                    _link.value = Link.Retrying(why)
                }
                delay(minOf(2000L * failures.coerceAtLeast(1), 15_000L))
            }
        } finally {
            _link.value = Link.Off
        }
    }

    private suspend fun connectOnce(cfg: PrinterConfig, onOnline: () -> Unit) = coroutineScope {
        _link.value = Link.Connecting("Finding the printer")
        val sn = cfg.serial.ifBlank { _serial.value }.ifBlank { findSerial(cfg) }
        _serial.value = sn

        _link.value = Link.Connecting("Signing in")
        val clientId = "1_PC_${Random.nextInt(1000, 10000)}"
        val requestId = "${clientId}_req"
        val base = "elegoo/$sn"
        val s = Session(newMqtt(cfg, clientId), "$base/$clientId")
        val incoming = Channel<Pair<String, String>>(Channel.UNLIMITED)
        val registered = CompletableDeferred<String>()
        val merged = JSONObject()
        var haveFull = false
        var lastPush = 0L

        s.mqtt.setCallback(object : MqttCallback {
            override fun connectionLost(cause: Throwable?) { incoming.close(IOException("The printer closed the connection", cause)) }
            override fun messageArrived(topic: String, m: MqttMessage) { incoming.trySend(topic to String(m.payload, Charsets.UTF_8)) }
            override fun deliveryComplete(token: IMqttDeliveryToken?) {}
        })
        try {
            mqttConnect(s.mqtt, cfg)
            log("MQTT signed in")
            // Every message is handled on this one coroutine, so `merged` needs no locking.
            val reader = launch(Dispatchers.Default) {
                for ((topic, text) in incoming) {
                    val j = runCatching { JSONObject(text) }.getOrNull() ?: continue
                    if (topic.endsWith("/register_response")) { registered.complete(j.optString("error", "ok")); continue }
                    val result = j.optJSONObject("result")
                    when (val method = j.optInt("method", -1)) {
                        6000 -> if (result != null) {
                            raw[6000] = text
                            lastPush = System.currentTimeMillis()
                            if (haveFull) { Parse.merge(merged, result); emitStatus(merged) }
                        }
                        6008 -> {}
                        else -> if (topic == "${s.base}/api_response" && result != null) {
                            raw[method] = text
                            if (method == STATUS && result.optInt("error_code") == 0) {
                                merged.keys().asSequence().toList().forEach(merged::remove)
                                Parse.merge(merged, result)
                                haveFull = true
                                emitStatus(merged)
                            }
                            s.pending.remove(j.optInt("id", -1))?.complete(result)
                        }
                    }
                }
            }
            withContext(Dispatchers.IO) {
                s.mqtt.subscribe(arrayOf("$base/$requestId/register_response", "${s.base}/api_response", "$base/api_status"), IntArray(3)).waitForCompletion(8000)
                publish(s.mqtt, "$base/api_register", JSONObject().put("client_id", clientId).put("request_id", requestId))
            }
            _link.value = Link.Connecting("Registering this device")
            when (val answer = withTimeoutOrNull(8000) { registered.await() }) {
                null -> { _serial.value = ""; throw IOException("The printer didn't answer the registration request. If you typed a serial number, check it.") }
                "ok", "already registered" -> log("Registered")
                "too many clients" -> throw IOException("Too many apps are connected to the printer. Close the slicer or Printer Tools.")
                else -> throw IOException("The printer refused registration: $answer")
            }
            session = s
            request(STATUS)
            _link.value = Link.Online
            onOnline()
            launch {
                runCatchingLogged("printer info") { _info.value = Parse.info(request(ATTRIBUTES)) }
                runCatchingLogged("Canvas") { _trays.value = Parse.trays(request(CANVAS)) }
                runCatchingLogged("layer count") { fillLayers() }
            }
            var tick = 0
            while (isActive) {
                delay(10_000)
                if (!reader.isActive) break
                withContext(Dispatchers.IO) { publish(s.mqtt, "${s.base}/api_request", JSONObject().put("type", "PING")) }
                tick++
                if (System.currentTimeMillis() - lastPush > 10_000 || tick % 6 == 0) request(STATUS)
                runCatchingLogged("layer count") { fillLayers() }
                if (tick % 3 == 0) runCatchingLogged("Canvas") { _trays.value = Parse.trays(request(CANVAS)) }
            }
        } finally {
            session = null
            s.pending.values.forEach { it.completeExceptionally(IOException("Disconnected")) }
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { s.mqtt.disconnectForcibly(200, 500) }
                runCatching { s.mqtt.close(true) }
            }
        }
    }

    // Some firmware leaves total_layer out of the status, so it is read once from the file's details.
    private val layerCounts = ConcurrentHashMap<String, Int>()

    /** Kept apart from [status], because it changes with every message. */
    val motion = MutableSharedFlow<Motion>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private fun emitStatus(full: JSONObject) {
        val s = Parse.status(full)
        _status.value = if (s.totalLayers == null) s.copy(totalLayers = layerCounts[s.fileName]?.takeIf { it > 0 }) else s
        motion.tryEmit(Parse.motion(full, System.currentTimeMillis()))
    }

    private suspend fun fillLayers() {
        val s = _status.value ?: return
        if (!s.jobActive || s.totalLayers != null || s.fileName.isBlank() || layerCounts.containsKey(s.fileName)) return
        layerCounts[s.fileName] = 0 // ask only once per file
        val n = request(DETAIL, JSONObject().put("storage_media", "local").put("filename", s.fileName)).optInt("layer")
        layerCounts[s.fileName] = n
        _status.value = _status.value?.copy(totalLayers = n.takeIf { it > 0 })
    }

    private suspend fun runCatchingLogged(what: String, block: suspend () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { log("Couldn't read $what: ${e.message}") }
    }

    suspend fun request(method: Int, params: JSONObject = JSONObject(), timeoutMs: Long = 8_000): JSONObject {
        require(method in READ_METHODS) { "Method $method changes the printer and must use a control function" }
        // The printer silently drops requests when it is busy. These are all reads, so asking twice is safe.
        val r = attempt(method, params, timeoutMs) ?: attempt(method, params, timeoutMs)
            ?: throw IOException("The printer didn't answer request $method")
        val code = r.optInt("error_code", 0)
        if (code != 0) throw PrinterReplyException(code)
        return r
    }

    // --- controls ---

    /** Sends once. With [repeatable] (setting the same value twice is harmless) a lost request is sent again. */
    private suspend fun command(method: Int, params: JSONObject = JSONObject(), repeatable: Boolean = false, timeoutMs: Long = 10_000): JSONObject {
        urgent.incrementAndGet()
        try {
            log("Control $method $params")
            val r = attempt(method, params, if (repeatable) 4_000 else timeoutMs, first = true)
                ?: (if (repeatable) attempt(method, params, timeoutMs, first = true) else null)
                ?: throw NoAnswerException()
            val code = r.optInt("error_code", 0)
            if (code != 0) throw PrinterReplyException(code)
            return r
        } finally { urgent.decrementAndGet() }
    }

    suspend fun pause() { command(1021) }
    suspend fun stop() { command(1022) }
    /** The printer reheats and moves back before it answers, which can take minutes, so silence is normal here. */
    suspend fun resume() { try { command(1023, timeoutMs = 4_000) } catch (_: NoAnswerException) {} }

    suspend fun light(on: Boolean) { command(1029, JSONObject().put("power", if (on) 1 else 0), repeatable = true) }
    suspend fun speed(mode: Int) {
        require(mode in 0..3)
        command(1031, JSONObject().put("mode", mode), repeatable = true)
    }
    suspend fun nozzle(c: Int) { require(c in 0..MAX_NOZZLE); command(1028, JSONObject().put("extruder", c), repeatable = true) }
    suspend fun bed(c: Int) { require(c in 0..MAX_BED); command(1028, JSONObject().put("heater_bed", c), repeatable = true) }
    /** [fan] is fan, aux_fan or box_fan. The printer counts 0..255. */
    suspend fun fan(fan: String, percent: Int) {
        require(fan in setOf("fan", "aux_fan", "box_fan") && percent in 0..100)
        command(1030, JSONObject().put(fan, (percent * 255 / 100.0).roundToInt()), repeatable = true)
    }

    /**
     * [slots] maps every tool in the file to a Canvas slot; null lets the printer choose. A partial map is dangerous:
     * the printer accepts it and silently prints from the first slot, so callers must cover every tool.
     * Leveling and timelapse are always sent, because the printer otherwise repeats whatever the last job used.
     */
    suspend fun startPrint(storage: String, file: String, leveling: Boolean, timelapse: Boolean, slots: Map<Int, Tray>?) {
        val map = JSONArray()
        slots?.toSortedMap()?.forEach { (tool, t) -> map.put(JSONObject().put("t", tool).put("canvas_id", t.canvasId).put("tray_id", t.trayId)) }
        val config = JSONObject().put("slot_map", map).put("printer_check", leveling).put("delay_video", timelapse)
        command(1020, JSONObject().put("storage_media", storage).put("filename", file).put("config", config), timeoutMs = 15_000)
    }

    /** True once the file is really gone from the list; an "ok" reply alone isn't proof. */
    suspend fun remove(storage: String, file: String) { command(1047, JSONObject().put("storage_media", storage).put("file_path", JSONArray().put(file))) }
    suspend fun delete(storage: String, file: String): Boolean {
        remove(storage, file)
        return listFiles(storage).none { it.name == file }
    }

    suspend fun history(): List<PastPrint> = Parse.history(request(HISTORY, timeoutMs = 15_000))
    /** Asks for a video from raw frames. The reply only means "started". */
    suspend fun renderTimelapse(url: String) { require(url.startsWith("picture/")); command(1051, JSONObject().put("url", url)) }

    private suspend fun attempt(method: Int, params: JSONObject, timeoutMs: Long, first: Boolean = false): JSONObject? {
        val s = session ?: throw IOException("Not connected")
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<JSONObject>()
        s.pending[id] = answer
        try {
            // Let a waiting control (Stop, above all) go ahead of queued reads such as file previews.
            while (true) {
                while (!first && urgent.get() > 0) delay(50)
                sendLock.lock()
                if (first || urgent.get() == 0) break
                sendLock.unlock()
            }
            val quick = try {
                val wait = lastSend + SPACING_MS - System.currentTimeMillis()
                if (wait > 0) delay(wait)
                withContext(Dispatchers.IO) {
                    publish(s.mqtt, "${s.base}/api_request", JSONObject().put("id", id).put("method", method).put("params", params))
                }
                // Hold the line until this one is answered, but don't let a slow reply block everything else.
                val early = withTimeoutOrNull(2_000) { answer.await() }
                lastSend = System.currentTimeMillis()
                early
            } finally { sendLock.unlock() }
            return quick ?: withTimeoutOrNull(timeoutMs - 2_000) { answer.await() }
        } finally {
            s.pending.remove(id)
        }
    }

    suspend fun listFiles(storage: String): List<PrintFile> {
        val all = LinkedHashMap<String, PrintFile>()
        while (true) {
            val params = JSONObject().put("storage_media", storage).put("offset", all.size).put("limit", 100)
            if (storage == "u-disk") params.put("dir", "/")
            val r = request(FILES, params, 15_000)
            val before = all.size
            Parse.files(r).forEach { all[it.name] = it }
            val received = r.optJSONArray("file_list")?.length() ?: 0
            // Stop on the last page, or if this firmware ignores offset and repeats itself.
            if (all.size == before || received < 100 || all.size >= r.optInt("total", Int.MAX_VALUE)) break
        }
        return all.values.toList()
    }

    suspend fun disk(storage: String): Disk? {
        val r = request(DISK, JSONObject().put("storage_media", storage))
        log("Free space ($storage): ${r.toString().take(300)}") // kept in the problem report until every firmware's answer is understood
        return Parse.disk(r)
    }

    /** Base64 PNG, or null if the file has no preview. */
    suspend fun thumbnail(storage: String, file: String): String? =
        request(THUMBNAIL, JSONObject().put("storage_media", storage).put("file_name", file)).optString("thumbnail").substringAfter("base64,").ifBlank { null }

    // --- finding the serial number (it is part of every MQTT topic) ---

    private suspend fun findSerial(cfg: PrinterConfig): String {
        serialByUdp(cfg.host)?.let { log("Serial number found by discovery"); return it }
        serialByHttp(cfg)?.let { log("Serial number found over HTTP"); return it }
        serialByMqtt(cfg)?.let { log("Serial number found from status messages"); return it }
        throw BlockedException("Reached the printer, but it wouldn't share its serial number. Type it under Advanced (Settings > Device on the printer).")
    }

    private suspend fun serialByUdp(host: String): String? = withContext(Dispatchers.IO) {
        try {
            DatagramSocket().use { sock ->
                sock.soTimeout = 1500
                val msg = """{"id":0,"method":7000}""".toByteArray()
                val buf = DatagramPacket(ByteArray(4096), 4096)
                repeat(2) {
                    sock.send(DatagramPacket(msg, msg.size, InetAddress.getByName(host), ports.udp))
                    try {
                        sock.receive(buf)
                        val r = JSONObject(String(buf.data, 0, buf.length)).optJSONObject("result")
                        if (r?.optInt("lan_status", 1) == 0) log("Discovery says LAN Only mode is off")
                        r?.optString("sn")?.takeIf { it.isNotBlank() }?.let { return@withContext it }
                    } catch (_: SocketTimeoutException) {}
                }
            }
            null
        } catch (e: UnknownHostException) { throw e } catch (e: Exception) { log("Discovery failed: ${e.message}"); null }
    }

    private suspend fun serialByHttp(cfg: PrinterConfig): String? = withContext(Dispatchers.IO) {
        try {
            val c = URL("http://${cfg.host}:${ports.http}/system/info?X-Token=" + URLEncoder.encode(cfg.accessCode, "UTF-8")).openConnection() as HttpURLConnection
            c.connectTimeout = 4000; c.readTimeout = 4000
            try {
                val code = c.responseCode
                if (code != 200) { log("HTTP info answered $code"); null }
                else JSONObject(c.inputStream.bufferedReader().readText()).optJSONObject("system_info")?.optString("sn")?.ifBlank { null }
            } finally { c.disconnect() }
        } catch (e: Exception) { log("HTTP info failed: ${e.javaClass.simpleName}"); null }
    }

    private suspend fun serialByMqtt(cfg: PrinterConfig): String? {
        val client = newMqtt(cfg, "1_PC_${Random.nextInt(1000, 10000)}")
        val found = CompletableDeferred<String>()
        try {
            client.setCallback(object : MqttCallback {
                override fun connectionLost(cause: Throwable?) {}
                override fun messageArrived(topic: String, m: MqttMessage) { topic.split('/').getOrNull(1)?.let(found::complete) }
                override fun deliveryComplete(token: IMqttDeliveryToken?) {}
            })
            mqttConnect(client, cfg)
            withContext(Dispatchers.IO) { client.subscribe("elegoo/+/api_status", 0).waitForCompletion(5000) }
            return withTimeoutOrNull(12_000) { found.await() }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { runCatching { client.disconnectForcibly(200, 500) }; runCatching { client.close(true) } }
        }
    }

    // --- MQTT plumbing ---

    private fun newMqtt(cfg: PrinterConfig, id: String) = MqttAsyncClient("tcp://${cfg.host}:${ports.mqtt}", id, MemoryPersistence())

    private suspend fun mqttConnect(c: MqttAsyncClient, cfg: PrinterConfig) = withContext(Dispatchers.IO) {
        val o = MqttConnectOptions().apply {
            userName = "elegoo"; password = cfg.accessCode.toCharArray()
            isCleanSession = true; keepAliveInterval = 60; connectionTimeout = 8
            mqttVersion = MqttConnectOptions.MQTT_VERSION_3_1_1
        }
        try { c.connect(o).waitForCompletion(10_000) } catch (e: MqttException) {
            if (e.reasonCode in listOf(4, 5)) throw BlockedException("The printer rejected the access code. It is case-sensitive, and l, I, 1, O and 0 look alike.")
            throw e
        }
        Unit
    }

    private fun publish(c: MqttAsyncClient, topic: String, body: JSONObject) { c.publish(topic, body.toString().toByteArray(), 0, false) }

    private fun explain(e: Exception): String = when {
        e is UnknownHostException -> "That address isn't valid."
        e is MqttException && e.cause is ConnectException || e is MqttException && e.reasonCode.toInt() == 32103 ->
            "Can't reach the printer. Check that it's on, LAN Only mode is enabled, and the IP address hasn't changed."
        e is MqttException -> "Can't reach the printer. Check that you're on the same Wi-Fi. If you use a VPN, it has to let you reach your home network."
        else -> e.message ?: "Connection lost."
    }
}
