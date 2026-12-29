package app.lantern.printer

import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.*
import java.net.*
import java.security.MessageDigest

/**
 * Sends a G-code file the way Elegoo's own library does: 1 MB PUTs with Content-Range over ONE kept-open connection.
 * Written on a plain socket because the printer answers 429 if each piece opens a new connection, and a repeated piece
 * corrupts the file. HTTP libraries may do either without telling us. Any failure stops the upload; nothing is resent.
 */
suspend fun uploadGcode(host: String, port: Int, code: String, name: String, file: File, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
    val total = file.length()
    if (total == 0L) throw IOException("That file is empty.")
    val md5 = MessageDigest.getInstance("MD5").also { d -> file.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; d.update(b, 0, n) } } }
        .digest().joinToString("") { "%02x".format(it) }
    val sock = Socket()
    val cancelWatch = launch { try { awaitCancellation() } finally { runCatching { sock.close() } } }
    try {
        sock.connect(InetSocketAddress(host, port), 8000)
        sock.soTimeout = 60_000
        val out = BufferedOutputStream(sock.getOutputStream(), 1 shl 16)
        val input = BufferedInputStream(sock.getInputStream())
        DataInputStream(file.inputStream()).use { src ->
            var offset = 0L
            val buf = ByteArray(1 shl 20)
            while (offset < total) {
                ensureActive()
                val n = minOf(buf.size.toLong(), total - offset).toInt()
                src.readFully(buf, 0, n)
                val head = "PUT /upload HTTP/1.1\r\nHost: $host\r\nUser-Agent: Lantern\r\nAccept: application/json\r\nConnection: keep-alive\r\n" +
                    "Content-Type: application/octet-stream\r\nContent-Length: $n\r\nContent-Range: bytes $offset-${offset + n - 1}/$total\r\n" +
                    "X-File-Name: $name\r\nX-File-MD5: $md5\r\nX-Token: $code\r\n\r\n"
                out.write(head.toByteArray()); out.write(buf, 0, n); out.flush()
                val (status, body) = readResponse(input)
                when {
                    status == 401 || status == 403 -> throw IOException("The printer refused the access code.")
                    status == 429 -> throw IOException("The printer is busy. Wait a minute and try again.")
                    status !in 200..299 -> throw IOException("The upload failed (HTTP $status).")
                }
                val err = runCatching { JSONObject(body).optInt("error_code", 0) }.getOrDefault(0)
                if (err == 9004) throw IOException("The file arrived damaged. Try again.")
                if (err != 0) throw PrinterReplyException(err)
                offset += n
                onProgress(offset.toFloat() / total)
            }
        }
    } catch (e: IOException) {
        ensureActive()
        throw if (e is SocketException || e is SocketTimeoutException || e is EOFException) IOException("The connection dropped during the upload. Try again.", e) else e
    } finally { cancelWatch.cancel(); runCatching { sock.close() } }
}

private fun line(i: InputStream): String {
    val sb = StringBuilder()
    while (true) { val b = i.read(); if (b < 0) throw EOFException(); if (b == '\n'.code) return sb.toString().trimEnd('\r'); if (sb.length < 8192) sb.append(b.toChar()) }
}

