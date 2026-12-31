package app.lantern.printer

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) = Panel {
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    content()
}

@Composable
private fun ColorDot(name: String, fill: Brush, ring: Color, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).selectable(selected, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = name }
        .then(if (selected) Modifier.border(3.dp, ring, CircleShape) else Modifier), contentAlignment = Alignment.Center) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(fill).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp).clip(CircleShape).background(Color(0x99000000)).padding(2.dp), tint = Color.White)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(hub: Hub, s: Settings, onEdit: () -> Unit) {
    val config by hub.config.collectAsStateWithLifecycle()
    val info by hub.client.info.collectAsStateWithLifecycle()
    val log by hub.log.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val dark = when (s.mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    val wallpaper = s.accent == "wallpaper"
    var showLog by rememberSaveable { mutableStateOf(false) }
    val setAlerts = rememberAlertsSetter(hub)
    val ring = MaterialTheme.colorScheme.onSurface
    var words by rememberSaveable { mutableStateOf(false) }
    var shortcuts by remember { mutableStateOf(false) }
    if (words) { WordsScreen { words = false }; return }
    if (shortcuts) ShortcutsDialog { shortcuts = false }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section("Colors") {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("system" to "Match device", "light" to "Light", "dark" to "Dark").forEachIndexed { i, (id, n) ->
                    SegmentedButton(s.mode == id, { hub.update { it.copy(mode = id) } }, SegmentedButtonDefaults.itemShape(i, 3), icon = {}) { Text(n, maxLines = 1) }
                }
            }
            if (dark) ToggleRow("Pure black background", "Saves power on OLED screens", s.black) { v -> hub.update { it.copy(black = v) } }
            Text("Accent")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ACCENTS.forEach { a -> ColorDot(a.name, Brush.linearGradient(List(2) { Color(oklch(if (dark) .80f else .60f, a.chroma, a.hue)) }), ring, s.accent == a.id) { hub.update { it.copy(accent = a.id) } } }
                ColorDot("Custom color", Brush.sweepGradient((0..12).map { Color(oklch(.75f, .15f, it * 30f)) }), ring, s.accent == "custom") { hub.update { it.copy(accent = "custom") } }
            }
            if (s.accent == "custom") {
                var hue by remember { mutableFloatStateOf(s.customHue) }
                val rainbow = remember { Brush.horizontalGradient((0..24).map { Color(oklch(.75f, .15f, it * 15f)) }) }
                Slider(hue, { v -> hue = v; hub.update { it.copy(customHue = v) } }, Modifier.semantics { contentDescription = "Custom color" }, valueRange = 0f..360f,
                    track = { Box(Modifier.fillMaxWidth().height(16.dp).clip(CircleShape).background(rainbow)) })
            }
            if (canUseWallpaper) ToggleRow("Use my wallpaper colors", null, wallpaper) { v -> hub.update { it.copy(accent = if (v) "wallpaper" else "amber") } }
            if (!wallpaper) {
                Text("Background")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BASES.forEach { b -> FilterChip(s.base == b.id, { hub.update { it.copy(base = b.id) } }, { Text(b.name) }, leadingIcon = {
                        Box(Modifier.size(18.dp).clip(CircleShape).background(Color(if (dark) oklch(.34f, b.chroma * 1.4f, b.hue) else oklch(.86f, b.chroma, b.hue))).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
                    }) }
                }
            }
        }
        Section("Alerts") {
            ToggleRow("Tell me when a print ends", "Also when it pauses or needs attention, with a picture from the camera. Shows progress in your notifications while printing and uses some battery.", s.alerts, onChange = setAlerts)
        }
        Section("Camera") {
            ToggleRow("Show on the Printer page", null, s.showCamera) { v -> hub.update { it.copy(showCamera = v) } }
            ToggleRow("Turn picture upside down", null, s.flipCamera) { v -> hub.update { it.copy(flipCamera = v) } }
        }
        Section("Watch for failed prints") {
            val w by hub.watch.state.collectAsStateWithLifecycle(); val on = s.watch && s.alerts; val muted = MaterialTheme.colorScheme.onSurfaceVariant
            ToggleRow("Look for spaghetti (test)", "While you print, your phone checks the printer's camera every few seconds and alerts you if it sees a tangle of loose plastic. Pictures stay on your phone.", on) { v ->
                if (v) { setAlerts(true); hub.update { it.copy(watch = true) }; hub.watch.get() } else { hub.watch.cancel(); hub.update { it.copy(watch = false) } }
            }
            if (on) {
                val g = w.getting
                if (g != null) {
                    Text("Downloading the detector, ${(g * 100).toInt()}% of ${WatchModel.SIZE / 1_000_000} MB"); LinearProgressIndicator({ g }, Modifier.fillMaxWidth(), drawStopIndicator = {}); TextButton({ hub.watch.cancel() }, contentPadding = PaddingValues(0.dp)) { Text("Cancel") }
                } else if (!w.ready) {
                    Text(w.error ?: "The detector is a one-time download of ${WatchModel.SIZE / 1_000_000} MB."); Button({ hub.watch.get() }) { Text("Download") }
                } else {
                    w.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    ToggleRow("Pause the print too", "Leave this off until you trust it. A wrong guess would stop a good print.", s.watchPause) { v -> hub.update { it.copy(watchPause = v) } }
                    Text("Sensitivity")
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        Sensitivity.entries.forEachIndexed { i, x -> SegmentedButton(s.watchLevel == x.id, { hub.update { it.copy(watchLevel = x.id) } }, SegmentedButtonDefaults.itemShape(i, 3), icon = {}) { Text(x.label, maxLines = 1) } }
                    }
                    Text("High catches more but gives more false alarms. Low waits until it's surer.", color = muted, style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton({ hub.watch.checkNow() }, enabled = !w.checking) { Text(if (w.checking) "Checking" else "Check the camera now") }
                    Text("It looks for tangles, so it won't notice a single string or a blob on the nozzle. It can also miss failures, especially with black filament. Keep the printer's light on and your phone on the same Wi-Fi.", color = muted, style = MaterialTheme.typography.bodyMedium)
                }
            } else if (hub.watch.removable) TextButton({ hub.watch.remove() }, contentPadding = PaddingValues(0.dp)) { Text("Delete the ${WatchModel.SIZE / 1_000_000} MB detector") }
            Text("Uses the failure detector from Obico, the makers of The Spaghetti Detective.", color = muted, style = MaterialTheme.typography.bodyMedium)
        }
        Section("Learning") {
            ToggleRow("Explain settings", "Plain-language help with pictures while you set up a print. Turn it off if you already know 3D printing.", s.explain) { v -> hub.update { it.copy(explain = v) } }
            if (s.explain) OutlinedButton({ words = true }) { Text("3D printing words") }
        }
        Section("App") {
            ToggleRow("Lock controls", "Only look, don't touch. Hides pause, stop, heating, printing and deleting.", s.locked) { v -> hub.update { it.copy(locked = v) } }
            ToggleRow("Live print stats", "Speed, flow and height while printing", s.stats) { v -> hub.update { it.copy(stats = v) } }
            ToggleRow("Keep screen on", "While Lantern is open", s.keepOn) { v -> hub.update { it.copy(keepOn = v) } }
            OutlinedButton({ shortcuts = true }) { Text("Keyboard, mouse and touch") }
        }
        Section("Printer") {
            Row(Modifier.fillMaxWidth()) {
                Fact("Address", config?.host ?: "–", Modifier.weight(1f))
                Fact("Firmware", info?.firmware?.ifBlank { "–" } ?: "–", Modifier.weight(1f))
            }
            OutlinedButton(onEdit) { Text("Connection settings") }
        }
        Section("Help") {
            Text("If something doesn't work, copy this report into the chat. Your access code and serial number are removed from it, but file names stay in.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Lantern report", hub.report())); hub.say("Report copied") }) { Text("Copy report") }
                OutlinedButton({ ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, hub.report()), "Share report")) }) { Text("Share") }
            }
            TextButton({ showLog = !showLog }, contentPadding = PaddingValues(0.dp)) { Text(if (showLog) "Hide log" else "Show log") }
            if (showLog) log.takeLast(60).asReversed().forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
        }
        Section("Updates") {
            val u by hub.updates.state.collectAsStateWithLifecycle(); val r = u.found
            Text(if (r != null) "You have Lantern ${BuildConfig.VERSION_NAME}. Version ${r.version} is out." else "You have Lantern ${BuildConfig.VERSION_NAME}.")
            if (r != null) UpdateButtons(hub, r)
            ToggleRow("Tell me about new versions", "Asks GitHub when you open Lantern. Nothing about you or your printer is sent.", s.updates) { v -> hub.update { it.copy(updates = v) }; if (v) hub.updates.opened() }
            OutlinedButton({ hub.updates.check(true) }, enabled = !u.checking) { Text(if (u.checking) "Checking" else "Check now") }
            u.result?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
        }
    }
    }
}

/** Turns alerts on or off, asking for the notification permission when it is needed. */
@Composable
private fun rememberAlertsSetter(hub: Hub): (Boolean) -> Unit {
    val ctx = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) hub.update { it.copy(alerts = true) } else hub.say("Allow notifications for Lantern in your phone's settings first.")
    }
    return { on ->
        if (on && Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        else hub.update { it.copy(alerts = on) }
    }
}

@Composable
fun AlertsPrompt(hub: Hub, s: Settings) {
    val set = rememberAlertsSetter(hub)
    if (!s.alerts) TextButton({ set(true) }, contentPadding = PaddingValues(0.dp)) { Text("Tell me when it's done") }
}
