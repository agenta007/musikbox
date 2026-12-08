package app.musikbox.ui

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import app.musikbox.AppContainer
import app.musikbox.shortcuts.KeyCombo
import app.musikbox.shortcuts.Keymap
import app.musikbox.shortcuts.ShortcutAction
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Android key codes (KeyEvent.KEYCODE_*): their names, and which are only modifiers. */
object AndroidKeys {
    fun name(code: Int): String = when (code) {
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> ('A' + (code - KeyEvent.KEYCODE_A)).toString()
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> ('0' + (code - KeyEvent.KEYCODE_0)).toString()
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "F${code - KeyEvent.KEYCODE_F1 + 1}"
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> "Num ${code - KeyEvent.KEYCODE_NUMPAD_0}"
        KeyEvent.KEYCODE_DPAD_LEFT -> "←"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "→"
        KeyEvent.KEYCODE_DPAD_UP -> "↑"
        KeyEvent.KEYCODE_DPAD_DOWN -> "↓"
        KeyEvent.KEYCODE_SPACE -> "Space"
        KeyEvent.KEYCODE_ENTER -> "Enter"
        KeyEvent.KEYCODE_TAB -> "Tab"
        KeyEvent.KEYCODE_DEL -> "Backspace"
        KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
        KeyEvent.KEYCODE_ESCAPE -> "Esc"
        KeyEvent.KEYCODE_INSERT -> "Insert"
        KeyEvent.KEYCODE_MOVE_HOME -> "Home"
        KeyEvent.KEYCODE_MOVE_END -> "End"
        KeyEvent.KEYCODE_PAGE_UP -> "Page Up"
        KeyEvent.KEYCODE_PAGE_DOWN -> "Page Down"
        KeyEvent.KEYCODE_COMMA -> ","
        KeyEvent.KEYCODE_PERIOD -> "."
        KeyEvent.KEYCODE_MINUS -> "-"
        KeyEvent.KEYCODE_EQUALS -> "="
        KeyEvent.KEYCODE_PLUS -> "+"
        KeyEvent.KEYCODE_LEFT_BRACKET -> "["
        KeyEvent.KEYCODE_RIGHT_BRACKET -> "]"
        KeyEvent.KEYCODE_SEMICOLON -> ";"
        KeyEvent.KEYCODE_APOSTROPHE -> "'"
        KeyEvent.KEYCODE_SLASH -> "/"
        KeyEvent.KEYCODE_BACKSLASH -> "\\"
        KeyEvent.KEYCODE_GRAVE -> "`"
        else -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").split('_')
            .joinToString(" ") { w -> w.lowercase().replaceFirstChar(Char::uppercase) }
    }

    /** Shift, Ctrl, Alt, Meta and the like: held with a key, never a shortcut alone. */
    fun isModifier(code: Int) = code in setOf(
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT, KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT,
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT, KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT,
        KeyEvent.KEYCODE_SYM, KeyEvent.KEYCODE_FUNCTION, KeyEvent.KEYCODE_CAPS_LOCK, KeyEvent.KEYCODE_NUM_LOCK,
        KeyEvent.KEYCODE_SCROLL_LOCK, KeyEvent.KEYCODE_UNKNOWN,
    )
}

val KeyCombo.label: String get() = label(AndroidKeys::name)

private fun ctrl(key: Int) = KeyCombo(key, ctrl = true)

/**
 * Shortcuts for a keyboard plugged in or paired: the same actions and keys as on the desktop
 * (there is nothing to quit on Android). Media keys aren't here: Android sends those to the
 * player's media session.
 */
