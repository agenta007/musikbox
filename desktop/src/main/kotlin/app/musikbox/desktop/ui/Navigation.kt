package app.musikbox.desktop.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import app.musikbox.desktop.DesktopContainer

sealed interface Screen {
    data object Home : Screen
    data class Playlist(val id: String) : Screen
    data class Search(val query: String = "") : Screen
    data object Downloads : Screen
    data object Discover : Screen
    data object Radio : Screen
    data object Devices : Screen
    data object Settings : Screen
    /** musikbox-server's own controls, for its admins. */
    data object Server : Screen
    /** The tracks pool, apart from the playlists: newest first, what's new marked. */
    data object Pool : Screen
    /** Listening stats, from musikbox-server's play history. */
    data object Stats : Screen
    data object NowPlaying : Screen
}

class Navigator {
    private val stack = mutableStateListOf<Screen>(Screen.Home)
    val current: Screen get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1

    fun go(screen: Screen) {
        if (current == screen) return
        // Top-level destinations don't pile up: going Home clears the stack.
        if (screen == Screen.Home) { reset(); return }
        stack.add(screen)
    }

    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun reset() { stack.clear(); stack.add(Screen.Home) }
}

val LocalContainer = staticCompositionLocalOf<DesktopContainer> { error("No container") }
val LocalNav = staticCompositionLocalOf<Navigator> { error("No navigator") }
val LocalSnackbar = staticCompositionLocalOf { SnackbarHostState() }

/** The app's window, for what it draws with (Compose's own LocalWindow is internal). */
val LocalAppWindow = staticCompositionLocalOf<androidx.compose.ui.awt.ComposeWindow?> { null }

/** False while nobody can see the window (minimized, screen locked): continuous animations stop requesting frames. */
val LocalMotion = compositionLocalOf { true }

/** The player's position, frozen while [LocalMotion] is off so a hidden window draws nothing. */
@Composable
fun rememberPlayhead(): State<Long> {
    val player = LocalContainer.current.player
    val motion = LocalMotion.current
    return produceState(player.position.value, motion) {
        if (motion) player.position.collect { value = it }
    }
}

/**
 * Whether a text field has keyboard focus. Global shortcuts (Space, Ctrl+arrows) are
 * handled before focused widgets see them, so they must stand aside while the user types.
 */
object TextFocus {
    @Volatile var active = false
}

fun Modifier.tracksTextFocus(): Modifier = onFocusChanged { TextFocus.active = it.isFocused }
