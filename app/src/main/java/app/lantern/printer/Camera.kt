package app.lantern.printer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import java.io.*
import java.net.HttpURLConnection
import java.net.URL

sealed interface Cam {
    data object Loading : Cam
    data class Frame(val bitmap: Bitmap) : Cam
    data class Problem(val text: String) : Cam
}

/** Pulls whole JPEGs out of a multipart/x-mixed-replace stream. */
class MjpegReader(stream: InputStream) {
    private val input = BufferedInputStream(stream, 64 * 1024)

    /** Next JPEG, or null when the stream ends. */
    fun next(): ByteArray? {
        val head = StringBuilder()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (prev == 0xFF && b == 0xD8) break
            if (b < 0x80 && head.length < 4096) head.append(b.toChar())
            prev = b
        }
        val len = Regex("content-length:\\s*(\\d+)", RegexOption.IGNORE_CASE).findAll(head).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
        val out = ByteArrayOutputStream(len ?: 128 * 1024)
        out.write(0xFF); out.write(0xD8)
        if (len != null && len in 4..MAX) {
            val rest = ByteArray(len - 2)
            DataInputStream(input).readFully(rest)
            out.write(rest)
            return out.toByteArray()
        }
        prev = -1
        while (out.size() < MAX) {
            val b = input.read()
            if (b < 0) return null
            out.write(b)
            if (prev == 0xFF && b == 0xD9) return out.toByteArray()
            prev = b
        }
        throw IOException("Camera frame too large")
    }
    private companion object { const val MAX = 8 * 1024 * 1024 }
}

/** Live camera frames. Holds one connection only while somebody collects, and reopens it if it drops. */
fun cameraFlow(host: String, port: Int, log: (String) -> Unit): Flow<Cam> = callbackFlow {
    var conn: HttpURLConnection? = null
    val job = launch(Dispatchers.IO) {
        while (isActive) {
            try {
                val c = URL("http://$host:$port/?action=stream").openConnection() as HttpURLConnection
                conn = c
                c.connectTimeout = 5000; c.readTimeout = 10_000
                val code = c.responseCode
                if (code != 200) throw IOException("camera answered HTTP $code")
                val reader = MjpegReader(c.inputStream)
                var count = 0
                while (isActive) {
                    val jpeg = reader.next() ?: throw IOException("stream ended")
                    val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: continue
                    if (count++ == 0) log("Camera streaming at ${bmp.width}x${bmp.height}")
                    trySend(Cam.Frame(bmp))
                }
            } catch (e: Exception) {
                if (!isActive) break
                log("Camera: ${e.javaClass.simpleName}: ${e.message}")
                trySend(Cam.Problem("No camera picture. Another app may be using it. Trying again."))
            } finally { conn?.disconnect() }
            delay(3000)
        }
    }
    awaitClose { job.cancel(); val c = conn; Thread { runCatching { c?.disconnect() } }.start() }
}.conflate()
