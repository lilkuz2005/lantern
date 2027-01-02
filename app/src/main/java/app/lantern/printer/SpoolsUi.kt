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

private fun plain(v: Double) = if (v % 1 == 0.0) v.toLong().toString() else "%.2f".format(java.util.Locale.US, v).trimEnd('0').trimEnd('.')
private fun number(t: String) = t.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100_000.0 }
private val decimal = KeyboardOptions(keyboardType = KeyboardType.Decimal)
private fun place(s: Spool) = when (s.slot) { null -> "Not loaded"; 0 -> "On the printer"; else -> "Slot ${s.slot}" }

@Composable
fun SpoolsScreen(hub: Hub, onClose: () -> Unit) {
    val b by hub.books.collectAsStateWithLifecycle(); val trays by hub.client.trays.collectAsStateWithLifecycle(); val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var editing by remember { mutableStateOf<Spool?>(null) }; var bill by remember { mutableStateOf<Bill?>(null) }
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.padding(start = 4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(painterResource(R.drawable.ic_close), "Close spools") }; Text("Spools", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) { Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (b.spools.isEmpty()) Panel { Text("Add the spools you're using. After each print, Lantern takes off what it used and works out the cost."); Text("It starts counting with the next print that finishes.", color = muted, style = MaterialTheme.typography.bodyMedium) }
            b.spools.forEach { s -> SpoolCard(s) { editing = s } }
            // A loaded slot without a spool is the quickest way to add one: the Canvas already knows its color.
            trays.filter { t -> t.loaded && b.inSlot(t.slot) == null }.forEach { t -> OutlinedButton({ editing = Spool(0, t.name.ifBlank { t.type.ifBlank { "Filament" } }, hub.hex(t.color), 1000.0, 1000.0, null, t.slot) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Swatch(t.color, 20); Spacer(Modifier.width(12.dp)); Text("Add the spool in slot ${t.slot}") } }
            OutlinedButton({ editing = Spool(0, "", "#F2F2F2", 1000.0, 1000.0, null, if (trays.isEmpty() && b.inSlot(0) == null) 0 else null) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Add another spool") }
            if (b.bills.isNotEmpty()) Panel {
                Text("What prints used", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row { Fact("Prints", "${b.bills.size}", Modifier.weight(1f)); Fact("Filament", grams(b.bills.sumOf { it.grams }), Modifier.weight(1f)); Fact("Cost", b.bills.mapNotNull { it.cost }.takeIf { it.isNotEmpty() }?.let { money(it.sum()) } ?: "–", Modifier.weight(1f)) }
                b.bills.take(50).forEach { x -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant); Column(Modifier.fillMaxWidth().clickable { bill = x }.heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) { Text(niceName(x.name), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(said(x), color = if (x.open) MaterialTheme.colorScheme.primary else muted, style = MaterialTheme.typography.bodyMedium) } }
            }
            Text("The weights come from the slicer, so the amounts are close, not exact. A print that's stopped early counts for the part that was done.", color = muted, style = MaterialTheme.typography.bodyMedium)
        } }
    }
    editing?.let { SpoolDialog(hub, it, trays) { editing = null } }
    bill?.let { BillDialog(hub, it) { bill = null } }
}
fun said(b: Bill) = listOfNotNull(b.grams.takeIf { it > 0 }?.let(::grams), b.cost?.let(::money), if (b.open) "tap to choose the spool" else null).joinToString(", ")

@Composable
private fun SpoolCard(s: Spool, onClick: () -> Unit) = Surface(onClick, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant; val low = s.left < 50
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Swatch(s.color, 40)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row { Text(s.name, Modifier.weight(1f), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(place(s), color = muted, style = MaterialTheme.typography.bodyMedium) }
            LinearProgressIndicator({ (s.left / s.full.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {})
            Text("${grams(s.left)} left of ${grams(s.full)}" + (s.price?.let { ", ${money(it)}" } ?: ""), color = if (low) MaterialTheme.colorScheme.error else muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpoolDialog(hub: Hub, s: Spool, trays: List<Tray>, onClose: () -> Unit) {
    var name by remember { mutableStateOf(s.name) }; var color by remember { mutableStateOf(s.color) }; var slot by remember { mutableStateOf(s.slot) }; var removing by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(plain(s.full)) }; var left by remember { mutableStateOf(plain(s.left)) }; var price by remember { mutableStateOf(s.price?.let(::plain).orEmpty()) }
    val f = number(full)?.takeIf { it > 0 }; val l = number(left); val p = number(price)
    AlertDialog(onClose, title = { Text(if (s.id == 0) "Add a spool" else "Spool") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(left, { left = it.take(7) }, Modifier.weight(1f), label = { Text("Grams left", maxLines = 1) }, isError = l == null, singleLine = true, keyboardOptions = decimal)
                OutlinedTextField(full, { full = it.take(7) }, Modifier.weight(1f), label = { Text("Grams when new", maxLines = 1) }, isError = f == null, singleLine = true, keyboardOptions = decimal)
            }
            Text("Not sure what's left? Weigh it, then take off the weight of an empty spool.", style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(price, { price = it.take(8) }, Modifier.fillMaxWidth(), label = { Text("Price you paid (optional)") }, isError = price.isNotBlank() && p == null, singleLine = true, keyboardOptions = decimal)
            Text("Where it is", fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (if (trays.isEmpty()) listOf(0) else trays.map { it.slot }).plus(listOfNotNull(s.slot)).distinct().forEach { n -> FilterChip(slot == n, { slot = n }, { Text(if (n == 0) "On the printer" else "Slot $n") }) }
                FilterChip(slot == null, { slot = null }, { Text("Not loaded") })
            }
            Text("Color", fontWeight = FontWeight.Medium); Palette(color) { color = it }
            if (s.id != 0) TextButton({ removing = true }, contentPadding = PaddingValues(0.dp), colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Remove this spool") }
        }
    }, confirmButton = { Button({ hub.saveSpool(s.copy(name = name.trim(), color = color, full = f!!, left = l!!, price = p?.takeIf { it > 0 }, slot = slot)); onClose() }, enabled = name.isNotBlank() && f != null && l != null && (price.isBlank() || p != null)) { Text("Save") } }, dismissButton = { TextButton(onClose) { Text("Cancel") } })
    if (removing) AlertDialog({ removing = false }, title = { Text("Remove ${s.name}?") }, text = { Text("What past prints used stays in the list.") }, confirmButton = { Button({ hub.dropSpool(s); removing = false; onClose() }) { Text("Remove") } }, dismissButton = { TextButton({ removing = false }) { Text("Keep") } })
}

/** Says which spools a print used, for when Lantern couldn't tell or guessed wrong. */
@Composable
fun BillDialog(hub: Hub, b: Bill, onClose: () -> Unit) {
    val books by hub.books.collectAsStateWithLifecycle()
    val text = remember { mutableStateMapOf<Int, String>().also { m -> b.uses.forEach { u -> if (u.spool != null) m[u.spool] = plain(Math.round(((number(m[u.spool].orEmpty()) ?: 0.0) + u.grams) * 10) / 10.0) } } }
    val good = text.values.all { it.isBlank() || number(it) != null }
    AlertDialog(onClose, title = { Text(niceName(b.name), maxLines = 2, overflow = TextOverflow.Ellipsis) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (b.grams > 0) "This print used about ${grams(b.grams)}. How much came from each spool?" else "Lantern doesn't know how much this print used. How much came from each spool?")
            books.spools.forEach { s -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Swatch(s.color, 24); Text(s.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (b.grams > 0 && text.values.all { it.isBlank() }) TextButton({ text[s.id] = plain(Math.round(b.grams * 10) / 10.0) }) { Text("All of it") }
                OutlinedTextField(text[s.id].orEmpty(), { text[s.id] = it.take(7) }, Modifier.width(88.dp), suffix = { Text("g") }, isError = text[s.id].orEmpty().let { it.isNotBlank() && number(it) == null }, singleLine = true, keyboardOptions = decimal)
            } }
        }
    }, confirmButton = { Button({ hub.saveBill(b.copy(open = false, uses = books.spools.mapNotNull { s -> number(text[s.id].orEmpty())?.takeIf { it > 0 }?.let { Use(s.id, it, s.cost(it)) } })); onClose() }, enabled = good && text.values.any { it.isNotBlank() }) { Text("Save") } }, dismissButton = { TextButton(onClose) { Text("Cancel") } })
}

/** What a print will cost, and a warning when a roll is too short for it. [needs] pairs a slot with grams. */
@Composable
fun SpoolCheck(hub: Hub, needs: List<Pair<Int, Double>>) {
    val b by hub.books.collectAsStateWithLifecycle(); val from = needs.groupBy({ it.first }, { it.second }).mapNotNull { (slot, g) -> b.inSlot(slot)?.let { it to g.sum() } }; if (from.isEmpty()) return
    from.filter { (s, g) -> s.left < g }.forEach { (s, g) -> Notice("${s.name} has about ${grams(s.left)} left, and this needs ${grams(g)}. It would run out partway.") }
    from.mapNotNull { (s, g) -> s.cost(g) }.takeIf { it.isNotEmpty() }?.let { Text("About ${money(it.sum())} of filament" + from.singleOrNull()?.let { (s, g) -> if (s.left >= g) ", leaving ${grams(s.left - g)}" else "" }.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
}
