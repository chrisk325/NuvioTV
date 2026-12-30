package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import com.nuvio.tv.core.xray.SceneButton
import com.nuvio.tv.core.xray.SceneCastState
import com.nuvio.tv.core.xray.SceneDoubt
import com.nuvio.tv.core.xray.ScenePerson
import com.nuvio.tv.domain.model.MetaCastMember
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneCastSelectionTest {
    private val notThem = SceneButton("That's not them", JsonObject(emptyMap()))
    private val noneOfThem = SceneButton("None of them", JsonObject(emptyMap()))
    private val lori = MetaCastMember("Sarah Wayne Callies", "Lori Grimes")
    private val maggie = MetaCastMember("Lauren Cohan", "Maggie Greene")
    private val hershel = ScenePerson("scene:Hershel", MetaCastMember("Scott Wilson"), buttons = listOf(notThem))
    private val face = ScenePerson(
        key = "doubt:Lori",
        person = MetaCastMember("Sarah Wayne Callies?"),
        doubt = SceneDoubt("Could be", "face", listOf(lori, maggie)),
        buttons = listOf(noneOfThem)
    )
    private val state = SceneCastState(
        inScene = listOf(hershel, face),
        cast = listOf(ScenePerson("cast:1", hershel.person), ScenePerson("cast:2", maggie))
    )
    private val selection = SceneCastSelection()
    private val pressed = mutableListOf<SceneButton>()
    private val picked = mutableListOf<MetaCastMember>()

    private fun press(keyCode: Int, isRepeat: Boolean = false) =
        selection.onKey(
            keyCode, isRepeat, state, isRtl = false,
            onButton = { pressed += it },
            onPick = { _, person -> picked += person }
        )

    @Test
    fun `ok on a person of the scene still resumes, down still closes`() {
        assertFalse(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertFalse(press(KeyEvent.KEYCODE_DPAD_DOWN))
    }

    @Test
    fun `up leads to the button and down back`() {
        assertTrue(press(KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(selection.isOnButton(state))
        assertTrue(press(KeyEvent.KEYCODE_DPAD_DOWN))
        assertFalse(selection.isOnButton(state))
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertTrue(press(KeyEvent.KEYCODE_DPAD_UP))
        press(KeyEvent.KEYCODE_DPAD_CENTER, isRepeat = true)
        assertEquals(listOf(notThem), pressed)
    }

    @Test
    fun `a doubtful face opens whoever it could be`() {
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(face, selection.shown(state))
        assertEquals(0, selection.selectedRow(state))
        assertNull(selection.openedOption(state))
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(maggie, selection.openedOption(state))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertNull(selection.openedOption(state))
        assertEquals(listOf(maggie), picked)
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_UP) }
        assertTrue(selection.isOnButton(state))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf(noneOfThem), pressed)
    }

    @Test
    fun `the last card opens the whole cast`() {
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertTrue(selection.wholeCast)
        assertEquals("cast:1", selection.shown(state)?.key)
        assertFalse(press(KeyEvent.KEYCODE_DPAD_UP))
    }
}