/** Status and body of one keep-alive response. */
internal fun readResponse(i: InputStream): Pair<Int, String> {
    val status = line(i).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("The printer sent an unreadable answer.")
    val h = HashMap<String, String>()
    while (true) { val l = line(i); if (l.isEmpty()) break; h[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim() }
    if (status == 100) return readResponse(i)
    val body = ByteArrayOutputStream()
    val d = DataInputStream(i)
    if (h["transfer-encoding"]?.contains("chunked", true) == true) while (true) {
        val n = line(i).substringBefore(';').trim().toInt(16)
        if (n > 1 shl 20) throw IOException("The printer sent an unreadable answer.")
        if (n == 0) { while (line(i).isNotEmpty()) Unit; break }
        val b = ByteArray(n); d.readFully(b); body.write(b); line(i)
    } else {
        val n = h["content-length"]?.toIntOrNull() ?: 0
        if (n > 1 shl 20) throw IOException("The printer sent an unreadable answer.")
        val b = ByteArray(n); d.readFully(b); body.write(b)
    }
    return status to body.toString("UTF-8")
}

/** Streams a file such as video/x.mp4 from the printer. A missing file gets no answer at all, hence the short timeout. */
suspend fun downloadFile(host: String, port: Int, code: String, path: String, out: OutputStream) = withContext(Dispatchers.IO) {
    fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    val c = URL("http://$host:$port/download?X-Token=${enc(code)}&file_name=${enc(path)}").openConnection() as HttpURLConnection
    c.connectTimeout = 5000; c.readTimeout = 10_000
    try {
        if (c.responseCode != 200) throw IOException("The printer couldn't send that file.")
        c.inputStream.use { i -> val b = ByteArray(1 shl 16); while (true) { ensureActive(); val n = i.read(b); if (n < 0) break; out.write(b, 0, n) } }
    } catch (e: SocketTimeoutException) { throw IOException("That video is no longer on the printer, or the printer is busy printing.") } finally { c.disconnect() }
}

/** Printer-safe file name that keeps the .gcode ending. */
fun safeName(raw: String): String {
    val stem = raw.substringAfterLast('/').replace(Regex("(?i)\\.gcode$"), "").replace(Regex("[\\\\:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').take(100)
    return stem.ifBlank { "print" } + ".gcode"
}

/** The name to show for a print file. ElegooSlicer packs the printer, nozzle, filament, layer height and time around the model's name; those are shown separately. */
fun niceName(file: String): String {
    val stem = file.substringAfterLast('/').replace(Regex("(?i)\\.gcode$"), "")
    val m = Regex("[A-Z][A-Z0-9]*_0\\.\\d+_(.+)_[^_]+_\\d*\\.\\d+_(?:\\d+[dhms])+( ?\\(\\d+\\))?").matchEntire(stem) ?: return stem
    return m.groupValues[1].trim().ifBlank { return stem } + m.groupValues[2]
}

/** Lifts a dark preview (ARGB pixels) so black prints can be told apart from the dark background. Lighter ones stay as they are. */
fun lighten(px: IntArray) {
    fun lum(c: Int) = (((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000
    val seen = px.filter { (it ushr 24) > 128 }.map(::lum).sorted(); if (seen.isEmpty() || seen[seen.size / 2] >= 80) return
    val lo = seen[seen.size / 50]; val hi = seen[seen.size - 1 - seen.size / 50]
    val gain = (110f / maxOf(hi - lo, 1)).coerceIn(.6f, 3f)
    for (i in px.indices) { val c = px[i]; if (c ushr 24 == 0) continue
        val l = lum(c); val add = (90 + (l - lo) * gain).toInt() - l
        fun ch(s: Int) = (((c shr s) and 255) + add).coerceIn(0, 255) shl s
        px[i] = (c and (255 shl 24)) or ch(16) or ch(8) or ch(0) }
}

/** Best Canvas slot for each color in the file: same material first, then the nearest color. */
fun matchSlots(colors: List<FileColor>, trays: List<Tray>): Map<Int, Tray> {
    val loaded = trays.filter { it.loaded }
    if (loaded.isEmpty()) return emptyMap()
    return colors.associate { c -> c.tool to loaded.minBy { (if (sameMaterial(c.material, it.type)) 0.0 else 1000.0) + colorDistance(c.color, it.color) } }
}
fun sameMaterial(a: String, b: String): Boolean {
    if (a.isBlank() || b.isBlank()) return true
    return a.trim().split(' ', '-', '+')[0].equals(b.trim().split(' ', '-', '+')[0], true)
}
fun colorDistance(a: String, b: String): Double {
    fun p(s: String) = s.removePrefix("#").take(6).toIntOrNull(16)
    val x = p(a) ?: return 500.0; val y = p(b) ?: return 500.0
    return listOf(16, 8, 0).sumOf { val d = ((x shr it) and 255) - ((y shr it) and 255); (d * d).toDouble() }.let(Math::sqrt)
}

/** What to tell the user when the printer moves from one status to the next, or null. */
fun printEvent(prev: PrinterStatus?, now: PrinterStatus): Pair<String, String>? {
    if (prev == null) return null
    val newErrors = now.errorCodes - prev.errorCodes.toSet()
    val file = niceName(prev.fileName.ifBlank { now.fileName }).ifBlank { "Your print" }
    return when {
        newErrors.isNotEmpty() -> "The printer needs attention" to "It reports code ${newErrors.joinToString()}. Check its screen."
        now.phase == Phase.Paused && prev.phase == Phase.Active -> "Print paused" to "$file is at ${now.progress}%."
        !prev.jobActive -> null
        now.phase == Phase.Finished -> "Print finished" to "$file is done."
        now.phase == Phase.Stopped -> "Print stopped" to "$file stopped at ${prev.progress}%."
        now.phase == Phase.Idle && prev.progress >= 99 -> "Print finished" to "$file is done."
        now.phase == Phase.Idle -> "Print ended" to "$file was last seen at ${prev.progress}%."
        else -> null
    }
}
