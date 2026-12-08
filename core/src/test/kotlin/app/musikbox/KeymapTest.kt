package app.musikbox

import app.musikbox.shortcuts.KeyCombo
import app.musikbox.shortcuts.Keymap
import app.musikbox.shortcuts.ShortcutAction
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shortcut rules both apps share; key codes here are made up (each app has its own). */
class KeymapTest {
    private val L = 76; private val F = 70; private val SPACE = 32; private val RIGHT = 39
    private val ctrlL = KeyCombo(L, ctrl = true)
    private val ctrlF = KeyCombo(F, ctrl = true)
    private val space = KeyCombo(SPACE)

    /** Like Android's: no Quit. */
    private val keymap = Keymap(
        mapOf(
            ShortcutAction.PlayPause to listOf(space),
            ShortcutAction.Next to listOf(KeyCombo(RIGHT, ctrl = true)),
            ShortcutAction.Search to listOf(ctrlF),
            ShortcutAction.SearchInPlaylist to listOf(ctrlL),
            ShortcutAction.Home to emptyList(),
        ),
    )

    @Test fun onlyTheAppsActionsInTheUsualOrder() {
        assertEquals(
            listOf(ShortcutAction.PlayPause, ShortcutAction.Next, ShortcutAction.Search, ShortcutAction.SearchInPlaylist, ShortcutAction.Home),
            keymap.actions,
        )
        // A setting for an action this app doesn't have is ignored.
        val b = keymap.bindings(mapOf(ShortcutAction.Quit.name to listOf(KeyCombo(81, ctrl = true))))
        assertFalse(ShortcutAction.Quit in b)
        assertEquals(ShortcutAction.SearchInPlaylist, keymap.find(b, ctrlL))
    }

    @Test fun editAddMoveRemoveAndReset() {
        var b = keymap.bindings(null)
        val ctrlShiftF = KeyCombo(F, ctrl = true, shift = true)
        b = keymap.assign(b, ShortcutAction.SearchInPlaylist, ctrlShiftF, replacing = ctrlL)
        assertEquals(listOf(ctrlShiftF), b[ShortcutAction.SearchInPlaylist])
        assertNull(keymap.find(b, ctrlL))
        b = keymap.assign(b, ShortcutAction.SearchInPlaylist, ctrlL)
        assertEquals(listOf(ctrlShiftF, ctrlL), b[ShortcutAction.SearchInPlaylist])
        // Taking Ctrl + F from Search moves it.
        b = keymap.assign(b, ShortcutAction.SearchInPlaylist, ctrlF)
        assertEquals(emptyList<KeyCombo>(), b[ShortcutAction.Search])
        b = keymap.remove(b, ShortcutAction.SearchInPlaylist, ctrlShiftF)
        assertEquals(listOf(ctrlL, ctrlF), b[ShortcutAction.SearchInPlaylist])
        // Stored by name, read back the same (also through JSON); all defaults again → nothing stored.
        val stored = keymap.toSettings(b)!!
        val serializer = MapSerializer(String.serializer(), ListSerializer(KeyCombo.serializer()))
        assertEquals(b, keymap.bindings(Json.decodeFromString(serializer, Json.encodeToString(serializer, stored))))
        assertNull(keymap.toSettings(keymap.bindings(null)))
    }

    @Test fun whileTypingOnlyCommandKeysOfTextSafeActions() {
        assertTrue(keymap.applies(ShortcutAction.SearchInPlaylist, ctrlL, typing = true))
        assertFalse(keymap.applies(ShortcutAction.SearchInPlaylist, KeyCombo(L), typing = true))
        assertFalse(keymap.applies(ShortcutAction.PlayPause, space, typing = true))
        assertFalse(keymap.applies(ShortcutAction.Next, KeyCombo(RIGHT, ctrl = true), typing = true))
        assertTrue(keymap.applies(ShortcutAction.PlayPause, space, typing = false))
    }

    @Test fun labels() {
        val names = mapOf(L to "L", RIGHT to "→")
        assertEquals("Ctrl + L", ctrlL.label { names.getValue(it) })
        assertEquals("Ctrl + Alt + Shift + Super + →", KeyCombo(RIGHT, ctrl = true, shift = true, alt = true, meta = true).label { names.getValue(it) })
    }
}
