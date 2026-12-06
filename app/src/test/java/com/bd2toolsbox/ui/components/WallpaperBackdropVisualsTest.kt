package com.bd2toolsbox.ui.components

import com.bd2toolsbox.ui.screens.WallpaperClarityRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperBackdropVisualsTest {
    @Test
    fun clarityRangeIncludesZeroAndOneHundredPercent() {
        assertEquals(0f, WallpaperClarityRange.start, 0f)
        assertEquals(1f, WallpaperClarityRange.endInclusive, 0f)
    }

    @Test
    fun fullClarityHasNoBlurOrScrim() {
        val visuals = computeWallpaperVisuals(0f)

        assertEquals(0f, visuals.blurDp, 0f)
        assertEquals(0f, visuals.scrimAlpha, 0f)
    }

    @Test
    fun zeroClarityHasMaximumBlurAndScrim() {
        val visuals = computeWallpaperVisuals(1f)

        assertEquals(26f, visuals.blurDp, 0f)
        assertEquals(0.86f, visuals.scrimAlpha, 0f)
    }

    @Test
    fun halfClarityHasBalancedBlurAndScrim() {
        val visuals = computeWallpaperVisuals(0.5f)

        assertEquals(13f, visuals.blurDp, 0f)
        assertEquals(0.43f, visuals.scrimAlpha, 0.000001f)
    }

    @Test
    fun blurAndScrimIncreaseMonotonicallyAsClarityDecreases() {
        val visuals = listOf(0f, 0.25f, 0.5f, 0.75f, 1f).map(::computeWallpaperVisuals)

        visuals.zipWithNext().forEach { (previous, next) ->
            assertTrue("Blur must increase as clarity decreases", next.blurDp > previous.blurDp)
            assertTrue("Scrim must increase as clarity decreases", next.scrimAlpha > previous.scrimAlpha)
        }
    }

    @Test
    fun negativeScrimClampsToFullClarity() {
        assertEquals(computeWallpaperVisuals(0f), computeWallpaperVisuals(-0.5f))
    }

    @Test
    fun scrimAboveOneClampsToZeroClarity() {
        assertEquals(computeWallpaperVisuals(1f), computeWallpaperVisuals(1.5f))
    }
}
