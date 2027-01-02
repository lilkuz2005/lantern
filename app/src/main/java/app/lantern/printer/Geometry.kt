package app.lantern.printer

import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** 3x3 matrices, row by row. */
object M3 {
    val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    fun mul(a: FloatArray, b: FloatArray) = FloatArray(9) { i -> (0..2).sumOf { (a[i / 3 * 3 + it] * b[it * 3 + i % 3]).toDouble() }.toFloat() }
    fun turn(axis: Int, degrees: Int): FloatArray {
        val c = cos(Math.toRadians(degrees.toDouble())).toFloat().let { if (abs(it) < 1e-6f) 0f else it }; val s = sin(Math.toRadians(degrees.toDouble())).toFloat().let { if (abs(it) < 1e-6f) 0f else it }
        return when (axis) { 0 -> floatArrayOf(1f, 0f, 0f, 0f, c, -s, 0f, s, c); 1 -> floatArrayOf(c, 0f, s, 0f, 1f, 0f, -s, 0f, c); else -> floatArrayOf(c, -s, 0f, s, c, 0f, 0f, 0f, 1f) }
    }
    fun scale(x: Float, y: Float = x, z: Float = x) = floatArrayOf(x, 0f, 0f, 0f, y, 0f, 0f, 0f, z)
    fun det(m: FloatArray) = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
    /** The shortest turn that points unit direction [n] straight down. */
    fun toFloor(n: FloatArray): FloatArray {
        val c = -n[2]; if (c > 0.99999f) return identity; if (c < -0.99999f) return turn(0, 180)
        // Axis is n x (0, 0, -1).
        val x = -n[1]; val y = n[0]; val k = 1 / (1 + c)
        return floatArrayOf(c + x * x * k, x * y * k, y, x * y * k, c + y * y * k, -x, -y, x, c)
    }
}

/** Box (minX, minY, minZ, maxX, maxY, maxZ) in mm and the area in mm2 that hangs over nothing. */
class Shape(val box: FloatArray, val overhang: Float, /** Its outline from above, counterclockwise and bulging outward everywhere. */ val hull: List<FloatArray> = corners(box))

