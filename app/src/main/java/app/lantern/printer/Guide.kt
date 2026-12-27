package app.lantern.printer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

enum class Art { Layers, Walls, Infill, Support, Brim, Foot, Seam, Vase, Strings, Color, Warp }

/** Plain-language help. [short] fits under a setting's name; [change] says when you'd touch it. */
class Guide(val title: String, val short: String, val what: String, val change: String, val art: Art? = null)

/** Help by the engine's setting names. Only settings a newcomer is likely to need; the rest keep the desktop slicer's own text. */
val GUIDES: Map<String, Guide> = mapOf(
    "layer_height" to Guide("Layer height", "How thick each layer is", "The printer builds your model from thin layers, stacked bottom to top. This is how thick each one is.",
        "Go thinner for smoother curves and finer detail. Go thicker to finish sooner. 0.20 mm suits most prints.", Art.Layers),
    "initial_layer_print_height" to Guide("First layer height", "How thick the very first layer is", "The first layer has the most important job: holding the whole print to the plate.", "Rarely. A slightly thicker first layer can help if prints won't stick.", Art.Layers),
    "wall_loops" to Guide("Walls", "Lines drawn around the outside of each layer", "Every layer starts with a few lines around its edge. Together they make the shell you see and touch.",
        "Use 2 for most things. Use 3 or 4 for parts that get handled, screwed down or bumped. Extra walls add more strength than extra infill.", Art.Walls),
    "sparse_infill_density" to Guide("Infill", "How full the inside is", "Prints are rarely solid. Inside the walls is a light pattern that holds up the top and adds strength.",
        "10 to 15% suits most prints. Try 25 to 40% for parts that carry weight. More than that mostly costs time and filament.", Art.Infill),
    "sparse_infill_pattern" to Guide("Infill pattern", "The shape of the pattern inside", "The inside can be filled with different patterns, such as grids, waves or cubes.", "Rarely. Gyroid and cubic are good all-rounders because they're strong in every direction.", Art.Infill),
    "enable_support" to Guide("Supports", "Throwaway plastic under parts that hang in the air", "The printer can't print on nothing. Where a part sticks out, supports hold it up, and you snap them off afterward.",
        "Turn them on when something hangs out, like a beak or an outstretched arm. Turn them off when the designer says none are needed. Turning the model another way can also avoid them.", Art.Support),
    "support_type" to Guide("Support type", "Tree or normal supports", "Tree supports grow like branches, use less filament and come off easily. Normal supports are straight columns.", "Tree suits figures and curved shapes. Normal suits wide, flat undersides.", Art.Support),
    "support_threshold_angle" to Guide("Support angle", "How steep a slope may be before it gets support", "Gentle slopes hold themselves up, because each layer rests on the one below.", "Lower it if you're getting more supports than you need. Raise it if undersides look droopy.", Art.Support),
    "support_on_build_plate_only" to Guide("Supports from the plate only", "No supports standing on the model itself", "Supports can start on the plate or on top of the model. Where they touch the model, they can leave marks.", "Turn it on if you don't want marks on the top of your model. Some overhangs may then go without support.", Art.Support),
    "support_top_z_distance" to Guide("Support gap", "Space between a support and the part above it", "A tiny gap keeps supports from fusing to your model.", "Raise it a little if supports are hard to remove. Lower it if undersides look rough."),
    "brim_type" to Guide("Brim", "A thin, flat edge around the bottom", "A brim gives the print a wider footprint, so it holds onto the plate better. You peel or trim it off afterward.",
        "Turn it on for tall, thin or small prints, or if corners lift. Auto adds one when the slicer thinks it's needed.", Art.Brim),
    "brim_width" to Guide("Brim width", "How far the brim sticks out", "A wider brim holds better but takes longer to clean off.", "Widen it if a print still comes loose or its corners lift.", Art.Brim),
    "elefant_foot_compensation" to Guide("Elephant foot compensation", "Keeps the bottom edge from bulging out", "The first layer is pressed into the warm plate, so it can spread a little, like an elephant's foot. This shrinks that layer to make up for it.",
        "Raise it to 0.15 or 0.2 mm if you feel a ridge around the bottom, or if parts are too tight to fit together.", Art.Foot),
    "seam_position" to Guide("Seam position", "Where each layer starts and stops", "Every outside line has to start somewhere, and that leaves a small mark. Stacked up, the marks look like a zipper.", "Aligned keeps them in one line you can turn to the back. Random spreads them out as tiny dots.", Art.Seam),
    "ironing_type" to Guide("Ironing", "Smooths flat tops with the hot nozzle", "After a flat top is printed, the nozzle goes over it again with almost no plastic, like a clothes iron.", "Nice for signs, lids and name tags. It adds time and does nothing for curved tops."),
    "top_shell_layers" to Guide("Top layers", "Solid layers on top", "Solid layers close over the infill to make a smooth top.", "Add one or two if you see holes, or the infill pattern shows through."),
    "bottom_shell_layers" to Guide("Bottom layers", "Solid layers at the bottom", "These make the flat, solid base of your print.", "Rarely. Add some for a sturdier base."),
    "outer_wall_line_width" to Guide("Outer wall width", "How wide the outside line is", "The nozzle's hole is 0.4 mm, but it can lay down a slightly wider or narrower line.", "Follow the designer if they give a number, often to make thin walls come out solid.", Art.Walls),
    "inner_wall_line_width" to Guide("Inner wall width", "How wide the inside wall lines are", "Like the outer wall, but for the lines behind it.", "Follow the designer if they give a number, often to make thin walls come out solid.", Art.Walls),
    "skirt_loops" to Guide("Skirt", "A loop drawn around the print before it starts", "A skirt doesn't touch your model. It gets the plastic flowing first.", "Rarely. This printer already clears the nozzle before each print."),
    "raft_layers" to Guide("Raft", "A throwaway platform under the whole print", "A raft lifts your model onto its own layers of plastic.", "Only if a print won't stick even with a brim. It uses more filament and leaves a rougher bottom."),
    "spiral_mode" to Guide("Spiral vase", "One thin wall that winds upward without stopping", "The model becomes a hollow shell with a base, a single wall and no top or seam.", "Great for vases and lampshades. Not for parts that need to be strong.", Art.Vase),
    "fuzzy_skin" to Guide("Fuzzy skin", "Gives the outside a rough texture", "The nozzle wiggles as it draws the outside, so the surface feels like fabric or stone.", "Use it for looks or grip. It also hides layer lines."),
    "nozzle_temperature" to Guide("Nozzle temperature", "How hot the plastic is melted", "Each kind of filament has a range it likes, printed on the spool.", "Lower it by 5° if you get fine hairs. Raise it by 5° if layers split apart. Stay within the range on the spool.", Art.Strings),
    "nozzle_temperature_initial_layer" to Guide("Nozzle temperature, first layer", "How hot the plastic is for the first layer", "The first layer can run a little hotter to stick better.", "Rarely. Try 5° more if the first layer won't stick."),
    "textured_plate_temp" to Guide("Bed temperature", "How warm the plate is", "A warm plate keeps the bottom of the print soft enough to hold on.", "Raise it by 5° if corners lift. Lower it by 5° if the bottom edge bulges.", Art.Warp),
    "textured_plate_temp_initial_layer" to Guide("Bed temperature, first layer", "How warm the plate is at the start", "The plate matters most while the first layer goes down.", "Raise it by 5° if the first layer won't stick. Lower it by 5° if the bottom edge bulges.", Art.Foot),
    "outer_wall_speed" to Guide("Outer wall speed", "How fast the visible outside is drawn", "Slower lines usually look cleaner.", "Lower it if the outside looks rough or wavy."),
    "initial_layer_speed" to Guide("First layer speed", "How fast the first layer goes down", "Going slowly helps the plastic grip the plate.", "Lower it if the first layer doesn't stick."),
    "fan_max_speed" to Guide("Highest fan speed", "How hard the fan can cool the print", "A fan blows on the fresh plastic so it sets quickly.", "PLA likes plenty of cooling. ABS and ASA want very little, or they crack."),
    "filament_flow_ratio" to Guide("Flow", "How much plastic comes out", "This fine-tunes the amount of plastic for one filament.", "Rarely, and in tiny steps such as 0.98. Lower it if surfaces look overfilled, raise it if you see gaps."),
    "xy_hole_compensation" to Guide("Hole size", "Makes holes slightly bigger or smaller", "Printed holes often come out a bit tight.", "Try 0.05 to 0.1 mm if screws or pins don't fit."),
    "print_sequence" to Guide("Print order", "All models together, or one after another", "By layer builds everything on the plate at once. By object finishes one model before starting the next.", "Leave it by layer. By object needs a lot of room, so the print head doesn't hit finished models."),
    "color_change" to Guide("Color changes", "Print in another color above a height you choose", "The printer pauses, pushes out the old color, and carries on with the new one. It's an easy way to get stripes, or raised letters in a second color.",
        "Pick the height where the new color should start. Each change takes about a minute and a half and wastes a little filament.", Art.Color),
)

