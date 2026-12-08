package app.musikbox

import android.view.KeyEvent
import app.musikbox.shortcuts.KeyCombo
import app.musikbox.shortcuts.ShortcutAction
import app.musikbox.ui.AndroidKeys
import app.musikbox.ui.Shortcuts
import app.musikbox.ui.label
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android's keyboard shortcuts: the desktop's keys, in Android key codes, and their names. */
class KeyboardTest {
    @Test fun sameKeysAsTheDesktopWithoutQuit() {
        val b = Shortcuts.bindings(null)
        assertFalse(ShortcutAction.Quit in Shortcuts.actions)
        assertEquals(ShortcutAction.SearchInPlaylist, Shortcuts.find(b, KeyCombo(KeyEvent.KEYCODE_L, ctrl = true)))
        assertEquals(ShortcutAction.Search, Shortcuts.find(b, KeyCombo(KeyEvent.KEYCODE_F, ctrl = true)))
        assertEquals(ShortcutAction.PlayPause, Shortcuts.find(b, KeyCombo(KeyEvent.KEYCODE_SPACE)))
        assertEquals(ShortcutAction.Next, Shortcuts.find(b, KeyCombo(KeyEvent.KEYCODE_DPAD_RIGHT, ctrl = true)))
        assertEquals(ShortcutAction.Back, Shortcuts.find(b, KeyCombo(KeyEvent.KEYCODE_DPAD_LEFT, alt = true)))
    }

    @Test fun keyNames() {
        assertEquals("Ctrl + L", KeyCombo(KeyEvent.KEYCODE_L, ctrl = true).label)
        assertEquals("Alt + ←", KeyCombo(KeyEvent.KEYCODE_DPAD_LEFT, alt = true).label)
        assertEquals("Space", KeyCombo(KeyEvent.KEYCODE_SPACE).label)
        assertEquals("Ctrl + Shift + 7", KeyCombo(KeyEvent.KEYCODE_7, ctrl = true, shift = true).label)
        assertEquals("F12", AndroidKeys.name(KeyEvent.KEYCODE_F12))
        assertEquals("Num 3", AndroidKeys.name(KeyEvent.KEYCODE_NUMPAD_3))
        assertEquals("Z", AndroidKeys.name(KeyEvent.KEYCODE_Z))
    }

    @Test fun modifiersAloneAreNotShortcuts() {
        assertTrue(AndroidKeys.isModifier(KeyEvent.KEYCODE_CTRL_LEFT))
        assertTrue(AndroidKeys.isModifier(KeyEvent.KEYCODE_META_RIGHT))
        assertFalse(AndroidKeys.isModifier(KeyEvent.KEYCODE_L))
    }
}
