package app.lantern.printer

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date

/** True when a delete would leave nothing behind, except perhaps the file being printed. That gets a second warning. */
fun emptiesAll(chosen: Set<String>, all: List<String>, printing: String?) = chosen.size > 1 && all.all { it in chosen || it == printing }

private val SORTS = listOf("Newest", "Name", "Quickest")

@Composable
fun FilesScreen(hub: Hub, settings: Settings) {
    val f by hub.files.collectAsStateWithLifecycle()
    val link by hub.client.link.collectAsStateWithLifecycle()
    val st by hub.client.status.collectAsStateWithLifecycle()
    val up by hub.upload.collectAsStateWithLifecycle()
    val online = link is Link.Online
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(hub::offer) }
    LaunchedEffect(online) { if (online && f.files == null) hub.loadFiles() }
    val list = f.files
    val shown = remember(list, query, sort) {
        list.orEmpty().filter { it.name.contains(query.trim(), true) }.let { l ->
            when (sort) { 0 -> l.sortedByDescending { it.created }; 1 -> l.sortedBy { it.name.lowercase() }; else -> l.sortedBy { it.printSec ?: Int.MAX_VALUE } }
        }
    }
    // Not saved across restarts on purpose: a forgotten selection shouldn't come back next to a delete button.
    var chosen by remember(f.storage) { mutableStateOf<Set<String>?>(null) }
    var ask by remember { mutableIntStateOf(0) }
    val busy by hub.busy.collectAsStateWithLifecycle()
    val deleting by hub.deleting.collectAsStateWithLifecycle()
    val printing = list?.firstOrNull { st?.jobActive == true && st?.fileName == it.name.substringAfterLast('/') }?.name
    // Files that vanish from the list, or start printing, drop out of the selection.
    val picked = chosen?.let { c -> list.orEmpty().filter { it.name in c && it.name != printing } }
    if (settings.locked && chosen != null) chosen = null
    BackHandler(chosen != null) { chosen = null }
    Column(Modifier.fillMaxSize()) {
    val search = remember { FocusRequester() }; val idle = online && !settings.locked && "delete" !in busy
    OnKeys(hub) { e -> when {
        e.ctrl(KeyEvent.KEYCODE_F) && (list?.size ?: 0) > 5 -> { runCatching { search.requestFocus() }; true }
        e.plain(KeyEvent.KEYCODE_F5) || e.ctrl(KeyEvent.KEYCODE_R) -> { if (online && !f.loading) hub.loadFiles(); true }
        e.ctrl(KeyEvent.KEYCODE_A) && idle && shown.isNotEmpty() -> { chosen = chosen.orEmpty() + shown.map { it.name }.filter { it != printing }; true }
        e.plain(KeyEvent.KEYCODE_FORWARD_DEL) && idle && !picked.isNullOrEmpty() -> { ask = 1; true }
        else -> false
    } }
    // One column on a phone, more when the window is wide.
    fun LazyGridScope.wide(content: @Composable () -> Unit) = item(span = { GridItemSpan(maxLineSpan) }) { Column { content() } }
    LazyVerticalGrid(GridCells.Adaptive(340.dp), Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        wide {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(f.storage == "local", { hub.loadFiles("local") }, { Text("Printer") }, enabled = online)
                FilterChip(f.storage == "u-disk", { hub.loadFiles("u-disk") }, { Text("USB drive") }, enabled = online)
                Spacer(Modifier.weight(1f))
                IconButton({ hub.loadFiles() }, enabled = online && !f.loading) { Icon(painterResource(R.drawable.ic_refresh), "Refresh files") }
            }
            Text(f.disk?.let { "${bytes(it.total - it.used)} free of ${bytes(it.total)}" } ?: if (f.noDisk) "Free space isn't available from this printer" else if (f.loading) "Checking free space" else "", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!list.isNullOrEmpty()) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${list.size} ${if (list.size == 1) "file uses" else "files use"} ${bytes(list.sumOf { it.size })}", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!settings.locked && chosen == null) TextButton({ chosen = emptySet() }, enabled = online && "delete" !in busy) { Text("Select") }
            }
        }
        if (!settings.locked && chosen == null) wide {
            Button({ pick.launch(arrayOf("*/*")) }, Modifier.widthIn(max = 480.dp).fillMaxWidth().height(48.dp), enabled = up == null) { Text("Open a model or print file") }
        }
        if ((list?.size ?: 0) > 5) wide {
            OutlinedTextField(query, { query = it }, Modifier.widthIn(max = 480.dp).fillMaxWidth().focusRequester(search), placeholder = { Text("Search files") }, singleLine = true,
                trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(painterResource(R.drawable.ic_close), "Clear search") } })
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { SORTS.forEachIndexed { i, n -> FilterChip(sort == i, { sort = i }, { Text(n) }) } }
        }
        if (f.loading) wide { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        f.error?.let { wide { Notice(it) } }
        if (list == null && !f.loading && f.error == null) wide { Text("Files appear here once the printer is connected.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (list != null && shown.isEmpty()) wide { Text(if (query.isBlank()) "No print files here yet." else "No file name contains \"$query\".", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(shown, key = { it.name }) { file ->
            val c = chosen
            FileRow(hub, f.storage, file, file.name == printing, c?.contains(file.name),
                onClick = { if (c == null) hub.openFile.value = file else if (file.name != printing && "delete" !in busy) chosen = if (file.name in c) c - file.name else c + file.name },
                onHold = { if (c == null && !settings.locked && online && file.name != printing && "delete" !in busy) chosen = setOf(file.name) })
        }
    }
    if (picked != null) Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val d = deleting
            if (d != null) { Text("Deleting ${d.first + 1} of ${d.second}"); LinearProgressIndicator({ d.first / d.second.toFloat() }, Modifier.fillMaxWidth().padding(vertical = 8.dp)) }
            else {
                val can = shown.map { it.name }.filter { it != printing }; val every = can.isNotEmpty() && picked.map { it.name }.containsAll(can)
                Text(if (picked.isEmpty()) "Tap the files to delete" else "${picked.size} selected, ${bytes(picked.sumOf { it.size })}", fontWeight = FontWeight.Medium)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ chosen = if (every) emptySet() else chosen.orEmpty() + can }, contentPadding = PaddingValues(0.dp)) { Text(if (every) "Select none" else "Select all") }
                    Spacer(Modifier.width(16.dp))
                    TextButton({ chosen = null }, contentPadding = PaddingValues(0.dp)) { Text("Cancel") }
                    Spacer(Modifier.weight(1f))
                    Button({ ask = 1 }, enabled = picked.isNotEmpty() && online && "delete" !in busy, colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)) { Text("Delete") }
                }
            }
        }
    }
    }
    // Leave selection mode once a delete that was running has finished.
    var ran by remember { mutableStateOf(false) }
    LaunchedEffect(deleting != null) { if (deleting != null) ran = true else if (ran) { ran = false; chosen = null } }
    if (ask > 0 && !picked.isNullOrEmpty()) {
        val where = if (f.storage == "local") "printer" else "USB drive"; val n = picked.size
        val all = emptiesAll(picked.map { it.name }.toSet(), list.orEmpty().map { it.name }, printing)
        val go = { ask = 0; hub.deleteMany(f.storage, picked.map { it.name }) }
        val red = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)
        if (ask == 1) AlertDialog({ ask = 0 }, title = { Text(if (n == 1) "Delete this file?" else if (all) "Delete all $n files?" else "Delete $n files?") },
            text = { Text(picked.take(4).joinToString("\n") { niceName(it.name) } + (if (n > 4) "\nand ${n - 4} more" else "") + "\n\nThis frees ${bytes(picked.sumOf { it.size })} on the $where. It can't be undone.") },
            confirmButton = { Button({ if (all) ask = 2 else go() }, colors = red) { Text(if (all) "Continue" else "Delete") } }, dismissButton = { TextButton({ ask = 0 }) { Text("Cancel") } })
        else AlertDialog({ ask = 0 }, title = { Text("Are you sure?") },
            text = { Text("This empties the $where's file list${if (f.storage == "local") ", including any sample prints it came with" else ""}. You would have to slice or copy the files again to get them back.") },
            confirmButton = { Button({ go() }, colors = red) { Text("Delete all $n files") } }, dismissButton = { TextButton({ ask = 0 }) { Text("Keep my files") } })
    } else if (ask > 0) SideEffect { ask = 0 }
}

