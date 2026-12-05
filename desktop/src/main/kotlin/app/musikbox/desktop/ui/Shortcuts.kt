package app.musikbox.desktop.ui

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.serialization.Serializable
import java.awt.event.KeyEvent as Awt

/** A key with its modifiers, e.g. Ctrl + L. [key] is the AWT key code (Compose's Key.nativeKeyCode). */
@Serializable
data class KeyCombo(
    val key: Int,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val meta: Boolean = false,
) {
    /** With Ctrl, Alt or Super held it can't be text being typed. */
    val isCommand: Boolean get() = ctrl || alt || meta

    val label: String
        get() = buildList {
            if (ctrl) add("Ctrl")
            if (alt) add("Alt")
            if (shift) add("Shift")
            if (meta) add("Super")
            add(keyName(key))
        }.joinToString(" + ")

    companion object {
        fun keyName(code: Int): String = when (code) {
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
}

private fun ctrl(key: Int) = KeyCombo(key, ctrl = true)

/**
 * What a shortcut can do. [whileTyping]: it also works in a text field, as long as it has Ctrl,
 * Alt or Super (a plain key there is typed, not a shortcut).
 */
enum class ShortcutAction(val label: String, val whileTyping: Boolean, val defaults: List<KeyCombo>) {
    PlayPause("Play / pause", false, listOf(KeyCombo(Awt.VK_SPACE))),
    Next("Next song", false, listOf(ctrl(Awt.VK_RIGHT))),
    Previous("Previous song", false, listOf(ctrl(Awt.VK_LEFT))),
    SeekForward("Forward 10 seconds", false, emptyList()),
    SeekBack("Back 10 seconds", false, emptyList()),
    VolumeUp("Volume up", false, listOf(ctrl(Awt.VK_UP))),
    VolumeDown("Volume down", false, listOf(ctrl(Awt.VK_DOWN))),
    Shuffle("Shuffle on / off", false, emptyList()),
    Repeat("Repeat: off, all, one", false, emptyList()),
    StarSong("Star the playing song", false, emptyList()),
    Search("Search", true, listOf(ctrl(Awt.VK_F))),
    SearchInPlaylist("Search in this playlist", true, listOf(ctrl(Awt.VK_L))),
    NowPlaying("Now Playing", true, emptyList()),
    Home("Home", true, emptyList()),
    Back("Go back", true, listOf(KeyCombo(Awt.VK_LEFT, alt = true))),
    Quit("Quit musikbox", true, listOf(ctrl(Awt.VK_Q))),
}

/** The shortcuts in force, and the edits the Keyboard settings make to them. */
object Shortcuts {
    /** True while Settings waits for a new shortcut to be pressed: keys go there, not to actions. */
    @Volatile var recording = false

    /** Every action's keys: [custom] (from settings, by action name) or the defaults. */
    fun bindings(custom: Map<String, List<KeyCombo>>?): Map<ShortcutAction, List<KeyCombo>> =
        ShortcutAction.entries.associateWith { a -> custom?.get(a.name) ?: a.defaults }

    fun find(bindings: Map<ShortcutAction, List<KeyCombo>>, combo: KeyCombo): ShortcutAction? =
        bindings.entries.firstOrNull { combo in it.value }?.key

    /** Whether [combo] should run its action now, with a text field focused or not. */
    fun applies(action: ShortcutAction, combo: KeyCombo, typing: Boolean): Boolean =
        !typing || (action.whileTyping && combo.isCommand)

    /**
     * [action] gets [combo], in place of [replacing] when editing one of its keys or as one
     * more. Another action that had [combo] loses it (the settings ask first).
     */
    fun assign(
        bindings: Map<ShortcutAction, List<KeyCombo>>,
        action: ShortcutAction,
        combo: KeyCombo,
        replacing: KeyCombo? = null,
    ): Map<ShortcutAction, List<KeyCombo>> = bindings.mapValues { (a, keys) ->
        when {
            a == action -> {
                val i = replacing?.let(keys::indexOf) ?: -1
                val edited = if (i >= 0) keys.toMutableList().apply { set(i, combo) } else keys + combo
                edited.distinct()
            }
            else -> keys - combo
        }
    }

    fun remove(bindings: Map<ShortcutAction, List<KeyCombo>>, action: ShortcutAction, combo: KeyCombo) =
        bindings.mapValues { (a, keys) -> if (a == action) keys - combo else keys }

    /** For settings: by action name, or null when everything is as it came. */
    fun toSettings(bindings: Map<ShortcutAction, List<KeyCombo>>): Map<String, List<KeyCombo>>? =
        if (bindings.all { (a, keys) -> keys == a.defaults }) null
        else bindings.entries.associate { (a, keys) -> a.name to keys }

    private val _searchInPlaylist = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Ctrl + L: the open playlist puts the cursor in its search field. */
    val searchInPlaylist: SharedFlow<Unit> = _searchInPlaylist
    fun requestSearchInPlaylist() = _searchInPlaylist.tryEmit(Unit)
}
