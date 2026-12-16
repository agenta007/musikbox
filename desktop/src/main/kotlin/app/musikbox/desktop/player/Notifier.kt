@file:Suppress("FunctionName")

package app.musikbox.desktop.player

import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

/** The desktop's notification server (the freedesktop.org Notifications spec). */
@DBusInterfaceName("org.freedesktop.Notifications")
interface FreedesktopNotifications : DBusInterface {
    fun Notify(
        appName: String,
        replacesId: UInt32,
        appIcon: String,
        summary: String,
        body: String,
        actions: Array<String>,
        hints: Map<String, Variant<*>>,
        expireTimeout: Int,
    ): UInt32

    class ActionInvoked(path: String, val id: UInt32, val actionKey: String) : DBusSignal(path, id, actionKey)
}

/**
 * Desktop notifications over D-Bus (KDE, GNOME and the rest), each clickable. One per
 * [key]: a newer one replaces the one before instead of piling up.
 */
class Notifier {
    private var conn: DBusConnection? = null
    private var server: FreedesktopNotifications? = null
    private val shown = HashMap<String, UInt32>()
    private val clicks = HashMap<Long, () -> Unit>()

    fun start(): Result<Unit> = runCatching {
        val c = DBusConnectionBuilder.forSessionBus().build()
        server = c.getRemoteObject("org.freedesktop.Notifications", "/org/freedesktop/Notifications", FreedesktopNotifications::class.java)
        c.addSigHandler(FreedesktopNotifications.ActionInvoked::class.java) { signal ->
            if (signal.actionKey == "default") synchronized(clicks) { clicks[signal.id.toLong()] }?.invoke()
        }
        conn = c
    }

    /** Shows [summary] and [body]; a click on it runs [onClick]. Quietly does nothing without a notification server. */
    fun show(key: String, summary: String, body: String, onClick: () -> Unit) {
        val s = server ?: return
        runCatching {
            val id = s.Notify(
                "musikbox", shown[key] ?: UInt32(0), "musikbox", summary, body,
                arrayOf("default", "Open"), mapOf("desktop-entry" to Variant("musikbox")), -1,
            )
            shown[key] = id
            synchronized(clicks) { clicks[id.toLong()] = onClick }
        }.onFailure { System.err.println("[dbg] notify failed: $it") }
    }

    fun stop() {
        runCatching { conn?.close() }
        conn = null
        server = null
    }
}
