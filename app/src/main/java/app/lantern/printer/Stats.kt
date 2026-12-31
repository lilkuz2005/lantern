package app.lantern.printer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.PI
import kotlin.math.roundToInt

/** Where the head is and how fast it was told to go. [speed] is in mm/s, [e] is the filament position in mm. */
data class Motion(val at: Long, val speed: Double?, val e: Double?, val z: Double?)
data class LiveStats(val speed: Double?, val filament: Double?, val z: Double?, val trail: List<Float>) {
    /** Melted plastic per second for the usual 1.75 mm filament. */
    val flow get() = filament?.let { it * AREA }
    companion object { const val AREA = PI * 1.75 * 1.75 / 4 }
}

/**
 * The printer says where the filament is, not how fast it moves, so the speed is worked out from how far it got over the last [WINDOW].
 * One reading alone would jump between a fast wall, a pull-back and a move with nothing coming out.
 */
class FlowMeter {
    /** [used] filament and the [counted] time it took, both since the first reading. */
    private class Mark(val at: Long, val used: Double, val counted: Long)
    private val seen = ArrayDeque<Mark>()
    private var last: Double? = null; private var lastAt = 0L; private var total = 0.0; private var counted = 0L
    private val trail = ArrayDeque<Float>(); private var trailAt = 0L

    fun clear() { seen.clear(); last = null; total = 0.0; counted = 0; trail.clear(); trailAt = 0 }
    fun add(m: Motion): LiveStats {
        val gap = seen.lastOrNull()?.let { m.at - it.at } ?: 0
        if (gap > WINDOW || gap < 0) clear() // the connection dropped, so there's nothing to average over
        var rate: Double? = null
        if (m.e != null) {
            // The slicer sets the position back to zero on every layer, and pulls filament back a little (0.8 mm) before moves.
            // A bigger step back is a reset. What came out during it can't be known, so that stretch counts for neither filament nor time.
            last?.let { val d = m.e - it; if (d > -RESET) { total += d; counted += m.at - lastAt } }
            last = m.e; lastAt = m.at; seen.addLast(Mark(m.at, total, counted))
            while (seen.size > 2 && m.at - seen[1].at >= WINDOW) seen.removeFirst()
            val from = seen.first(); val span = counted - from.counted
            if (m.at - from.at >= WINDOW / 3 && span >= 1000) rate = ((total - from.used) / span * 1000).coerceAtLeast(0.0)
        }
        if (rate != null && m.at - trailAt >= STEP) { trail.addLast((rate * LiveStats.AREA).toFloat()); trailAt = m.at; while (trail.size > POINTS) trail.removeFirst() }
        return LiveStats(m.speed, rate, m.z, trail.toList())
    }
    companion object { const val WINDOW = 15_000L; const val STEP = 2000L; const val POINTS = 90; const val RESET = 1.5 }
}

fun oneDecimal(v: Double) = "%.1f".format(v)

@Composable
fun StatsBlock(hub: Hub) {
    val s = hub.stats.collectAsStateWithLifecycle().value ?: return
    if (s.speed == null && s.filament == null && s.z == null) return // this firmware doesn't share them
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Live stats", style = MaterialTheme.typography.bodyMedium, color = soft)
        Row(Modifier.fillMaxWidth()) {
            Fact("Head speed", s.speed?.let { "${it.roundToInt()} mm/s" } ?: "–", Modifier.weight(1f))
            Fact("Height", s.z?.let { "${oneDecimal(it)} mm" } ?: "–", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            Fact("Extrusion speed", s.filament?.let { "${oneDecimal(it)} mm/s" } ?: "–", Modifier.weight(1f))
            Fact("Flow", s.flow?.let { "${oneDecimal(it)} mm³/s" } ?: "–", Modifier.weight(1f))
        }
        if (s.trail.size >= 5) {
            val top = maxOf(s.trail.max(), 1f); val line = MaterialTheme.colorScheme.primary; val base = MaterialTheme.colorScheme.outlineVariant
            Canvas(Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = "Flow over the last few minutes, highest ${oneDecimal(top.toDouble())} cubic millimeters per second" }) {
                val w = 2.dp.toPx(); val h = size.height - 2 * w; val step = size.width / (FlowMeter.POINTS - 1)
                drawLine(base, Offset(0f, size.height - w / 2), Offset(size.width, size.height - w / 2), 1.dp.toPx())
                val p = Path(); val x0 = size.width - step * (s.trail.size - 1)
                s.trail.forEachIndexed { i, v -> val x = x0 + i * step; val y = w + h * (1 - v / top); if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }
                drawPath(p, line, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            Text("Flow over the last ${FlowMeter.POINTS * FlowMeter.STEP / 60_000} minutes, highest ${oneDecimal(top.toDouble())}", style = MaterialTheme.typography.bodySmall, color = soft)
        }
    }
}