@Composable
private fun Thumb(hub: Hub, storage: String, name: String, size: Int) {
    LaunchedEffect(storage, name) { hub.loadThumb(storage, name) }
    val t = hub.thumbs["$storage/$name"]
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        if (t != null) Image(t.asImageBitmap(), null, Modifier.fillMaxSize()) else Icon(painterResource(R.drawable.ic_folder), null, tint = MaterialTheme.colorScheme.outline)
    }
}

private fun facts(f: PrintFile) = listOfNotNull(f.printSec?.let(::duration), f.grams?.let { "%.0f g".format(it) }, f.layers?.let { "$it layers" }, bytes(f.size).takeIf { f.size > 0 }).joinToString(", ")

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(hub: Hub, storage: String, file: PrintFile, printing: Boolean, chosen: Boolean?, onClick: () -> Unit, onHold: () -> Unit) {
    Surface(Modifier.clip(RoundedCornerShape(16.dp)).combinedClickable(onLongClickLabel = "Select", onLongClick = onHold, onClick = onClick).semantics { if (chosen != null) selected = chosen },
        color = if (chosen == true) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (chosen != null) Checkbox(chosen, null, enabled = !printing)
            Thumb(hub, storage, file.name, 72)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(niceName(file.name), maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                Text(facts(file), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    file.colors.map { it.color }.distinct().take(8).forEach { Swatch(it, 16) }
                    if (printing) Text("Printing now", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FileSheet(hub: Hub, settings: Settings, file: PrintFile, onClose: () -> Unit) {
    val files by hub.files.collectAsStateWithLifecycle()
    val st by hub.client.status.collectAsStateWithLifecycle()
    val link by hub.client.link.collectAsStateWithLifecycle()
    val trays by hub.client.trays.collectAsStateWithLifecycle()
    val busy by hub.busy.collectAsStateWithLifecycle()
    val storage = files.storage
    val loaded = trays.filter { it.loaded }
    var auto by remember(file.name) { mutableStateOf(false) }
    var picks by remember(file.name, loaded.map { it.color to it.type }) { mutableStateOf(matchSlots(file.colors, trays)) }
    var confirmDelete by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { it?.let { to -> hub.saveFile(file, to) } }
    var timer by remember { mutableStateOf(false) }; val need = remember(file.name, file.size) { hub.split(file) }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Thumb(hub, storage, file.name, 112)
                Column {
                    Text(niceName(file.name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(facts(file), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!settings.locked) {
                val canMap = loaded.isNotEmpty() && file.colors.isNotEmpty()
                if (canMap) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ToggleRow("Let the printer choose slots", null, auto) { auto = it }
                    if (!auto) file.colors.forEach { c ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // The color it will really print in. With several colors, the file's own stays beside it so you can tell which part is which.
                            val chosen = picks[c.tool]?.color ?: c.color
                            if (file.colors.size > 1 && colorDistance(chosen, c.color) > 1) { Swatch(c.color, 24); Text("→", Modifier.semantics { contentDescription = "prints as" }) }
                            Swatch(chosen, 24)
                            Text(if (file.colors.size == 1) "Print with" else "Color ${c.tool + 1}", Modifier.width(72.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                loaded.forEach { t -> FilterChip(picks[c.tool]?.slot == t.slot, { picks = picks + (c.tool to t) }, { Text("${t.slot}") }, leadingIcon = { Swatch(t.color, 18) }) }
                            }
                        }
                        val t = picks[c.tool]
                        if (t != null && !sameMaterial(c.material, t.type)) Text("Slot ${t.slot} holds ${t.type}, but this was sliced for ${c.material}.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (!auto && picks.values.groupBy { it.slot }.any { it.value.size > 1 }) Text("Two colors are set to the same slot, so they'll look the same.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                } else if (loaded.isNotEmpty()) Text("This file doesn't list its colors, so the printer will choose the slots.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (need != null && !(canMap && auto)) SpoolCheck(hub, need.mapIndexedNotNull { tool, g -> (if (canMap) picks[tool]?.slot else if (trays.isEmpty()) 0 else null)?.let { it to g } })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ToggleRow("Level the bed first", "Adds a few minutes", settings.leveling) { v -> hub.update { it.copy(leveling = v) } }
                ToggleRow("Record a timelapse", null, settings.timelapse) { v -> hub.update { it.copy(timelapse = v) } }
                val ready = st?.canStart == true && link is Link.Online
                Text(if (ready) "Make sure the build plate is empty and in place." else "You can start this when the printer is ready.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ hub.print(storage, file, if (canMap && !auto) picks else null) }, Modifier.fillMaxWidth().height(52.dp), enabled = ready && "start" !in busy) { Text(if ("start" in busy) "Starting" else "Start print") }
                OutlinedButton({ timer = true }, Modifier.fillMaxWidth().height(48.dp), enabled = ready && "start" !in busy) { Text("Print timer") }
                if (timer) TimerDialog(hub, settings, storage, file, if (canMap && !auto) picks else null) { timer = false }
                // The printer only hands out files from its own storage.
                if (storage == "local") OutlinedButton({ save.launch(file.name.substringAfterLast('/')) }, Modifier.fillMaxWidth().height(48.dp), enabled = link is Link.Online && "save" !in busy) { Text(if ("save" in busy) "Saving" else "Save a copy") }
                TextButton({ confirmDelete = true }, Modifier.align(Alignment.CenterHorizontally), enabled = link is Link.Online && "delete" !in busy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete file") }
            }
        }
    }
    if (confirmDelete) AlertDialog({ confirmDelete = false }, title = { Text("Delete this file?") }, text = { Text("${file.name} will be removed from the ${if (storage == "local") "printer" else "USB drive"}. This can't be undone.") },
        confirmButton = { Button({ confirmDelete = false; hub.delete(storage, file) }, colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)) { Text("Delete") } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } })
}

@Composable
fun HistoryScreen(hub: Hub, settings: Settings, onSpools: () -> Unit) {
    val books by hub.books.collectAsStateWithLifecycle(); var bill by remember { mutableStateOf<Bill?>(null) }; bill?.let { BillDialog(hub, it) { bill = null } }
    val h by hub.history.collectAsStateWithLifecycle()
    val link by hub.client.link.collectAsStateWithLifecycle()
    val busy by hub.busy.collectAsStateWithLifecycle()
    val online = link is Link.Online
    LaunchedEffect(online) { if (online) hub.loadHistory() }
    val list = h.items
    fun LazyGridScope.wide(content: @Composable () -> Unit) = item(span = { GridItemSpan(maxLineSpan) }) { content() }
    LazyVerticalGrid(GridCells.Adaptive(340.dp), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!list.isNullOrEmpty()) wide {
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Fact("Prints", "${list.size}", Modifier.weight(1f))
                    Fact("Finished", "${list.count { it.result == 1 }}", Modifier.weight(1f))
                    Fact("Print time", duration(list.sumOf { it.seconds ?: 0 }), Modifier.weight(1.3f))
                    IconButton({ hub.loadHistory() }, enabled = online && !h.loading) { Icon(painterResource(R.drawable.ic_refresh), "Refresh history") }
                }
                OutlinedButton(onSpools, Modifier.fillMaxWidth().height(48.dp)) { Text("Spools and costs") }
            }
        }
        if (h.loading) wide { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        h.error?.let { wide { Notice(it, "Try again" to hub::loadHistory) } }
        if (list == null && !h.loading && h.error == null) wide { Text("Past prints appear here once the printer is connected.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (list != null && list.isEmpty()) wide { Text("No prints yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(list.orEmpty()) { p ->
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(niceName(p.name), fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val result = when (p.result) { 1 -> "Finished"; 2, 3 -> "Stopped early"; 4 -> "Printing"; 5 -> "Paused"; else -> "Unknown result" }
                    Text(listOfNotNull(result, p.seconds?.let(::duration), p.begin.takeIf { it > 0 }?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it * 1000)) }).joinToString(", "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    books.bills.find { it.id == p.id }?.let { b -> Text(said(b).replaceFirstChar(Char::uppercase), Modifier.clickable { bill = b }.padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = if (b.open) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (p.videoState == 2 && p.videoUrl.startsWith("video/")) TextButton({ hub.saveVideo(p) }, enabled = online && "save" !in busy, contentPadding = PaddingValues(0.dp)) { Text(if ("save" in busy) "Saving" else "Save timelapse") }
                    if (p.videoState == 1 && p.videoUrl.startsWith("picture/") && !settings.locked) TextButton({ hub.makeVideo(p) }, enabled = online && "video" !in busy, contentPadding = PaddingValues(0.dp)) { Text("Make timelapse video") }
                }
            }
        }
    }
}