/** Triangles ready for the screen: 3 floats of position and 4 bytes of normal per corner. */
class Mesh(val data: ByteBuffer, val triangles: Int, parts: List<Int> = emptyList()) {
    /** Triangle ranges of each separately colored part, in file order. */
    val ranges: List<IntArray> = if (parts.size > 1 && parts.sum() == triangles) { var at = 0; parts.map { n -> intArrayOf(at, n).also { at += n } } } else listOf(intArrayOf(0, triangles))
    /** Measures the model as turned by [m]. */
    fun measure(m: FloatArray): Shape {
        val b = floatArrayOf(1e9f, 1e9f, 1e9f, -1e9f, -1e9f, -1e9f); val v = FloatArray(9)
        for (i in 0 until triangles * 3) {
            val x = data.getFloat(i * 16); val y = data.getFloat(i * 16 + 4); val z = data.getFloat(i * 16 + 8)
            for (k in 0..2) { val q = m[k * 3] * x + m[k * 3 + 1] * y + m[k * 3 + 2] * z; if (q < b[k]) b[k] = q; if (q > b[k + 3]) b[k + 3] = q }
        }
        var hang = 0.0; val side = if (M3.det(m) < 0) -1f else 1f // a mirrored shape has its triangles inside out
        for (t in 0 until triangles) {
            for (c in 0..2) { val o = (t * 3 + c) * 16; val x = data.getFloat(o); val y = data.getFloat(o + 4); val z = data.getFloat(o + 8); for (k in 0..2) v[c * 3 + k] = m[k * 3] * x + m[k * 3 + 1] * y + m[k * 3 + 2] * z }
            val ax = v[3] - v[0]; val ay = v[4] - v[1]; val az = v[5] - v[2]; val bx = v[6] - v[0]; val by = v[7] - v[1]; val bz = v[8] - v[2]
            val nx = ay * bz - az * by; val ny = az * bx - ax * bz; val nz = ax * by - ay * bx; val l = sqrt(nx * nx + ny * ny + nz * nz)
            // Facing down more steeply than about 50 degrees, and not lying on the plate.
            if (l > 0 && side * nz / l < -0.77f && (v[2] + v[5] + v[8]) / 3 > b[2] + 0.6f) hang += l / 2
        }
        // The outline only needs the leftmost and rightmost point of each thin strip, which keeps this quick for millions of triangles.
        val rows = 512; val deep = (b[4] - b[1]).coerceAtLeast(1e-6f); val left = arrayOfNulls<FloatArray>(rows); val right = arrayOfNulls<FloatArray>(rows); val ends = arrayOfNulls<FloatArray>(2)
        for (i in 0 until triangles * 3) {
            val x0 = data.getFloat(i * 16); val y0 = data.getFloat(i * 16 + 4); val z0 = data.getFloat(i * 16 + 8)
            val x = m[0] * x0 + m[1] * y0 + m[2] * z0; val y = m[3] * x0 + m[4] * y0 + m[5] * z0; val r = ((y - b[1]) / deep * (rows - 1)).toInt().coerceIn(0, rows - 1)
            left[r].let { if (it == null) left[r] = floatArrayOf(x, y) else if (x < it[0]) { it[0] = x; it[1] = y } }
            right[r].let { if (it == null) right[r] = floatArrayOf(x, y) else if (x > it[0]) { it[0] = x; it[1] = y } }
            if (y == b[1]) ends[0] = floatArrayOf(x, y) else if (y == b[4]) ends[1] = floatArrayOf(x, y)
        }
        return Shape(b, hang.toFloat(), outline(left.filterNotNull() + right.filterNotNull() + ends.filterNotNull()).ifEmpty { corners(b) })
    }
    /** Which way the surface faces where a ray first meets the model, then how far away that is, or null for a miss. The model is turned by [m], then moved by [move]. */
    fun facing(m: FloatArray, move: FloatArray, from: FloatArray, dir: FloatArray): FloatArray? {
        val v = FloatArray(9); var best = Float.MAX_VALUE; var out: FloatArray? = null; val side = if (M3.det(m) < 0) -1f else 1f
        for (t in 0 until triangles) {
            for (c in 0..2) { val o = (t * 3 + c) * 16; val x = data.getFloat(o); val y = data.getFloat(o + 4); val z = data.getFloat(o + 8); for (k in 0..2) v[c * 3 + k] = m[k * 3] * x + m[k * 3 + 1] * y + m[k * 3 + 2] * z + move[k] }
            val ax = v[3] - v[0]; val ay = v[4] - v[1]; val az = v[5] - v[2]; val bx = v[6] - v[0]; val by = v[7] - v[1]; val bz = v[8] - v[2]
            val px = dir[1] * bz - dir[2] * by; val py = dir[2] * bx - dir[0] * bz; val pz = dir[0] * by - dir[1] * bx
            val det = ax * px + ay * py + az * pz; if (abs(det) < 1e-12f) continue
            val sx = from[0] - v[0]; val sy = from[1] - v[1]; val sz = from[2] - v[2]
            val u = (sx * px + sy * py + sz * pz) / det; if (u < 0 || u > 1) continue
            val qx = sy * az - sz * ay; val qy = sz * ax - sx * az; val qz = sx * ay - sy * ax
            val w = (dir[0] * qx + dir[1] * qy + dir[2] * qz) / det; if (w < 0 || u + w > 1) continue
            val far = (bx * qx + by * qy + bz * qz) / det; if (far <= 0 || far >= best) continue
            val nx = ay * bz - az * by; val ny = az * bx - ax * bz; val nz = ax * by - ay * bx; val l = side * sqrt(nx * nx + ny * ny + nz * nz); if (l == 0f) continue
            best = far; out = floatArrayOf(nx / l, ny / l, nz / l, far)
        }
        return out
    }
    companion object {
        fun readStl(f: File, parts: List<Int> = emptyList()): Mesh = BufferedInputStream(f.inputStream(), 1 shl 16).use { s ->
            val head = ByteArray(84); s.fully(head)
            val n = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt(80)
            if (n <= 0 || f.length() < 84L + 50L * n) throw IOException("The model couldn't be read.")
            val out = ByteBuffer.allocateDirect(n * 48).order(ByteOrder.nativeOrder())
            val rec = ByteArray(50); val r = ByteBuffer.wrap(rec).order(ByteOrder.LITTLE_ENDIAN); val p = FloatArray(9)
            repeat(n) {
                s.fully(rec); for (i in 0..8) p[i] = r.getFloat(12 + i * 4)
                val ax = p[3] - p[0]; val ay = p[4] - p[1]; val az = p[5] - p[2]; val bx = p[6] - p[0]; val by = p[7] - p[1]; val bz = p[8] - p[2]
                val x = ay * bz - az * by; val y = az * bx - ax * bz; val z = ax * by - ay * bx; val l = sqrt(x * x + y * y + z * z).coerceAtLeast(1e-20f)
                for (c in 0..2) { out.putFloat(p[c * 3]).putFloat(p[c * 3 + 1]).putFloat(p[c * 3 + 2]); out.put((x / l * 127).toInt().toByte()).put((y / l * 127).toInt().toByte()).put((z / l * 127).toInt().toByte()).put(0) }
            }
            out.rewind(); Mesh(out, n, parts)
        }
        private fun InputStream.fully(b: ByteArray) { var o = 0; while (o < b.size) { val n = read(b, o, b.size - o); if (n < 0) throw IOException("The model file is cut short."); o += n } }
    }
}

