package com.example

import com.example.ui.FullscreenGestureMath
import com.example.ui.FullscreenGestureType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BingrFullscreenGesturesTest {

    @Test
    fun edgeExclusionZone_ignoresTopAndBottomEdges() {
        val height = 1000f
        val edge = 80f

        assertTrue(FullscreenGestureMath.isInsideEdgeExclusionZone(20f, height, edge))
        assertTrue(FullscreenGestureMath.isInsideEdgeExclusionZone(950f, height, edge))
        assertFalse(FullscreenGestureMath.isInsideEdgeExclusionZone(200f, height, edge))
        assertFalse(FullscreenGestureMath.isInsideEdgeExclusionZone(500f, height, edge))
    }

    @Test
    fun resolveSide_mapsLeftToBrightnessAndRightToVolume() {
        assertEquals(FullscreenGestureType.BRIGHTNESS, FullscreenGestureMath.resolveSide(100f, 1000f))
        assertEquals(FullscreenGestureType.BRIGHTNESS, FullscreenGestureMath.resolveSide(499f, 1000f))
        assertEquals(FullscreenGestureType.VOLUME, FullscreenGestureMath.resolveSide(500f, 1000f))
        assertEquals(FullscreenGestureType.VOLUME, FullscreenGestureMath.resolveSide(900f, 1000f))
    }

    @Test
    fun swipeClassification_ignoresTinyMovementsAndHorizontalScrubbing() {
        val slop = 24f

        // Small jitter (tap)
        assertFalse(FullscreenGestureMath.isVerticalSwipe(4f, 10f, slop))
        assertFalse(FullscreenGestureMath.isHorizontalOrNonVerticalDrag(4f, 10f, slop))

        // Horizontal seek/scrub
        assertFalse(FullscreenGestureMath.isVerticalSwipe(80f, 20f, slop))
        assertTrue(FullscreenGestureMath.isHorizontalOrNonVerticalDrag(80f, 20f, slop))

        // Diagonal drag not clearly vertical
        assertFalse(FullscreenGestureMath.isVerticalSwipe(40f, 45f, slop))
        assertTrue(FullscreenGestureMath.isHorizontalOrNonVerticalDrag(40f, 45f, slop))

        // Clear vertical swipe
        assertTrue(FullscreenGestureMath.isVerticalSwipe(12f, 60f, slop))
        assertFalse(FullscreenGestureMath.isHorizontalOrNonVerticalDrag(12f, 60f, slop))
    }

    @Test
    fun brightnessAndVolume_clampProperly() {
        val lowBrightness = FullscreenGestureMath.computeAdjustedFraction(
            startFraction = 0.2f,
            deltaYUp = -900f,
            containerHeight = 1000f,
            minFraction = FullscreenGestureMath.MIN_BRIGHTNESS,
        )
        assertEquals(0.01f, lowBrightness, 0.0001f)
        assertEquals(1, FullscreenGestureMath.computeBrightnessPercent(lowBrightness))

        val highBrightness = FullscreenGestureMath.computeAdjustedFraction(
            startFraction = 0.8f,
            deltaYUp = 900f,
            containerHeight = 1000f,
            minFraction = FullscreenGestureMath.MIN_BRIGHTNESS,
        )
        assertEquals(1.0f, highBrightness, 0.0001f)
        assertEquals(100, FullscreenGestureMath.computeBrightnessPercent(highBrightness))

        assertEquals(0, FullscreenGestureMath.computeVolumeIndex(-0.5f, 15))
        assertEquals(9, FullscreenGestureMath.computeVolumeIndex(0.6f, 15))
        assertEquals(15, FullscreenGestureMath.computeVolumeIndex(1.4f, 15))
        assertEquals(60, FullscreenGestureMath.computeVolumePercent(9, 15))
        assertEquals(0, FullscreenGestureMath.computeVolumePercent(0, 15))
    }
}
