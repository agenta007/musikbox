package app.musikbox.desktop.data

import app.musikbox.data.remote.MusikboxServerApi
import app.musikbox.data.remote.SubsonicClient
import app.musikbox.data.settings.Credentials
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Whether the server signed in to is musikbox-server and this login one of its admins. Then the
 * Server section shows, with a count of the releases and suggestions waiting for a decision.
 */
class ServerAccess(
    private val subsonic: SubsonicClient,
    val api: MusikboxServerApi,
    private val settings: SettingsRepo,
    private val scope: CoroutineScope,
) {
    data class State(
        val musikboxServer: Boolean = false,
        val admin: Boolean = false,
        val version: String? = null,
        /** Releases and suggestions waiting for a decision. */
        val pending: Int = 0,
    ) {
        val canManage: Boolean get() = musikboxServer && admin
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null

    /** Follows the sign-in; asks the server again every few minutes. */
    fun start() {
        if (job != null) return
        job = scope.launch {
            settings.state.map { it.credentials }.distinctUntilChanged().collectLatest { creds ->
                _state.value = State()
                if (creds == null) return@collectLatest
                while (true) {
                    refresh(creds)
                    delay(if (_state.value.canManage) 2 * 60_000L else 30 * 60_000L)
                }
            }
        }
    }

    /** Asks again now, after something changed what's waiting. */
    fun refreshNow() {
        val creds = settings.current.credentials ?: return
        scope.launch { refresh(creds) }
    }

    private suspend fun refresh(creds: Credentials) {
        // Offline or a hiccup: keep what was known.
        runCatching {
            val ping = subsonic.ping(creds)
            if (!MusikboxServerApi.isMusikboxServer(ping.type)) {
                _state.value = State()
                return
            }
            val admin = subsonic.getUser(creds.username).adminRole
            val pending = if (admin) runCatching { api.status().pending }.getOrDefault(_state.value.pending) else 0
            _state.value = State(musikboxServer = true, admin = admin, version = ping.serverVersion, pending = pending)
        }
    }
}
