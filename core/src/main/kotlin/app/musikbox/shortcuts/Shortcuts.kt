package app.musikbox.shortcuts

import kotlinx.serialization.Serializable

/**
 * A key with its modifiers, e.g. Ctrl + L. [key] is the platform's own key code: AWT's on the
 * desktop, android.view.KeyEvent's on Android.
 */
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

    /** "Ctrl + Shift + L", with the key itself named by [keyName]. */
    fun label(keyName: (Int) -> String): String = buildList {
        if (ctrl) add("Ctrl")
        if (alt) add("Alt")
        if (shift) add("Shift")
        if (meta) add("Super")
        add(keyName(key))
    }.joinToString(" + ")
}

/**
 * What a shortcut can do. [whileTyping]: it also works in a text field, as long as it has Ctrl,
 * Alt or Super (a plain key there is typed, not a shortcut).
 */
enum class ShortcutAction(val label: String, val whileTyping: Boolean) {
    PlayPause("Play / pause", false),
    Next("Next song", false),
    Previous("Previous song", false),
    SeekForward("Forward 10 seconds", false),
    SeekBack("Back 10 seconds", false),
    VolumeUp("Volume up", false),
    VolumeDown("Volume down", false),
    Shuffle("Shuffle on / off", false),
    Repeat("Repeat: off, all, one", false),
    StarSong("Star the playing song", false),
    Search("Search", true),
    SearchInPlaylist("Search in this playlist", true),
    NowPlaying("Now Playing", true),
    Home("Home", true),
    Back("Go back", true),
    Quit("Quit musikbox", true),
}

/**
 * One app's shortcuts: the actions it has with their keys out of the box ([defaults], in the
 * platform's key codes), and the edits Settings makes to them. Stored by action name, so a
 * setting written by one version still reads in the next.
 */
open class Keymap(val defaults: Map<ShortcutAction, List<KeyCombo>>) {
    /** The actions this app has, in the order Settings lists them. */
    val actions: List<ShortcutAction> = ShortcutAction.entries.filter { it in defaults }

    /** Every action's keys: [custom] (from settings, by action name) or the defaults. */
    fun bindings(custom: Map<String, List<KeyCombo>>?): Map<ShortcutAction, List<KeyCombo>> =
        actions.associateWith { a -> custom?.get(a.name) ?: defaults.getValue(a) }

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
        if (bindings.all { (a, keys) -> keys == defaults[a] }) null
        else bindings.entries.associate { (a, keys) -> a.name to keys }
}
