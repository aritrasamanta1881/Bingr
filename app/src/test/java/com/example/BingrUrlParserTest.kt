package com.example

import com.example.ui.BingrUrlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BingrUrlParserTest {

    @Test
    fun `parses DOMAINS array in exact priority order`() {
        val sampleHtml = """
            <html>
            <body>
              <a class="pill dc" href="https://discord.gg/ytxEStcQzQ">Discord</a>
              <a class="pill tg" href="https://t.me/BINGRONE">Telegram</a>
              <script>
              /* Official addresses, best first. Change this list only. */
              var DOMAINS = [
                { host: 'bingr.ac', label: 'Main' },
                { host: 'bingr.st', label: 'Mirror' },
                { host: 'bingr.one', label: 'Classic' }
              ];
              </script>
            </body>
            </html>
        """.trimIndent()

        val candidates = BingrUrlParser.parseCandidates(sampleHtml)
        assertEquals(3, candidates.size)
        assertEquals("https://bingr.ac", candidates[0].url)
        assertEquals("bingr.ac", candidates[0].host)
        assertEquals("Main", candidates[0].label)
        assertEquals("https://bingr.st", candidates[1].url)
        assertEquals("Mirror", candidates[1].label)
        assertEquals("https://bingr.one", candidates[2].url)
        assertEquals("Classic", candidates[2].label)
    }

    @Test
    fun `falls back to static item anchors when script array is absent`() {
        val sampleHtml = """
            <ul class="list">
              <li><a class="item main" href="https://bingr.live">Live</a></li>
              <li><a class="item" href="https://bingr.st">Mirror</a></li>
              <li><a class="pill" href="https://discord.gg/abc">Discord</a></li>
              <li><a class="item" href="https://bingr.fans">Directory</a></li>
            </ul>
        """.trimIndent()

        val candidates = BingrUrlParser.parseCandidates(sampleHtml)
        assertEquals(listOf("https://bingr.live", "https://bingr.st"), candidates.map { it.url })
    }

    @Test
    fun `rejects unsafe schemes and blocked hosts`() {
        assertNull(BingrUrlParser.normalizeEndpoint("javascript:alert(1)"))
        assertNull(BingrUrlParser.normalizeEndpoint("http://bingr.ac"))
        assertNull(BingrUrlParser.normalizeEndpoint("file:///etc/passwd"))
        assertNull(BingrUrlParser.normalizeEndpoint("https://discord.gg/ytxEStcQzQ"))
        assertNull(BingrUrlParser.normalizeEndpoint("https://bingr.fans/"))
    }

    @Test
    fun `classifies cloudflare challenge as live and origin errors as dead`() {
        assertTrue(BingrUrlParser.isLiveHttpResponse(200, null, null, false))
        assertTrue(BingrUrlParser.isLiveHttpResponse(301, null, null, false))
        assertTrue(BingrUrlParser.isLiveHttpResponse(403, "cloudflare", "challenge", true))
        assertTrue(BingrUrlParser.isLiveHttpResponse(503, "cloudflare", null, true))
        assertFalse(BingrUrlParser.isLiveHttpResponse(404, "cloudflare", null, true))
        assertFalse(BingrUrlParser.isLiveHttpResponse(522, "cloudflare", null, true))
        assertFalse(BingrUrlParser.isLiveHttpResponse(523, "cloudflare", null, true))
        assertFalse(BingrUrlParser.isLiveHttpResponse(500, "nginx", null, false))
    }
}
