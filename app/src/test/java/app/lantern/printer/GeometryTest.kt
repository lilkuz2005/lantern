package app.lantern.printer

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GeometryTest {
    private fun stl(tris: List<FloatArray>): File {
        val b = ByteBuffer.allocate(84 + 50 * tris.size).order(ByteOrder.LITTLE_ENDIAN); b.putInt(80, tris.size)
        tris.forEachIndexed { i, t -> t.forEachIndexed { k, v -> b.putFloat(84 + i * 50 + 12 + k * 4, v) } }
        return File.createTempFile("mesh", ".stl").apply { writeBytes(b.array()); deleteOnExit() }
    }
    /** A floor on the plate and a 10x10 ceiling facing down at z = 20. */
    private val shape = listOf(floatArrayOf(0f, 0f, 0f, 0f, 10f, 0f, 10f, 0f, 0f), floatArrayOf(0f, 0f, 20f, 0f, 10f, 20f, 10f, 0f, 20f), floatArrayOf(10f, 10f, 20f, 10f, 0f, 20f, 0f, 10f, 20f))

    @Test fun measuresBoxAndOverhang() {
        val m = Mesh.readStl(stl(shape)); val s = m.measure(M3.identity)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 10f, 10f, 20f), s.box, 1e-4f); assertEquals(100f, s.overhang, 0.1f)
        assertEquals("on its side nothing faces down", 0f, m.measure(M3.turn(0, 90)).overhang, 0.1f)
        assertEquals(20f, m.measure(M3.turn(0, 90)).box.let { it[4] - it[1] }, 1e-4f)
    }
    @Test fun fourTurnsComeBack() { for (a in 0..2) { var m = M3.identity; repeat(4) { m = M3.mul(M3.turn(a, 90), m) }; assertArrayEquals(M3.identity, m, 1e-5f) } }
    @Test fun rejectsShortStl() { val f = stl(shape); f.writeBytes(f.readBytes().copyOf(120)); assertThrows(java.io.IOException::class.java) { Mesh.readStl(f) } }

    private fun check(f: File) {
        val p = Preview.read(f); var changes = 0; f.forEachLine { if (it == ";LAYER_CHANGE") changes++ }
        assertEquals(changes, p.layers); assertEquals(changes, p.outside.ends.size); assertEquals(changes, p.inside.ends.size); assertEquals(0.2f, p.heights[0], 1e-4f)
        fun kinds(l: Lines) = (0 until l.size).map { l.data.get(it * 8 + 6).toInt() and 7 }.toSet().map { Part.entries[it] }.toSet()
        assertTrue(kinds(p.outside).containsAll(setOf(Part.Wall, Part.Support, Part.Surface))); assertEquals(setOf(Part.Inner, Part.Infill), kinds(p.inside))
        for (l in listOf(p.outside, p.inside)) {
            assertEquals(l.size, l.ends.last()); assertTrue(l.ends.toList().zipWithNext().all { (a, b) -> b >= a }); assertEquals(l.size * 8, l.data.limit())
            for (i in 0 until l.size) for (k in 0..1) assertTrue(l.data.getShort(i * 8 + k * 2) in 0..25600)
            val mid = p.layers / 2; assertEquals(p.heights[mid], l.data.getShort((l.ends[mid] - 1) * 8 + 4) / 100f, 0.011f)
        }
        println("${f.name}: ${p.outside.size * 8 / 1000} + ${p.inside.size * 8 / 1000} KB")
    }
    @Test fun readsRealEngineOutput() { val f = File("/tmp/t.gcode"); assumeTrue(f.exists()); check(f) }
    @Test fun readsTheRaven() { val f = File("/mnt/user-data/uploads/raven.gcode"); assumeTrue(f.exists()); check(f) }

    @Test fun laysAnySideDown() {
        for (n in listOf(floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, -1f), floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, -1f, 0f), floatArrayOf(0.6f, 0f, 0.8f), floatArrayOf(0.48f, -0.6f, 0.64f))) {
            val r = M3.toFloor(n); val o = (0..2).map { r[it * 3] * n[0] + r[it * 3 + 1] * n[1] + r[it * 3 + 2] * n[2] }
            assertEquals(0f, o[0], 1e-5f); assertEquals(0f, o[1], 1e-5f); assertEquals(-1f, o[2], 1e-5f); assertEquals(1f, M3.det(r), 1e-5f)
        }
    }
    @Test fun findsTheTappedSide() {
        val m = Mesh.readStl(stl(shape)); val none = floatArrayOf(0f, 0f, 0f); val up = floatArrayOf(0f, 0f, 1f); val from = floatArrayOf(5f, 5f, 10f)
        assertEquals("from below, the ceiling faces down", -1f, m.facing(M3.identity, none, from, up)!![2], 1e-4f)
        assertEquals("mirrored it still does", -1f, m.facing(M3.scale(-1f, 1f, 1f), floatArrayOf(10f, 0f, 0f), from, up)!![2], 1e-4f)
        assertNull(m.facing(M3.identity, none, floatArrayOf(50f, 5f, 10f), up))
    }
    @Test fun mirroringKeepsOverhang() { val m = Mesh.readStl(stl(shape)); assertEquals(m.measure(M3.identity).overhang, m.measure(M3.scale(-1f, 1f, 1f)).overhang, 0.1f) }
    private fun check(feet: List<Foot>) = arrange(feet).also { a ->
        assertEquals(feet.size, a.at.size)
        for (i in feet.indices) { if (a.fits) assertTrue(kotlin.math.abs(a.at[i][0]) + feet[i].w / 2 <= 128.01f && kotlin.math.abs(a.at[i][1]) + feet[i].d / 2 <= 128.01f)
            for (j in 0 until i) assertTrue(kotlin.math.abs(a.at[i][0] - a.at[j][0]) >= (feet[i].w + feet[j].w) / 2 + feet[i].pad + feet[j].pad - .1f || kotlin.math.abs(a.at[i][1] - a.at[j][1]) >= (feet[i].d + feet[j].d) / 2 + feet[i].pad + feet[j].pad - .1f) }
    }
    @Test fun arrangesThePlate() {
        assertTrue(check(listOf(Foot(256f, 256f, 4f))).fits); assertFalse(check(listOf(Foot(257f, 20f, 4f))).fits); assertFalse(check(List(2) { Foot(200f, 200f, 4f) }).fits); assertTrue(check(List(2) { Foot(200f, 100f, 4f) }).fits)
        assertTrue(check(List(60) { Foot(20f, 22f, 4f) }).fits); assertArrayEquals(floatArrayOf(0f, 0f), check(listOf(Foot(50f, 50f, 17.5f))).at[0], 0f)
        assertTrue("raven, cube and a bar", check(listOf(Foot(127f, 95f, 17.5f), Foot(20f, 20f, 4f), Foot(200f, 10f, 4f))).fits)
        val r = java.util.Random(7); repeat(300) { check(List(1 + r.nextInt(25)) { Foot(5 + r.nextFloat() * 90, 5 + r.nextFloat() * 90, if (r.nextBoolean()) 4f else 17.5f) }) }
    }
    @Test fun looksBeforeEveryTriangle() {
        val a = floatArrayOf(0f, 0f, 0f); val b = floatArrayOf(10f, 10f, 10f)
        assertTrue(crosses(floatArrayOf(5f, 5f, 50f), floatArrayOf(0f, 0f, -1f), a, b)); assertFalse(crosses(floatArrayOf(5f, 5f, 50f), floatArrayOf(0f, 0f, 1f), a, b)); assertFalse(crosses(floatArrayOf(15f, 5f, 50f), floatArrayOf(0f, 0f, -1f), a, b))
    }
    @Test fun recognizesFilesByContent() {
        fun kind(f: File) = f.inputStream().use { sniff(it.readNBytes(65536), f.length()) }
        assertEquals("stl", kind(stl(shape))); assertEquals("zip", sniff(byteArrayOf(80, 75, 3, 4, 0), 5))
        assertEquals("stl", sniff("solid x\n facet normal 0 0 1\n".toByteArray(), 30)); assertEquals("obj", sniff("# hi\nv 0 0 0\nv 1 0 0\nv 0 1 0.5\nf 1 2 3".toByteArray(), 40))
        assertEquals("gcode", sniff("; hi\nG28\nM104 S200\nG1 X1 Y2\n".toByteArray(), 40))
        assertNull(sniff("Hello, this is a letter.\nBye".toByteArray(), 30)); assertNull(sniff(byteArrayOf(-119, 80, 78, 71, 0, 0), 6)); assertNull(sniff(ByteArray(0), 0))
        for (n in listOf("raven.gcode")) File("/mnt/user-data/uploads/$n").takeIf { it.exists() }?.let { assertEquals("gcode", kind(it)) }
        File("/mnt/user-data/outputs/Lantern test cube.stl").takeIf { it.exists() }?.let { assertEquals("stl", kind(it)) }
    }
    @Test fun saysAlmostDone() { assertEquals("Almost done", timeLeft(0, 99)); assertNull(timeLeft(0, 0)); assertNull(timeLeft(null, 99)); assertEquals(duration(90), timeLeft(90, 99)) }
}

