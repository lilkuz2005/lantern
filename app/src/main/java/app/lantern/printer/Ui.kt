package app.lantern.printer

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.collectLatest
import java.text.DateFormat
import java.util.*
import kotlin.math.roundToInt

private val TABS = listOf("Printer" to R.drawable.ic_home, "Files" to R.drawable.ic_folder, "History" to R.drawable.ic_history, "Settings" to R.drawable.ic_settings)

@Composable
fun LanternApp(hub: Hub) {
    val settings by hub.settings.collectAsStateWithLifecycle()
    val dark = when (settings.mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    val colors = lanternColors(settings, dark)
    val view = LocalView.current
    LaunchedEffect(dark) {
        // Clock and battery icons must follow the app's own light/dark choice, not the phone's.
        val clear = Color.Transparent.toArgb()
        (view.context as? ComponentActivity)?.enableEdgeToEdge(SystemBarStyle.auto(clear, clear) { dark }, SystemBarStyle.auto(clear, clear) { dark })
    }
    MaterialTheme(colorScheme = colors) {
        val config by hub.config.collectAsStateWithLifecycle()
        val incoming by hub.incoming.collectAsStateWithLifecycle()
        val openFile by hub.openFile.collectAsStateWithLifecycle()
        var editing by rememberSaveable { mutableStateOf(false) }
        var full by rememberSaveable { mutableStateOf(false) }
        var tab by rememberSaveable { mutableIntStateOf(0) }; var spools by rememberSaveable { mutableStateOf(false) }; var layers by rememberSaveable { mutableStateOf(false) }
        val slice by hub.slice.collectAsStateWithLifecycle()
        val snack = remember { SnackbarHostState() }
        LaunchedEffect(openFile) { if (openFile != null) tab = 1 }
        LaunchedEffect(Unit) { hub.messages.collectLatest { snack.showSnackbar(it) } }
        DisposableEffect(settings.keepOn, full) { view.keepScreenOn = settings.keepOn || full; onDispose { view.keepScreenOn = false } }
        val room = room(); var help by remember { mutableStateOf(false) }; var over by remember { mutableStateOf(false) }
        val up by hub.upload.collectAsStateWithLifecycle()
        val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(hub::offer) }
        fun canOpen() = config != null && !editing && !settings.locked && up == null && !spools && !layers && (slice == null || slice!!.step == Step.Ready && slice!!.busy == null)
        OnKeys(hub) { e -> when {
            e.plain(KeyEvent.KEYCODE_F1) -> { help = true; true }
            e.ctrl(KeyEvent.KEYCODE_O) && canOpen() -> { full = false; open.launch(arrayOf("*/*")); true }
            e.keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_4 && e.ctrl(e.keyCode) && config != null && !editing && slice == null && !spools && !layers -> { full = false; tab = e.keyCode - KeyEvent.KEYCODE_1; true }
            else -> false
        } }
        if (help) ShortcutsDialog { help = false }
        Surface(Modifier.fillMaxSize().dropFiles(hub, ::canOpen) { over = it }, color = MaterialTheme.colorScheme.background) {
            when {
                config == null || editing -> SetupScreen(config, onCancel = { editing = false }) { hub.save(it); editing = false; tab = 0 }
                full -> Box { FullCamera(hub, settings) { full = false }; SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).safeDrawingPadding()) }
                slice != null -> Box { SliceScreen(hub, settings, slice!!); SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).safeDrawingPadding()) }
                layers -> Box { LayersScreen(hub, settings) { layers = false }; SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).safeDrawingPadding()) }
                spools -> Box { SpoolsScreen(hub) { spools = false }; SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).safeDrawingPadding()) }
                else -> Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    snackbarHost = { SnackbarHost(snack) },
                    topBar = { Header(hub) },
                    bottomBar = {
                        if (!room.rail) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                            TABS.forEachIndexed { i, (name, icon) ->
                                NavigationBarItem(tab == i, { tab = i }, { Icon(painterResource(icon), null) }, label = { Text(name) })
                            }
                        }
                    },
                ) { pad ->
                    if (tab != 0) BackHandler { tab = 0 }
                    Row(Modifier.padding(pad).fillMaxSize()) {
                    if (room.rail) NavigationRail(containerColor = MaterialTheme.colorScheme.background, windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) {
                        TABS.forEachIndexed { i, (name, icon) -> NavigationRailItem(tab == i, { tab = i }, { Icon(painterResource(icon), null) }, label = { Text(name) }) }
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        UploadBar(hub)
                        Box(Modifier.weight(1f)) {
                            when (tab) {
                                0 -> PrinterScreen(hub, settings, { full = true }, { spools = true }, { layers = true }) { editing = true }
                                1 -> FilesScreen(hub, settings)
                                2 -> HistoryScreen(hub, settings) { spools = true }
                                else -> SettingsScreen(hub, settings) { editing = true }
                            }
                        }
                    }
                    }
                }
            }
        }
        if (over) Box(Modifier.fillMaxSize().padding(12.dp).border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer) { Text("Drop to open in Lantern", Modifier.padding(horizontal = 24.dp, vertical = 12.dp), style = MaterialTheme.typography.titleMedium) }
        }
        openFile?.let { FileSheet(hub, settings, it) { hub.openFile.value = null } }
        incoming?.let { f ->
            AlertDialog({ hub.incoming.value = null }, title = { Text("Send to printer?") }, text = { Text(f.name) },
                confirmButton = { Button({ hub.send(f); tab = 1 }) { Text("Send") } }, dismissButton = { TextButton({ hub.incoming.value = null }) { Text("Cancel") } })
        }
    }
}

