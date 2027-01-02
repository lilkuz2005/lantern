package app.lantern.printer

import kotlin.math.*

fun corners(b: FloatArray) = listOf(floatArrayOf(b[0], b[1]), floatArrayOf(b[3], b[1]), floatArrayOf(b[3], b[4]), floatArrayOf(b[0], b[4]))

/** The rubber band around a set of points. */
fun outline(p: List<FloatArray>): List<FloatArray> {
    val s = p.sortedWith(compareBy({ it[0] }, { it[1] })); if (s.size < 3) return emptyList()
    fun side(l: List<FloatArray>): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        for (c in l) {
            while (out.size > 1) { val a = out[out.size - 2]; val b = out.last(); if ((b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]) > 1e-5f) break; out.removeAt(out.size - 1) }
            out += c
        }
        return out.dropLast(1)
    }
    return (side(s) + side(s.asReversed())).takeIf { it.size > 2 }.orEmpty()
}

/** How far apart two outlines are at least, in mm; zero or less when they touch. Never more than the true distance. */
fun gap(a: List<FloatArray>, b: List<FloatArray>): Float {
    var best = -Float.MAX_VALUE
    for ((p, q) in listOf(a to b, b to a)) for (i in p.indices) {
        val u = p[i]; val v = p[(i + 1) % p.size]; val x = v[1] - u[1]; val y = u[0] - v[0]; val l = hypot(x, y); if (l < 1e-6f) continue
        best = max(best, q.minOf { ((it[0] - u[0]) * x + (it[1] - u[1]) * y) / l })
    }
    return best
}

/** Something standing on the plate. [key] names one copy of one model and stays the same while others come and go. [hull] is measured from its middle. */
class Stand(val key: Int, val foot: Foot, val hull: List<FloatArray>) {
    val reach = max(foot.w, foot.d) / 2
    fun at(x: Float, y: Float) = hull.map { floatArrayOf(it[0] + x, it[1] + y) }
    companion object {
        const val TOWER = -1
        fun key(item: Int, copy: Int) = item * 100 + copy
        fun box(key: Int, f: Foot) = Stand(key, f, corners(floatArrayOf(-f.w / 2, -f.d / 2, 0f, f.w / 2, f.d / 2, 0f)))
    }
}

/** The front right corner belongs to the printer's own parts, so nothing can print there. */
val KEEP_OUT = corners(floatArrayOf(118f, -128f, 0f, 128f, -108f, 0f))

/** Where everything stands once things have been moved by hand. [touching] are the keys that overlap something; [close] the ones with less room around them than they'd like. */
class Placed(val at: List<FloatArray>, val touching: Set<Int>, val close: Set<Int>, val fits: Boolean)

/** Keeps the middle of something far enough in that all of it stays on the plate. */
fun onPlate(f: Foot, x: Float, y: Float) = floatArrayOf(max(0f, 128 - f.w / 2).let { x.coerceIn(-it, it) }, max(0f, 128 - f.d / 2).let { y.coerceIn(-it, it) })

/** Things in [hand] stay where they were put. Anything else, such as a model that was just added, gets the free spot closest to the middle. */
fun place(stands: List<Stand>, hand: Map<Int, FloatArray>): Placed {
    val at = arrayOfNulls<FloatArray>(stands.size); var full = false
    stands.forEachIndexed { i, s -> hand[s.key]?.let { at[i] = onPlate(s.foot, it[0], it[1]) } }
    for (i in stands.indices.filter { at[it] == null }.sortedByDescending { stands[it].foot.w * stands[it].foot.d }) {
        val s = stands[i]; val spots = ArrayList<FloatArray>(); val w = 125 - s.foot.w / 2; val d = 125 - s.foot.d / 2
        if (w >= 0 && d >= 0) { val nx = (w / 4).toInt(); val ny = (d / 4).toInt(); for (x in -nx..nx) for (y in -ny..ny) spots += floatArrayOf(x * 4f, y * 4f) }
        fun free(p: FloatArray): Boolean {
            fun clear(f: Foot, q: FloatArray, more: Float) = abs(p[0] - q[0]) >= (f.w + s.foot.w) / 2 + more || abs(p[1] - q[1]) >= (f.d + s.foot.d) / 2 + more
            return clear(Foot(10f, 20f, 0f), floatArrayOf(123f, -118f), 1f) && stands.indices.all { j -> at[j].let { it == null || clear(stands[j].foot, it, s.foot.pad + stands[j].foot.pad) } }
        }
        at[i] = spots.sortedBy { it[0] * it[0] + it[1] * it[1] }.firstOrNull(::free) ?: floatArrayOf(0f, 0f).also { full = true }
    }
    val touching = HashSet<Int>(); val close = HashSet<Int>(); val p = at.map { it!! }; val hulls = stands.mapIndexed { i, s -> s.at(p[i][0], p[i][1]) }
    for (i in stands.indices) {
        val s = stands[i]; if (gap(hulls[i], KEEP_OUT) <= 0) touching += s.key
        for (j in 0 until i) {
            val o = stands[j]; val pad = s.foot.pad + o.foot.pad; if (abs(p[i][0] - p[j][0]) > (s.foot.w + o.foot.w) / 2 + pad || abs(p[i][1] - p[j][1]) > (s.foot.d + o.foot.d) / 2 + pad) continue
            val g = gap(hulls[i], hulls[j]); if (g <= 0.3f) { touching += s.key; touching += o.key } else if (g < pad - 0.1f) { close += s.key; close += o.key }
        }
    }
    return Placed(p, touching, close - touching, !full && touching.isEmpty() && stands.all { it.foot.w <= 256.01f && it.foot.d <= 256.01f })
}
