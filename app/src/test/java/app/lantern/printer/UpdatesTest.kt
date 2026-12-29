package app.lantern.printer

import org.junit.Assert.*
import org.junit.Test

class UpdatesTest {
    private fun rel(tag: String, pre: Boolean = false, file: String = "Lantern.apk", body: String = "", site: String = "https://github.com/lilkuz2005/lantern") =
        """{"tag_name":"$tag","draft":false,"prerelease":$pre,"html_url":"$site/releases/tag/$tag","body":"$body","assets":[{"browser_download_url":"$site/releases/download/$tag/$file"}]}"""
    @Test fun comparesVersions() {
        for ((a, b) in listOf("0.7.0" to "0.6.1", "0.10.0" to "0.9.9", "v1.0" to "0.99.9", "0.7.0" to "0.7.0-test", "0.7.1" to "0.7")) { assertEquals("$a > $b", true, newer(a, b)); assertEquals(false, newer(b, a)) }
        assertEquals(false, newer("v0.7.0", "0.7.0")); assertNull(newer("watch-1", "0.7.0")); assertNull(newer("", "0.7.0"))
    }
    @Test fun picksTheNewestRealRelease() {
        val r = newestRelease("[${listOf(rel("watch-1", file = "watch-1.onnx"), rel("v0.9.0", pre = true), rel("v0.8.0-beta"), rel("v0.7.5", file = "notes.txt"), rel("v9.0.0", site = "https://example.com/x"), rel("v0.6.1"), rel("v0.7.0", body = "## New\\n\\n- **Watch** for failures"), rel("v0.6.0")).joinToString(",")}]")!!
        assertEquals("0.7.0", r.version); assertEquals("New\n• Watch for failures", r.notes); assertEquals("https://github.com/lilkuz2005/lantern/releases/download/v0.7.0/Lantern.apk", r.apk)
        assertEquals(r, Release.of(r.json())); assertNull(newestRelease("[]")); assertNull(Release.of("junk")); assertNull(Release.of(null))
    }
    @Test fun skippingHidesOnlyThatVersion() {
        val a = Release("0.8.0", "", "", ""); assertNull(UpdateState(a, "0.8.0").notice); assertNotNull(UpdateState(a.copy(version = "0.8.1"), "0.8.0").notice)
    }
}
