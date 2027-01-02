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

/** Shown on the Printer page while a print is waiting. */
@Composable
fun TimerCard(hub: Hub) {
    val t = hub.timer.collectAsStateWithLifecycle().value; val busy by hub.timing.collectAsStateWithLifecycle()
    if (t == null && !busy) return
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Print timer", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (t == null) Text("Starting your print now") else {
                Text("${niceName(t.name)} starts around ${clock(t.at)}" + (t.end?.let { " and should finish around ${clock(it)}." } ?: "."))
                Text("Keep this phone on and on your Wi-Fi, and leave the build plate empty.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton({ hub.cancelTimer() }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSecondaryContainer)) { Text("Turn off") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimerDialog(hub: Hub, settings: Settings, storage: String, file: PrintFile, slots: Map<Int, Tray>?, onClose: () -> Unit) {
    val busy by hub.busy.collectAsStateWithLifecycle(); val waiting by hub.timer.collectAsStateWithLifecycle(); val ctx = androidx.compose.ui.platform.LocalContext.current
    var finish by remember { mutableStateOf(false) }; var empty by remember { mutableStateOf(false) }; var allowed by remember { mutableStateOf(hub.timerAllowed) }; val alerts = rememberAlertsSetter(hub)
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { allowed = hub.timerAllowed; onPauseOrDispose {} }
    val soon = remember { java.time.LocalTime.now().plusMinutes(64).let { it.minusMinutes(it.minute % 5L) } } // about an hour from now
    val time = rememberTimePickerState(soon.hour, soon.minute, android.text.format.DateFormat.is24HourFormat(ctx))
    val plan = Plan.of(System.currentTimeMillis(), time.hour, time.minute, finish, file.printSec, settings.leveling)
    AlertDialog(onClose, title = { Text("Print timer") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (file.printSec != null) SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(!finish, { finish = false }, SegmentedButtonDefaults.itemShape(0, 2), icon = {}) { Text("Start at") }; SegmentedButton(finish, { finish = true }, SegmentedButtonDefaults.itemShape(1, 2), icon = {}) { Text("Finish at") }
            } else Text("Start at", fontWeight = FontWeight.Medium)
        // Only this part scrolls, so the choice above is always in view.
        Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!allowed) Notice("Android needs your OK before Lantern can wake up at an exact time.", "Allow alarms" to { runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:${ctx.packageName}"))) } })
            val c = MaterialTheme.colorScheme; val colors = TimePickerDefaults.colors(clockDialColor = c.surfaceContainerHighest, periodSelectorSelectedContainerColor = c.primaryContainer, periodSelectorSelectedContentColor = c.onPrimaryContainer)
            // The dial needs a tall screen; typing suits short and wide ones.
            if (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp >= 700) TimePicker(time, Modifier.align(Alignment.CenterHorizontally), colors, TimePickerLayoutType.Vertical) else TimeInput(time, Modifier.align(Alignment.CenterHorizontally), colors)
            if (plan.later && finish) Text("There isn't enough time before the next ${clock(plan.end!!).substringBefore(" tomorrow").substringBefore(" on ")}, so this is for the day after.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Starts around ${clock(plan.start)}" + (plan.end?.let { " and should finish around ${clock(it)}." } ?: "."), fontWeight = FontWeight.Medium)
            waiting?.let { Text("This replaces the timer for ${niceName(it.name)}.") }
            Row(Modifier.fillMaxWidth().clickable { empty = !empty }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { Checkbox(empty, null); Spacer(Modifier.width(12.dp)); Text("The build plate is empty and in place") }
            Text("Your phone starts the print, so keep it on, charged and on your Wi-Fi. Only set this for times when someone is home.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        }
    }, confirmButton = { Button({ if (!settings.alerts) alerts(true); hub.setTimer(storage, file, slots, plan, onClose) }, enabled = empty && allowed && "timer" !in busy) { Text("Set timer") } }, dismissButton = { TextButton(onClose) { Text("Cancel") } })
}