@Composable
fun UploadBar(hub: Hub) {
    val up by hub.upload.collectAsStateWithLifecycle()
    val u = up ?: return
    Column(Modifier.padding(start = 20.dp, end = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sending ${u.name}, ${(u.progress * 100).toInt()}%", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton({ hub.cancelUpload() }) { Text("Cancel") }
        }
        LinearProgressIndicator({ u.progress }, Modifier.fillMaxWidth().padding(end = 12.dp, bottom = 12.dp), drawStopIndicator = {})
    }
}

@Composable
private fun Header(hub: Hub) {
    val info by hub.client.info.collectAsStateWithLifecycle()
    val link by hub.client.link.collectAsStateWithLifecycle()
    Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp)) {
        Text(info?.name ?: "Printer", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val l = link
        Text(when (l) {
            is Link.Online -> "Connected"
            is Link.Connecting -> l.step
            is Link.Retrying -> "Reconnecting"
            is Link.Blocked -> "Needs attention"
            Link.Off -> "Not connected"
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SetupScreen(current: PrinterConfig?, onCancel: () -> Unit, onSave: (PrinterConfig) -> Unit) {
    var host by rememberSaveable { mutableStateOf(current?.host ?: "192.168.1.") }
    var code by rememberSaveable { mutableStateOf(current?.accessCode ?: "") }
    var serial by rememberSaveable { mutableStateOf(current?.serial ?: "") }
    var show by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(serial.isNotBlank()) }
    val hostOk = Regex("""(\d{1,3}\.){3}\d{1,3}""").matches(host.trim()) && host.trim().split('.').all { it.toInt() <= 255 }
    if (current != null) BackHandler(onBack = onCancel)
    Box(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) { Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Connect to your printer", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text("Turn on LAN Only mode on the printer, and connect this device to the same Wi-Fi.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text("IP address") }, supportingText = { Text("Settings > Network on the printer") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next))
        OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), label = { Text("Access code") }, supportingText = { Text("Settings > Device on the printer. Capital letters matter.") },
            singleLine = true, visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = { TextButton({ show = !show }) { Text(if (show) "Hide" else "Show") } },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done))
        if (advanced) OutlinedTextField(serial, { serial = it }, Modifier.fillMaxWidth(), label = { Text("Serial number (optional)") }, supportingText = { Text("Only needed if the app can't find it by itself") }, singleLine = true)
        else TextButton({ advanced = true }) { Text("Advanced") }
        Button({ onSave(PrinterConfig(host.trim(), code.trim(), serial.trim())) }, Modifier.fillMaxWidth().height(52.dp), enabled = hostOk && code.isNotBlank()) { Text("Connect") }
        if (current != null) OutlinedButton(onCancel, Modifier.fillMaxWidth().height(52.dp)) { Text("Cancel") }
        Text("The code stays on this device.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } }
}

