package app.lantern.printer

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import java.io.File

private fun mock(mode: String = ""): Process =
    ProcessBuilder("node", "mock.js").directory(File("../mock")).redirectErrorStream(true).redirectOutput(File("build/mock-$mode.log")).apply { environment()["MODE"] = mode }.start().also { Thread.sleep(1500) }

private val PORTS = PrinterClient.Ports(21883, 20080, 25270)

class ClientTest {
    private fun withClient(mode: String, code: String = "Ab3dEf", body: suspend CoroutineScope.(PrinterClient) -> Unit) = runBlocking {
        val p = mock(mode); val c = PrinterClient({ println("  [$mode] $it") }, PORTS)
        val j = launch(Dispatchers.Default) { c.run(PrinterConfig("127.0.0.1", code)) }
        try { body(c) } finally { j.cancelAndJoin(); p.destroy(); p.waitFor() }
    }
    @Test fun readsEverything() = withClient("") { c ->
        withTimeout(20_000) { c.link.first { it is Link.Online } }
        val first = c.status.value!!
        assertEquals("Printing", first.stateLabel); assertEquals(listOf("Part" to 100, "Aux" to 50, "Chamber" to 0), first.fans)
        withTimeout(10_000) { c.status.first { it!!.layer!! > first.layer!! } }
        assertEquals(220.0, c.status.value!!.nozzleTarget!!, 0.1)   // delta merge keeps the rest
        withTimeout(20_000) { c.status.first { it!!.totalLayers == 240 } }
        assertEquals(134, c.listFiles("local").size)                // paging
        assertNotNull(c.thumbnail("local", "Benchy_PLA_0.2.gcode"))
        val report = redactSecrets(c.raw.toString(), listOf("Ab3dEf", "MOCKSN0001"))
        assertTrue(c.raw.toString().contains("MOCKSN0001")); assertFalse(report.contains("MOCKSN0001")); assertFalse(report.contains("AA:BB"))
        withTimeout(10_000) { c.trays.first { it.size == 4 } }
        try { c.request(1022); fail("stop must be refused") } catch (_: IllegalArgumentException) {}
        // bursts are spaced so the printer never drops them
        coroutineScope { repeat(5) { launch { c.request(PrinterClient.DISK) } } }
    }
    @Test fun wrongCode() = withClient("", "nope") { c -> val l = withTimeout(20_000) { c.link.first { it is Link.Blocked } }; assertTrue("$l".contains("access code")) }
    @Test fun noDiscoveryFallsBack() = withClient("noudp") { c -> withTimeout(30_000) { c.link.first { it is Link.Online } } }
    @Test fun tooManyClients() = withClient("full") { c -> val l = withTimeout(20_000) { c.link.first { it is Link.Retrying } }; assertTrue("$l".contains("Too many")) }
    @Test fun offlineThenReconnects() = runBlocking {
        val c = PrinterClient({ println("  [re] $it") }, PORTS)
        val j = launch(Dispatchers.Default) { c.run(PrinterConfig("127.0.0.1", "Ab3dEf")) }
        var p: Process? = null
        try {
            withTimeout(20_000) { println(c.link.first { it is Link.Retrying }) }
            p = mock("re"); withTimeout(30_000) { c.link.first { it is Link.Online } }
            p.destroy(); p.waitFor(); withTimeout(20_000) { println(c.link.first { it is Link.Retrying }) }
            p = mock("re2"); withTimeout(30_000) { c.link.first { it is Link.Online } }
        } finally { j.cancelAndJoin(); p?.destroy(); p?.waitFor() }
        Unit
    }
    private suspend fun PrinterClient.online() = withTimeout(20_000) { link.first { it is Link.Online } }
    private suspend fun PrinterClient.until(what: (PrinterStatus) -> Boolean) = withTimeout(8_000) { status.first { it != null && what(it) }!! }

