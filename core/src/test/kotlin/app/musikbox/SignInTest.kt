package app.musikbox

import app.musikbox.data.remote.SubsonicClient
import app.musikbox.data.remote.WrongCredentials
import app.musikbox.data.remote.cleanSignInField
import app.musikbox.data.remote.friendlySignInMessage
import app.musikbox.data.remote.signIn
import app.musikbox.data.remote.signInHints
import app.musikbox.data.remote.SubsonicException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SignInTest {
    @Test fun lineBreaksFromAPasteOrQrCodeAreDropped() {
        assertEquals("secret33", cleanSignInField("secret33\n"))
        assertEquals("secret33", cleanSignInField("secret33\r\n"))
        assertEquals(" spaced ", cleanSignInField(" spaced "))
    }

    @Test fun hintsPointAtWhatAPasswordFieldHides() {
        assertEquals(emptyList<String>(), signInHints("admin", "plain-pass1"))
        assertTrue(signInHints("admin", "pass ").single().contains("space"))
        assertTrue(signInHints("admin", "пароль").single().contains("A–Z"))
        val msg = WrongCredentials("https://music.example.com", "Admin", "pass ", SubsonicException(40, "Wrong username or password"))
            .friendlySignInMessage()
        assertTrue(msg, "https://music.example.com" in msg && "“Admin”" in msg && "space" in msg)
        assertTrue("never shows the password", "pass " !in msg.replace("password", ""))
    }

    /** Against a real Navidrome: MB_TEST_SERVER=http://127.0.0.1:4599 (admin / testpass). */
    @Test fun signsInWithAScannedPassword() = runBlocking {
        val server = System.getenv("MB_TEST_SERVER")
        assumeTrue(server != null)
        val api = SubsonicClient(OkHttpClient()) { null }
        assertTrue(api.signIn(server!!, "admin\n", "testpass\n").isSuccess)
        val wrong = api.signIn(server, "admin", "testpass ").exceptionOrNull()
        assertTrue(wrong is WrongCredentials)
    }
}
