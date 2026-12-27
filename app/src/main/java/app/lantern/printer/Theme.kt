package app.lantern.printer

import android.os.Build
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlin.math.*

/** Accent and background are chosen separately; every shade is derived from a hue at fixed lightness, so contrast holds for any color. */
data class Accent(val id: String, val name: String, val hue: Float, val chroma: Float)
data class Base(val id: String, val name: String, val hue: Float, val chroma: Float)

val ACCENTS = listOf(
    Accent("amber", "Amber", 75f, .15f), Accent("orange", "Orange", 50f, .16f), Accent("red", "Red", 25f, .16f), Accent("pink", "Pink", 355f, .16f),
    Accent("purple", "Purple", 305f, .15f), Accent("blue", "Blue", 255f, .14f), Accent("cyan", "Cyan", 210f, .13f), Accent("teal", "Teal", 180f, .13f),
    Accent("green", "Green", 148f, .17f), Accent("lime", "Lime", 122f, .18f), Accent("silver", "Silver", 250f, .01f),
)
val BASES = listOf(
    Base("slate", "Slate", 245f, .025f), Base("graphite", "Graphite", 250f, .002f), Base("coffee", "Coffee", 60f, .02f),
    Base("forest", "Forest", 155f, .025f), Base("plum", "Plum", 320f, .03f), Base("navy", "Navy", 268f, .05f),
)

/** OKLCH to sRGB (0xAARRGGBB). Colors a screen can't show are made less vivid until they fit. */
fun oklch(l: Float, c: Float, hue: Float): Int {
    fun rgb(c: Double): DoubleArray {
        val h = Math.toRadians(hue.toDouble()); val a = c * cos(h); val b = c * sin(h)
        val x = (l + 0.3963377774 * a + 0.2158037573 * b).pow(3); val y = (l - 0.1055613458 * a - 0.0638541728 * b).pow(3); val z = (l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        return doubleArrayOf(4.0767416621 * x - 3.3077115913 * y + 0.2309699292 * z, -1.2684380046 * x + 2.6097574011 * y - 0.3413193965 * z, -0.0041960863 * x - 0.7034186147 * y + 1.7076147010 * z)
    }
    var chroma = c.toDouble()
    var v = rgb(chroma)
    while (chroma > 0 && v.any { it < -0.0005 || it > 1.0005 }) { chroma = max(0.0, chroma - 0.004); v = rgb(chroma) }
    fun ch(x: Double): Int { val t = x.coerceIn(0.0, 1.0); return ((if (t <= 0.0031308) 12.92 * t else 1.055 * t.pow(1 / 2.4) - 0.055) * 255).roundToInt() }
    return (0xFF shl 24) or (ch(v[0]) shl 16) or (ch(v[1]) shl 8) or ch(v[2])
}

class Shades(val accentHue: Float, val accentChroma: Float, val baseHue: Float, val baseChroma: Float, val dark: Boolean, val black: Boolean) {
    private fun a(l: Float, k: Float = 1f) = oklch(l, accentChroma * k, accentHue)
    private fun b(l: Float, k: Float = 1f) = oklch(l, baseChroma * k, baseHue)
    val primary = if (dark) a(.83f) else a(.48f)
    val onPrimary = if (dark) a(.22f, .35f) else 0xFFFFFFFF.toInt()
    val primaryContainer = if (dark) a(.36f, .5f) else a(.91f, .45f)
    val onPrimaryContainer = if (dark) a(.92f, .4f) else a(.26f, .5f)
    val secondaryContainer = if (dark) b(.355f, 1.5f) else b(.90f, .9f)
    val onSecondaryContainer = if (dark) b(.92f, .8f) else b(.24f)
    val background = if (dark) (if (black) 0xFF000000.toInt() else b(.207f)) else b(.975f, .2f)
    val container = if (dark) b(if (black) .185f else .257f) else 0xFFFFFFFF.toInt()
    val containerHigh = if (dark) b(if (black) .225f else .295f) else b(.95f, .3f)
    val containerHighest = if (dark) b(if (black) .28f else .34f) else b(.92f, .5f)
    val onSurface = if (dark) b(.935f, .4f) else b(.24f)
    val onSurfaceVariant = if (dark) b(.765f, 1.1f) else b(.45f, 1.3f)
    val outline = if (dark) b(.60f, 1.3f) else b(.58f, 1.2f)
    val outlineVariant = if (dark) b(.355f, 1.3f) else b(.87f, .7f)

    fun scheme(): ColorScheme {
        val base = if (dark) darkColorScheme() else lightColorScheme()
        return base.copy(
            primary = Color(primary), onPrimary = Color(onPrimary), primaryContainer = Color(primaryContainer), onPrimaryContainer = Color(onPrimaryContainer),
            secondary = Color(primary), onSecondary = Color(onPrimary), secondaryContainer = Color(secondaryContainer), onSecondaryContainer = Color(onSecondaryContainer),
            tertiary = Color(primary), onTertiary = Color(onPrimary),
            background = Color(background), onBackground = Color(onSurface), surface = Color(background), onSurface = Color(onSurface),
            surfaceVariant = Color(containerHighest), onSurfaceVariant = Color(onSurfaceVariant), surfaceTint = Color(primary),
            surfaceContainerLowest = Color(background), surfaceContainerLow = Color(container), surfaceContainer = Color(container),
            surfaceContainerHigh = Color(containerHigh), surfaceContainerHighest = Color(containerHighest),
            inverseSurface = Color(onSurface), inverseOnSurface = Color(background), inversePrimary = Color(if (dark) oklch(.48f, accentChroma, accentHue) else oklch(.83f, accentChroma, accentHue)),
            outline = Color(outline), outlineVariant = Color(outlineVariant),
            error = Color(if (dark) 0xFFFFB4A9 else 0xFFB3261E), onError = Color(if (dark) 0xFF5C1008 else 0xFFFFFFFF),
            errorContainer = Color(if (dark) 0xFF5C1F1A else 0xFFFFDAD4), onErrorContainer = Color(if (dark) 0xFFFFDAD4 else 0xFF5C1008),
        )
    }
}

fun Settings.shades(dark: Boolean): Shades {
    val a = ACCENTS.find { it.id == accent }
    val b = BASES.find { it.id == base } ?: BASES[0]
    return Shades(a?.hue ?: customHue, a?.chroma ?: .15f, b.hue, b.chroma, dark, black)
}

val canUseWallpaper get() = Build.VERSION.SDK_INT >= 31

@Composable
fun lanternColors(s: Settings, dark: Boolean): ColorScheme {
    if (s.accent == "wallpaper" && canUseWallpaper) {
        val ctx = LocalContext.current
        val c = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        return if (dark && s.black) c.copy(background = Color.Black, surface = Color.Black) else c
    }
    return s.shades(dark).scheme()
}