enum class Part { Wall, Support, Brim, Surface, Inner, Infill, Tower }

/** Lines of one kind for the screen. Per corner: x, y, z as hundredths of a millimeter (shorts), the part plus 8 times the filament, and a brightness from the
    line's direction so shapes read as solid. [ends] is the corner count after each layer. */
class Lines {
    var data: ByteBuffer = ByteBuffer.allocateDirect(1 shl 18).order(ByteOrder.nativeOrder()); private set
    private val marks = ArrayList<Int>(); private var count = 0
    val ends by lazy { marks.toIntArray() }
    val size get() = count
    fun add(x: Float, y: Float, nx: Float, ny: Float, z: Float, part: Part, tool: Int = 0) {
        if (data.remaining() < 16) {
            if (data.capacity() > 200_000_000) throw IOException("The preview is too large to show.")
            val b = ByteBuffer.allocateDirect(data.capacity() * 2).order(ByteOrder.nativeOrder()); data.flip(); b.put(data); data = b
        }
        val dx = nx - x; val dy = ny - y; val light = (150 + 100 * abs((dx * 0.8f + dy * 0.6f) / sqrt(dx * dx + dy * dy))).toInt()
        val kind = part.ordinal + 8 * tool; corner(x, y, z, kind, light); corner(nx, ny, z, kind, light); count += 2
    }
    private fun corner(x: Float, y: Float, z: Float, kind: Int, light: Int) { data.putShort((x * 100).roundToInt().toShort()).putShort((y * 100).roundToInt().toShort()).putShort((z * 100).roundToInt().toShort()).put(kind.toByte()).put(light.toByte()) }
    fun endLayer() { marks += count }
    fun done() { data.flip() }
}

/** The sliced print: [outside] is what you'd see from outside; [inside] is shown only for the layer you're looking at. */
class Preview(val outside: Lines, val inside: Lines, val heights: FloatArray) {
    val layers get() = heights.size
    /** Twice the distance from the middle of the plate to the farthest line, or the height if that's more. */
    val span by lazy { val d = outside.data.duplicate().order(ByteOrder.nativeOrder()); var far = 0; for (i in 0 until outside.size) { far = maxOf(far, abs(d.getShort(i * 8) - 12800), abs(d.getShort(i * 8 + 2) - 12800)) }; maxOf(far / 50f, heights.last()) }
    companion object {
        /** The CC2 presets write relative extrusion (M83) and straight moves only. */
        fun read(f: File): Preview = f.inputStream().use(::read)
        fun read(f: InputStream): Preview {
            val out = Lines(); val ins = Lines(); val heights = ArrayList<Float>(); var done = 0
            var x = 0f; var y = 0f; var z = 0f; var part: Part? = null; var started = false; var tool = 0
            fun close() { out.endLayer(); ins.endLayer(); done++ }
            f.reader(Charsets.ISO_8859_1).buffered(1 shl 16).let { r ->
                while (true) {
                    val l = r.readLine() ?: break
                    if (l.isEmpty()) continue
                    if (l[0] == ';') {
                        if (l == ";LAYER_CHANGE") { if (started) close(); started = true; part = null }
                        else if (l.startsWith(";Z:")) { if (heights.size == done) heights += l.substring(3).toFloatOrNull() ?: z }
                        else if (l.startsWith(";TYPE:")) part = when (l.substring(6)) {
                            "Outer wall", "Overhang wall" -> Part.Wall
                            "Support", "Support interface", "Support transition" -> Part.Support
                            "Brim", "Skirt" -> Part.Brim
                            "Top surface", "Bottom surface", "Bridge", "Ironing" -> Part.Surface
                            "Inner wall", "Gap infill" -> Part.Inner
                            "Prime tower" -> Part.Tower
                            "Custom" -> null
                            else -> Part.Infill
                        } else if (l.startsWith("; EXECUTABLE_BLOCK_END")) break
                        continue
                    }
                    if (l[0] == 'T' && l.length > 1 && l[1].isDigit()) { tool = (l[1] - '0').coerceAtMost(3); continue }
                    if (l[0] != 'G' || l.length < 4 || l[2] != ' ' || (l[1] != '1' && l[1] != '0')) continue
                    var nx = x; var ny = y; var e = 0f; var i = 3
                    while (i < l.length) {
                        val c = l[i]; if (c == ';') break
                        if (c == ' ') { i++; continue }
                        var j = i + 1; while (j < l.length && l[j] != ' ' && l[j] != ';') j++
                        if (c == 'X' || c == 'Y' || c == 'Z' || c == 'E') { val v = l.substring(i + 1, j).toFloatOrNull(); if (v != null) when (c) { 'X' -> nx = v; 'Y' -> ny = v; 'Z' -> z = v; else -> e = v } }
                        i = j
                    }
                    val p = part
                    if (e > 0 && started && p != null && (nx != x || ny != y)) (if (p == Part.Inner || p == Part.Infill) ins else out).add(x, y, nx, ny, z, p, tool)
                    x = nx; y = ny
                }
            }
            if (started) close()
            if (done == 0 || out.size == 0) throw IOException("This file doesn't say where its layers are.")
            while (heights.size < done) heights += heights.lastOrNull() ?: 0f
            out.done(); ins.done()
            return Preview(out, ins, heights.toFloatArray())
        }
    }
}

