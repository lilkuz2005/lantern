package app.lantern.printer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

/** Every print setting ElegooSlicer's engine offers for a single filament, in the desktop app's order. */
@Composable
fun SettingsScreen(hub: Hub, o: SliceOptions, onClose: () -> Unit) {
    val cat = hub.catalog; val explain = explaining(hub)
    var tab by remember { mutableIntStateOf(0) }; var query by remember { mutableStateOf("") }; var open by remember { mutableStateOf<Setting?>(null) }; var clearing by remember { mutableStateOf(false) }
    BackHandler { if (query.isNotEmpty()) query = "" else onClose() }
    val tabs = cat.pages.map { it.name } + "Changed"
    val words = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
    val groups: List<Group> = when {
        words.isNotEmpty() -> cat.pages.flatMap { p -> p.groups.map { g -> Group("${p.name}, ${g.name.lowercase()}", g.settings.filter { s -> val t = "${s.label} ${p.name} ${g.name} ${if (explain) GUIDES[s.key]?.let { it.title + " " + it.short } else ""}".lowercase(); words.all { it in t } }) } }
        tab == cat.pages.size -> cat.pages.flatMap { p -> p.groups.map { g -> Group("${p.name}, ${g.name.lowercase()}", g.settings.filter { it.key in o.set }) } }
        else -> cat.pages[tab].groups
    }.filter { it.settings.isNotEmpty() }
    val scroll = rememberLazyListState(); LaunchedEffect(tab, query) { scroll.scrollToItem(0) }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(painterResource(R.drawable.ic_close), "Close settings") }
            Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (o.set.isNotEmpty()) TextButton({ clearing = true }) { Text("Reset all") }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp), placeholder = { Text("Search settings") }, singleLine = true,
            trailingIcon = if (query.isEmpty()) null else { { IconButton({ query = "" }) { Icon(painterResource(R.drawable.ic_close), "Clear search") } } })
        if (words.isEmpty()) ScrollableTabRow(tab, edgePadding = 12.dp, containerColor = MaterialTheme.colorScheme.background) {
            tabs.forEachIndexed { i, n -> Tab(tab == i, { tab = i }, text = { Text(if (i == cat.pages.size && o.set.isNotEmpty()) "$n (${o.set.size})" else n) }) }
        }
        LazyColumn(Modifier.weight(1f), scroll, contentPadding = PaddingValues(bottom = 24.dp)) {
            if (groups.isEmpty()) item { Text(if (words.isNotEmpty()) "No settings match that." else "Nothing changed yet. You're using Elegoo's preset as it is.", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            groups.forEach { g ->
                item(key = "g:" + g.name) { Text(g.name, Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 4.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) }
                items(g.settings, key = { it.key }) { s ->
                    val v = cat.value(o, s.key); val changed = s.key in o.set
                    Row(Modifier.fillMaxWidth().clickable { open = s }.heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(s.label)
                            if (explain) GUIDES[s.key]?.let { Text(it.short, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
                            if (changed) Text("Preset: ${s.show(cat.preset(o, s.key))}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (s.type == "bool") Switch(v == "1", { hub.set(s.key, if (it) "1" else "0") })
                        else Text(s.show(v), Modifier.widthIn(max = 160.dp), color = if (changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = if (changed) FontWeight.SemiBold else null)
                    }
                }
            }
        }
    }
    open?.let { s -> SettingDialog(hub, o, s) { open = null } }
    if (clearing) AlertDialog({ clearing = false }, title = { Text("Reset all settings?") }, text = { Text("Everything goes back to Elegoo's preset, including supports, brim, walls and infill.") },
        confirmButton = { Button({ hub.options { it.copy(set = emptyMap()) }; clearing = false }) { Text("Reset") } }, dismissButton = { TextButton({ clearing = false }) { Text("Cancel") } })
}

@Composable
private fun SettingDialog(hub: Hub, o: SliceOptions, s: Setting, onClose: () -> Unit) {
    val now = hub.catalog.value(o, s.key); val first = if (s.type == "percent") now.removeSuffix("%") else now; var field by remember { mutableStateOf(TextFieldValue(first, TextRange(0, first.length))) }; val text = field.text; val focus = remember { FocusRequester() }
    val typed = s.type != "bool" && s.type != "choice"; val value = if (typed) s.parse(text) else null
    AlertDialog(onClose, title = { Text(s.label) }, text = {
        if (typed) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } } // ready to type over the old value
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (typed) OutlinedTextField(field, { if (it.text.length <= 12) field = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true, isError = value == null, suffix = s.unit.ifBlank { null }?.takeIf { s.type != "mixed" }?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = if (s.type == "mixed" || (s.min ?: -1.0) < 0) KeyboardType.Text else KeyboardType.Decimal),
                supportingText = { Text(listOfNotNull(if (s.type == "mixed") "${s.unit.ifBlank { "A number or a percent" }}, such as 50%" else s.range, "Preset: ${s.show(hub.catalog.preset(o, s.key))}").joinToString(". ")) })
            if (s.type == "choice") Column { s.values.forEachIndexed { i, v -> Row(Modifier.fillMaxWidth().clickable { hub.set(s.key, v); onClose() }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(v == now, null); Spacer(Modifier.width(12.dp)); Text(s.labels.getOrElse(i) { v }) } } }
            val guide = if (explaining(hub)) GUIDES[s.key] else null
            if (guide != null) GuideText(guide)
            else if (s.tip.isNotBlank()) Text(s.tip, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }, confirmButton = { if (typed) Button({ hub.set(s.key, value!!); onClose() }, enabled = value != null) { Text("Apply") } else TextButton(onClose) { Text("Close") } },
        dismissButton = { if (s.key in o.set) TextButton({ hub.reset(s.key); onClose() }) { Text("Use preset") } else if (typed) TextButton(onClose) { Text("Cancel") } })
}