/** Things people say about prints, for the list in Settings. */
val WORDS = listOf(
    Guide("Slicing", "", "Turning a 3D model into layers and planning every move the printer makes.", "", Art.Layers),
    Guide("G-code", "", "The finished list of moves and temperatures. It's what the printer actually runs.", ""),
    Guide("Filament", "", "The plastic on the spool. PLA is the easiest to print. PETG is tougher. ABS and ASA handle heat better but need more care.", ""),
    Guide("Overhang", "", "A part that sticks out with nothing under it. Steep ones need supports.", "", Art.Support),
    Guide("Bridge", "", "Plastic stretched across a gap between two points. Short bridges usually work without supports.", ""),
    Guide("Elephant's foot", "", "A bulge around the bottom edge, where the first layer spread out.", "Raise Elephant foot compensation, or cool the bed by 5°.", Art.Foot),
    Guide("Stringing", "", "Fine hairs between parts, left when the nozzle crosses a gap.", "Lower the nozzle temperature by 5°, or dry the filament. A quick pass with warm air removes the hairs.", Art.Strings),
    Guide("Warping", "", "Corners that lift off the plate while printing.", "Clean the plate, add a brim, or warm the bed by 5°.", Art.Warp),
    Guide("Spaghetti", "", "A tangle of loose plastic. The print came off the plate, or a support failed.", "Stop the print. Clean the plate, then try a brim or supports.", Art.Strings),
    Guide("Bed leveling", "", "The printer touches the plate in many spots to learn its exact shape, so the first layer is even.", ""),
    Guide("Purge", "", "Plastic flushed out when changing colors, so the new color comes out clean. Many people call it poop.", "", Art.Color),
    Guide("Prime tower", "", "A small block printed next to your model in multi-color prints. It gets the new color flowing evenly.", "", Art.Color),
)

