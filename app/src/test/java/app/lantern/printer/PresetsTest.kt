package app.lantern.printer

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import org.json.JSONObject

class PresetsTest {
    private val assets = File("src/main/assets"); private val p = Presets(File(assets, "engine/profiles/Elegoo.json").readText(), File(assets, "engine/filaments.json").readText())
    @Test fun everyNozzleHasItsOwnChoices() {
        assertEquals(listOf("0.2", "0.4", "0.6", "0.8"), p.nozzles); assertEquals(21, p.qualities.size)
        for (z in p.nozzles) {
            val q = p.qualities(z); assertTrue(q.any { it.name == "Standard" }); assertEquals("$z has two alike", q.size, q.map { it.name }.distinct().size)
            val f = p.filaments(z); assertEquals("$z has two alike", f.size, f.map { it.name }.distinct().size)
            for (n in listOf("Elegoo PLA", "Generic PLA", "Generic PETG", "Generic TPU", "Generic ASA", "Bambu PLA Basic", "SUNLU PLA+")) assertTrue("$n for $z", f.any { it.name == n })
        }
        assertEquals(289, p.filaments("0.4").size); assertEquals("Elegoo", p.filaments[0].brand)
    }
    @Test fun settingsListKnowsEveryPreset() {
        val j = JSONObject(File(assets, "settings.json").readText())
        for (f in p.filaments) assertTrue(f.preset, j.getJSONObject("filament").has(f.preset)); for (q in p.qualities) assertTrue(q.preset, j.getJSONObject("process").has(q.preset))
        val hot = j.getJSONObject("filament").getJSONObject("Generic PETG @System"); assertEquals("255", hot.getString("nozzle_temperature"))
    }
    @Test fun findsAndFits() {
        assertEquals(listOf("SUNLU PETG"), p.filaments("0.4").search("sunlu petg").map { it.name }); assertTrue(p.filaments("0.4").search("polymaker").any { it.name == "PolyTerra PLA" }); assertTrue(p.filaments.search("zzz").isEmpty())
        assertEquals("Generic PLA @System", p.fit("Generic PLA @Elegoo Centauri", "0.2")); assertEquals("Generic PLA @Elegoo Centauri", p.fit("Generic PLA @System", "0.4")); assertEquals(Presets.PLA, p.fit("gone", "0.6"))
        assertEquals("0.6", nozzleOf("0.30mm Standard @Elegoo CC2 0.6 nozzle")); assertEquals("0.4", nozzleOf(""))
    }
    @Test fun sameMaterial() {
        assertEquals("PLA", Ink("Bambu PLA Aero @System", "").material); assertEquals(Ink("Elegoo PLA @ECC2", "").material, Ink("SUNLU PLA+ @System", "").material)
        assertNotEquals(Ink("Elegoo PLA @ECC2", "").material, Ink("Generic PETG @System", "").material); assertEquals("HIPS", Ink("Generic HIPS @System", "").material)
    }
}
