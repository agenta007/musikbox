package app.musikbox.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Listening after a pause: when the music pauses or stops, voice commands switch on by
 * themselves, so "play 3" or "start" works from across the room. If nothing plays again within
 * the time set in Settings, they switch off, and the microphone with them.
 *
 * The countdown runs whenever listening is on and nothing plays, however it was switched on.
 * Music starting by any means (voice, the app, a headset button) ends it; the listener then
 * stays on while the music plays, and the next pause starts the countdown again.
 */
object PauseListening {
    const val DEFAULT_MINUTES = 30
    const val MIN_MINUTES = 5
    const val MAX_MINUTES = 120

    /**
     * Runs until [scope] ends. [playing]: whether music is playing; [listening]: whether voice
     * commands are on; [enabled]: the setting. A pause switches listening on ([turnOn]); while
     * it is on with no music playing, a countdown of [minutes] runs and then calls [turnOff].
     */
    fun watch(
        scope: CoroutineScope,
        playing: Flow<Boolean>,
        listening: Flow<Boolean>,
        enabled: () -> Boolean,
        minutes: () -> Int,
        turnOn: suspend () -> Unit,
        turnOff: suspend () -> Unit,
    ): Job = scope.launch {
        var countdown: Job? = null
        var wasPlaying = false
        combine(playing.distinctUntilChanged(), listening.distinctUntilChanged()) { p, l -> p to l }.collect { (play, listen) ->
            // turnOn flips [listening], which comes back here and starts the countdown.
            if (wasPlaying && !play && !listen && enabled()) turnOn()
            wasPlaying = play
            val idle = !play && listen && enabled()
            if (!idle) {
                countdown?.cancel()
                countdown = null
            } else if (countdown?.isActive != true) {
                countdown = launch {
                    delay(minutes().coerceIn(MIN_MINUTES, MAX_MINUTES) * 60_000L)
                    if (enabled()) turnOff()
                }
            }
        }
    }

    fun label(minutes: Int): String = if (minutes % 60 == 0) "${minutes / 60} h" else if (minutes > 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
}