@Composable
fun explaining(hub: Hub): Boolean = hub.settings.collectAsStateWithLifecycle().value.explain

/** A small question mark that explains a setting. Shows nothing when explanations are off. */
@Composable
fun WhatIs(hub: Hub, key: String) {
    if (!explaining(hub)) return
    val g = GUIDES[key] ?: return
    var open by remember { mutableStateOf(false) }
    IconButton({ open = true }) { Icon(painterResource(R.drawable.ic_help), "What is ${g.title}?", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    if (open) AlertDialog({ open = false }, title = { Text(g.title) }, text = { Column(Modifier.verticalScroll(rememberScrollState())) { GuideText(g) } }, confirmButton = { TextButton({ open = false }) { Text("Got it") } })
}

@Composable
fun GuideText(g: Guide) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    g.art?.let { Drawing(it) }
    Text(g.what)
    if (g.change.isNotEmpty()) Column { Text("When to change it", fontWeight = FontWeight.SemiBold); Text(g.change) }
}

@Composable
fun WordsScreen(onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(painterResource(R.drawable.ic_close), "Close") }
            Text("3D printing words", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            WORDS.forEach { g ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(g.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    g.art?.let { Drawing(it) }
                    Text(g.what)
                    if (g.change.isNotEmpty()) Column { Text("What to do", fontWeight = FontWeight.SemiBold); Text(g.change) }
                }
            }
        }
    }
}

@Composable
fun Drawing(art: Art) {
    val c = MaterialTheme.colorScheme; val main = c.primary; val soft = c.primary.copy(alpha = .35f); val other = Color(0xFF2FB56A); val line = c.outline
    Canvas(Modifier.fillMaxWidth().height(132.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceContainerLowest)) { picture(art, main, soft, if (near(main, other)) Color(0xFFB56AE8) else other, line) }
}
private fun near(a: Color, b: Color) = kotlin.math.abs(a.red - b.red) + kotlin.math.abs(a.green - b.green) + kotlin.math.abs(a.blue - b.blue) < .7f

