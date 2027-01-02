package app.lantern.printer

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt

@Composable
fun SliceScreen(hub: Hub, settings: Settings, s: SliceState) {
    var leaving by remember { mutableStateOf(false) }
    var allSettings by remember { mutableStateOf(false) }
    val up by hub.upload.collectAsStateWithLifecycle()
    var layer by remember(s.preview) { mutableIntStateOf((s.preview?.layers ?: 1) - 1) }
    BackHandler { if (s.laying) hub.laying(false) else if (s.moving) hub.moving(false) else when (s.step) { Step.Done -> hub.editSlice(); Step.Preparing -> hub.closeSlice(); else -> leaving = true } }
    val panes = room().panes; var view by remember { mutableStateOf<PlateView?>(null) }
    val plate = remember { movableContentOf<SliceState, Settings, Int> { x, set, l -> Box(Modifier.fillMaxSize()) { Plate(hub, set, x, l) { view = it } } } } // moved, not rebuilt, when the window changes shape
    val ready = s.step == Step.Ready && s.busy == null
    OnKeys(hub) { e -> val v = view; val i = s.item
        when {
            e.ctrl(KeyEvent.KEYCODE_D) && ready && i != null -> { hub.copies(i.copies + 1); true }
            e.plain(KeyEvent.KEYCODE_FORWARD_DEL) && ready && i != null -> { if (s.items.size > 1) hub.removeItem(i.id) else hub.say("That's the only model. Close the plate instead."); true }
            e.plain(KeyEvent.KEYCODE_R) && ready -> { hub.turn(2); true }
            e.plain(KeyEvent.KEYCODE_M) && ready -> { hub.mirror(); true }
            e.plain(KeyEvent.KEYCODE_A) && ready -> { hub.autoOrient(); true }
            e.plain(KeyEvent.KEYCODE_L) && ready -> { hub.laying(!s.laying); true }
            e.plain(KeyEvent.KEYCODE_G) && ready -> { hub.moving(!s.moving); true }
            v == null -> false
            e.plain(KeyEvent.KEYCODE_0) || e.plain(KeyEvent.KEYCODE_NUMPAD_0) -> { v.reset(); true }
            e.plain(KeyEvent.KEYCODE_7) || e.plain(KeyEvent.KEYCODE_NUMPAD_7) -> { v.look(0f, 90f); true }
            e.plain(KeyEvent.KEYCODE_1) || e.plain(KeyEvent.KEYCODE_NUMPAD_1) -> { v.look(0f, 0f); true }
            !e.isCtrlPressed && e.keyCode in listOf(KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD) -> { v.zoom(.88f); true }
            !e.isCtrlPressed && e.keyCode in listOf(KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT) -> { v.zoom(1.14f); true }
            else -> false
        }
    }
    // First, because Enter would otherwise press whichever button has the focus.
    OnKeys(hub, first = true, on = s.step == Step.Ready) { e -> if (e.ctrl(KeyEvent.KEYCODE_ENTER) || e.ctrl(KeyEvent.KEYCODE_NUMPAD_ENTER)) { hub.startSlicing(); true } else false }
    OnKeys(hub, first = true, on = s.moving && ready) { e -> val far = if (e.isShiftPressed) 10f else 1f
        if (e.isCtrlPressed || e.isAltPressed) false else when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { hub.nudge(-far, 0f); true }; KeyEvent.KEYCODE_DPAD_RIGHT -> { hub.nudge(far, 0f); true }
            KeyEvent.KEYCODE_DPAD_UP -> { hub.nudge(0f, far); true }; KeyEvent.KEYCODE_DPAD_DOWN -> { hub.nudge(0f, -far); true }
            else -> false
        }
    }
    OnKeys(hub, first = true, on = s.step == Step.Done) { e ->
        val by = when (e.keyCode) { KeyEvent.KEYCODE_DPAD_UP -> 1; KeyEvent.KEYCODE_DPAD_DOWN -> -1; else -> 0 }
        if (by == 0 || e.isCtrlPressed || e.isAltPressed) false else { layer = (layer + by * if (e.isShiftPressed) 10 else 1).coerceIn(0, (s.preview?.layers ?: 1) - 1); true }
    }
    if (allSettings && s.step == Step.Ready && !panes) { SettingsScreen(hub, s.options) { allSettings = false }; return }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.padding(start = 4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ if (s.step == Step.Preparing) hub.closeSlice() else leaving = true }) { Icon(painterResource(R.drawable.ic_close), "Close plate") }
            Text(s.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        @Composable fun Stage(m: Modifier) = Box(m) {
            if (s.items.isNotEmpty()) {
                plate(s, settings, layer)
                if (panes) Row(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Reset view" to { view?.reset() }, "Top" to { view?.look(0f, 90f) }, "Front" to { view?.look(0f, 0f) }).forEach { (n, go) -> FilledTonalButton({ go() }, Modifier.height(48.dp)) { Text(n) } }
                }
                if (s.moving && s.busy == null) MoveBar(hub, s)
                else if (s.laying) Hint("Tap the side that should sit on the plate") { hub.laying(false) }
                else s.busy?.let { Hint(it, if (s.adding) hub::cancelAdding else null) }
            } else Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) { CircularProgressIndicator(); Text(s.text) }
        }
        @Composable fun Work(m: Modifier) = when (s.step) {
            Step.Preparing -> {}
            Step.Ready -> Box(m) { if (allSettings) SettingsScreen(hub, s.options) { allSettings = false } else Choices(hub, s) { allSettings = true } }
            Step.Slicing -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Slicing, ${s.progress}%", style = MaterialTheme.typography.titleMedium)
                LinearProgressIndicator({ s.progress / 100f }, Modifier.fillMaxWidth(), drawStopIndicator = {})
                Text("${s.text}. You can switch apps while this runs.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton({ hub.editSlice() }, Modifier.fillMaxWidth().height(48.dp)) { Text("Cancel") }
            }
            Step.Done -> Result(hub, settings, s, layer, up, if (panes) Modifier.fillMaxHeight() else Modifier.heightIn(max = 460.dp)) { layer = it }
        }
        if (panes) Row(Modifier.weight(1f)) {
            Stage(Modifier.weight(1f).fillMaxHeight())
            if (s.step != Step.Preparing) { VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant); Box(Modifier.width(if (LocalConfiguration.current.screenWidthDp >= 1000) 440.dp else 360.dp).fillMaxHeight()) { Work(Modifier.fillMaxSize()) } }
        } else { Stage(Modifier.fillMaxWidth().weight(1f)); Work(Modifier.weight(1.25f)) }
    }
    val zip by hub.zipPick.collectAsStateWithLifecycle(); zip?.let { ZipDialog(it, if (s.adding) hub::cancelAdding else hub::closeSlice) }
    if (leaving) AlertDialog({ leaving = false }, title = { Text(if (s.items.size > 1) "Close these models?" else "Close this model?") }, text = { Text("The plate and its settings won't be kept.") },
        confirmButton = { Button({ leaving = false; hub.cancelUpload(); hub.closeSlice() }) { Text("Close") } }, dismissButton = { TextButton({ leaving = false }) { Text("Keep working") } })
}