class CatalogTest {
    private val c = Catalog(File("src/main/assets/settings.json").readText())
    private val o = SliceOptions("0.20mm Standard @Elegoo CC2 0.4 nozzle", "Elegoo PLA @ECC2", "#000000")
    @Test fun knowsPresets() { assertEquals("2", c.value(o, "wall_loops")); assertEquals("15%", c.value(o, "sparse_infill_density")); assertEquals("210", c.value(o, "nozzle_temperature")); assertEquals("tree(auto)", c.value(o, "support_type")); assertEquals("auto_brim", c.value(o, "brim_type")) }
    @Test fun keepsOnlyChanges() { val a = c.with(o, "wall_loops", "3"); assertEquals(mapOf("wall_loops" to "3"), a.set); assertTrue(c.with(a, "wall_loops", "2").set.isEmpty()) }
    @Test fun vaseSetsItsNeeds() { val v = c.with(c.with(o, "enable_support", "1"), "spiral_mode", "1"); assertEquals("1", c.value(v, "wall_loops")); assertEquals("0", c.value(v, "enable_support")); assertEquals("2", c.value(c.with(v, "spiral_mode", "0"), "wall_loops")) }
    @Test fun checksTyping() {
        val t = c.all.getValue("nozzle_temperature"); assertEquals("215", t.parse(" 215 ")); assertNull(t.parse("400")); assertNull(t.parse("21.5")); assertNull(t.parse("NaN")); assertNull(t.parse(""))
        assertEquals("20%", c.all.getValue("sparse_infill_density").parse("20")); assertNull(c.all.getValue("sparse_infill_density").parse("120"))
        val w = c.all.getValue("outer_wall_line_width"); assertEquals("0.45", w.parse("0,45")); assertEquals("110%", w.parse("110%")); assertNull(w.parse("-1"))
    }
    @Test fun profilesRoundTrip() { val p = Profile("Ünïque \"x\"", o.quality, o.filament, mapOf("wall_loops" to "3")); assertEquals(listOf(p), profiles(profileJson(listOf(p)))); assertTrue(profiles("junk").isEmpty()) }
    /** Every setting must have a value it would itself accept for each preset. */
    @Test fun presetValuesAreValid() { val j = org.json.JSONObject(File("src/main/assets/settings.json").readText()); val bad = ArrayList<String>()
        for (q in j.getJSONObject("process").keys()) for (f in j.getJSONObject("filament").keys()) for (s in c.all.values) { val v = c.value(SliceOptions(q, f, "#000000"), s.key); val ok = when (s.type) { "bool" -> v == "0" || v == "1"; "choice" -> v in s.values; else -> s.parse(v) != null }; if (!ok) bad += "${s.key}=$v" }
        println(bad.toSet()); assertTrue(bad.toSet().toString(), bad.isEmpty()) }
    @Test fun guidesMatchRealSettings() { for ((k, g) in GUIDES) { assertTrue(k, k in c.all || k == "color_change"); assertTrue(k, g.short.length in 5..70 && g.what.isNotEmpty() && g.change.isNotEmpty()) } }

