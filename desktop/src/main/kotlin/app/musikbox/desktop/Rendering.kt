package app.musikbox.desktop

import org.jetbrains.skiko.GraphicsApi

/**
 * What the window is drawn with (Settings → Appearance → Drawing; takes effect on the next
 * start). Compose draws with DirectX on Windows, and on some computers that flickers where the
 * window redraws a lot: the player bar while a song plays and the mouse is over it. OpenGL
 * doesn't, so it's what "Automatic" picks there. On Linux Compose draws with OpenGL; software
 * drawing is the way out when the graphics driver misbehaves.
 */
enum class Renderer(private val name0: String, private val skiko: String?) {
    Automatic("Automatic", null),
    OpenGL("OpenGL", "OPENGL"),
    DirectX("DirectX", "DIRECT3D"),
    Software("Software (slow, always works)", "SOFTWARE");

    /** As Settings lists it; Automatic says what it picks on this computer. */
    val label: String get() = if (this == Automatic) "Automatic (${automatic.name0})" else name0

    companion object {
        /** Windows on ARM has no OpenGL for Compose to draw with. */
        private val hasOpenGl = !System.getProperty("os.arch").orEmpty().lowercase().let { it == "aarch64" || it == "arm64" }

        /** What Automatic draws with: OpenGL wherever it can (on Linux that is Compose's own choice too). */
        private val automatic: Renderer get() = if (hasOpenGl) OpenGL else DirectX

        /** The choices Settings offers on this computer: DirectX only on Windows, OpenGL where it exists. */
        val offered: List<Renderer>
            get() = entries.filter { r ->
                when (r) {
                    OpenGL -> hasOpenGl && AppPaths.isWindows // on Linux it is what Automatic draws with
                    DirectX -> AppPaths.isWindows
                    else -> true
                }
            }

        fun named(name: String?): Renderer = entries.firstOrNull { it.name == name } ?: Automatic

        /** The choice this run started with ([apply]); a later change waits for the next start. */
        var atStart: Renderer = Automatic
            private set

        /**
         * Tells Compose what to draw with; must run before the first window opens. A choice made
         * outside the app wins: `-Dskiko.renderApi=…`, or the SKIKO_RENDER_API environment variable.
         * A choice this computer can't use (copied settings: DirectX on Linux) is left to Compose.
         */
        fun apply(chosen: String?) {
            atStart = named(chosen)
            if (System.getProperty("skiko.renderApi") != null) return
            val r = atStart.takeIf { it in offered } ?: return
            val api = (if (r == Automatic) automatic.takeIf { AppPaths.isWindows } else r)?.skiko ?: return
            System.setProperty("skiko.renderApi", api)
        }

        /** "OpenGL", "DirectX", … for what a window ended up drawing with (it falls back when one fails). */
        fun describe(api: GraphicsApi): String = when (api) {
            GraphicsApi.OPENGL -> "OpenGL"
            GraphicsApi.DIRECT3D -> "DirectX"
            GraphicsApi.SOFTWARE_FAST, GraphicsApi.SOFTWARE_COMPAT -> "software"
            else -> api.name
        }
    }
}
