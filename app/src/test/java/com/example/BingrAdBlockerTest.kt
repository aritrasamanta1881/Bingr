package com.example

import com.example.ui.BingrAdBlocker
import com.example.ui.NavigationDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BingrAdBlockerTest {

    @Test
    fun `blocks known ad and popunder domains including subdomains`() {
        val blocker = BingrAdBlocker()
        assertTrue(blocker.shouldBlockSubresource("https://cdn.popads.net/pop.js", isMainFrame = false))
        assertTrue(blocker.shouldBlockSubresource("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js", isMainFrame = false))
        assertTrue(blocker.shouldBlockSubresource("https://sub.adsterra.com/banner.js", isMainFrame = false))
        assertTrue(blocker.getBlockedCount() == 3)
    }

    @Test
    fun `never blocks video streams subtitles or bingr infrastructure`() {
        val blocker = BingrAdBlocker()
        assertFalse(blocker.shouldBlockSubresource("https://cdn123.example-video.net/master.m3u8", isMainFrame = false))
        assertFalse(blocker.shouldBlockSubresource("https://cdn123.example-video.net/seg-001.ts", isMainFrame = false))
        assertFalse(blocker.shouldBlockSubresource("https://cdn123.example-video.net/movie.mp4?token=abc", isMainFrame = false))
        assertFalse(blocker.shouldBlockSubresource("https://subs.example-video.net/en.vtt", isMainFrame = false))
        assertFalse(blocker.shouldBlockSubresource("https://subs.example-video.net/en.srt", isMainFrame = false))
        assertFalse(blocker.shouldBlockSubresource("https://bingr.st/assets/app.js", isMainFrame = false))
        assertFalse(blocker.shouldBlockSubresource("https://challenges.cloudflare.com/cdn-cgi/challenge-platform/h/b/scripts/jsd", isMainFrame = false))
        assertFalse(blocker.shouldBlockSubresource("https://image.tmdb.org/t/p/w342/poster.jpg", isMainFrame = false))
    }

    @Test
    fun `allows bingr and player domains while blocking redirects and forced intents`() {
        val blocker = BingrAdBlocker()
        blocker.updateAllowedBingrHosts(listOf("bingr.ac"))

        assertEquals(
            NavigationDecision.ALLOW,
            blocker.evaluateNavigation("https://bingr.st/watch/123", isMainFrame = true, hasUserGesture = true),
        )
        assertEquals(
            NavigationDecision.ALLOW,
            blocker.evaluateNavigation("https://m.bingr.st/movies", isMainFrame = true, hasUserGesture = true),
        )
        assertEquals(
            NavigationDecision.ALLOW,
            blocker.evaluateNavigation("https://bingr.ac/home", isMainFrame = true, hasUserGesture = true),
        )
        assertEquals(
            NavigationDecision.ALLOW,
            blocker.evaluateNavigation("https://vidsrc.to/embed/movie/123", isMainFrame = true, hasUserGesture = true),
        )
        assertEquals(
            NavigationDecision.BLOCK,
            blocker.evaluateNavigation("https://bingr.st.evil-ad.com/offer", isMainFrame = true, hasUserGesture = true),
        )
        assertEquals(
            NavigationDecision.BLOCK,
            blocker.evaluateNavigation("https://random-redirect.xyz/afu.php?zoneid=999", isMainFrame = true, hasUserGesture = true),
        )
        assertEquals(
            NavigationDecision.BLOCK,
            blocker.evaluateNavigation("intent://play.google.com/store/apps/details?id=com.spam#Intent;scheme=https;end", isMainFrame = true, hasUserGesture = true),
        )
        assertEquals(
            NavigationDecision.BLOCK,
            blocker.evaluateNavigation("market://details?id=com.spam", isMainFrame = true, hasUserGesture = true),
        )
        assertEquals(
            NavigationDecision.BLOCK,
            blocker.evaluateNavigation("https://popcash.net/world/go/123", isMainFrame = false, hasUserGesture = false),
        )
    }

    @Test
    fun `respects disabled toggle`() {
        val blocker = BingrAdBlocker(initialEnabled = false)
        assertFalse(blocker.shouldBlockSubresource("https://cdn.popads.net/pop.js", isMainFrame = false))
        assertEquals(
            NavigationDecision.ALLOW,
            blocker.evaluateNavigation("https://cdn.popads.net/landing", isMainFrame = true, hasUserGesture = true),
        )
    }

    @Test
    fun `parses hosts txt ignoring comments and blanks`() {
        val parsed = BingrAdBlocker.parseHostList(
            """
            # Comment line
            
            PopAds.net.
            adsterra.com # inline comment
            invalid host with spaces
            """.trimIndent(),
        )
        assertEquals(setOf("popads.net", "adsterra.com"), parsed)
    }
}
