package app.musikbox.desktop

import kotlinx.coroutines.flow.first

import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.nativeKeyCode
import kotlinx.coroutines.launch
import app.musikbox.desktop.ui.Shortcuts
import app.musikbox.shortcuts.ShortcutAction
import app.musikbox.shortcuts.KeyCombo
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.musikbox.desktop.ui.AppUiState
import app.musikbox.desktop.ui.LocalAppWindow
import app.musikbox.desktop.ui.LocalMotion
import app.musikbox.desktop.ui.MusikboxApp
import app.musikbox.desktop.ui.Navigator
import app.musikbox.desktop.ui.Screen
import app.musikbox.desktop.ui.TextFocus
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import okio.Path.Companion.toOkioPath
import org.jetbrains.skia.Image
import java.awt.Dimension

fun main(args: Array<String>) {
    // From the launcher's "Shuffle the tracks pool": a musikbox already running does it.
    val shufflePool = "--shuffle-pool" in args
    if (shufflePool && !AppPaths.isWindows &&
        app.musikbox.desktop.player.Mpris.tellRunning(app.musikbox.desktop.player.POOL_SHUFFLE_URI)
    ) return

    // Sharper text on HiDPI X11/XWayland and a proper WM_CLASS for the taskbar/.desktop match.
    System.setProperty("awt.useSystemAAFontSettings", "lcd")
    System.setProperty("sun.java2d.uiScale.enabled", "true")
    runCatching {
        val toolkit = java.awt.Toolkit.getDefaultToolkit()
        toolkit.javaClass.getDeclaredField("awtAppClassName").apply { isAccessible = true }.set(toolkit, "musikbox")
    }

    val container = DesktopContainer()
    // Before any window exists: Compose picks what it draws with when the first one opens.
    Renderer.apply(container.settings.current.renderer)
    val icon = Thread.currentThread().contextClassLoader.getResourceAsStream("musikbox.png")?.use {
        BitmapPainter(Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap())
    }

    application(exitProcessOnExit = true) {
        val nav = remember { Navigator() }
        val ui = remember { AppUiState() }
        val snackbar = remember { SnackbarHostState() }
        val initial = container.settings.current
        val windowState = rememberWindowState(size = DpSize(initial.windowWidth.dp, initial.windowHeight.dp))

        setSingletonImageLoaderFactory { ctx ->
            ImageLoader.Builder(ctx)
                .components { add(OkHttpNetworkFetcherFactory(callFactory = { container.okHttp })) }
                .memoryCache { MemoryCache.Builder().maxSizeBytes(160L * 1024 * 1024).build() }
                .diskCache { DiskCache.Builder().directory(AppPaths.artworkDir.toOkioPath()).maxSizeBytes(512L * 1024 * 1024).build() }
                .crossfade(true)
                .build()
        }

        fun quit() {
            container.settings.update {
                it.copy(windowWidth = windowState.size.width.value.toInt(), windowHeight = windowState.size.height.value.toInt())
            }
            container.shutdown()
            exitApplication()
        }

        Window(
            onCloseRequest = ::quit,
            state = windowState,
            title = "musikbox",
            icon = icon,
            // Preview: runs before a focused button can treat Space as a click.
            onPreviewKeyEvent = { e ->
                if (e.type != KeyEventType.KeyDown || Shortcuts.recording) return@Window false
                // The shortcuts set in Settings → Keyboard.
                val combo = KeyCombo(e.key.nativeKeyCode, e.isCtrlPressed, e.isShiftPressed, e.isAltPressed, e.isMetaPressed)
                val action = Shortcuts.find(Shortcuts.bindings(container.settings.current.shortcuts), combo)
                if (action == ShortcutAction.Quit) { quit(); return@Window true }
                if (container.settings.current.credentials == null) return@Window false
                if (action == null || !Shortcuts.applies(action, combo, TextFocus.active)) {
                    return@Window if (e.key == Key.Escape && nav.current == Screen.NowPlaying) { nav.back(); true } else false
                }
                val p = container.player
                when (action) {
                    ShortcutAction.PlayPause -> p.togglePlay()
                    ShortcutAction.Next -> p.next()
                    ShortcutAction.Previous -> p.previous()
                    ShortcutAction.SeekForward -> p.seekBy(10_000)
                    ShortcutAction.SeekBack -> p.seekBy(-10_000)
                    ShortcutAction.VolumeUp -> p.setVolume(p.state.value.volume + 5)
                    ShortcutAction.VolumeDown -> p.setVolume(p.state.value.volume - 5)
                    ShortcutAction.Shuffle -> p.toggleShuffle()
                    ShortcutAction.Repeat -> p.cycleRepeat()
                    ShortcutAction.StarSong -> p.state.value.song?.let { s -> container.scope.launch { container.library.toggleStar(s) } }
                    ShortcutAction.Search -> nav.go(Screen.Search())
                    // Only a playlist has a search of its own; elsewhere the key does what it normally would.
                    ShortcutAction.SearchInPlaylist -> if (nav.current is Screen.Playlist) Shortcuts.requestSearchInPlaylist() else return@Window false
                    ShortcutAction.NowPlaying -> nav.go(Screen.NowPlaying)
                    ShortcutAction.Home -> nav.go(Screen.Home)
                    ShortcutAction.Back -> nav.back()
                    ShortcutAction.Quit -> quit()
                }
                true
            },
        ) {
            window.minimumSize = Dimension(980, 620)
            // Coming back to the window: pull changes other devices made meanwhile, and repaint
            // in full in case the compositor dropped frames while the screen was locked or asleep.
            DisposableEffect(window) {
                val focus = object : java.awt.event.WindowAdapter() {
                    override fun windowGainedFocus(e: java.awt.event.WindowEvent?) {
                        container.windowFocused = true
                        window.repaint()
                        container.onForeground()
                    }

                    override fun windowLostFocus(e: java.awt.event.WindowEvent?) {
                        container.windowFocused = false
                    }
                }
                window.addWindowFocusListener(focus)
                onDispose { window.removeWindowFocusListener(focus) }
            }
            LaunchedEffect(Unit) {
                container.start(
                    onRaise = {
                        // toFront() leaves a minimized window minimized.
                        window.extendedState = window.extendedState and java.awt.Frame.ICONIFIED.inv()
                        window.isVisible = true
                        window.toFront()
                        window.requestFocus()
                    },
                    onQuit = ::quit,
                )
                // Started to shuffle the pool: once it's known (signed in, library read), for a minute at most.
                if (shufflePool) {
                    kotlinx.coroutines.withTimeoutOrNull(60_000) { container.library.poolSongs.first { it.isNotEmpty() } }
                        ?.let { container.pool.playShuffled(container.player) }
                }
            }
            // A click on a "new songs" notification opens the pool.
            LaunchedEffect(Unit) { container.pool.openRequests.collect { nav.go(app.musikbox.desktop.ui.Screen.Pool) } }
            val locked by container.screenLock.locked.collectAsState()
            LaunchedEffect(locked) { if (!locked) window.repaint() }
            CompositionLocalProvider(LocalMotion provides (!locked && !windowState.isMinimized), LocalAppWindow provides window) {
                MusikboxApp(container, nav, ui, snackbar)
            }
        }
    }
}
