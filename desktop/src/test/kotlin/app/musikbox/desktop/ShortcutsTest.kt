package app.musikbox.desktop

import app.musikbox.desktop.ui.AwtKeys
import app.musikbox.desktop.ui.label
import app.musikbox.shortcuts.KeyCombo
import app.musikbox.shortcuts.ShortcutAction
import app.musikbox.desktop.ui.Shortcuts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.event.KeyEvent

class ShortcutsTest {
    private val ctrlL = KeyCombo(KeyEvent.VK_L, ctrl = true)
    private val ctrlF = KeyCombo(KeyEvent.VK_F, ctrl = true)
    private val space = KeyCombo(KeyEvent.VK_SPACE)

    @Test fun defaultsIncludeCtrlLForPlaylistSearch() {
        val b = Shortcuts.bindings(null)
        assertEquals(ShortcutAction.SearchInPlaylist, Shortcuts.find(b, ctrlL))
        assertEquals(ShortcutAction.PlayPause, Shortcuts.find(b, space))
        assertEquals("Ctrl + L", ctrlL.label)
        assertEquals("Alt + ←", KeyCombo(KeyEvent.VK_LEFT, alt = true).label)
    }

    @Test fun editAddMoveRemoveAndReset() {
        var b = Shortcuts.bindings(null)
        // Edit: Ctrl + L becomes Ctrl + Shift + F.
        val ctrlShiftF = KeyCombo(KeyEvent.VK_F, ctrl = true, shift = true)
        b = Shortcuts.assign(b, ShortcutAction.SearchInPlaylist, ctrlShiftF, replacing = ctrlL)
        assertEquals(listOf(ctrlShiftF), b[ShortcutAction.SearchInPlaylist])
        assertNull(Shortcuts.find(b, ctrlL))
        // Add a second key.
        b = Shortcuts.assign(b, ShortcutAction.SearchInPlaylist, ctrlL)
        assertEquals(listOf(ctrlShiftF, ctrlL), b[ShortcutAction.SearchInPlaylist])
        // Taking Ctrl + F from Search moves it.
        b = Shortcuts.assign(b, ShortcutAction.SearchInPlaylist, ctrlF)
        assertEquals(ShortcutAction.SearchInPlaylist, Shortcuts.find(b, ctrlF))
        assertEquals(emptyList<KeyCombo>(), b[ShortcutAction.Search])
        // Remove.
        b = Shortcuts.remove(b, ShortcutAction.SearchInPlaylist, ctrlShiftF)
        assertEquals(listOf(ctrlL, ctrlF), b[ShortcutAction.SearchInPlaylist])
        // Stored by name, read back the same; all defaults again → nothing stored.
        val stored = Shortcuts.toSettings(b)!!
        assertEquals(b, Shortcuts.bindings(stored))
        assertNull(Shortcuts.toSettings(Shortcuts.bindings(null)))
    }

    @Test fun anActionAddedLaterGetsItsDefaults() {
        val stored = mapOf(ShortcutAction.PlayPause.name to listOf(KeyCombo(KeyEvent.VK_P)))
        val b = Shortcuts.bindings(stored)
        assertEquals(listOf(KeyCombo(KeyEvent.VK_P)), b[ShortcutAction.PlayPause])
        assertEquals(Shortcuts.defaults[ShortcutAction.SearchInPlaylist], b[ShortcutAction.SearchInPlaylist])
    }

    @Test fun whileTypingOnlyCommandKeysOfTextSafeActions() {
        assertTrue(Shortcuts.applies(ShortcutAction.SearchInPlaylist, ctrlL, typing = true))
        assertFalse(Shortcuts.applies(ShortcutAction.SearchInPlaylist, KeyCombo(KeyEvent.VK_L), typing = true))
        assertFalse(Shortcuts.applies(ShortcutAction.PlayPause, space, typing = true))
        assertFalse(Shortcuts.applies(ShortcutAction.Next, KeyCombo(KeyEvent.VK_RIGHT, ctrl = true), typing = true))
        assertTrue(Shortcuts.applies(ShortcutAction.PlayPause, space, typing = false))
    }

    @Test fun modifiersAloneAreNotShortcuts() {
        assertTrue(AwtKeys.isModifier(KeyEvent.VK_CONTROL))
        assertTrue(AwtKeys.isModifier(KeyEvent.VK_SHIFT))
        assertFalse(AwtKeys.isModifier(KeyEvent.VK_L))
    }
}
