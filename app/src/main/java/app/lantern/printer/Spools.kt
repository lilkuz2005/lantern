package app.lantern.printer

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** A roll of filament. [left] and [full] are grams of plastic, without the empty roll. [slot] is the Canvas slot it's in, 0 for a printer without a Canvas, or null while it's on the shelf. */
data class Spool(val id: Int, val name: String, val color: String, val full: Double, val left: Double, val price: Double?, val slot: Int?) {
    fun cost(grams: Double) = price?.takeIf { full > 0 }?.let { it * grams / full }
}
/** What one color of a print took, and from which roll. The cost is kept, so a later price change doesn't rewrite old prints. */
data class Use(val spool: Int?, val grams: Double, val cost: Double?)
/** What one print used. [open] means Lantern couldn't work out part of it and the user has to fill it in. */
data class Bill(val id: String, val name: String, val uses: List<Use>, val open: Boolean) {
    val grams get() = uses.sumOf { it.grams }
    val cost get() = uses.mapNotNull { it.cost }.takeIf { it.isNotEmpty() }?.sum()
}
/** What was known when a print began: grams for each color of the file, and the slot each one was set to. */
data class Begun(val name: String, val grams: List<Double>, val slots: Map<Int, Int>)

/** Rolls and what came off them. [seen] is null until the printer's history has been read once, so prints from before the first roll was added are never counted. */
data class Books(val spools: List<Spool> = emptyList(), val bills: List<Bill> = emptyList(), val seen: Set<String>? = null, val begun: List<Begun> = emptyList()) {
    fun inSlot(slot: Int?) = slot?.let { s -> spools.find { it.slot == s } }
    /** Takes [u] off the rolls, or puts it back when [back] is set. A roll can't hold less than nothing. */
    private fun take(u: List<Use>, back: Boolean) = copy(spools = spools.map { s -> val g = u.filter { it.spool == s.id }.sumOf { it.grams }; if (g == 0.0) s else s.copy(left = (s.left + if (back) g else -g).coerceIn(0.0, maxOf(s.full, s.left))) })
    fun put(s: Spool): Books {
        val n = if (s.id > 0) s else s.copy(id = (spools.maxOfOrNull { it.id } ?: 0) + 1)
        val rest = spools.filter { it.id != n.id }.map { if (n.slot != null && it.slot == n.slot) it.copy(slot = null) else it }
        return copy(spools = (rest + n).sortedWith(compareBy({ it.slot ?: 99 }, { it.id })))
    }
    fun drop(id: Int) = copy(spools = spools.filter { it.id != id }, bills = bills.map { b -> b.copy(uses = b.uses.map { if (it.spool == id) it.copy(spool = null) else it }) })
    /** Replaces what a print used, and moves the grams between rolls to match. */
    fun rewrite(b: Bill): Books { val old = bills.find { it.id == b.id } ?: return this; return take(old.uses, true).take(b.uses, false).copy(bills = bills.map { if (it.id == b.id) b else it }) }

    /**
     * Counts prints that ended since the last look. [part] says how far a stopped print got, when that was seen. [lastSlot] is the slot that was feeding.
     * Returns the new books; the same ones when there's nothing new.
     */
    fun settle(history: List<PastPrint>, files: List<PrintFile>, part: Map<String, Float> = emptyMap(), lastSlot: Int? = null): Books {
        val done = history.filter { it.result in 1..3 }
        if (spools.isEmpty()) return this
        if (seen == null) return copy(seen = done.map { it.id }.toSet())
        val fresh = done.filter { it.id !in seen }.sortedBy { it.begin }; if (fresh.isEmpty()) return this
        var b = this
        for (p in fresh) {
            val file = files.find { same(it.name, p.name) }; val begun = b.begun.find { same(it.name, p.name) }; val newest = p === fresh.last()
            val how = if (p.result == 1) 1.0 else (part[p.name]?.toDouble() ?: file?.printSec?.let { s -> p.seconds?.let { it.toDouble() / s } } ?: 1.0).coerceIn(0.0, 1.0)
            // Without the slicer's split, several colors can only be told apart by the user.
            val each = begun?.grams?.takeIf { it.isNotEmpty() } ?: file?.grams?.takeIf { file.colors.map { it.tool }.distinct().size <= 1 }?.let(::listOf)
            val uses = each?.mapIndexedNotNull { tool, g -> if (g <= 0) null else {
                val from = b.inSlot(begun?.slots?.get(tool) ?: if (each.count { it > 0 } == 1 && newest) lastSlot ?: 0 else null); val used = g * how
                Use(from?.id, used, from?.cost(used)) } } ?: listOfNotNull(file?.grams?.let { Use(null, it * how, null) })
            b = b.take(uses, false).copy(bills = (listOf(Bill(p.id, p.name, uses, uses.isEmpty() || uses.any { it.spool == null })) + b.bills).take(200))
        }
        return b.copy(seen = (fresh.map { it.id } + seen).take(1000).toSet())
    }

    fun save(p: SharedPreferences) = p.edit().putString("books", json().toString()).apply()
    fun json(): JSONObject = JSONObject()
        .put("spools", JSONArray(spools.map { JSONObject().put("id", it.id).put("name", it.name).put("color", it.color).put("full", it.full).put("left", it.left).putOpt("price", it.price).putOpt("slot", it.slot) }))
        .put("bills", JSONArray(bills.map { b -> JSONObject().put("id", b.id).put("name", b.name).put("open", b.open).put("uses", JSONArray(b.uses.map { JSONObject().putOpt("spool", it.spool).put("grams", it.grams).putOpt("cost", it.cost) })) }))
        .putOpt("seen", seen?.let { JSONArray(it.toList()) })
        .put("begun", JSONArray(begun.map { b -> JSONObject().put("name", b.name).put("grams", JSONArray(b.grams)).put("slots", JSONObject(b.slots.mapKeys { it.key.toString() })) }))

    companion object {
        fun same(a: String, b: String) = a.substringAfterLast('/').removeSuffix(".gcode") == b.substringAfterLast('/').removeSuffix(".gcode")
        fun load(p: SharedPreferences) = read(p.getString("books", null))
        fun read(s: String?): Books = runCatching {
            val j = JSONObject(s ?: return Books())
            fun JSONArray.all() = (0 until length()).map { getJSONObject(it) }
            fun JSONObject.num(k: String) = if (has(k)) getDouble(k) else null
            fun JSONObject.whole(k: String) = if (has(k)) getInt(k) else null
            Books(j.getJSONArray("spools").all().map { Spool(it.getInt("id"), it.getString("name"), it.getString("color"), it.getDouble("full"), it.getDouble("left"), it.num("price"), it.whole("slot")) },
                j.getJSONArray("bills").all().map { b -> Bill(b.getString("id"), b.getString("name"), b.getJSONArray("uses").all().map { Use(it.whole("spool"), it.getDouble("grams"), it.num("cost")) }, b.getBoolean("open")) },
                j.optJSONArray("seen")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() },
                j.getJSONArray("begun").all().map { b -> Begun(b.getString("name"), b.getJSONArray("grams").let { a -> (0 until a.length()).map { a.getDouble(it) } }, b.getJSONObject("slots").let { o -> o.keys().asSequence().associate { it.toInt() to o.getInt(it) } }) })
        }.getOrDefault(Books())
    }
}
fun money(v: Double): String = java.text.NumberFormat.getCurrencyInstance().format(v)
fun grams(v: Double) = if (v < 10) "%.1f g".format(v) else "%.0f g".format(v)
