package com.nuvio.tv.ui.theme

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.VectorConverter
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
    fun homeScrollEasesInAndSlidesOut() {
        val spec = CinemaTokens.homeScroll.vectorize(Float.VectorConverter)
        val target = AnimationVector1D(0f)
        for (fps in listOf(30, 60)) {
            val frame = 1_000_000_000L / fps
            var value = AnimationVector1D(560f)
            var velocity = AnimationVector1D(0f)
            val steps = mutableListOf<Float>()
            // As bring-into-view does: each frame starts from what is left, at the carried velocity.
            while (value.value != 0f && steps.size < 1_000) {
                val next = spec.getValueFromNanos(frame, value, target, velocity)
                velocity = spec.getVelocityFromNanos(frame, value, target, velocity)
                steps += value.value - next.value
                value = next
            }
            assertTrue(steps.all { it >= 0f })
            assertTrue("starts from rest", steps[0] < steps[1])
            assertEquals(0.33f, steps.take(fps / 10).sum() / 560f, 0.02f)
            assertTrue("no step too long to follow", steps.max() * fps / 60 < 45f)
            assertTrue("took ${steps.size} frames at $fps", steps.size <= fps * 9 / 10)
        }
    }

    @Test
    fun pagesGlideInWithoutOvershoot() {
        val path = (0..60).map { NuvioGlideEasing.transform(it / 60f) }
        assertEquals(0f, path.first(), 0f)
        assertEquals(1f, path.last(), 0f)
        assertTrue(path.zipWithNext().all { (now, next) -> next >= now })
        assertTrue("most of the way by the middle", NuvioGlideEasing.transform(0.5f) > 0.75f)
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
