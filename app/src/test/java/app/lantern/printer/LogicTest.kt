package app.lantern.printer

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

class LogicTest {
    private fun lum(c: Int): Double { fun f(s: Int): Double { val v = ((c shr s) and 255) / 255.0; return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }; return 0.2126 * f(16) + 0.7152 * f(8) + 0.0722 * f(0) }
    private fun contrast(a: Int, b: Int): Double { val (x, y) = listOf(lum(a), lum(b)).sortedDescending(); return (x + 0.05) / (y + 0.05) }

    /** Every accent, custom hue, background and light/dark mix must stay readable. */
    @Test fun everyThemeIsReadable() {
        var worst = 99.0
        val accents = ACCENTS.map { it.hue to it.chroma } + (0..355 step 5).map { it.toFloat() to .15f }
        for ((h, c) in accents) for (b in BASES) for ((dark, black) in listOf(true to false, true to true, false to false)) {
            val s = Shades(h, c, b.hue, b.chroma, dark, black)
            for ((fg, bgs) in listOf(s.onSurface to listOf(s.background, s.container, s.containerHigh, s.containerHighest), s.onSurfaceVariant to listOf(s.background, s.container, s.containerHigh),
                s.primary to listOf(s.background, s.container), s.onPrimary to listOf(s.primary), s.onPrimaryContainer to listOf(s.primaryContainer), s.onSecondaryContainer to listOf(s.secondaryContainer)))
                for (bg in bgs) { val k = contrast(fg, bg); worst = minOf(worst, k); assertTrue("hue $h ${b.id} dark=$dark black=$black: $k", k >= 4.5) }
        }
        println("worst contrast %.2f".format(worst))
    }

    private val base = PrinterStatus(Phase.Active, "Printing", "cube.gcode", 50, 1, 2, 3, 4, 220.0, 220.0, 60.0, 60.0, 30.0, emptyList(), true, 1, emptyList())
    @Test fun events() {
        assertNull(printEvent(null, base)); assertNull(printEvent(base, base.copy(progress = 51)))
        assertEquals("Print paused", printEvent(base, base.copy(phase = Phase.Paused))!!.first)
        assertNull(printEvent(base.copy(phase = Phase.Paused), base))
        assertEquals("Print finished", printEvent(base, base.copy(phase = Phase.Finished))!!.first)
        assertNull(printEvent(base.copy(phase = Phase.Finished), base.copy(phase = Phase.Idle, fileName = "")))
        assertEquals("Print finished", printEvent(base.copy(progress = 100), base.copy(phase = Phase.Idle, fileName = "", progress = 0))!!.first)
        assertEquals("Print ended", printEvent(base, base.copy(phase = Phase.Idle, progress = 0))!!.first)
        assertTrue(printEvent(base, base.copy(errorCodes = listOf(109)))!!.second.contains("109"))
        assertNull(printEvent(base.copy(errorCodes = listOf(109)), base.copy(errorCodes = listOf(109))))
    }
    @Test fun filamentSwapIsStillPrinting() {
        assertEquals(Phase.Active, Parse.phase(3, 1133, "a.gcode")); assertEquals(Phase.Busy, Parse.phase(3, 1133, "")); assertEquals(Phase.Paused, Parse.phase(2, 2505, "a"))
    }
    @Test fun slotsAndNames() {
        val t = listOf(Tray(0, 0, 1, "#FF0000", "PETG", "", true, false), Tray(0, 1, 2, "#00FF00", "PLA", "", true, false), Tray(0, 2, 3, "#FF0000", "PLA", "", false, false))
        assertEquals(2, matchSlots(listOf(FileColor(0, "#FF0000", "PLA")), t)[0]!!.slot) // right material beats right color; empty slots are never used
        assertTrue(sameMaterial("PLA", "PLA Silk")); assertFalse(sameMaterial("PLA", "PETG"))
        assertEquals("a_b.gcode", safeName("/x/a:b.GCODE")); assertEquals("print.gcode", safeName(".gcode")); assertFalse(safeName("a\r\nX: y.gcode").contains("\n"))
    }

    @Test fun showsShortNames() {
        assertEquals("FONY case", niceName("ECC2_0.4_FONY case_Elegoo PLA _0.2_1h27m.gcode")); assertEquals("raven", niceName("/local/ECC2_0.4_raven_Elegoo PLA _0.2_8h54m.gcode"))
        assertEquals("testcube", niceName("ECC2_0.4_testcube_Elegoo PLA _0.2_12m40s.gcode")); assertEquals("a_b_c (2)", niceName("ECC2_0.4_a_b_c_Elegoo PETG_0.28_1d2h (2).gcode"))
        for (n in listOf("PS2_3.5inch_HDD_Caddy", "print-all", "RndmCC2ChuteV5", "ECC2_0.4_thing", "")) assertEquals(n, niceName("$n.gcode"))
    }
    @Test fun lightensOnlyDarkPreviews() {
        val flat = IntArray(100) { if (it < 50) 0 else 0xFF1A1A1A.toInt() }; lighten(flat); assertEquals(0, flat[0]); assertEquals(90, flat[99] and 255); assertEquals(255, flat[99] ushr 24)
        val shaded = IntArray(100) { (0xFF shl 24) or ((20 + it / 5) * 0x010101) }; lighten(shaded); assertTrue((shaded[99] and 255) - (shaded[0] and 255) > 40)
        val grey = IntArray(100) { 0xFF747C7E.toInt() }; lighten(grey); assertEquals(0xFF747C7E.toInt(), grey[5])
    }