@Composable
private fun BoxScope.MoveBar(hub: Hub, s: SliceState) = Surface(Modifier.align(Alignment.TopCenter).padding(12.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
    Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp).width(IntrinsicSize.Max)) {
        Text(if (s.byHand?.touching.isNullOrEmpty()) "Drag a model to move it" else "The red ones touch something", fontWeight = FontWeight.Medium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ hub.reshape { M3.mul(M3.turn(2, 15), it) } }, contentPadding = PaddingValues(0.dp)) { Text("Turn left") }; Spacer(Modifier.width(12.dp))
            TextButton({ hub.reshape { M3.mul(M3.turn(2, -15), it) } }, contentPadding = PaddingValues(0.dp)) { Text("Turn right") }; Spacer(Modifier.width(12.dp).weight(1f))
            Button({ hub.moving(false) }) { Text("Done") }
        }
    }
}

@Composable
private fun BoxScope.Hint(text: String, onCancel: (() -> Unit)?) = Surface(Modifier.align(Alignment.TopCenter).padding(12.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
    Row(Modifier.heightIn(min = 48.dp).padding(start = 16.dp, end = if (onCancel == null) 16.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) { Text(text, Modifier.weight(1f, false)); onCancel?.let { TextButton(it) { Text("Cancel") } } }
}

private fun rgb(color: String): Int? = runCatching { android.graphics.Color.parseColor(color) }.getOrNull()

@Composable
private fun look(s: SliceState, set: Settings): Look {
    val dark = MaterialTheme.colorScheme.surfaceContainerLow.luminance() < .5f; val inks = s.inks.map { it.color }.ifEmpty { listOf(s.options.color) }
    return remember(inks, dark, set.viewModel, set.viewSupport, set.viewBrim) { Look(inks.map { rgb(it) ?: 0xFF9AA7B2.toInt() }, dark, rgb(set.viewModel), rgb(set.viewSupport), rgb(set.viewBrim)) }
}

@Composable
private fun BoxScope.Plate(hub: Hub, settings: Settings, s: SliceState, layer: Int, onView: (PlateView) -> Unit) {
    var menu by remember { mutableStateOf<Offset?>(null) }; var sizing by remember { mutableStateOf(false) }
    val add = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(hub::offer) }; val free = s.step == Step.Ready && s.busy == null
    OnKeys(hub, on = free) { e -> if (e.plain(KeyEvent.KEYCODE_S)) { sizing = true; true } else false }
    val c = MaterialTheme.colorScheme; val look = look(s, settings); var coloring by remember { mutableStateOf(false) }
    val back = c.surfaceContainerLow.toArgb(); val grid = c.outlineVariant.toArgb(); val accent = c.primary.toArgb()
    AndroidView({ PlateView(it).also(onView) }, Modifier.fillMaxSize().padding(horizontal = 12.dp)) { v ->
        v.colors(back, grid, accent, look)
        v.onPick = if (s.step == Step.Ready) hub::tapped else null
        v.onDrag = if (free && s.moving) hub::tryMove else null; v.onDrop = hub::move
        v.onMenu = if (free && !s.laying && !s.moving) { x, y -> menu = Offset(x, y) } else null
        val p = s.preview
        if (p != null) v.showPreview(p, layer)
        else v.showModels(s.items.map { i -> PlateView.Draw(i.mesh, i.matrix, i.shape.box, s.spots(i), s.items.size == 1 || i.id == s.item?.id, i.inks.map(s.inks::indexOf), i.id, s.byHand?.touching.orEmpty().filter { it >= 0 && it / 100 == i.id }.map { it % 100 }.toSet()) }, s.used.map { it.z to s.inks.indexOf(it.ink) }, s.towerBox)
    }
    FilledTonalIconButton({ coloring = true }, Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 8.dp).size(48.dp)) { Icon(painterResource(R.drawable.ic_palette), "View colors") }
    menu?.let { at -> val i = s.item
        Box(Modifier.padding(start = 12.dp).offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }) {
            DropdownMenu(free && i != null, { menu = null }, shape = RoundedCornerShape(12.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHighest) {
                @Composable fun Do(name: String, on: Boolean = true, go: () -> Unit) = DropdownMenuItem({ Text(name) }, { menu = null; go() }, enabled = on)
                if (i != null) {
                    Text(i.name, Modifier.padding(horizontal = 12.dp, vertical = 8.dp).widthIn(max = 240.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Do("Change size") { sizing = true }; Do("Add a copy", s.items.sumOf { it.copies } < 60) { hub.copies(i.copies + 1) }; Do("Auto orient") { hub.autoOrient() }; Do("Lay on a side") { hub.laying(true) }
                    Do("Move by hand") { hub.moving(true) }
                    Do("Spin a quarter turn") { hub.turn(2) }; Do("Mirror") { hub.mirror() }; HorizontalDivider()
                    Do("Add another model") { add.launch(arrayOf("*/*")) }; if (s.items.size > 1) Do("Remove") { hub.removeItem(i.id) }
                }
            }
        }
    }
    if (sizing) s.item?.let { SizeDialog(it, hub) { sizing = false } }
    if (coloring) ViewColors(hub, settings, s.inks.size > 1) { coloring = false }
}

private val PALETTE = listOf("#F2F2F2" to "White", "#9AA7B2" to "Gray", "#26282B" to "Black", "#D94A3A" to "Red", "#E8843B" to "Orange", "#F2C83A" to "Yellow", "#3DB56A" to "Green", "#35B8B0" to "Teal", "#3A7BD9" to "Blue", "#9A62DB" to "Purple", "#E86AA8" to "Pink", "#9A6B45" to "Brown")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Palette(chosen: String, onPick: (String) -> Unit) = FlowRow {
    PALETTE.forEach { (c, n) -> Box(Modifier.size(48.dp).clip(CircleShape).clickable { onPick(c) }.semantics { contentDescription = n; selected = c == chosen }, contentAlignment = Alignment.Center) {
        if (c == chosen) Box(Modifier.size(42.dp).border(2.5.dp, MaterialTheme.colorScheme.primary, CircleShape)); Swatch(c, 32) } }
}

/** Colors on the screen only; what gets printed doesn't change. */
@Composable
private fun ViewColors(hub: Hub, set: Settings, several: Boolean, onClose: () -> Unit) = AlertDialog(onClose, title = { Text("View colors") }, text = {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("How things look on this screen. The print itself uses the filament you load.")
        @Composable fun Pick(name: String, auto: String, now: String, save: (String) -> Unit) { Row(verticalAlignment = Alignment.CenterVertically) { Text(name, Modifier.weight(1f), fontWeight = FontWeight.Medium); FilterChip(now.isEmpty(), { save("") }, { Text(auto) }) }; Palette(now, save) }
        if (several) Text("Models are showing their filament colors, because this plate has more than one.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Pick("Model", "Filament color", set.viewModel) { c -> hub.update { it.copy(viewModel = c) } }
        Pick("Supports", "Automatic", set.viewSupport) { c -> hub.update { it.copy(viewSupport = c) } }
        Pick("Brim and skirt", "Automatic", set.viewBrim) { c -> hub.update { it.copy(viewBrim = c) } }
    }
}, confirmButton = { TextButton(onClose) { Text("Done") } })

/** Canvas slots to print with, or any other color when the filament isn't loaded yet. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InkChips(hub: Hub, now: Ink, onPick: (Ink, Tray?) -> Unit) {
    val trays by hub.client.trays.collectAsStateWithLifecycle(); val loaded = trays.filter { it.loaded }; var other by remember { mutableStateOf(false) }
    val same = loaded.find { hub.ink(it).color.equals(now.color, true) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        loaded.forEach { t -> FilterChip(hub.ink(t).color.equals(now.color, true), { onPick(hub.ink(t), t) }, { Text("Slot ${t.slot}") }, leadingIcon = { Swatch(t.color, 18) }) }
        FilterChip(same == null, { other = true }, { Text(if (loaded.isEmpty()) "Choose color" else "Other") }, leadingIcon = if (same == null) { { Swatch(now.color, 18) } } else null)
    }
    if (other) AlertDialog({ other = false }, title = { Text("Filament color") }, text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text("Pick the closest color. You choose the slot when you start the print."); Palette(now.color) { onPick(now.copy(color = it), null); other = false } } },
        confirmButton = { TextButton({ other = false }) { Text("Cancel") } })
}

@Composable
private fun inkName(hub: Hub, k: Ink): String {
    val trays by hub.client.trays.collectAsStateWithLifecycle()
    return trays.find { it.loaded && hub.ink(it).color.equals(k.color, true) }?.let { "Slot ${it.slot}" } ?: PALETTE.find { it.first == k.color }?.second ?: k.filament.substringBefore(" @")
}

/** Picks a color for everything above a height. [fixed] is set when it comes from a layer in the preview. */
@Composable
private fun ChangeDialog(hub: Hub, s: SliceState, fixed: Float?, onClose: () -> Unit) {
    val top = s.items.maxOfOrNull { it.size[2] } ?: 1f; val start = s.solo ?: s.inks.first()
    var z by remember { mutableFloatStateOf(fixed ?: ((top / 2 * 5).roundToInt() / 5f)) }; var ink by remember { mutableStateOf<Ink?>(null) }
    val trays by hub.client.trays.collectAsStateWithLifecycle()
    AlertDialog(onClose, title = { Text("Change color") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("From %.1f mm up, print in".format(z))
            val before = s.used.lastOrNull { it.z < z }?.ink ?: start; val shown = ink ?: before
            InkChips(hub, shown) { k, _ -> ink = k }
            if (fixed == null) { Text("Height", fontWeight = FontWeight.Medium); Slider(z, { z = (it * 5).roundToInt() / 5f }, valueRange = 0.4f..maxOf(top - .2f, .6f)) }
            Text("Every model on the plate changes at this height." + if (trays.count { it.loaded } < 2) " Load a second filament in the Canvas before you print." else "", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, confirmButton = { val before = s.used.lastOrNull { it.z < z - .01f }?.ink ?: start; Button({ hub.addChange(z, ink!!); if (fixed != null) hub.again(); onClose() }, enabled = ink != null && ink != before && s.changes.size < 8) { Text(if (fixed != null) "Slice again" else "Add") } }, dismissButton = { TextButton(onClose) { Text("Cancel") } })
}

@Composable
private fun ChangeRow(hub: Hub, c: Change, onRemove: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Swatch(c.ink.color, 20); Text("From %.1f mm: %s".format(c.z, inkName(hub, c.ink)), Modifier.weight(1f)); IconButton(onRemove) { Icon(painterResource(R.drawable.ic_close), "Remove the change at %.1f mm".format(c.z)) }
}

private fun mm(v: Float) = if (v < 10) "%.1f".format(v) else "%.0f".format(v)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(hub: Hub, s: SliceState, onAll: () -> Unit) {
    var changing by remember { mutableStateOf(false) }
    val o = s.options; val item = s.item!!; val size = item.size; val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var sizing by remember { mutableStateOf(false) }; var choosing by remember { mutableStateOf(false) }; var saved by remember { mutableStateOf(false) }
    fun value(k: String) = hub.catalog.value(o, k)
    val add = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(hub::offer) }
    Column {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            s.error?.let { Notice(it) }
            s.items.find { !it.fits && it.id != item.id }?.let { Notice("${it.name} is bigger than the 256 mm build space.", "Show it" to { hub.pick(it.id) }) }
            if (!item.fits && item.pieces.size > 1) Notice("This is bigger than the 256 mm build space, but it's made of ${item.pieces.size} separate pieces.", "Separate the pieces" to { hub.separate() })
            else if (!item.fits) Notice("This is bigger than the 256 mm build space.", "Shrink to fit" to { val k = 250f / size.max(); hub.resize(k, k, k) })
            else if (s.byHand?.touching?.isNotEmpty() == true) s.byHand!!.touching.let { t -> Notice(if (t.size == 1) "${s.named(t)[0].replaceFirstChar(Char::uppercase)} is over the front right corner of the plate, where the printer can't print." else "These touch or overlap: ${s.named(t).joinToString(", ")}. Move them apart first.", "Line them up for me" to { hub.lineUp() }) }
            else if (!s.placed && s.items.all { it.fits }) Notice("Everything together doesn't fit on the plate. Use fewer or make them smaller." + (if (value("enable_support") == "1") " Models with supports need extra room." else "") + if (s.inks.size > 1) " Several colors need room for a tower too." else "")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.items.size > 1) s.items.forEach { i -> FilterChip(i.id == item.id, { hub.pick(i.id) }, { Text(i.name + if (i.copies > 1) " ×${i.copies}" else "", Modifier.widthIn(max = 180.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) }) }
                AssistChip({ add.launch(arrayOf("*/*")) }, { Text("Add a model") }, enabled = s.busy == null)
                if (item.pieces.size > 1 && item.fits) AssistChip({ hub.separate() }, { Text("Separate ${item.pieces.size} pieces") }, enabled = s.busy == null)
                if (s.items.size > 1) AssistChip({ hub.removeItem(item.id) }, { Text("Remove", Modifier.semantics { contentDescription = "Remove ${item.name}" }) }, enabled = s.busy == null)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Size", fontWeight = FontWeight.Medium); Text(size.joinToString(" × ") { mm(it) } + " mm" + (item.percent?.let { ", ${it.roundToInt()}%" } ?: ""), color = muted) }
                TextButton({ sizing = true }) { Text("Change") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(hub::autoOrient, { Text("Auto orient") }); AssistChip({ hub.laying(true) }, { Text("Lay on a side") })
                AssistChip({ hub.turn(0) }, { Text("Tip forward") }); AssistChip({ hub.turn(1) }, { Text("Tip sideways") }); AssistChip({ hub.turn(2) }, { Text("Spin") }); AssistChip(hub::mirror, { Text("Mirror") })
                if (!item.matrix.contentEquals(M3.identity)) AssistChip({ hub.reshape { M3.identity } }, { Text("Reset") })
                AssistChip({ hub.moving(true) }, { Text("Move by hand") }, enabled = s.busy == null); if (s.hand != null) AssistChip(hub::lineUp, { Text("Line up for me") })
            }
            if (s.byHand?.let { it.fits && it.close.isNotEmpty() } == true) Text("${s.named(s.byHand!!.close).joinToString(" and ").replaceFirstChar(Char::uppercase)} are close together. Their brims or supports could join up.", color = muted, style = MaterialTheme.typography.bodyMedium)
            Stepper("Copies", item.copies.toString(), { hub.copies(item.copies - 1) }, { hub.copies(item.copies + 1) }, item.copies > 1, s.items.sumOf { it.copies } < 60)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Filament", fontWeight = FontWeight.Medium); Text(o.filament.substringBefore(" @"), color = muted) }
                TextButton({ choosing = true }) { Text("Change") }
            }
            item.inks.forEachIndexed { n, k ->
                if (item.inks.size > 1) Text("Color ${n + 1} of ${item.name}", color = muted)
                InkChips(hub, k) { ink, t -> if (t != null) hub.useTray(t, n) else hub.paint(ink, n) }
            }
            if (s.items.size > 1 && s.solo == null && item.inks.size == 1) TextButton({ hub.paint(item.inks[0], everything = true) }, contentPadding = PaddingValues(0.dp)) { Text("Use this color for every model") }
            if (s.inks.size > 4) Notice("A print can use up to 4 colors, and this plate has ${s.inks.size}.")
            if (s.mixed.size > 1) Notice("${s.mixed.joinToString(" and ")} don't stick to each other well and print at different temperatures. Use one type of filament.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { Text("Color changes", fontWeight = FontWeight.Medium); WhatIs(hub, "color_change") }
                TextButton({ changing = true }, enabled = s.solo != null && s.changes.size < 8) { Text("Add") }
            }
            if (s.solo != null) s.changes.forEach { c -> ChangeRow(hub, c) { hub.removeChange(c) } }
            else Text(if (s.changes.isEmpty()) "Changing color at a height works when everything on the plate starts in one color." else "Your color changes at a height are off, because the models use different colors.", color = muted, style = MaterialTheme.typography.bodyMedium)
            if (s.inks.size > 1) Text("The crossed box on the plate is room for a small tower, where the printer cleans the nozzle after each color.", color = muted, style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val nozzle = nozzleOf(o.quality)
            Text("Nozzle on your printer", fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { hub.presets.nozzles.forEach { z -> FilterChip(z == nozzle, { hub.nozzle(z) }, { Text("$z mm") }) } }
            if (nozzle != "0.4") Notice("Only use this if you've put a $nozzle mm nozzle on your printer. It normally comes with 0.4 mm. These are Elegoo's settings, but Lantern hasn't tried them on a real printer yet.")
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Quality", fontWeight = FontWeight.Medium); WhatIs(hub, "layer_height") }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                hub.presets.qualities(nozzle).forEach { q -> FilterChip(o.quality == q.preset, { hub.options { it.copy(quality = q.preset) } }, { Text("${q.name} ${q.detail}") }) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow("Supports", if (s.items.size == 1) { if (item.hangs) "Recommended. Parts of this shape hang in the air." else "This shape doesn't seem to need them." }
                else s.items.filter { it.hangs }.let { h -> if (h.isEmpty()) "None of these seem to need them." else "Recommended for ${h.joinToString(", ") { it.name }}. Only added where something hangs in the air." }, value("enable_support") == "1", help = { WhatIs(hub, "enable_support") }) { v -> hub.set("enable_support", if (v) "1" else "0") }
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Brim", fontWeight = FontWeight.Medium); WhatIs(hub, "brim_type") }; Text("A thin edge that helps prints stick. Auto adds one when the slicer thinks it's needed.", color = muted, style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val b = value("brim_type"); val known = listOf("auto_brim" to "Auto", "outer_only" to "On", "no_brim" to "Off")
                    known.forEach { (v, n) -> FilterChip(b == v, { hub.set("brim_type", v) }, { Text(n) }) }
                    if (known.none { it.first == b }) FilterChip(true, onAll, { Text(hub.catalog.all.getValue("brim_type").show(b)) })
                }
            }
            val walls = value("wall_loops").toIntOrNull() ?: 2
            Stepper("Walls", walls.toString(), { hub.set("wall_loops", (walls - 1).toString()) }, { hub.set("wall_loops", (walls + 1).toString()) }, walls > 1, walls < 20) { WhatIs(hub, "wall_loops") }
            Column {
                val infill = value("sparse_infill_density").removeSuffix("%").toFloatOrNull() ?: 15f
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Infill ${infill.roundToInt()}%", fontWeight = FontWeight.Medium); WhatIs(hub, "sparse_infill_density") }
                Slider(infill, { v -> hub.set("sparse_infill_density", "${(v / 5).roundToInt() * 5}%") }, valueRange = 0f..100f, steps = 19)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onAll, Modifier.weight(1f).height(48.dp)) { Text(if (o.set.isEmpty()) "All settings" else "All settings (${o.set.size})") }
                OutlinedButton({ saved = true }, Modifier.weight(1f).height(48.dp)) { Text("Saved settings") }
            }
            listOfNotNull(if (item.original > item.mesh.triangles * 1.2) "Simplified from ${"%,d".format(item.original)} to ${"%,d".format(item.mesh.triangles)} triangles. Your file is unchanged." else null,
                if (item.openEdges > 0) "This model has small gaps in its surface. Check the layers closely after slicing." else null).forEach { Text(it, color = muted, style = MaterialTheme.typography.bodyMedium) }
        }
        Button({ hub.startSlicing() }, Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth().height(52.dp), enabled = s.fits && s.busy == null) { Text("Slice") }
    }
    if (changing) ChangeDialog(hub, s, null) { changing = false }
    if (sizing) SizeDialog(item, hub) { sizing = false }
    if (saved) SavedDialog(hub, o) { saved = false }
    if (choosing) FilamentDialog(hub.presets.filaments(nozzleOf(o.quality)), o.filament, { choosing = false }) { hub.filament(it); choosing = false }
}