    // --- several colors ---
    private val black = Ink("Elegoo PLA @ECC2", "#000000"); private val grey = Ink("Elegoo PLA @ECC2", "#747C7E")
    private fun cube(id: Int, vararg inks: Ink) = Item(id, "m$id", Mesh(ByteBuffer.allocate(0), 0), Shape(floatArrayOf(0f, 0f, 0f, 20f, 20f, 20f), 0f), inks = inks.toList())
    private fun plate(vararg i: Item, changes: List<Change> = emptyList()) = SliceState("x", Step.Ready, o, items = i.toList(), changes = changes)
    @Test fun numbersColorsAndLeavesRoomForTheTower() {
        val one = plate(cube(1, black)); assertEquals(listOf(black), one.inks); assertNull(one.tower); assertArrayEquals(floatArrayOf(0f, 0f), one.spots(one.items[0])[0], 0f)
        val two = plate(cube(1, black), cube(2, grey)); assertEquals(listOf(black, grey), two.inks); assertTrue(two.fits)
        val t = two.towerBox!!; for (i in two.items) { val at = two.spots(i)[0]; assertTrue(kotlin.math.abs(at[0] - t[0]) >= 10 + t[2] / 2 + 5 || kotlin.math.abs(at[1] - t[1]) >= 10 + t[3] / 2 + 5) }
        val up = plate(cube(1, black), changes = listOf(Change(5f, grey), Change(10f, black))); assertEquals(listOf(black, grey), up.inks); assertEquals(2, up.used.size)
        val off = plate(cube(1, black, grey), changes = listOf(Change(5f, grey))); assertTrue("height changes only work from one color", off.used.isEmpty())
        val j = sliceJson(File("/r"), File("/d"), File("/o"), File("/t"), off); val parts = j.getJSONArray("items").getJSONObject(0).getJSONArray("parts")
        assertEquals("/d/clean-1.stl.2.stl", parts.getJSONObject(1).getString("model")); assertEquals(2, parts.getJSONObject(1).getInt("tool")); assertEquals(2, j.getJSONArray("tower").length())
        assertEquals(2, sliceJson(File("/r"), File("/d"), File("/o"), File("/t"), up).getJSONArray("changes").getJSONObject(0).getInt("tool"))
        assertEquals(listOf("PLA", "PETG"), plate(cube(1, black), cube(2, Ink("Elegoo PETG @ECC2", "#ffffff"))).mixed)
    }
    @Test fun towerRoomCoversTheEnginesTowers() { for ((n, h, d) in listOf(Triple(2, 20f, 17.2f), Triple(4, 10f, 32.8f), Triple(2, 50f, 33.2f), Triple(4, 50f, 33.2f), Triple(4, 100f, 60f), Triple(2, 200f, 113.6f))) assertTrue("$n $h", towerRoom(n, h).d >= d && towerRoom(n, h).w >= 44.8f)
        for ((n, l, d) in listOf(Triple(2, .08f, 29f), Triple(3, .08f, 44.7f), Triple(4, .08f, 61.6f), Triple(2, .1f, 25.1f), Triple(2, .12f, 22.4f), Triple(2, .14f, 20.3f), Triple(2, .16f, 18f), Triple(2, .2f, 15.6f))) assertTrue("$n $l", towerRoom(n, 4f, l).d >= d && towerRoom(n, 4f, l).w >= 46.2f)
        assertEquals(0.08f, SliceOptions("0.08mm Optimal @Elegoo CC2 0.2 nozzle", "", "").layer); assertEquals(0.3f, SliceOptions("0.08mm Optimal", "", "", mapOf("layer_height" to "0.3")).layer) }
    @Test fun givesPartsDifferentSlots() {
        val slots = listOf(grey, black, Ink("Elegoo PLA @ECC2", "#FF0000"))
        assertEquals(listOf(black, grey), partInks(listOf("", ""), black, slots)); assertEquals(listOf(slots[2], black), partInks(listOf("#EE1111", "#111111FF"), black, slots))
        assertEquals(2, partInks(listOf("", ""), black, emptyList()).distinct().size)
    }
    @Test fun seesWhichColorIsPrinting() {
        val f = File("/home/claude/engine/t/mc_z.gcode"); assumeTrue(f.exists()); val p = Preview.read(f)
        fun tool(layer: Int, part: Part) = (p.outside.ends[layer - 1] until p.outside.ends[layer]).map { p.outside.data.get(it * 8 + 6).toInt() }.filter { it and 7 == part.ordinal }.map { it shr 3 }.toSet()
        for ((z, t) in listOf(4.8f to 0, 5f to 1, 9.8f to 1, 10f to 0, 19f to 0)) { val l = p.heights.indexOfFirst { kotlin.math.abs(it - z) < .01f }; assertEquals("$z", setOf(t), tool(l, Part.Wall)) }
        assertTrue(p.outside.data.let { d -> (0 until p.outside.size).any { d.get(it * 8 + 6).toInt() and 7 == Part.Tower.ordinal } })
    }
}
