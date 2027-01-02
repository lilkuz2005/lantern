package app.lantern.printer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** A print file kept on the phone so its layers can be followed while it prints. [colors] and [grams] are in the order the file numbers its colors. */
class SentFile(val name: String, val size: Long, val colors: List<String>, val grams: List<Double>, val file: File)

/** The last few files sent to the printer, squeezed to about a fifth of their size. */
class Sent(private val dir: File, private val limit: Long = 300_000_000, private val most: Int = 12) {
    private val index = File(dir, "index.json")
    @Synchronized fun all(): List<SentFile> = runCatching { val a = JSONArray(index.readText()); (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
        SentFile(o.getString("name"), o.getLong("size"), o.getJSONArray("colors").let { c -> (0 until c.length()).map { c.getString(it) } }, o.getJSONArray("grams").let { c -> (0 until c.length()).map { c.getDouble(it) } }, File(dir, o.getString("file"))) }.filter { it.file.exists() } }.getOrDefault(emptyList())
    private fun write(l: List<SentFile>) = index.writeText(JSONArray(l.map { JSONObject().put("name", it.name).put("size", it.size).put("colors", JSONArray(it.colors)).put("grams", JSONArray(it.grams)).put("file", it.file.name) }).toString())
    /** [size] is the file's size on the printer when that's known. A different one means it was replaced by another file with the same name. */
    fun find(name: String, size: Long?) = all().find { Books.same(it.name, name) && (size == null || size <= 0 || size == it.size) }
    /** Newest first; the oldest make way. Returns null when there's no room for it. */
    fun keep(name: String, colors: List<String>, grams: List<Double>, from: File): SentFile? {
        dir.mkdirs(); if (dir.usableSpace < from.length()) return null
        val to = File(dir, "${System.nanoTime()}.gz"); try { GZIPOutputStream(to.outputStream().buffered(1 shl 16), 1 shl 16).use { o -> from.inputStream().use { it.copyTo(o, 1 shl 16) } } } catch (e: Throwable) { to.delete(); throw e }
        val new = SentFile(name, from.length(), colors, grams, to)
        synchronized(this) {
            var room = limit; val keep = (listOf(new) + all().filter { !Books.same(it.name, name) }).take(most).filterIndexed { i, s -> room -= s.file.length(); i == 0 || room >= 0 }
            write(keep); val names = keep.map { it.file.name }.toSet(); dir.listFiles { f -> f.name.endsWith(".gz") && f.name !in names }?.forEach { it.delete() }
        }
        return new
    }
    fun read(s: SentFile) = GZIPInputStream(s.file.inputStream(), 1 shl 16).use(Preview::read)
}

/** The live layer view. [ask] is a file that would have to be copied from the printer first, with its size. */
data class LayersState(val name: String = "", val busy: String? = null, val preview: Preview? = null, val colors: List<String> = emptyList(), val ask: Long? = null, val error: String? = null)
