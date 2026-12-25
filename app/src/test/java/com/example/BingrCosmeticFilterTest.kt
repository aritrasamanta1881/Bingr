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
    }

    @Test
    fun `disable script disconnects observer cleanly`() {
        val script = BingrCosmeticFilter.getDisableScript()
        assertTrue(script.contains("__bingrCosmeticEnabled = false"))
        assertTrue(script.contains(".disconnect()"))
        assertFalse(script.contains("new MutationObserver"))
    }
}