    @Test fun readsFreeSpaceOnlyWhenClear() {
        fun d(j: String) = Parse.disk(org.json.JSONObject(j))
        assertEquals(Disk(8589934592, 4294967296), d("""{"error_code":0,"total_bytes":8589934592,"free_bytes":4294967296,"used_bytes":4294967296}"""))
        assertEquals(Disk(1000000000, 400000000), d("""{"disk_info":{"totalSize":1000000000,"available":600000000}}"""))
        assertEquals(Disk(1000000000, 400000000), d("""{"total":"1000000000","used":"400000000"}"""))
        for (j in listOf("{}", """{"total_bytes":1000000000}""", """{"total":7400,"used":100}""", """{"total_bytes":1000000000,"free_bytes":2000000000}""")) assertNull(j, d(j))
    }
    @Test fun impossibleFreeSpaceIsNotShown() {
        val mb = 1L shl 20
        assertFalse(Disk(488 * mb, mb / 2).holds(156 * mb)) // what a real CC2 said
        assertTrue(Disk(8192 * mb, 900 * mb).holds(156 * mb)); assertTrue(Disk(488 * mb, 0).holds(0))
    }
    @Test fun readsMotionInMillimetersPerSecond() {
        val m = Parse.motion(org.json.JSONObject("""{"gcode_move_inf":{"x":1,"z":12.4,"e":138.87,"speed":9019,"speed_mode":1}}"""), 5)
        assertEquals(150.3, m.speed!!, .1); assertEquals(138.87, m.e!!, 1e-6); assertEquals(12.4, m.z!!, 1e-6)
        assertEquals(Motion(5, null, null, null), Parse.motion(org.json.JSONObject("{}"), 5))
    }
    @Test fun flowIsAveragedAndSurvivesResets() {
        val f = FlowMeter(); fun at(s: Int, e: Double) = f.add(Motion(s * 1000L + 1, 150.0, e, 1.0))
        assertNull(at(0, 1000.0).filament)
        for (s in 1..30) at(s, 1000.0 + 4 * s - if (s % 3 == 0) .8 else 0.0) // steady 4 mm/s with little pull-backs
        assertEquals(4.0, at(31, 1124.0).filament!!, .1); assertEquals(9.62, at(32, 1128.0).flow!!, .2)
        for (s in 33..60) assertTrue(at(s, 4.0 * (s - 33)).filament!! in 3.4..4.1) // back to zero: no spike, no negative
        for (s in 61..80) at(s, 108.0)
        assertEquals(0.0, at(81, 108.0).filament!!, 1e-9) // still
        assertNull(at(200, 500.0).filament) // a long gap starts over
        for (s in 201..900) at(s, 500.0 + s); assertEquals(FlowMeter.POINTS, at(901, 1401.0).trail.size)
    }
    @Test fun flowIsRightOnTinyLayers() {
        // A small part: a new layer every 4 seconds, each starting again from zero. This used to read 0.
        val f = FlowMeter()
        for (s in 0..60) { val r = f.add(Motion(s * 1000L + 1, 100.0, 3.0 * (s % 4) + .5, 1.0)).filament; if (s > 6) assertEquals("second $s", 3.0, r!!, .05) }
    }
    @Test fun emptyingTheListIsNoticed() {
        val all = listOf("a", "b", "c")
        assertTrue(emptiesAll(setOf("a", "b", "c"), all, null)); assertTrue(emptiesAll(setOf("a", "b"), all, "c"))
        assertFalse(emptiesAll(setOf("a", "b"), all, null)); assertFalse(emptiesAll(setOf("a"), listOf("a"), null)); assertFalse(emptiesAll(emptySet(), all, null))
    }
    @Test fun layoutSuitsTheWindow() {
        assertEquals(Room(false, false), Room.of(411, 890)) // phone
        assertEquals(Room(true, true), Room.of(890, 411)) // phone on its side
        assertEquals(Room(true, false), Room.of(800, 1280)) // tablet, upright
        assertEquals(Room(true, true), Room.of(1280, 800)); assertEquals(Room(true, true), Room.of(1920, 1080))
        assertEquals(Room(false, false), Room.of(400, 480)); assertEquals(Room(true, false), Room.of(620, 600)) // small desktop windows
    }
    @Test fun shortcutsDontClash() {
        for ((g, l) in SHORTCUTS) assertEquals(g, l.size, l.map { it.code to it.meta }.distinct().size)
    }
}
