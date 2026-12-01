package app.musikbox.data.remote

import app.musikbox.data.settings.Credentials
import java.io.IOException
import javax.net.ssl.SSLException

/**
 * Pings the server with token auth. If the user typed a bare host, tries HTTPS first and
 * falls back to plain HTTP (common for LAN installs).
 */
suspend fun SubsonicClient.signIn(rawServer: String, rawUser: String, rawPassword: String): Result<Credentials> {
    val trimmed = cleanSignInField(rawServer).trim()
    val user = cleanSignInField(rawUser).trim()
    val password = cleanSignInField(rawPassword)
    val explicitScheme = trimmed.startsWith("http://") || trimmed.startsWith("https://")
    val candidates = buildList {
        add(SubsonicClient.normalizeServerUrl(trimmed))
        if (!explicitScheme) add(SubsonicClient.normalizeServerUrl("http://$trimmed"))
    }
    var last: Throwable? = null
    for (url in candidates) {
        val creds = runCatching { Credentials.create(url, user, password) }.getOrElse { return Result.failure(it) }
        try {
            ping(creds)
            return Result.success(creds)
        } catch (e: SubsonicException) {
            // Reached the server; auth or similar — don't retry over HTTP.
            return Result.failure(if (e.code == 40 || e.code == 41) WrongCredentials(url, user, password, e) else e)
        } catch (e: Exception) {
            last = e
        }
    }
    return Result.failure(last ?: IOException("Couldn't connect"))
}

/**
 * A pasted or scanned value can carry line breaks (`echo text | qrencode` adds one) that a
 * one-line field can't show and nobody means to send. Spaces stay: a password may have them.
 */
fun cleanSignInField(s: String): String = s.filterNot { it == '\n' || it == '\r' }

/** The server said the username or password is wrong; keeps what was sent, to say so (never the password). */
class WrongCredentials(val serverUrl: String, val username: String, password: String, cause: SubsonicException) :
    Exception("Wrong username or password", cause) {
    val hints: List<String> = signInHints(username, password)
}

/** Things that make a correct-looking password wrong without being visible in a password field. */
fun signInHints(username: String, password: String): List<String> = buildList {
    if (password.isEmpty()) add("The password is empty.")
    if (password.isNotEmpty() && (password.first().isWhitespace() || password.last().isWhitespace())) {
        add("The password starts or ends with a space.")
    }
    if (password.any { it.code > 127 && it.isLetter() }) {
        add("The password has letters outside A–Z (another keyboard language, e.g. Cyrillic?).")
    }
    if (username.any { it.code > 127 && it.isLetter() }) add("The username has letters outside A–Z.")
}

fun Throwable.friendlySignInMessage(): String = when (this) {
    is WrongCredentials -> buildString {
        append("The server at ").append(serverUrl).append(" says the username or password is wrong for “").append(username).append("”.")
        hints.forEach { append("\n• ").append(it) }
        append("\nUse the eye icon to check what you typed.")
    }
    is SubsonicException -> when (code) {
        40, 41 -> "Wrong username or password."
        else -> message ?: "The server refused the request."
    }
    is SSLException -> "Secure connection failed. Check the address or certificate."
    is java.net.UnknownHostException -> "Can't find that server. Check the address."
    is java.net.ConnectException, is java.net.SocketTimeoutException -> "The server isn't responding."
    is IllegalArgumentException -> "That server address doesn't look right."
    else -> message ?: "Couldn't connect."
}
