package app.lantern.printer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt

/** The running print in 3D, built up to the layer the printer is on. */
@Composable
fun LayersScreen(hub: Hub, settings: Settings, onClose: () -> Unit) {
    val st by hub.client.status.collectAsStateWithLifecycle(); val x by hub.layers.collectAsStateWithLifecycle(); val s = st; val p = x.preview
    val running = s?.takeIf { it.jobActive }?.fileName.orEmpty()
    BackHandler(onBack = onClose); DisposableEffect(Unit) { onDispose { hub.closeLayers() } }
    LaunchedEffect(running) { if (running.isNotBlank()) hub.openLayers(running) }
    var follow by remember { mutableStateOf(true) }; var pick by remember { mutableIntStateOf(0) }; var rest by remember { mutableStateOf(true) }; var view by remember { mutableStateOf<PlateView?>(null) }
    var reached by remember(p) { mutableIntStateOf(0) }; s?.layer?.takeIf { s.jobActive && Books.same(s.fileName, x.name) }?.let { reached = it } // keeps the last one once the print ends
    val last = (p?.layers ?: 1) - 1; val now = (reached - 1).coerceIn(0, last); val layer = if (follow) now else pick.coerceIn(0, last)
    val c = MaterialTheme.colorScheme; val muted = c.onSurfaceVariant
    val dark = c.surfaceContainerLow.luminance() < .5f; val look = remember(x.colors, dark) { Look(x.colors.take(4).map { runCatching { android.graphics.Color.parseColor(hub.hex(it)) }.getOrDefault(0xFF9AA7B2.toInt()) }.ifEmpty { listOf(0xFF9AA7B2.toInt()) }, dark) }
    val panes = room().panes
    @Composable fun Stage(m: Modifier) = Box(m) {
        if (p != null) {
            AndroidView({ PlateView(it).also { v -> view = v } }, Modifier.fillMaxSize().padding(horizontal = 12.dp)) { v -> v.colors(c.surfaceContainerLow.toArgb(), c.outlineVariant.toArgb(), c.primary.toArgb(), look); v.showPreview(p, layer, rest) }
        } else Column(Modifier.align(Alignment.Center).padding(32.dp).widthIn(max = 480.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            when {
                x.busy != null -> { CircularProgressIndicator(); Text(x.busy!!) }
                x.error != null -> { Text(x.error!!); if (running.isNotBlank()) OutlinedButton({ hub.closeLayers(); hub.openLayers(running) }) { Text("Try again") } }
                x.ask != null -> { Text("This print wasn't sent from this phone with Lantern 0.9 or newer. Lantern can copy the file from the printer to show its layers."); Button(hub::copyLayers) { Text(if (x.ask!! > 0) "Copy it, ${bytes(x.ask!!)}" else "Copy it") } }
                else -> Text("Nothing is printing right now.")
            }
        }
    }
    @Composable fun Info(m: Modifier) = Column(m.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (p == null) return@Column
        val total = s?.totalLayers
        if (total != null && s.jobActive && kotlin.math.abs(total - p.layers) > 2) Notice("The printer says this print has $total layers, but this file has ${p.layers}. It may be a different version.")
        Row(Modifier.fillMaxWidth()) {
            Fact(if (follow) "Layer" else "Looking at", "${layer + 1} / ${last + 1}", Modifier.weight(1f)); Fact("Height", "%.1f mm".format(p.heights[layer]), Modifier.weight(1f))
            Fact("Time left", s?.takeIf { it.jobActive }?.let { timeLeft(it.remainingSec, it.progress) } ?: "–", Modifier.weight(1f))
        }
        if (s?.jobActive != true) Text("The print has ended.", color = muted)
        if (last > 0) Slider(layer.toFloat(), { follow = false; pick = it.roundToInt() }, valueRange = 0f..last.toFloat())
        ToggleRow("Follow the printer", null, follow) { pick = layer; follow = it }
        ToggleRow("Show what's still to come", null, rest) { rest = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("Reset view" to { view?.reset() }, "Top" to { view?.look(0f, 90f) }, "Front" to { view?.look(0f, 0f) }).forEach { (n, go) -> FilledTonalButton({ go() }, Modifier.height(48.dp)) { Text(n) } } }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.padding(start = 4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(painterResource(R.drawable.ic_close), "Close layers") }; Text(niceName(x.name.ifBlank { running }).ifBlank { "Layers" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (panes) Row(Modifier.weight(1f)) { Stage(Modifier.weight(1f).fillMaxHeight()); if (p != null) Info(Modifier.width(360.dp).verticalScroll(rememberScrollState())) }
        else { Stage(Modifier.fillMaxWidth().weight(1f)); Info(Modifier) }
    }
}
