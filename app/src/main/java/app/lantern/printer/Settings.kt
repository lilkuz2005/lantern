package app.lantern.printer

import android.content.SharedPreferences

data class Settings(
    val mode: String = "system", // system, light, dark
    val black: Boolean = false,
    val accent: String = "amber", // an ACCENTS id, "custom" or "wallpaper"
    val customHue: Float = 200f,
    val base: String = "slate",
    val alerts: Boolean = false,
    val keepOn: Boolean = false,
    val showCamera: Boolean = true,
    val flipCamera: Boolean = false,
    val locked: Boolean = false,
    val leveling: Boolean = true,
    val timelapse: Boolean = false,
    val quality: String = "", // last slicing choices
    val filament: String = "",
    val explain: Boolean = true, // plain-language help
    val viewModel: String = "", // colors on the plate while slicing; blank picks one
    val viewSupport: String = "",
    val viewBrim: String = "",
    val watch: Boolean = false, // look for failed prints with the camera
    val watchPause: Boolean = false,
    val watchLevel: String = "medium",
    val updates: Boolean = true, // ask GitHub about newer versions
    val stats: Boolean = true, // speed and flow while printing
) {
    fun save(p: SharedPreferences) = p.edit()
        .putString("mode", mode).putBoolean("black", black).putString("accent", accent).putFloat("customHue", customHue).putString("base", base)
        .putBoolean("alerts", alerts).putBoolean("keepOn", keepOn).putBoolean("showCamera", showCamera).putBoolean("flipCamera", flipCamera)
        .putBoolean("locked", locked).putBoolean("leveling", leveling).putBoolean("timelapse", timelapse).putString("quality", quality).putString("filament", filament).putBoolean("explain", explain).putString("viewModel", viewModel).putString("viewSupport", viewSupport).putString("viewBrim", viewBrim).putBoolean("watch", watch).putBoolean("watchPause", watchPause).putString("watchLevel", watchLevel).putBoolean("updates", updates).putBoolean("stats", stats).apply()

    companion object {
        fun load(p: SharedPreferences): Settings {
            val d = Settings()
            return Settings(p.getString("mode", d.mode)!!, p.getBoolean("black", d.black), p.getString("accent", d.accent)!!, p.getFloat("customHue", d.customHue), p.getString("base", d.base)!!,
                p.getBoolean("alerts", d.alerts), p.getBoolean("keepOn", d.keepOn), p.getBoolean("showCamera", d.showCamera), p.getBoolean("flipCamera", d.flipCamera),
                p.getBoolean("locked", d.locked), p.getBoolean("leveling", d.leveling), p.getBoolean("timelapse", d.timelapse), p.getString("quality", d.quality)!!, p.getString("filament", d.filament)!!, p.getBoolean("explain", d.explain), p.getString("viewModel", "")!!, p.getString("viewSupport", "")!!, p.getString("viewBrim", "")!!, p.getBoolean("watch", d.watch), p.getBoolean("watchPause", d.watchPause), p.getString("watchLevel", d.watchLevel)!!, p.getBoolean("updates", d.updates), p.getBoolean("stats", d.stats))
        }
    }
}
