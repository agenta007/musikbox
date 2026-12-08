package app.musikbox.desktop.ui

import app.musikbox.shortcuts.KeyCombo
import app.musikbox.shortcuts.Keymap
import app.musikbox.shortcuts.ShortcutAction
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.awt.event.KeyEvent as Awt

/** AWT key codes (Compose's Key.nativeKeyCode on the desktop): their names, and which are only modifiers. */
object AwtKeys {
    fun name(code: Int): String = when (code) {
        Awt.VK_LEFT -> "←"
        Awt.VK_RIGHT -> "→"
        Awt.VK_UP -> "↑"
        Awt.VK_DOWN -> "↓"
        Awt.VK_SPACE -> "Space"
        else -> Awt.getKeyText(code)
    }

    /** Shift, Ctrl, Alt, Super and the like: held with a key, never a shortcut alone. */
    fun isModifier(code: Int) = code in setOf(
        Awt.VK_SHIFT, Awt.VK_CONTROL, Awt.VK_ALT, Awt.VK_ALT_GRAPH, Awt.VK_META, Awt.VK_WINDOWS,
        Awt.VK_CAPS_LOCK, Awt.VK_NUM_LOCK, Awt.VK_UNDEFINED,
    )
}

val KeyCombo.label: String get() = label(AwtKeys::name)

private fun ctrl(key: Int) = KeyCombo(key, ctrl = true)

/** The desktop's shortcuts in force, and the edits the Keyboard settings make to them. */
object Shortcuts : Keymap(
    mapOf(
        ShortcutAction.PlayPause to listOf(KeyCombo(Awt.VK_SPACE)),
        ShortcutAction.Next to listOf(ctrl(Awt.VK_RIGHT)),
        ShortcutAction.Previous to listOf(ctrl(Awt.VK_LEFT)),
        ShortcutAction.SeekForward to emptyList(),
        ShortcutAction.SeekBack to emptyList(),
        ShortcutAction.VolumeUp to listOf(ctrl(Awt.VK_UP)),
        ShortcutAction.VolumeDown to listOf(ctrl(Awt.VK_DOWN)),
        ShortcutAction.Shuffle to emptyList(),
        ShortcutAction.Repeat to emptyList(),
        ShortcutAction.StarSong to emptyList(),
        ShortcutAction.Search to listOf(ctrl(Awt.VK_F)),
        ShortcutAction.SearchInPlaylist to listOf(ctrl(Awt.VK_L)),
        ShortcutAction.NowPlaying to emptyList(),
        ShortcutAction.Home to emptyList(),
        ShortcutAction.Back to listOf(KeyCombo(Awt.VK_LEFT, alt = true)),
        ShortcutAction.Quit to listOf(ctrl(Awt.VK_Q)),
    ),
) {
    /** True while Settings waits for a new shortcut to be pressed: keys go there, not to actions. */
    @Volatile var recording = false

    private val _searchInPlaylist = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Ctrl + L: the open playlist puts the cursor in its search field. */
    val searchInPlaylist: SharedFlow<Unit> = _searchInPlaylist
    fun requestSearchInPlaylist() = _searchInPlaylist.tryEmit(Unit)
}
