package com.example

import com.example.ui.BingrCosmeticFilter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BingrCosmeticFilterTest {

    @Test
    fun `enable script includes required fake gate phrases and protections`() {
        val script = BingrCosmeticFilter.getEnableScript()

        // Fake CAPTCHA and fake 18+ age gate phrases
        assertTrue(script.contains("please go to captcha to access the site"))
        assertTrue(script.contains("one more step"))
        assertTrue(script.contains("verify you are human"))
        assertTrue(script.contains("confirm you are 18+"))
        assertTrue(script.contains("are you 18"))
        assertTrue(script.contains("i am over 18"))
        assertTrue(script.contains("continue to site"))

        // Scroll unlock & MutationObserver
        assertTrue(script.contains("document.body.style.overflow = 'auto'"))
        assertTrue(script.contains("MutationObserver"))
        assertTrue(script.contains("isHighFloatingModal"))

        // Official verification & player protections
        assertTrue(script.contains("challenges.cloudflare.com"))
        assertTrue(script.contains("google.com/recaptcha"))
        assertTrue(script.contains("cf-turnstile"))
        assertTrue(script.contains("g-recaptcha"))
        assertTrue(script.contains("video, audio"))
        assertTrue(script.contains("document.fullscreenElement"))
        assertTrue(script.contains("looksLikeRealBingrUi"))

        // Fake game / play-button interstitial phrases & broken-image overlay rule
        assertTrue(script.contains("start new game"))
        assertTrue(script.contains("play now"))
        assertTrue(script.contains("tap to play"))
        assertTrue(script.contains("claim reward"))
        assertTrue(script.contains("hasStandaloneContinueCta"))
        assertTrue(script.contains("img.complete && img.naturalWidth === 0"))
        assertTrue(script.contains("hasBlockedAdBrokenImage"))

        // Fake human verification overlays, backdrops, account protection & JS dialog overrides
        assertTrue(script.contains("confirm you're not a robot"))
        assertTrue(script.contains("enter the verification code"))
        assertTrue(script.contains("resend code"))
        assertTrue(script.contains("quick verification"))
        assertTrue(script.contains("removeAdjacentBackdrops"))
        assertTrue(script.contains("isRealBingrAccountPage"))
        assertTrue(script.contains("window.confirm = function"))
        assertTrue(script.contains("window.alert = function"))

        val guardScript = BingrCosmeticFilter.getDialogGuardScript()
        assertTrue(guardScript.contains("window.confirm = function"))
        assertTrue(guardScript.contains("window.alert = function"))
        assertTrue(guardScript.contains("confirm you're human"))
    }

    @Test
    fun `disable script disconnects observer and image error listener cleanly`() {
        val script = BingrCosmeticFilter.getDisableScript()
        assertTrue(script.contains("__bingrCosmeticEnabled = false"))
        assertTrue(script.contains(".disconnect()"))
        assertTrue(script.contains("removeEventListener('error'"))
        assertTrue(script.contains("window.confirm = window.__bingrOrigConfirm"))
        assertTrue(script.contains("window.alert = window.__bingrOrigAlert"))
        assertFalse(script.contains("new MutationObserver"))
    }
}