@Composable
private fun CameraImage(cam: Cam, flip: Boolean, modifier: Modifier) {
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        when (cam) {
            is Cam.Frame -> Image(cam.bitmap.asImageBitmap(), "Live printer camera", Modifier.fillMaxSize().rotate(if (flip) 180f else 0f), contentScale = ContentScale.Fit)
            Cam.Loading -> CircularProgressIndicator()
            is Cam.Problem -> Text(cam.text, Modifier.padding(32.dp), color = Color(0xFFDDE3E8))
        }
    }
}

@Composable
private fun FullCamera(hub: Hub, settings: Settings, onClose: () -> Unit) {
    val cam by hub.camera.collectAsStateWithLifecycle()
    val st by hub.client.status.collectAsStateWithLifecycle()
    BackHandler(onBack = onClose)
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).clipToBounds()) {
        val w = constraints.maxWidth; val h = constraints.maxHeight
        val move = rememberTransformableState { z, p, _ ->
            zoom = (zoom * z).coerceIn(1f, 6f)
            val mx = w * (zoom - 1) / 2; val my = h * (zoom - 1) / 2
            pan = Offset((pan.x + p.x).coerceIn(-mx, mx), (pan.y + p.y).coerceIn(-my, my))
        }
        CameraImage(cam, settings.flipCamera, Modifier.fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (zoom > 1f) { zoom = 1f; pan = Offset.Zero } else zoom = 2.5f }) }
            .transformable(move)
            .pointerInput(w, h) { awaitPointerEventScope { while (true) { val e = awaitPointerEvent(); if (e.type == PointerEventType.Scroll) {
                zoom = (zoom * if (e.changes.sumOf { it.scrollDelta.y.toDouble() } < 0) 1.15f else .87f).coerceIn(1f, 6f); val mx = w * (zoom - 1) / 2; val my = h * (zoom - 1) / 2; pan = Offset(pan.x.coerceIn(-mx, mx), pan.y.coerceIn(-my, my)); e.changes.forEach { it.consume() } } } } }
            .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y })
        Row(Modifier.safeDrawingPadding().padding(12.dp).align(Alignment.TopEnd), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cam is Cam.Frame) FilledTonalIconButton({ hub.savePhoto() }, Modifier.size(48.dp)) { Icon(painterResource(R.drawable.ic_photo), "Save photo") }
            FilledTonalIconButton(onClose, Modifier.size(48.dp)) { Icon(painterResource(R.drawable.ic_close), "Close full screen") }
        }
        st?.takeIf { it.jobActive }?.let {
            Text("${it.progress}%" + (timeLeft(it.remainingSec, it.progress)?.let { t -> if (it.remainingSec!! > 0) ", $t left" else ", almost done" } ?: ""),
                Modifier.safeDrawingPadding().padding(16.dp).align(Alignment.BottomStart).clip(RoundedCornerShape(12.dp)).background(Color(0xB3000000)).padding(horizontal = 12.dp, vertical = 8.dp), color = Color.White)
        }
    }
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
fun Notice(text: String, action: Pair<String, () -> Unit>? = null) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.errorContainer) {
        Column(Modifier.padding(16.dp)) {
            Text(text, color = MaterialTheme.colorScheme.onErrorContainer)
            action?.let { (label, go) -> TextButton(go, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer), contentPadding = PaddingValues(0.dp)) { Text(label) } }
        }
    }
}

@Composable
private fun UpdateCard(hub: Hub, settings: Settings) {
    val u by hub.updates.state.collectAsStateWithLifecycle(); val r = u.notice ?: return
    if (!settings.updates) return
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Lantern ${r.version} is out", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (r.notes.isNotEmpty()) Text(r.notes, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
            UpdateButtons(hub, r) { TextButton({ hub.updates.skip() }) { Text("Skip this one") } }
        }
    }
}

