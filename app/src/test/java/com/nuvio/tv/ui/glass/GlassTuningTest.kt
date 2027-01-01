package com.nuvio.tv.ui.glass

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.nuvio.tv.data.local.GlassPreferenceStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassTuningTest {

    private val look = GlassLook(
        shape = RoundedCornerShape(20.dp),
        blur = GlassBlur(16.dp, GlassColors.Vibrant),
        tint = Color.Black.copy(alpha = 0.6f),
        bendDepth = 24.dp,
        bend = 56.dp,
        light = GlassLight,
        grain = 0.1f
    )

    @Test
    fun withoutAnythingSetAllGlassIsAsItWasDesigned() {
        assertSame(look, look.tuned(GlassTuning.Default))
    }

    @Test
    fun everySettingReachesTheGlass() {
        val tuned = look.tuned(
            GlassTuning(blur = 0.5f, bend = 2f, edge = 0.5f, colour = 2f, tint = 2f, light = 0.5f, grain = 2f)
        )
        assertEquals(8.dp, tuned.blur.radius)
        assertEquals(3f, tuned.blur.colors.saturation, 0.001f)
        assertEquals(112.dp, tuned.bend)
        assertEquals(12.dp, tuned.bendDepth)
        assertEquals(1f, tuned.tint.alpha, 0.01f)
        assertEquals(0.25f, tuned.light, 0.001f)
        assertEquals(0.2f, tuned.grain, 0.001f)
    }

    @Test
    fun whatIsSetComesBackAndNonsenseDoesNot() {
        val set = GlassTuning(enabled = false, quality = GlassQuality.FINE, blur = 1.4f, rainbow = 0.3f, grain = 0f)
        val stored = mutablePreferencesOf().also { GlassPreferenceStore.encode(it, set) }
        assertEquals(set, GlassPreferenceStore.decode(stored))
        assertEquals(GlassTuning.Default, GlassPreferenceStore.decode(mutablePreferencesOf()))
        val odd = GlassTuning(blur = Float.NaN, bend = -3f, rainbow = 9f, tint = Float.POSITIVE_INFINITY).sanitized()
        assertEquals(GlassTuning(bend = 0f, rainbow = 1f), odd)
    }

    @Test
    fun aWiderBlurIsMadeFromFewerPixels() {
        var before = 0
        for (sigma in 0..60) {
            val shrink = glassShrink(sigma.toFloat(), GlassQuality.BALANCED)
            assertTrue(shrink in maxOf(1, before)..6)
            // Never so few that the blur could be told from a finer one.
            if (shrink > 1) assertTrue(sigma / shrink.toFloat() >= 2.3f)
            before = shrink
        }
        assertEquals(1, glassShrink(0f, GlassQuality.BALANCED))
        assertTrue(glassShrink(28f, GlassQuality.LIGHT) < glassShrink(60f, GlassQuality.LIGHT))
        assertTrue(glassShrink(28f, GlassQuality.FINE) < glassShrink(28f, GlassQuality.BALANCED))
    }

    @Test
    fun plainColoursStayAsTheyAre() {
        assertArrayEquals(
            floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f),
            GlassColors.Plain.matrix(),
            0.0001f
        )
    }

    @Test
    fun aPaneAtTheEdgeTakesInNothingFromOutsideThePage() {
        val page = Size(1920f, 1080f)
        assertEquals(
            Rect(0f, 0f, 452f, 1080f),
            glassCaptureBounds(Offset.Zero, Size(400f, 1080f), 52f, page)
        )
        assertTrue(glassCaptureBounds(Offset(-500f, 0f), Size(400f, 100f), 20f, page).isEmpty)
    }

    @Test
    fun theBlurredPageBehindAMenuLooksTheSameInOneDrawAsInTwo() {
        for (blurred in listOf(0f, 0.3f, 0.8f, 1f)) for (dim in listOf(0f, 0.2f, 0.55f)) {
            val veil = pageVeil(blurred, dim)
            for (page in listOf(0f, 0.4f, 1f)) for (still in listOf(0f, 0.7f, 1f)) {
                val inTwo = (page * (1f - blurred) + still * blurred) * (1f - dim)
                val inOne = page * (1f - veil.alpha) + still * veil.light * veil.alpha
                assertEquals(inTwo, inOne, 0.0001f)
            }
        }
    }
}