    @Test fun controls() = withClient("ctl") { c ->
        c.online()
        c.light(false); c.nozzle(235); c.bed(70); c.fan("aux_fan", 100); c.fan("box_fan", 40); c.speed(2)
        c.request(PrinterClient.STATUS)
        c.until { it.lightOn == false && it.nozzleTarget == 235.0 && it.bedTarget == 70.0 && it.speedMode == 2 && it.fans == listOf("Part" to 100, "Aux" to 100, "Chamber" to 40) }
        for (bad in listOf<suspend () -> Unit>({ c.nozzle(301) }, { c.bed(111) }, { c.bed(-1) }, { c.fan("heater_fan", 5) }, { c.speed(4) }))
            try { bad(); fail("must be refused") } catch (_: IllegalArgumentException) {}
        c.pause(); c.until { it.phase == Phase.Paused }
        c.resume(); c.until { it.stateLabel == "Printing" }
        try { c.startPrint("local", "Phone stand v3.gcode", true, false, null); fail() } catch (e: PrinterReplyException) { assertEquals(1009, e.code) }
        c.stop(); c.until { it.phase == Phase.Idle }
        try { c.pause(); fail() } catch (e: PrinterReplyException) { assertEquals(1010, e.code) }
    }
    @Test fun startUploadDelete() = withClient("idle") { c ->
        c.online()
        val trays = withTimeout(10_000) { c.trays.first { it.size == 4 } }
        val f = File("build/test upload.gcode").apply { writeBytes(ByteArray(3_400_000) { (it * 31).toByte() }) }
        var last = 0f
        uploadGcode("127.0.0.1", 20080, "Ab3dEf", "Tëst (2).gcode", f) { assertTrue(it > last); last = it }
        assertEquals(1f, last)
        val sent = c.listFiles("local").single { it.name == "Tëst (2).gcode" }
        assertEquals(f.length(), sent.size)
        val slots = matchSlots(sent.colors, trays)
        assertEquals(3, slots[0]!!.slot) // blue file, blue filament
        c.startPrint("local", sent.name, leveling = false, timelapse = true, slots = slots)
        c.until { it.phase == Phase.Active && it.fileName == sent.name }
        c.stop(); c.until { it.phase == Phase.Idle }
        assertTrue(c.delete("local", sent.name)); assertEquals(134, c.listFiles("local").size)
        try { uploadGcode("127.0.0.1", 20080, "nope", "x.gcode", f) {}; fail() } catch (e: java.io.IOException) { assertTrue(e.message!!.contains("access code")) }
        val h = c.history(); assertEquals(listOf("c", "b", "a"), h.drop(1).map { it.id }); assertEquals(7440, h[3].seconds)
        val out = java.io.ByteArrayOutputStream(); downloadFile("127.0.0.1", 20080, "Ab3dEf", h[3].videoUrl, out); assertEquals(300005, out.size())
        out.reset(); downloadFile("127.0.0.1", 20080, "Ab3dEf", "Part 001.gcode", out); assertEquals(900000, out.size())
        repeat(5) { c.remove("local", "Part 00$it.gcode") }; assertEquals(129, c.listFiles("local").size)
        c.renderTimelapse(h[1].videoUrl)
    }
    @Test fun damagedUploadIsReported() { val p = mock("corrupt"); try { runBlocking {
        val f = File("build/x.gcode").apply { writeText("G28") }
        try { uploadGcode("127.0.0.1", 20080, "Ab3dEf", "x.gcode", f) {}; fail() } catch (e: java.io.IOException) { assertTrue(e.message!!.contains("damaged")) }
    } } finally { p.destroy(); p.waitFor() } }
    @Test fun riskyCommandsAreNeverRepeated() {
        withClient("deaf") { c -> c.online(); try { c.stop(); fail() } catch (_: NoAnswerException) {} }
        assertEquals(1, File("build/mock-deaf.log").readLines().count { it.startsWith("REQ 1022") })
    }
    @Test fun lostLightCommandIsRepeated() { withClient("lossy") { c -> c.online(); c.light(false); c.request(PrinterClient.STATUS); c.until { it.lightOn == false } } }
    @Test fun stopJumpsTheQueue() = withClient("jump") { c ->
        c.online()
        val reads = List(12) { launch { try { c.thumbnail("local", "Benchy_PLA_0.2.gcode") } catch (_: java.io.IOException) {} } }
        delay(300); val t = System.currentTimeMillis(); c.stop(); assertTrue("took ${System.currentTimeMillis() - t}", System.currentTimeMillis() - t < 3000)
        reads.forEach { it.cancelAndJoin() }
    }
    private fun frames(mode: String) { val p = mock(mode); try {
        val r = MjpegReader(java.net.URL("http://127.0.0.1:28080/?action=stream").openStream())
        repeat(5) { i -> val f = r.next()!!; assertArrayEquals(File("../mock/f$i.jpg").readBytes(), f) }
    } finally { p.destroy(); p.waitFor() } }
    @Test fun cameraWithLengths() = frames("")
    @Test fun cameraWithoutLengths() = frames("nolen")
}