/** Android itself asks before anything is installed, and installing over the old version keeps the settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdateButtons(hub: Hub, r: Release, more: @Composable () -> Unit = {}) {
    val links = LocalUriHandler.current
    fun open(url: String) { try { links.openUri(url) } catch (_: Exception) { hub.say("Couldn't open a browser.") } }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ open(r.apk) }) { Text("Download") }
        TextButton({ open(r.page) }) { Text("What's new") }
        more()
    }
}

@Composable
private fun PrinterScreen(hub: Hub, settings: Settings, onFull: () -> Unit, onSpools: () -> Unit, onLayers: () -> Unit, onEdit: () -> Unit) {
    val books by hub.books.collectAsStateWithLifecycle()
    val link by hub.client.link.collectAsStateWithLifecycle()
    val st by hub.client.status.collectAsStateWithLifecycle()
    val trays by hub.client.trays.collectAsStateWithLifecycle()
    val busy by hub.busy.collectAsStateWithLifecycle()
    val can = link is Link.Online && !settings.locked
    var heater by rememberSaveable { mutableStateOf<String?>(null) }
    var fans by rememberSaveable { mutableStateOf(false) }
    var askStop by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (val l = link) { is Link.Retrying -> Notice(l.reason, "Connection settings" to onEdit); is Link.Blocked -> Notice(l.reason, "Connection settings" to onEdit); else -> {} }
        UpdateCard(hub, settings); TimerCard(hub)
        val s = st; val panes = room().panes
        if (s == null) { if (settings.showCamera) Box(Modifier.widthIn(max = 900.dp)) { CameraCard(hub, settings, onFull) }; return@Column }
        @Composable fun Main() {
        if (settings.showCamera) CameraCard(hub, settings, onFull)
        if (link !is Link.Online) Text("Showing the last known values.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (s.errorCodes.isNotEmpty()) Notice("The printer reports code ${s.errorCodes.joinToString()}. Check its screen for details.")
        WatchCard(hub, settings, s)
        JobPanel(hub, settings, s, can, busy, onLayers) { askStop = true }
        }
        @Composable fun Side() {
        Panel {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Temp("Nozzle", s.nozzle, s.nozzleTarget, Modifier.weight(1f), if (can) ({ heater = "nozzle" }) else null)
                Temp("Bed", s.bed, s.bedTarget, Modifier.weight(1f), if (can) ({ heater = "bed" }) else null)
                Temp("Chamber", s.chamber, null, Modifier.weight(1f), null)
            }
            if (s.fans.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth()) { s.fans.forEach { (n, v) -> Fact("$n fan", if (v == 0) "Off" else "$v%", Modifier.weight(1f)) } }
            }
            if (can) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.fans.isNotEmpty()) OutlinedButton({ fans = true }) { Text("Adjust fans") }
                if (!s.jobActive && ((s.nozzleTarget ?: 0.0) > 0 || (s.bedTarget ?: 0.0) > 0))
                    OutlinedButton({ hub.act("heat", "Heaters off") { hub.client.nozzle(0); hub.client.bed(0) } }, enabled = "heat" !in busy) { Text("Cool down") }
            }
            s.lightOn?.let { on ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ToggleRow("Light", null, on, can && "light" !in busy) { hub.act("light") { hub.client.light(it) } }
            }
        }
        if (trays.isNotEmpty()) Panel {
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Canvas", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold); TextButton(onSpools) { Text("Spools") } }
            trays.forEach { t ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Swatch(if (t.loaded) t.color else "", 32)
                    Column(Modifier.weight(1f)) {
                        Text("Slot ${t.slot}")
                        Text(if (t.loaded) t.name.ifBlank { t.type.ifBlank { "Unknown filament" } } else "Empty", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    }
                    Column(horizontalAlignment = Alignment.End) { if (t.active) Text("In use", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold); if (t.loaded) books.inSlot(t.slot)?.let { Text("${grams(it.left)} left", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) } }
                }
            }
        }
        }
        if (panes) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1.5f), verticalArrangement = Arrangement.spacedBy(12.dp)) { Main() }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { Side() }
        } else { Main(); Side() }
    }
    val s = st
    if (s != null) heater?.let { h -> HeaterDialog(h, if (h == "nozzle") s.nozzleTarget else s.bedTarget, s.jobActive, { heater = null }) { c ->
        heater = null
        hub.act("heat", if (c == 0) "Heater off" else "Target set to $c°") { if (h == "nozzle") hub.client.nozzle(c) else hub.client.bed(c) }
    } }
    if (s != null && fans) FanDialog(hub, s) { fans = false }
    if (askStop) AlertDialog({ askStop = false }, title = { Text("Stop this print?") }, text = { Text("A stopped print can't be continued.") },
        confirmButton = { Button({ askStop = false; hub.act("job", "Stopping the print") { hub.client.stop() } }, colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)) { Text("Stop print") } },
        dismissButton = { TextButton({ askStop = false }) { Text("Keep printing") } })
}

/** On its own so new frames redraw only the picture, not the whole screen. */
@Composable
private fun CameraCard(hub: Hub, settings: Settings, onFull: () -> Unit) {
    val cam by hub.camera.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(20.dp))) {
        CameraImage(cam, settings.flipCamera, Modifier.fillMaxSize())
        if (cam is Cam.Frame) Row(Modifier.align(Alignment.BottomEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalIconButton({ hub.savePhoto() }, Modifier.size(48.dp)) { Icon(painterResource(R.drawable.ic_photo), "Save photo") }
            FilledTonalIconButton(onFull, Modifier.size(48.dp)) { Icon(painterResource(R.drawable.ic_full), "Full screen") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchCard(hub: Hub, settings: Settings, s: PrinterStatus) {
    val w by hub.watch.state.collectAsStateWithLifecycle()
    if (!w.on || !s.jobActive) return
    if (w.alert) Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.errorContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val c = MaterialTheme.colorScheme.onErrorContainer
            Text("This print may have failed", color = c, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(if (w.pausedIt) "Lantern paused it. Check the camera picture." else "The camera shows what looks like loose plastic. Check the picture above.", color = c)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!w.pausedIt && s.phase == Phase.Active && !settings.locked) Button({ hub.watch.pause() }) { Text("Pause print") }
                OutlinedButton({ hub.watch.dismiss() }, colors = ButtonDefaults.outlinedButtonColors(contentColor = c)) { Text(if (w.pausedIt) "Not a problem, resume" else "Not a problem") }
            }
        }
    } else Text(when {
        w.muted -> "Not watching for the rest of this print"
        w.dark -> "Too dark to watch the print. Turn on the light."
        w.blind -> "Can't watch the print: no camera picture"
        w.last == null -> "Watching for failed prints"
        else -> "Watching for failed prints. Last check: " + (if (w.last!! >= Sensitivity.of(settings.watchLevel).score) "possible problem" else "looks fine") + " (${(w.last!! * 100).toInt()} of 100)"
    }, Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JobPanel(hub: Hub, settings: Settings, s: PrinterStatus, can: Boolean, busy: Set<String>, onLayers: () -> Unit, onStop: () -> Unit) = Panel {
    Row(verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text(s.stateLabel, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            if (s.fileName.isNotBlank()) Text(niceName(s.fileName), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (s.jobActive) Text("${s.progress}%", fontSize = 40.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
    }
    if (!s.jobActive) return@Panel
    LinearProgressIndicator({ s.progress / 100f }, Modifier.fillMaxWidth().height(8.dp), trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {})
    Row(Modifier.fillMaxWidth()) {
        Fact("Time left", timeLeft(s.remainingSec, s.progress) ?: "–", Modifier.weight(1f))
        Fact("Elapsed", s.elapsedSec?.let(::duration) ?: "–", Modifier.weight(1f))
        Fact("Layer", (s.layer?.toString() ?: "–") + (s.totalLayers?.let { " / $it" } ?: ""), Modifier.weight(1f))
    }
    s.remainingSec?.takeIf { it > 0 }?.let {
        Text("Done around ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(System.currentTimeMillis() + it * 1000L))}", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (can) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val idle = "job" !in busy
            if (s.phase == Phase.Paused) Button({ hub.act("job", "Resuming. The printer reheats first.") { hub.client.resume() } }, Modifier.weight(1f).height(48.dp), enabled = idle) { Text("Resume") }
            else FilledTonalButton({ hub.act("job", "Pausing the print") { hub.client.pause() } }, Modifier.weight(1f).height(48.dp), enabled = idle) { Text("Pause") }
            OutlinedButton(onStop, Modifier.weight(1f).height(48.dp), enabled = idle, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Stop") }
        }
        val chosen by hub.chosenSpeed.collectAsStateWithLifecycle()
        val speed = chosen ?: s.speedMode
        Text("Print speed", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("Silent", "Normal", "Sport", "Max").forEachIndexed { i, n ->
                SegmentedButton(speed == i, { hub.setSpeed(i) }, SegmentedButtonDefaults.itemShape(i, 4), enabled = "speed" !in busy, icon = {}) { Text(n, maxLines = 1) }
            }
        }
    }
    if (s.fileName.isNotBlank()) OutlinedButton(onLayers, Modifier.fillMaxWidth().height(48.dp)) { Text("Watch the layers in 3D") }
    if (settings.stats) StatsBlock(hub)
    AlertsPrompt(hub, settings)
}

@Composable
private fun HeaterDialog(which: String, target: Double?, printing: Boolean, onClose: () -> Unit, onSet: (Int) -> Unit) {
    val nozzle = which == "nozzle"
    // Mid-print, a cold or barely warm nozzle would ruin the job, so the low end is closed off.
    val range = if (nozzle) (if (printing) 170 else 0)..PrinterClient.MAX_NOZZLE else 0..PrinterClient.MAX_BED
    var text by rememberSaveable { mutableStateOf(target?.roundToInt()?.takeIf { it > 0 }?.toString() ?: "") }
    val value = text.toIntOrNull()
    AlertDialog(onClose, title = { Text(if (nozzle) "Nozzle temperature" else "Bed temperature") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(text, { t -> text = t.filter(Char::isDigit).take(3) }, label = { Text("Target in °C") }, supportingText = { Text("${range.first} to ${range.last}") }, singleLine = true,
                isError = value != null && value !in range, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (if (nozzle) listOf("PLA" to 220, "PETG" to 245, "ABS" to 260) else listOf("PLA" to 60, "PETG" to 75, "ABS" to 100)).forEach { (n, c) -> AssistChip({ text = "$c" }, { Text("$n $c") }) }
            }
            if (!printing) Text("The heater stays on until you turn it off or a print ends.", style = MaterialTheme.typography.bodyMedium)
        }
    }, confirmButton = { Button({ onSet(value!!) }, enabled = value != null && value in range) { Text("Set") } },
        dismissButton = { Row { if (!printing && (target ?: 0.0) > 0) TextButton({ onSet(0) }) { Text("Turn off") }; TextButton(onClose) { Text("Cancel") } } })
}

@Composable
private fun FanDialog(hub: Hub, s: PrinterStatus, onClose: () -> Unit) {
    AlertDialog(onClose, title = { Text("Fans") }, text = {
        Column {
            s.fans.forEach { (name, now) ->
                var v by remember(name) { mutableFloatStateOf(now.toFloat()) }
                Text("$name fan, ${v.roundToInt()}%")
                Slider(v, { v = it }, valueRange = 0f..100f, steps = 9, onValueChangeFinished = {
                    val key = when (name) { "Part" -> "fan"; "Aux" -> "aux_fan"; else -> "box_fan" }
                    hub.act("fan $name") { hub.client.fan(key, v.roundToInt()) }
                })
            }
            if (s.jobActive) Text("The print file can change the fans again at any layer.", style = MaterialTheme.typography.bodyMedium)
        }
    }, confirmButton = { TextButton(onClose) { Text("Done") } })
}

@Composable
fun ToggleRow(title: String, detail: String?, on: Boolean, enabled: Boolean = true, help: @Composable () -> Unit = {}, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Text(title); help() }
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, onChange, enabled = enabled)
    }
}

@Composable
fun Fact(label: String, value: String, modifier: Modifier = Modifier) = Column(modifier) {
    Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Temp(label: String, now: Double?, target: Double?, modifier: Modifier, onClick: (() -> Unit)?) {
    val m = if (onClick != null) modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClickLabel = "Change", onClick = onClick) else modifier
    Column(m.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(now?.let { "%.0f°".format(it) } ?: "–", fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
        if (target != null) Text(if (target > 0) "Target %.0f°".format(target) else "Off", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
fun Swatch(hex: String, size: Int) {
    val c = runCatching { Color(android.graphics.Color.parseColor(if (hex.startsWith("#")) hex.take(7) else "#" + hex.take(6))) }.getOrNull()
    Box(Modifier.size(size.dp).clip(CircleShape).background(c ?: Color.Transparent).border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape))
}

fun duration(sec: Int): String { val h = sec / 3600; val m = (sec % 3600) / 60; return if (h > 0) "${h}h ${m}m" else if (m > 0) "${m}m" else "${sec}s" }
fun bytes(b: Long): String = when { b >= 1L shl 30 -> "%.1f GB".format(b / 1073741824.0); b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0); else -> "${b / 1024} KB" }
