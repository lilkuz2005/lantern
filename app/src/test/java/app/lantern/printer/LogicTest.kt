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
}