/** Elegoo's and the generic ones are open; the other brands open with a tap, or by searching. */
@Composable
private fun FilamentDialog(all: List<Filament>, now: String, onClose: () -> Unit, onPick: (String) -> Unit) {
    var text by remember { mutableStateOf("") }; val brands = remember(all) { all.groupBy { it.brand } }
    var open by remember { mutableStateOf(setOf("Elegoo", "Generic") + listOfNotNull(all.find { it.preset == now }?.brand)) }
    val found = remember(all, text) { all.search(text).groupBy { it.brand } }
    val rows = remember(found, open, text) { found.flatMap { (b, l) -> listOf<Any>(b) + if (text.isNotBlank() || b in open) l else emptyList() } }
    val list = rememberLazyListState(remember { rows.indexOfFirst { it is Filament && it.preset == now }.let { if (it > 4) it - 2 else 0 } })
    LaunchedEffect(text) { if (text.isNotBlank()) list.scrollToItem(0) }
    AlertDialog(onClose, title = { Text("Filament") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(text, { text = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search ${all.size} filaments") })
            if (all.find { it.preset == now }?.let { it.brand != "Elegoo" } == true || rows.any { it is Filament && it.brand != "Elegoo" && it.brand != "Generic" })
                Text("Other brands' presets are made for any printer. Check the temperatures against your spool.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            if (rows.isEmpty()) Text("Nothing by that name. Try just the type, such as PETG.")
            LazyColumn(Modifier.weight(1f, fill = false), list) {
                items(rows, { if (it is Filament) it.preset else "brand $it" }) { x ->
                    if (x is Filament) Row(Modifier.fillMaxWidth().clickable { onPick(x.preset) }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(x.preset == now, null); Spacer(Modifier.width(12.dp)); Text(x.name) }
                    else { val b = x as String; val shown = text.isNotBlank() || b in open
                        Row(Modifier.fillMaxWidth().clickable(enabled = text.isBlank(), onClickLabel = if (shown) "Close" else "Open") { open = if (b in open) open - b else open + b }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(b, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            Text(if (shown) "" else "${brands.getValue(b).size}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClose) { Text("Cancel") } })
}

@Composable
private fun ZipDialog(z: ZipPick, onCancel: () -> Unit) {
    var on by remember(z) { mutableStateOf(setOf<Int>()) }
    AlertDialog(onCancel, title = { Text("Choose models") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("This zip has ${z.names.size} models in it.")
            z.names.forEachIndexed { i, n -> Row(Modifier.fillMaxWidth().clickable { on = if (i in on) on - i else on + i }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { Checkbox(i in on, null); Spacer(Modifier.width(12.dp)); Text(n) } }
        }
    }, confirmButton = { Button({ z.answer.complete(on.sorted()) }, enabled = on.isNotEmpty()) { Text(if (on.size > 1) "Open ${on.size}" else "Open") } }, dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}

@Composable
private fun Stepper(name: String, value: String, less: () -> Unit, more: () -> Unit, canLess: Boolean, canMore: Boolean, help: @Composable () -> Unit = {}) = Row(verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { Text(name, fontWeight = FontWeight.Medium); help() }
    FilledTonalIconButton(less, enabled = canLess) { Text("−", Modifier.semantics { contentDescription = "Fewer $name" }, style = MaterialTheme.typography.titleLarge) }
    Text(value, Modifier.widthIn(min = 48.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
    FilledTonalIconButton(more, enabled = canMore) { Text("+", Modifier.semantics { contentDescription = "More $name" }, style = MaterialTheme.typography.titleLarge) }
}

@Composable
private fun SizeDialog(s: Item, hub: Hub, onClose: () -> Unit) {
    val size = remember { s.size }; val base = remember { s.percent }
    var lock by remember { mutableStateOf(true) }
    fun t(v: Float) = "%.2f".format(java.util.Locale.US, v).trimEnd('0').trimEnd('.')
    val text = remember { mutableStateListOf(t(size[0]), t(size[1]), t(size[2]), base?.let(::t).orEmpty()) } // width, depth, height, percent
    fun num(i: Int) = text[i].replace(',', '.').toFloatOrNull()?.takeIf { it > 0 && it < 10000 }
    val k = (0..2).map { num(it)?.div(size[it])?.takeIf { f -> f in 0.001f..1000f } }
    fun edit(i: Int, v: String) {
        text[i] = v.take(8)
        val f = num(i)?.let { if (i == 3) it / base!! else it / size[i] } ?: return
        if (lock || i == 3) { for (j in 0..2) if (j != i) text[j] = t(size[j] * f); if (i != 3 && base != null) text[3] = t(base * f) }
    }
    val number = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    AlertDialog(onClose, title = { Text("Size") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Width", "Depth", "Height").forEachIndexed { i, n -> OutlinedTextField(text[i], { edit(i, it) }, Modifier.weight(1f), label = { Text(n, maxLines = 1) }, isError = k[i] == null, singleLine = true, keyboardOptions = number) }
            }
            if (lock && base != null) OutlinedTextField(text[3], { edit(3, it) }, label = { Text("Percent of original") }, isError = num(3) == null, singleLine = true, keyboardOptions = number)
            ToggleRow("Keep proportions", null, lock) { v -> lock = v; if (v) edit(0, text[0]) }
            if (size.max() < 10) TextButton({ lock = true; edit(0, t(size[0] * 25.4f)) }) { Text("It was made in inches") }
        }
    }, confirmButton = { Button({ hub.resize(k[0]!!, k[1]!!, k[2]!!); onClose() }, enabled = k.all { it != null }) { Text("Apply") } }, dismissButton = { TextButton(onClose) { Text("Cancel") } })
}

@Composable
private fun SavedDialog(hub: Hub, o: SliceOptions, onClose: () -> Unit) {
    val list by hub.profiles.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf("") }; var removing by remember { mutableStateOf<Profile?>(null) }
    AlertDialog(onClose, title = { Text("Saved settings") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (list.isEmpty()) Text("Save the quality, filament and every setting you've changed, then use them on other models.")
            list.forEach { p -> Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { hub.useProfile(p); onClose() }.heightIn(min = 48.dp).padding(vertical = 4.dp), verticalArrangement = Arrangement.Center) {
                    Text(p.name); Text("${p.filament.substringBefore(" @")}, ${p.quality.substringBefore(" @")}" + if (p.set.isEmpty()) "" else ", ${p.set.size} changed", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                IconButton({ removing = p }) { Icon(painterResource(R.drawable.ic_close), "Delete ${p.name}") }
            } }
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Name for the current settings") }, singleLine = true)
        }
    }, confirmButton = { Button({ hub.saveProfile(name.trim()); onClose() }, enabled = name.isNotBlank()) { Text(if (list.any { it.name == name.trim() }) "Replace" else "Save") } }, dismissButton = { TextButton(onClose) { Text("Close") } })
    removing?.let { p -> AlertDialog({ removing = null }, title = { Text("Delete ${p.name}?") }, confirmButton = { Button({ hub.deleteProfile(p); removing = null }) { Text("Delete") } }, dismissButton = { TextButton({ removing = null }) { Text("Keep") } }) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Result(hub: Hub, settings: Settings, s: SliceState, layer: Int, up: Upload?, size: Modifier, onLayer: (Int) -> Unit) {
    val p = s.preview!!; val last = p.layers - 1; val look = look(s, settings); var changing by remember { mutableStateOf(false) }; var where by remember { mutableStateOf(false) }
    val st by hub.client.status.collectAsStateWithLifecycle(); val link by hub.client.link.collectAsStateWithLifecycle()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { it?.let(hub::saveSliced) }
    if (changing) ChangeDialog(hub, s, p.heights[layer.coerceIn(0, last)]) { changing = false }
    OnKeys(hub) { e -> if (e.ctrl(KeyEvent.KEYCODE_S)) { save.launch(safeName(s.fileName)); true } else false }
    Column(size.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Layer ${layer + 1} of ${last + 1}, %.1f mm".format(p.heights[layer.coerceIn(0, last)]), Modifier.weight(1f), fontWeight = FontWeight.Medium)
                IconButton({ onLayer(layer - 1) }, enabled = layer > 0) { Text("−", Modifier.semantics { contentDescription = "One layer down" }, style = MaterialTheme.typography.titleLarge) }
                IconButton({ onLayer(layer + 1) }, enabled = layer < last) { Text("+", Modifier.semantics { contentDescription = "One layer up" }, style = MaterialTheme.typography.titleLarge) }
            }
            if (last > 0) Slider(layer.toFloat(), { onLayer(it.roundToInt()) }, valueRange = 0f..last.toFloat())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (s.inks.size > 1) s.inks.forEachIndexed { n, k -> Key(Color(look[Part.Wall, n]), inkName(hub, k)) }
                else { Key(Color(look[Part.Wall]), "Walls"); Key(Color(look[Part.Surface]), "Top and bottom"); Key(Color(look[Part.Infill]), "Infill") }
                if (s.supports) Key(Color(look[Part.Support]), "Supports"); if ("Brim" in s.times || "Skirt" in s.times) Key(Color(look[Part.Brim]), if ("Brim" in s.times) "Brim" else "Skirt")
            }
        }
        if (s.solo != null) Column {
            s.changes.forEach { c -> ChangeRow(hub, c) { hub.removeChange(c); hub.again() } }
            OutlinedButton({ changing = true }, enabled = layer > 0 && s.changes.size < 8) { Text("Change color from this layer") }
        }
        Row { Fact("Time", duration(s.seconds), Modifier.weight(1f)); Fact("Filament", "%.0f g".format(s.grams), Modifier.weight(1f)); Fact("Length", "%.1f m".format(s.meters), Modifier.weight(1f)) }
        val trays by hub.client.trays.collectAsStateWithLifecycle(); val each = s.usedGrams.takeIf { it.size == s.inks.size } ?: if (s.inks.size == 1) listOf(s.grams) else emptyList()
        SpoolCheck(hub, each.mapIndexedNotNull { n, g -> (trays.find { it.loaded && hub.ink(it).color.equals(s.inks[n].color, true) }?.slot ?: 0.takeIf { trays.isEmpty() })?.let { it to g } })
        if (s.swaps > 0) {
            if (s.usedGrams.size == s.inks.size) FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) { s.inks.forEachIndexed { n, k -> Text("${inkName(hub, k)}: %.1f g".format(s.usedGrams[n])) } }
            Text("${s.swaps} color change${if (s.swaps == 1) " takes" else "s take"} about ${duration(s.swapSeconds)}, and flushing uses about %.1f g of filament.".format(s.flushed) +
                if (s.swaps > 20) " Models in different colors side by side make the printer swap on every layer. Printing one color at a time is much faster and wastes less." else "", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (s.times.isNotEmpty()) {
            TextButton({ where = !where }, contentPadding = PaddingValues(0.dp)) { Text(if (where) "Hide time details" else "Show time details") }
            if (where) {
                val all = s.times.values.sum(); val top = s.times.entries.filter { it.key != "Custom" && it.key != "Other" }.sortedByDescending { it.value }; val rest = all - top.sumOf { it.value }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (top.map { it.key to it.value } + ("Startup and small moves" to rest)).forEach { (n, t) -> Row { Text(n, Modifier.weight(1f)); Text("${duration(t.toInt())}, ${(t / all * 100).roundToInt()}%", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                }
            }
        }
        s.notes.forEach { Notice(it) }
        if (up != null) UploadBar(hub) else {
            if (!settings.locked) Button({ hub.sendSliced() }, Modifier.fillMaxWidth().height(52.dp), enabled = link is Link.Online && st?.jobActive != true) {
                Text(if (link !is Link.Online) "Printer isn't connected" else if (st?.jobActive == true) "Send after this print" else "Send to printer")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ hub.editSlice() }, Modifier.weight(1f).height(48.dp)) { Text("Change settings") }
                OutlinedButton({ save.launch(safeName(s.fileName)) }, Modifier.weight(1f).height(48.dp)) { Text("Save a copy") }
            }
        }
    }
}

@Composable
private fun Key(c: Color, name: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    Box(Modifier.size(12.dp).background(c, RoundedCornerShape(3.dp)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(3.dp))); Text(name, style = MaterialTheme.typography.bodyMedium)
}
