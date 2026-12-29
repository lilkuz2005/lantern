package app.lantern.printer

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread

class WatchTest {
    private fun alerts(s: Sensitivity, vararg p: Float) = Judge().let { j -> p.map { j.add(it, s) } }
    @Test fun needsSeveralBadChecksInARow() {
        assertEquals(listOf(false, false, false, true, false, false), alerts(Sensitivity.Medium, .5f, .6f, .5f, .5f, .7f, .7f))
        assertTrue("one odd frame", alerts(Sensitivity.High, .9f, 0f, .9f, 0f, .9f, 0f, .9f, 0f).none { it })
        assertTrue("a spiky model near the line", alerts(Sensitivity.Medium, *FloatArray(200) { .40f }).none { it })
        assertEquals("one good check doesn't clear a real failure", 1, alerts(Sensitivity.Medium, .6f, .6f, .1f, .6f, .6f, .6f).count { it })
    }
    @Test fun alertsAgainOnlyAfterItLookedNormal() {
        val bad = FloatArray(4) { .8f }; val good = FloatArray(4) { 0f }
        assertEquals(1, alerts(Sensitivity.Medium, *bad, *bad, *bad).count { it }); assertEquals(2, alerts(Sensitivity.Medium, *bad, *good, *bad).count { it })
    }
    @Test fun closerLooksStayInsideThePicture() {
        for ((w, h) in listOf(1920 to 1080, 640 to 360, 1280 to 720)) { val l = looks(w, h); assertEquals(3, l.size); for (r in l) assertTrue(r[0] >= 0 && r[1] >= 0 && r[0] + r[2] <= w && r[1] + r[3] <= h) ; assertTrue("they cover the full width", l[1][2] + l[2][2] >= w) }
    }
    @Test fun keepsOnlyACompleteDownload() {
        val data = ByteArray(300_000) { (it * 7).toByte() }; val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val wrong = data.copyOf().also { it[5] = 0x55 }; val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { runCatching { while (true) s.accept().use { c -> runCatching {
            val r = c.getInputStream().bufferedReader(); val path = r.readLine().split(' ')[1]; while (r.readLine().isNotEmpty()) Unit
            val (head, body) = when (path) {
                "/ok" -> "200 OK" to data; "/wrong" -> "200 OK" to wrong; "/short" -> "200 OK" to data.copyOf(1000)
                "/moved" -> "302 Found\r\nLocation: /ok" to ByteArray(0); else -> "404 Not Found" to ByteArray(0)
            }
            c.getOutputStream().run { write("HTTP/1.1 $head\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
        } } } }
        val at = "http://127.0.0.1:${s.localPort}"; val dir = File.createTempFile("watch", "").let { it.delete(); it.mkdirs(); it }
        try {
            val f = File(dir, "m"); for (bad in listOf("/short", "/wrong", "/none")) { assertTrue(bad, runCatching { WatchModel.download(at + bad, f, data.size.toLong(), sha, {}) }.isFailure); assertFalse(f.exists()) }
            assertTrue(runCatching { WatchModel.download("$at/ok", f, data.size.toLong(), sha, {}) { false } }.isFailure); assertTrue("nothing left behind", dir.list()!!.isEmpty())
            var p = 0f; WatchModel.download("$at/moved", f, data.size.toLong(), sha, { p = it }); assertArrayEquals(data, f.readBytes()); assertEquals(1f, p, 0f)
        } finally { s.close(); dir.deleteRecursively() }
    }
}