/** One thing to stand on the plate: its size and how much room to keep around it. */
class Foot(val w: Float, val d: Float, val pad: Float)
/** Middles in the order given, from the plate's middle, and whether everything is on the plate. */
class Arranged(val at: List<FloatArray>, val fits: Boolean)

/** Room for the tower the printer cleans the nozzle on between colors. Taller prints get a deeper one so it can't tip, and thinner layers need more room
    to hold the same plastic. Measured from the engine's own towers. */
fun towerRoom(colors: Int, height: Float, layer: Float = 0.2f) = Foot(48f, maxOf(12.5f + 1.4f * (colors - 1) / layer.coerceIn(0.05f, 0.6f), 9f + 0.55f * height), 5f)

/** Lines everything up in rows, deepest first, in whichever row width gives the most compact block, and centers it. */
fun arrange(feet: List<Foot>): Arranged {
    if (feet.size == 1) return Arranged(listOf(floatArrayOf(0f, 0f)), feet[0].w <= 256 && feet[0].d <= 256)
    val order = feet.indices.sortedByDescending { feet[it].d + 2 * feet[it].pad }
    var best: List<FloatArray>? = null; var bestSpan = Float.MAX_VALUE
    val widest = feet.maxOf { it.w + 2 * it.pad }
    for (step in 0..100) {
        val limit = widest + step * 4f
        val at = Array(feet.size) { FloatArray(2) }; var x = 0f; var y = 0f; var deep = 0f
        for (i in order) {
            val w = feet[i].w + 2 * feet[i].pad; val d = feet[i].d + 2 * feet[i].pad
            if (x > 0 && x + w > limit + 0.01f) { x = 0f; y += deep; deep = 0f }
            at[i][0] = x + w / 2; at[i][1] = y + d / 2; x += w; deep = maxOf(deep, d)
        }
        val x0 = feet.indices.minOf { at[it][0] - feet[it].w / 2 }; val x1 = feet.indices.maxOf { at[it][0] + feet[it].w / 2 }
        val y0 = feet.indices.minOf { at[it][1] - feet[it].d / 2 }; val y1 = feet.indices.maxOf { at[it][1] + feet[it].d / 2 }
        val span = maxOf(x1 - x0, y1 - y0)
        if (span < bestSpan - 0.01f) { bestSpan = span; at.forEach { it[0] -= (x0 + x1) / 2; it[1] -= (y0 + y1) / 2 }; best = at.toList() }
    }
    return Arranged(best!!, bestSpan <= 250f)
}

/** How far along a line of sight a box begins, or null when the line misses it. */
fun enters(from: FloatArray, dir: FloatArray, min: FloatArray, max: FloatArray): Float? {
    var near = 0f; var far = Float.MAX_VALUE
    for (k in 0..2) {
        if (abs(dir[k]) < 1e-9f) { if (from[k] < min[k] || from[k] > max[k]) return null; continue }
        val a = (min[k] - from[k]) / dir[k]; val b = (max[k] - from[k]) / dir[k]; near = maxOf(near, minOf(a, b)); far = minOf(far, maxOf(a, b))
    }
    return near.takeIf { it <= far }
}
/** A quick check before looking at every triangle. */
fun crosses(from: FloatArray, dir: FloatArray, min: FloatArray, max: FloatArray) = enters(from, dir, min, max) != null

/** What a file really is, from its first bytes and length, for downloads that lost their proper name. Zips and 3MFs both come back as "zip". */
fun sniff(head: ByteArray, length: Long): String? {
    if (head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2].toInt() == 3 && head[3].toInt() == 4) return "zip"
    if (head.size >= 84) { val n = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt(80).toLong() and 0xffffffffL; if (n > 0 && length == 84 + 50 * n) return "stl" }
    if (head.any { it.toInt() == 0 }) return null
    val text = String(head, Charsets.ISO_8859_1); val lines = text.lines().map { it.trim() }
    return when {
        text.trimStart().startsWith("solid") && "facet" in text -> "stl"
        "HEADER_BLOCK_START" in text || lines.count { Regex("[GM]\\d+( .*)?").matches(it) } >= 3 -> "gcode"
        lines.count { Regex("v( +-?[\\d.eE+-]+){3,}.*").matches(it) } >= 3 -> "obj"
        else -> null
    }
}