/** Everything is drawn on a 240 x 100 board in the middle; the plate is the line at y = 88. */
private fun DrawScope.picture(art: Art, main: Color, soft: Color, other: Color, line: Color) {
    val k = minOf(size.width / 240, size.height / 100); val x0 = (size.width - 240 * k) / 2; val y0 = (size.height - 100 * k) / 2
    fun p(x: Float, y: Float) = Offset(x0 + x * k, y0 + y * k)
    fun box(x: Float, y: Float, w: Float, h: Float, c: Color) = drawRect(c, p(x, y), Size(w * k, h * k))
    fun frame(x: Float, y: Float, w: Float, h: Float, c: Color, t: Float) = drawRect(c, p(x, y), Size(w * k, h * k), style = Stroke(t * k))
    fun ln(x1: Float, y1: Float, x2: Float, y2: Float, c: Color, t: Float) = drawLine(c, p(x1, y1), p(x2, y2), t * k, StrokeCap.Round)
    fun path(c: Color, stroke: Float?, vararg v: Float) { val q = Path(); for (i in v.indices step 2) p(v[i], v[i + 1]).let { if (i == 0) q.moveTo(it.x, it.y) else q.lineTo(it.x, it.y) }; if (stroke == null) { q.close(); drawPath(q, c) } else drawPath(q, c, style = Stroke(stroke * k, cap = StrokeCap.Round)) }
    fun plate() = ln(12f, 90f, 228f, 90f, line, 2f)
    fun nozzle(x: Float, y: Float) { path(line, null, x - 9, y - 20, x + 9, y - 20, x + 9, y - 10, x + 2, y, x - 2, y, x - 9, y - 10) }
    when (art) {
        Art.Layers -> { plate()
            // The same dome in thick and in thin layers.
            fun dome(cx: Float, n: Int) { val h = 60f / n; for (i in 0 until n) { val t = (i + .5f) / n; val w = 42 * kotlin.math.sqrt(1 - t * t * .95f); box(cx - w, 88 - (i + 1) * h, w * 2, h - 1f, if (i % 2 == 0) main else main.copy(alpha = .7f)) } }
            dome(66f, 5); dome(174f, 15) }
        Art.Walls -> { frame(24f, 14f, 72f, 72f, main, 5f); frame(31f, 21f, 58f, 58f, main, 5f)
            for (i in 0..3) frame(144f + i * 7, 14f + i * 7, 72f - i * 14, 72f - i * 14, main, 5f) }
        Art.Infill -> { fun fill(x: Float, gap: Float) { frame(x, 14f, 72f, 72f, main, 5f); val a = p(x + 3, 17f); val b = p(x + 69, 83f)
                clipRect(a.x, a.y, b.x, b.y) { var d = -72f; while (d < 144) { ln(x + d, 14f, x + d + 72, 86f, soft, 2.5f); ln(x + d + 72, 14f, x + d, 86f, soft, 2.5f); d += gap } } }
            fill(24f, 36f); fill(144f, 12f) }
        Art.Support -> { plate(); box(100f, 28f, 26f, 60f, main); box(40f, 14f, 146f, 16f, main)
            for (s in listOf(62f, 164f)) { ln(s, 88f, s, 58f, other, 6f); ln(s, 60f, s - 14, 33f, other, 4f); ln(s, 60f, s + 12, 33f, other, 4f); ln(s, 58f, s, 33f, other, 4f) } }
        Art.Brim -> { plate(); box(104f, 14f, 32f, 74f, main); box(66f, 83f, 38f, 5f, other); box(136f, 83f, 38f, 5f, other) }
        Art.Foot -> { plate(); box(70f, 20f, 100f, 60f, main); path(main, null, 70f, 78f, 170f, 78f, 180f, 84f, 180f, 88f, 60f, 88f, 60f, 84f); ln(70f, 14f, 70f, 88f, line, 1.2f); ln(170f, 14f, 170f, 88f, line, 1.2f) }
        Art.Seam -> { plate(); box(34f, 18f, 60f, 70f, soft); box(146f, 18f, 60f, 70f, soft); val r = floatArrayOf(12f, 44f, 27f, 52f, 8f, 36f, 20f, 48f, 31f)
            for (i in 0..8) { val y = 23f + i * 7.5f; drawCircle(main, 2.6f * k, p(64f, y)); drawCircle(main, 2.6f * k, p(146 + r[i], y)) } }
        Art.Vase -> { plate(); for (i in 0..11) { val t = i / 11f; val w = 22 + 12 * kotlin.math.sin(t * 3.6f + .3f); val n = 22 + 12 * kotlin.math.sin((i + 1) / 11f * 3.6f + .3f); val y = 86 - i * 6f
                ln(120 - w, y, 120 + (w + n) / 2, y - 3, main, 2.4f); if (i < 11) ln(120 + (w + n) / 2, y - 3, 120 - n, y - 6, soft, 2.4f) } }
        Art.Strings -> { plate(); box(52f, 26f, 26f, 62f, main); box(162f, 26f, 26f, 62f, main)
            for (i in 0..4) { val q = Path(); val y = 32f + i * 11; val a = p(78f, y); val m = p(120f, y + 9); val b = p(162f, y - 2); q.moveTo(a.x, a.y); q.quadraticTo(m.x, m.y, b.x, b.y); drawPath(q, soft, style = Stroke(1.3f * k)) } }
        Art.Color -> { plate(); box(38f, 60f, 64f, 28f, main); box(38f, 32f, 64f, 28f, other); for (i in 0..4) box(150f, 88f - (i + 1) * 11.2f, 26f, 11.2f, if (i % 2 == 0) main else other)
            nozzle(70f, 30f); drawCircle(main, 5 * k, p(204f, 83f)); drawCircle(other, 5 * k, p(213f, 81f)); drawCircle(main, 4 * k, p(209f, 74f)) }
        Art.Warp -> { plate(); val q = Path(); p(46f, 76f).let { q.moveTo(it.x, it.y) }; val m = p(120f, 100f); val e = p(194f, 76f); q.quadraticTo(m.x, m.y, e.x, e.y); p(192f, 34f).let { q.lineTo(it.x, it.y) }; p(48f, 34f).let { q.lineTo(it.x, it.y) }; q.close(); drawPath(q, main) }
    }
}
