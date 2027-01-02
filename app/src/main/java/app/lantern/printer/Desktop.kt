package app.lantern.printer

import android.app.Activity
import android.content.res.Configuration
import android.view.KeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** How much room the window has. [rail] puts the menu down the side; [panes] puts two things next to each other. */
data class Room(val rail: Boolean, val panes: Boolean) {
    companion object {
        /** In dp. A phone held sideways gets both; a tablet held upright gets the side menu but keeps the plate above its settings. */
        fun of(width: Int, height: Int) = Room(rail = width >= 600, panes = width >= 840 || (width >= 640 && width > height))
    }
}
@Composable fun room(): Room { val c = LocalConfiguration.current; return Room.of(c.screenWidthDp, c.screenHeightDp) }
@Composable fun hasKeyboard() = LocalConfiguration.current.keyboard == Configuration.KEYBOARD_QWERTY

/**
 * Keyboard shortcuts. The newest screen is asked first. Text boxes and open dialogs get their keys before this does, so typing never sets anything off.
 * [first] handlers are the exception: they run before anything on screen, for keys that would otherwise move the focus.
 */
class Keys {
    private val late = ArrayList<(KeyEvent) -> Boolean>(); private val early = ArrayList<(KeyEvent) -> Boolean>()
    fun add(first: Boolean, f: (KeyEvent) -> Boolean): () -> Unit { val l = if (first) early else late; l.add(f); return { l.remove(f) } }
    fun before(e: KeyEvent) = e.action == KeyEvent.ACTION_DOWN && early.asReversed().toList().any { it(e) }
    fun after(e: KeyEvent) = late.asReversed().toList().any { it(e) }
}

@Composable
fun OnKeys(hub: Hub, first: Boolean = false, on: Boolean = true, f: (KeyEvent) -> Boolean) {
    val now by rememberUpdatedState(f)
    DisposableEffect(on, first) { val drop = if (on) hub.keys.add(first) { now(it) } else null; onDispose { drop?.invoke() } }
}
/** True for the plain key: no Ctrl, Alt or Meta held, and not a repeat from holding it down. */
fun KeyEvent.plain(code: Int) = keyCode == code && !isCtrlPressed && !isAltPressed && !isMetaPressed && repeatCount == 0
fun KeyEvent.ctrl(code: Int) = keyCode == code && isCtrlPressed && !isAltPressed && !isMetaPressed && repeatCount == 0

class Shortcut(val keys: String, val what: String, val code: Int, val meta: Int = 0)
val SHORTCUTS: List<Pair<String, List<Shortcut>>> = listOf(
    "Anywhere" to listOf(
        Shortcut("Ctrl + O", "Open a model or print file", KeyEvent.KEYCODE_O, KeyEvent.META_CTRL_ON),
        Shortcut("Ctrl + 1 to 4", "Printer, Files, History, Settings", KeyEvent.KEYCODE_1, KeyEvent.META_CTRL_ON),
        Shortcut("Esc", "Go back", KeyEvent.KEYCODE_ESCAPE),
        Shortcut("F1", "Show these shortcuts", KeyEvent.KEYCODE_F1)),
    "Files" to listOf(
        Shortcut("Ctrl + F", "Search files", KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON),
        Shortcut("Ctrl + A", "Select all files", KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON),
        Shortcut("Delete", "Delete the selected files", KeyEvent.KEYCODE_FORWARD_DEL),
        Shortcut("F5", "Refresh the list", KeyEvent.KEYCODE_F5)),
    "Setting up a print" to listOf(
        Shortcut("Ctrl + D", "Add a copy of the picked model", KeyEvent.KEYCODE_D, KeyEvent.META_CTRL_ON),
        Shortcut("Delete", "Remove the picked model", KeyEvent.KEYCODE_FORWARD_DEL),
        Shortcut("S", "Change size", KeyEvent.KEYCODE_S),
        Shortcut("R", "Spin a quarter turn", KeyEvent.KEYCODE_R),
        Shortcut("M", "Mirror", KeyEvent.KEYCODE_M),
        Shortcut("A", "Auto orient", KeyEvent.KEYCODE_A),
        Shortcut("L", "Lay on a side", KeyEvent.KEYCODE_L),
        Shortcut("G", "Move by hand. Arrow keys move 1 mm, or 10 with Shift.", KeyEvent.KEYCODE_G),
        Shortcut("Ctrl + Enter", "Slice", KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)),
    "Looking at the plate" to listOf(
        Shortcut("0", "Reset the view", KeyEvent.KEYCODE_0),
        Shortcut("7", "Look from the top", KeyEvent.KEYCODE_7),
        Shortcut("1", "Look from the front", KeyEvent.KEYCODE_1),
        Shortcut("+ and −", "Zoom in and out", KeyEvent.KEYCODE_EQUALS)),
    "After slicing" to listOf(
        Shortcut("Up and Down", "Move one layer. Hold Shift for ten.", KeyEvent.KEYCODE_DPAD_UP),
        Shortcut("Ctrl + S", "Save a copy", KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON)),
)

@Composable
fun ShortcutsDialog(onClose: () -> Unit) = AlertDialog(onClose, title = { Text("Keyboard, mouse and touch") }, text = {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        @Composable fun Line(a: String, b: String) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) { Text(a, Modifier.width(112.dp), fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface); Text(b, Modifier.weight(1f)) }
        @Composable fun Head(t: String) = Text(t, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        Head("Mouse on the plate"); Line("Left drag", "Turn the view"); Line("Right drag", "Move the view. Shift + left drag works too."); Line("Wheel", "Zoom"); Line("Right click", "Menu for a model"); Line("Move by hand", "Left drag on a model moves it")
        Head("Touch on the plate"); Line("One finger", "Turn the view"); Line("Two fingers", "Zoom and move"); Line("Long press", "Menu for a model")
        SHORTCUTS.forEach { (g, l) -> Head(g); l.forEach { Line(it.keys, it.what) } }
    }
}, confirmButton = { TextButton(onClose) { Text("Close") } })

/** Lets a file be dragged in from another window, such as the Files app. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.dropFiles(hub: Hub, ready: () -> Boolean, onOver: (Boolean) -> Unit): Modifier {
    val activity = LocalContext.current as? Activity; val can by rememberUpdatedState(ready); val over by rememberUpdatedState(onOver)
    val target = remember(activity) { object : DragAndDropTarget {
        override fun onEntered(event: DragAndDropEvent) = over(true)
        override fun onExited(event: DragAndDropEvent) = over(false)
        override fun onEnded(event: DragAndDropEvent) = over(false)
        override fun onDrop(event: DragAndDropEvent): Boolean {
            over(false); val e = event.toAndroidDragEvent(); val clip = e.clipData ?: return false
            val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.filter { it.scheme == "content" }
            if (uris.isEmpty()) return false
            if (!can()) { hub.say("Finish what's open first, then drop the file again."); return true }
            activity?.requestDragAndDropPermissions(e) // stays valid while the app is open, which the copy needs
            hub.offer(uris[0]); if (uris.size > 1) hub.say("Opening the first file. Drop the others one at a time.")
            return true
        }
    } }
    return dragAndDropTarget({ e -> e.toAndroidDragEvent().clipDescription?.let { d -> (0 until d.mimeTypeCount).any { !d.getMimeType(it).startsWith("text/plain") } } == true }, target)
}
