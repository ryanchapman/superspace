package sh.superspace.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class AccountsTest {
    @Test fun findsClaudesPageOnceItsWholeAddressIsPrinted() {
        val half = "Opening browser…\nIf it didn't open, visit: https://claude.ai/oauth/authorize?code=tr"
        assertNull(loginStep(Agent.CLAUDE, half))
        assertEquals(LoginStep("https://claude.ai/oauth/authorize?code=true", null), loginStep(Agent.CLAUDE, half + "ue\n\n"))
        assertNull(loginStep(Agent.CLAUDE, "see https://claude.ai.evil.com/login\n"))
    }

    @Test fun findsCodexsPageAndCode() {
        val text = "1. Open\n   \u001b[94mhttps://auth.openai.com/codex/device\u001b[0m\n\n2. Enter\n   \u001b[94mABCD-12345\u001b[0m"
        assertNull("the code may go on", loginStep(Agent.CODEX, text))
        assertEquals(LoginStep("https://auth.openai.com/codex/device", "ABCD-12345"), loginStep(Agent.CODEX, text + "\n"))
    }

    @Test fun readsWhoIsSignedIn() {
        assertTrue(signedIn(Agent.CLAUDE, "{\n  \"loggedIn\": true, \"authMethod\": \"claude.ai\"}"))
        assertFalse(signedIn(Agent.CLAUDE, "{\"loggedIn\": false}"))
        assertTrue(signedIn(Agent.CODEX, "Logged in using ChatGPT"))
        assertFalse(signedIn(Agent.CODEX, "Logged in using an API key - sk-…"))
        assertFalse(signedIn(Agent.CODEX, "Not logged in"))
    }

    @Test fun handsTheCodeToTheProgram() {
        val script = "echo https://claude.ai/x; echo; read code; [ \"\$code\" = good ] && exit 0; echo 'Bad code'; exit 1"
        val accounts = Accounts { _, _ -> ProcessBuilder("/bin/sh", "-c", script).redirectErrorStream(true).start() }
        for ((code, want) in mapOf(" good " to true, "bad" to false)) {
            val steps = LinkedBlockingQueue<LoginStep>()
            val ends = LinkedBlockingQueue<Pair<Boolean, String>>()
            val login = accounts.Login(Agent.CLAUDE, steps::add) { ok, last -> ends.add(ok to last) }
            assertEquals("https://claude.ai/x", steps.poll(5, TimeUnit.SECONDS)?.url)
            login.submit(code)
            val end = ends.poll(5, TimeUnit.SECONDS)!!
            assertEquals(want, end.first)
            if (!want) assertEquals("Bad code", end.second)
        }
    }
}
