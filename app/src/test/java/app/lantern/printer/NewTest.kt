package app.lantern.printer

import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.*

class NewTest {
    private fun box(id: Int, w: Float, d: Float, pad: Float = 4f) = Stand.box(Stand.key(id, 0), Foot(w, d, pad))
    private fun round(id: Int, r: Float) = Stand(Stand.key(id, 0), Foot(2 * r, 2 * r, 4f), List(48) { val a = it * PI / 24; floatArrayOf((r * cos(a)).toFloat(), (r * sin(a)).toFloat()) })
    private fun p(x: Number, y: Number) = floatArrayOf(x.toFloat(), y.toFloat())

    // --- moving by hand ---
    @Test fun handPlacesStay() {
        val l = place(listOf(box(1, 40f, 40f), box(2, 40f, 40f)), mapOf(100 to p(-50, 10), 200 to p(30, 10)))
        assertTrue(l.fits); assertArrayEquals(p(-50, 10), l.at[0], 0f); assertArrayEquals(p(30, 10), l.at[1], 0f); assertTrue(l.touching.isEmpty() && l.close.isEmpty())
    }
    @Test fun overlapsAreCaught() {
        val l = place(listOf(box(1, 40f, 40f), box(2, 40f, 40f), box(3, 10f, 10f)), mapOf(100 to p(0, 0), 200 to p(30, 0), 300 to p(-100, 100)))
        assertFalse(l.fits); assertEquals(setOf(100, 200), l.touching)
        val near = place(listOf(box(1, 40f, 40f), box(2, 40f, 40f)), mapOf(100 to p(0, 0), 200 to p(43, 0))); assertTrue(near.fits); assertEquals(setOf(100, 200), near.close)
    }
    @Test fun roundThingsMayShareCorners() { // their boxes overlap but the shapes don't
        val a = place(listOf(round(1, 20f), round(2, 20f)), mapOf(100 to p(0, 0), 200 to p(33, 33))); assertTrue(a.fits)
        assertFalse(place(listOf(round(1, 20f), round(2, 20f)), mapOf(100 to p(0, 0), 200 to p(25, 25))).fits)
    }
    @Test fun nothingLeavesThePlateOrCoversTheCorner() {
        val l = place(listOf(box(1, 40f, 40f)), mapOf(100 to p(500, 500))); assertArrayEquals(p(108, 108), l.at[0], 0f); assertTrue(l.fits)
        assertEquals(setOf(100), place(listOf(box(1, 40f, 40f)), mapOf(100 to p(108, -108))).touching)
        assertFalse(place(listOf(box(1, 300f, 40f)), mapOf(100 to p(0, 0))).fits)
    }
    @Test fun addedModelsFindRoom() {
        val l = place(listOf(box(1, 60f, 60f), box(2, 30f, 30f), box(3, 30f, 30f), Stand.box(Stand.TOWER, Foot(48f, 20f, 5f))), mapOf(100 to p(0, 0))); assertTrue(l.fits); assertTrue(l.close.isEmpty())
        assertFalse(place(listOf(box(1, 250f, 250f), box(2, 30f, 30f)), mapOf(100 to p(0, 0))).fits)
    }
    @Test fun outlineOfRealTriangles() {
        // A thin triangle turned on its side: the outline has to be the triangle, not its box.
        val d = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder()); for ((x, y) in listOf(0f to 0f, 100f to 0f, 0f to 100f)) { d.putFloat(x).putFloat(y).putFloat(0f).putInt(0) }; d.rewind()
        val s = Mesh(d, 1).measure(M3.identity); assertTrue(s.hull.size in 3..6)
        fun area(h: List<FloatArray>) = h.indices.sumOf { val a = h[it]; val b = h[(it + 1) % h.size]; (a[0] * b[1] - b[0] * a[1]).toDouble() } / 2
        assertEquals(5000.0, area(s.hull), 30.0)
        assertEquals(5000.0, area(Mesh(d, 1).measure(M3.turn(2, 15)).hull), 30.0)
    }
    @Test fun movingOneLeavesTheRest() {
        val k = Ink("Elegoo PLA @ECC2", "#FF0000"); fun cube(id: Int) = Item(id, "m$id", Mesh(ByteBuffer.allocate(0), 0), Shape(floatArrayOf(0f, 0f, 0f, 20f, 20f, 20f), 0f), inks = listOf(k))
        val s = SliceState("x", Step.Ready, SliceOptions("0.20mm Standard @Elegoo CC2 0.4 nozzle", k.filament, k.color), items = listOf(cube(1).copy(copies = 2), cube(2)))
        val before = s.held(); val after = s.copy(hand = before + (Stand.key(2, 0) to p(90, 90)))
        assertArrayEquals(before.getValue(100), after.spots(s.items[0])[0], 0f); assertArrayEquals(before.getValue(101), after.spots(s.items[0])[1], 0f); assertArrayEquals(p(90, 90), after.spots(s.items[1])[0], 0f); assertTrue(after.fits)
        assertEquals(listOf("m1", "m2"), s.named(linkedSetOf(100, 101, 200)))
        // A fourth model joins without disturbing anyone.
        val more = after.copy(items = after.items + cube(3)); assertTrue(more.fits); assertArrayEquals(p(90, 90), more.spots(more.items[1])[0], 0f)
    }

    // --- spools ---
    private fun past(id: String, name: String, result: Int, seconds: Long = 1000, begin: Long = 1000) = PastPrint(id, name, begin, begin + seconds, result, 0, "")
    private fun file(name: String, g: Double, colors: Int = 1, sec: Int = 2000) = PrintFile(name, 5, 10, sec, g, 0, List(colors) { FileColor(it, "#FF0000", "PLA") })
    private val red = Spool(0, "Red", "#FF0000", 1000.0, 500.0, 20.0, 2); private val blue = Spool(0, "Blue", "#0000FF", 1000.0, 800.0, null, 3)
    @Test fun printsComeOffTheRoll() {
        var b = Books().put(red).put(blue); assertEquals(listOf(1, 2), b.spools.map { it.id })
        b = b.settle(listOf(past("old", "a.gcode", 1)), emptyList()); assertEquals(setOf("old"), b.seen); assertTrue(b.bills.isEmpty()) // nothing from before counts
        b = b.copy(begun = listOf(Begun("a.gcode", listOf(100.0), mapOf(0 to 2))))
        val h = listOf(past("n", "a.gcode", 1), past("old", "a.gcode", 1)); b = b.settle(h, emptyList()) // works even when the file is already deleted
        assertEquals(400.0, b.spools.first { it.name == "Red" }.left, 1e-6); assertEquals(2.0, b.bills[0].cost!!, 1e-6); assertFalse(b.bills[0].open)
        assertSame(b, b.settle(h, emptyList())) // never twice
        assertEquals(b, Books.read(b.json().toString())) // survives a restart
    }
    @Test fun runningPrintsWait() { val b = Books().put(red).settle(listOf(past("r", "a.gcode", 4)), emptyList()); assertEquals(emptySet<String>(), b.seen); assertEquals(1, b.settle(listOf(past("r", "a.gcode", 1)), listOf(file("a.gcode", 10.0)), lastSlot = 2).bills.size) }
    @Test fun stoppedPrintsCountInPart() {
        val b = Books(seen = emptySet()).put(red)
        assertEquals(475.0, b.settle(listOf(past("x", "a.gcode", 2)), listOf(file("a.gcode", 100.0)), mapOf("a.gcode" to .25f), 2).spools[0].left, 1e-6)
        assertEquals(450.0, b.settle(listOf(past("x", "a.gcode", 2)), listOf(file("a.gcode", 100.0)), emptyMap(), 2).spools[0].left, 1e-6) // 1000 of 2000 s
    }
    @Test fun unknownSplitsAreAsked() {
        val b = Books(seen = emptySet()).put(red).put(blue).settle(listOf(past("x", "two.gcode", 1)), listOf(file("two.gcode", 30.0, 2))); assertTrue(b.bills[0].open); assertEquals(500.0, b.spools.first { it.name == "Red" }.left, 0.0)
        val c = b.rewrite(b.bills[0].copy(open = false, uses = listOf(Use(1, 20.0, .4), Use(2, 10.0, null)))); assertEquals(480.0, c.spools.first { it.id == 1 }.left, 1e-6); assertEquals(790.0, c.spools.first { it.id == 2 }.left, 1e-6)
        val d = c.rewrite(c.bills[0].copy(uses = listOf(Use(2, 30.0, null)))); assertEquals(500.0, d.spools.first { it.id == 1 }.left, 1e-6); assertEquals(770.0, d.spools.first { it.id == 2 }.left, 1e-6)
    }
    @Test fun oneSpoolPerSlot() { val b = Books().put(red).put(blue.copy(slot = 2)); assertNull(b.spools.first { it.name == "Red" }.slot); assertEquals("Blue", b.inSlot(2)!!.name); assertNull(b.inSlot(null)); assertNull(Books().put(red.copy(slot = null)).inSlot(null)) }

    // --- print timer ---
    private val zone = ZoneId.of("America/New_York"); private fun at(d: Int, h: Int, m: Int) = ZonedDateTime.of(2027, 1, d, h, m, 0, 0, zone).toInstant().toEpochMilli()
    @Test fun plansTheStart() {
        val a = Plan.of(at(2, 22, 0), 8, 0, true, 4 * 3600, true, zone); assertEquals(at(3, 3, 52), a.start); assertEquals(at(3, 8, 0), a.end); assertFalse(a.later)
        val b = Plan.of(at(2, 4, 0), 8, 0, true, 5 * 3600, false, zone); assertEquals(at(3, 2, 56), b.start); assertTrue(b.later) // not enough time today
        val c = Plan.of(at(2, 4, 0), 3, 30, false, null, true, zone); assertEquals(at(3, 3, 30), c.start); assertNull(c.end)
        val long = Plan.of(at(2, 4, 0), 8, 0, true, 40 * 3600, true, zone); assertTrue(long.start > at(2, 4, 0)); assertEquals(at(4, 8, 0), long.end)
        // The clock springs forward that night, and the print still ends on time.
        val spring = ZonedDateTime.of(2027, 3, 13, 22, 0, 0, 0, zone); assertEquals(8, java.time.Instant.ofEpochMilli(Plan.of(spring.toInstant().toEpochMilli(), 8, 0, true, 4 * 3600, true, zone).end!!).atZone(zone).hour)
        assertTrue(clock(at(3, 3, 52), at(2, 22, 0), zone).endsWith("tomorrow")); assertTrue(clock(at(4, 8, 0), at(2, 4, 0), zone).endsWith("Monday"))
    }
    @Test fun refusesWhenAnythingChanged() {
        val red = Tray(0, 1, 2, "#FF0000", "PLA", "Red", true, false); val t = TimedPrint("local", "a.gcode", 5, 2000, 1_000_000, mapOf(0 to red), true, false, setOf("old")); assertEquals(t, TimedPrint.read(t.json())); assertNull(TimedPrint.read(null)); assertNull(TimedPrint.read("{broken"))
        val idle = PrinterStatus(Phase.Idle, "", "", 0, null, null, null, null, null, null, null, null, null, emptyList(), null, null, emptyList()); val files = listOf(file("a.gcode", 1.0)); val h = listOf(past("old", "x", 1))
        fun ask(now: Long = 1_000_500, s: PrinterStatus? = idle, trays: List<Tray> = listOf(red.copy(active = true)), f: List<PrintFile> = files, hist: List<PastPrint> = h, locked: Boolean = false) = t.refusal(now, s, trays, f, hist, locked)
        assertNull(ask()); assertNotNull(ask(now = 1_000_000 + 31 * 60_000)); assertNotNull(ask(s = null)); assertNotNull(ask(s = idle.copy(phase = Phase.Active))); assertNotNull(ask(s = idle.copy(errorCodes = listOf(9)))); assertNotNull(ask(locked = true))
        assertNotNull(ask(trays = listOf(red.copy(color = "#00FF00")))); assertNotNull(ask(trays = listOf(red.copy(loaded = false)))); assertNotNull(ask(trays = emptyList())); assertNotNull(ask(f = emptyList())); assertNotNull(ask(f = listOf(file("a.gcode", 1.0).copy(size = 6))))
        assertNotNull(ask(hist = h + past("new", "b", 1, begin = 1))) // even when the printer's clock is wrong
    }

    // --- layers ---
    @Test fun keepsTheLastSentFiles() {
        val dir = File("build/sent-test").also { it.deleteRecursively() }; val g = File("build/x.gcode").also { it.writeText(";LAYER_CHANGE\n;Z:0.2\n;TYPE:Outer wall\nG1 X1 Y1\nG1 X9 Y1 E1\n;LAYER_CHANGE\n;Z:0.4\n;TYPE:Outer wall\nG1 X9 Y9 E1\n") }
        val s = Sent(dir, most = 3); for (i in 1..5) assertNotNull(s.keep("f$i.gcode", listOf("#FF0000"), listOf(i.toDouble()), g))
        assertEquals(listOf("f5.gcode", "f4.gcode", "f3.gcode"), s.all().map { it.name }); assertEquals(3, dir.listFiles { f -> f.name.endsWith(".gz") }!!.size)
        assertEquals(2, s.read(s.find("f5.gcode", g.length())!!).layers); assertNotNull(s.find("f5.gcode", null)); assertNull(s.find("f5.gcode", 7)); assertNull(s.find("f1.gcode", null))
        s.keep("f4.gcode", emptyList(), emptyList(), g); assertEquals(3, s.all().size)
        assertEquals(1, Sent(dir, limit = 1, most = 3).let { it.keep("big.gcode", emptyList(), emptyList(), g); it.all().size }) // the newest always stays
    }
}
