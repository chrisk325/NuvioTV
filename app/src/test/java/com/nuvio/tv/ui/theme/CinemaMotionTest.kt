package com.nuvio.tv.ui.theme

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaMotionTest {
    @Test
    fun renderingBudgetCoversMidrangeTvWithoutDowngradingLargerHeaps() {
        assertTrue(CinemaDevice.usesLightweightRendering(false, 192, 2393))
        assertTrue(CinemaDevice.usesLightweightRendering(true, 256, 4096))
        assertTrue(!CinemaDevice.usesLightweightRendering(false, 256, 3072))
        assertTrue(!CinemaDevice.usesLightweightRendering(false, 192, 4096))
    }

    private fun checkSpring(spec: SpringSpec<Float>, damping: Float, stiffness: Float) {
        assertEquals(stiffness, spec.stiffness, 0.001f)
        assertEquals(damping, 2f * spec.dampingRatio * sqrt(stiffness), 0.001f)
    }

    @Test
    fun titleAndNeighboursUseDirectionalSprings() {
        checkSpring(CinemaTokens.cardOpen, 30f, 150f)
        checkSpring(CinemaTokens.cardClose, 21f, 150f)
        checkSpring(CinemaTokens.stage, 30f, 150f)
        assertTrue(CinemaTokens.cardOpen.dampingRatio > 1f)
        assertTrue(CinemaTokens.cardClose.dampingRatio < 1f)
    }

    @Test
    fun navigationSpringsKeepTheirOwnDamping() {
        checkSpring(CinemaTokens.sidebar, 25f, 185f)
        assertEquals(180, CinemaTokens.sidebarIn.durationMillis)
        assertEquals(250, CinemaTokens.sidebarOut.durationMillis)
        // The profile panel closes with the same eased tween as the menus.
        assertTrue(CinemaTokens.profileClose === CinemaTokens.menuClose)
        checkSpring(CinemaTokens.searchKeyboard, 22f, 150f)
        checkSpring(CinemaTokens.productScroll, 30f, 150f)
    }

    @Test
    fun focusAndPressUseIndependentCurves() {
        assertEquals(85, CinemaTokens.cardFocus(true).durationMillis)
        assertEquals(230, CinemaTokens.cardFocus(false).durationMillis)
        assertTrue(CinemaTokens.cardFocus(true).easing.transform(0.5f) < 0.5f)
        assertTrue(CinemaTokens.cardFocus(false).easing.transform(0.5f) > 0.5f)
        assertEquals(80, CinemaTokens.cardPress(true).durationMillis)
        assertEquals(80, CinemaTokens.cardPress(false).durationMillis)
    }

    @Test
    fun choiceCheckmarkAppearsOnlyAtTheEndOfExpansion() {
        checkSpring(CinemaTokens.choiceExpand, 25f, 185f)
        checkSpring(CinemaTokens.choicePress, 50f, 300f)
        checkSpring(CinemaTokens.choiceRelease, 20f, 150f)
        assertEquals(0f, CinemaTokens.choiceCheckAlpha(0.7f), 0.001f)
        assertEquals(0.5f, CinemaTokens.choiceCheckAlpha(0.85f), 0.001f)
        assertEquals(1f, CinemaTokens.choiceCheckAlpha(1.1f), 0.001f)
    }

    @Test
    fun playerAndLibraryFadesAreLinear() {
        fun checkFade(spec: TweenSpec<Float>, duration: Int) {
            assertEquals(duration, spec.durationMillis)
            assertEquals(0, spec.delay)
            assertEquals(0.25f, spec.easing.transform(0.25f), 0.001f)
        }
        checkFade(CinemaTokens.playerFade, 300)
        checkFade(CinemaTokens.skipFade, 400)
        checkFade(CinemaTokens.libraryFade, 150)
    }

    @Test
    fun pillsAndMenuRowsUseDirectionalTimings() {
        assertEquals(100, CinemaTokens.buttonFocus(true).durationMillis)
        assertEquals(200, CinemaTokens.buttonFocus(false).durationMillis)
        assertEquals(75, CinemaTokens.menuFocus(true).durationMillis)
        assertEquals(150, CinemaTokens.menuFocus(false).durationMillis)
        assertEquals(280, CinemaTokens.heroDot.durationMillis)
        assertEquals(220, CinemaTokens.menuOpen.durationMillis)
        assertEquals(200, CinemaTokens.menuClose.durationMillis)
    }

    @Test
    fun verticalHomeScrollMatchesReferenceTravel() {
        val scroll = CinemaTokens.homeScroll
        for (fps in listOf(30, 60)) {
            val step = scroll.easing.transform(1000f / fps / scroll.durationMillis)
            var remaining = 1f
            repeat(fps / 10) { remaining *= 1f - step }
            assertEquals(0.5f, remaining, 0.005f)
        }
        assertEquals(0.83f, scroll.easing.transform(0.25f), 0.01f)
    }

    @Test
    fun aShelfMovesOnlyAsFarAsTheSafeMargin() {
        fun delta(x: Float) = CinemaTokens.rowScrollDistance(x, 130f, 960f, 40f)
        assertEquals(-20f, delta(20f), 0f)
        assertEquals(0f, delta(40f), 0f)
        assertEquals(0f, delta(790f), 0f)
        assertEquals(20f, delta(810f), 0f)
    }
}
