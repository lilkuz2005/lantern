package app.lantern.printer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat

class MainActivity : ComponentActivity() {
    private val hub get() = (application as LanternApplication).hub
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) take(intent)
        setContent { LanternApp(hub) }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); take(intent) }
    private fun take(i: Intent?) {
        val uri = when (i?.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_VIEW -> i.data
            else -> null
        } ?: return
        // Only files another app hands over; never a path into this app's own storage.
        if (uri.scheme == "content") hub.offer(uri)
    }
    override fun dispatchKeyEvent(e: KeyEvent) = hub.keys.before(e) || super.dispatchKeyEvent(e)
    // Reached only when nothing on screen used the key, so typing in a text box never triggers a shortcut.
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (code == KeyEvent.KEYCODE_ESCAPE && e.repeatCount == 0 && onBackPressedDispatcher.hasEnabledCallbacks()) { onBackPressedDispatcher.onBackPressed(); return true }
        return hub.keys.after(e) || super.onKeyDown(code, e)
    }
    /** Android's own shortcut list, opened with the Meta key and /. */
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        SHORTCUTS.forEach { (g, l) -> data += KeyboardShortcutGroup(g, l.map { KeyboardShortcutInfo(it.what, it.code, it.meta) }) }
    }
    override fun onStart() { super.onStart(); hub.start() }
    override fun onStop() { super.onStop(); hub.stop() }
}