object Shortcuts : Keymap(
    mapOf(
        ShortcutAction.PlayPause to listOf(KeyCombo(KeyEvent.KEYCODE_SPACE)),
        ShortcutAction.Next to listOf(ctrl(KeyEvent.KEYCODE_DPAD_RIGHT)),
        ShortcutAction.Previous to listOf(ctrl(KeyEvent.KEYCODE_DPAD_LEFT)),
        ShortcutAction.SeekForward to emptyList(),
        ShortcutAction.SeekBack to emptyList(),
        ShortcutAction.VolumeUp to listOf(ctrl(KeyEvent.KEYCODE_DPAD_UP)),
        ShortcutAction.VolumeDown to listOf(ctrl(KeyEvent.KEYCODE_DPAD_DOWN)),
        ShortcutAction.Shuffle to emptyList(),
        ShortcutAction.Repeat to emptyList(),
        ShortcutAction.StarSong to emptyList(),
        ShortcutAction.Search to listOf(ctrl(KeyEvent.KEYCODE_F)),
        ShortcutAction.SearchInPlaylist to listOf(ctrl(KeyEvent.KEYCODE_L)),
        ShortcutAction.NowPlaying to emptyList(),
        ShortcutAction.Home to emptyList(),
        ShortcutAction.Back to listOf(KeyCombo(KeyEvent.KEYCODE_DPAD_LEFT, alt = true)),
    ),
) {
    /** True while Settings waits for a new shortcut to be pressed: keys go there, not to actions. */
    @Volatile var recording = false

    /** A playlist is on screen (only it has a search of its own). */
    @Volatile var onPlaylist = false

    private val _screen = MutableSharedFlow<ShortcutAction>(extraBufferCapacity = 4)
    /** Actions the screens carry out: going somewhere, the playlist's search, starring with a message. */
    val screen: SharedFlow<ShortcutAction> = _screen

    private val _searchInPlaylist = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Ctrl + L: the open playlist shows its search field with the cursor in it. */
    val searchInPlaylist: SharedFlow<Unit> = _searchInPlaylist
    fun requestSearchInPlaylist() = _searchInPlaylist.tryEmit(Unit)

    /** Keys whose press ran an action: their release is kept from the screen too. */
    private val swallowed = mutableSetOf<Int>()

    /**
     * Called for every key the activity gets, before the screen sees it. True: it was a
     * shortcut and has been handled. Keys stay with the screen while a text field has the
     * cursor (unless the action allows Ctrl, Alt or Super there) and before signing in.
     */
    fun handle(event: KeyEvent, container: AppContainer, context: Context): Boolean {
        if (recording) return false
        if (event.action == KeyEvent.ACTION_UP) return swallowed.remove(event.keyCode)
        if (event.action != KeyEvent.ACTION_DOWN || AndroidKeys.isModifier(event.keyCode)) return false
        if (container.settings.current.credentials == null) return false
        val combo = KeyCombo(event.keyCode, event.isCtrlPressed, event.isShiftPressed, event.isAltPressed, event.isMetaPressed)
        val action = find(bindings(container.settings.current.shortcuts), combo) ?: return false
        if (!applies(action, combo, TextFocus.active)) return false
        if (!run(action, container, context, repeated = event.repeatCount > 0)) return false
        swallowed += event.keyCode
        return true
    }

    /** False: the key does what it would without the shortcut. */
    private fun run(action: ShortcutAction, container: AppContainer, context: Context, repeated: Boolean): Boolean {
        val p = container.player
        // Holding a key down repeats seeking and the volume; the rest happen once per press.
        val repeats = action in setOf(ShortcutAction.SeekForward, ShortcutAction.SeekBack, ShortcutAction.VolumeUp, ShortcutAction.VolumeDown)
        if (repeated && !repeats) return true
        when (action) {
            ShortcutAction.PlayPause -> p.togglePlayPause()
            ShortcutAction.Next -> p.next()
            ShortcutAction.Previous -> p.previous()
            ShortcutAction.SeekForward, ShortcutAction.SeekBack -> {
                val s = p.state.value
                if (s.isRadio || s.durationMs <= 0) return true
                val by = if (action == ShortcutAction.SeekForward) 10_000 else -10_000
                p.seekTo((p.positionMs + by).coerceIn(0, s.durationMs))
            }
            ShortcutAction.VolumeUp, ShortcutAction.VolumeDown -> {
                val audio = context.getSystemService(AudioManager::class.java)
                val direction = if (action == ShortcutAction.VolumeUp) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
            }
            ShortcutAction.Shuffle -> p.toggleShuffle()
            ShortcutAction.Repeat -> p.cycleRepeat()
            ShortcutAction.SearchInPlaylist -> if (onPlaylist) requestSearchInPlaylist() else return false
            ShortcutAction.StarSong, ShortcutAction.Search, ShortcutAction.NowPlaying,
            ShortcutAction.Home, ShortcutAction.Back -> _screen.tryEmit(action)
            ShortcutAction.Quit -> return false
        }
        return true
    }
}

/**
 * Whether a text field has the cursor. Shortcuts (Space, Ctrl + arrows) are handled before the
 * screen sees the keys, so they must stand aside while the person types.
 */
object TextFocus {
    @Volatile private var owner: Any? = null
    val active: Boolean get() = owner != null

    fun set(field: Any, focused: Boolean) {
        if (focused) owner = field else if (owner === field) owner = null
    }
}

/** For every text field on a screen: shortcuts leave its keys alone while it has the cursor. */
fun Modifier.tracksTextFocus(): Modifier = composed {
    val field = remember { Any() }
    // A field that goes away with the cursor in it doesn't always hear that it lost it.
    DisposableEffect(field) { onDispose { TextFocus.set(field, false) } }
    onFocusChanged { TextFocus.set(field, it.isFocused) }
}
