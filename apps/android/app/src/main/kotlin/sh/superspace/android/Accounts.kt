package sh.superspace.android

import java.io.IOException
import kotlin.concurrent.thread

/** The agents that run on this phone, each on the owner's own plan through its own login. */
enum class Agent(val program: String, val label: String) {
    CLAUDE("claude", "Claude Code"),
    CODEX("codex", "Codex"),
}

private val COLOURS = Regex("\u001b\\[[0-9;?]*[a-zA-Z]")
private val CLAUDE_URL = Regex("""(https://(?:claude\.ai|claude\.com|platform\.claude\.com)/\S+)\s*\n""")
private val CODEX_URL = Regex("""https://auth\.openai\.com/\S+""")
private val CODEX_CODE = Regex("""\b[A-Z0-9]{3,8}-[A-Z0-9]{3,8}\b""")

/** What a login asks of the owner: open [url], and for Codex type [code] there. Null until it's all been printed. */
data class LoginStep(val url: String, val code: String?)

fun loginStep(agent: Agent, output: String): LoginStep? {
    val text = output.replace(COLOURS, "")
    if (agent == Agent.CLAUDE) return CLAUDE_URL.find(text)?.let { LoginStep(it.groupValues[1], null) }
    // Whole lines only, so a half-read code isn't shown.
    val url = CODEX_URL.find(text) ?: return null
    val code = CODEX_CODE.find(text.substringBeforeLast('\n', ""), url.range.last) ?: return null
    return LoginStep(url.value, code.value)
}

/** Reads the answer of the agent's own status command. It never looks at the login itself. */
fun signedIn(agent: Agent, output: String): Boolean = when (agent) {
    Agent.CLAUDE -> Regex(""""loggedIn"\s*:\s*true""").containsMatchIn(output)
    Agent.CODEX -> "Logged in using ChatGPT" in output
}

/** Runs the agents' own login commands. All calls block unless they say otherwise. */
class Accounts(private val run: (name: String, args: Array<String>) -> Process) {

    fun signedIn(agent: Agent): Boolean = signedIn(
        agent,
        finish(if (agent == Agent.CLAUDE) arrayOf("auth", "status", "--json") else arrayOf("login", "status"), agent),
    )

    fun signOut(agent: Agent) {
        finish(if (agent == Agent.CLAUDE) arrayOf("auth", "logout") else arrayOf("logout"), agent)
    }

    private fun finish(args: Array<String>, agent: Agent): String {
        val process = run(agent.program, args)
        process.outputStream.close()
        val watchdog = thread(isDaemon = true) {
            try {
                Thread.sleep(60_000)
                process.destroyForcibly()
            } catch (_: InterruptedException) {
                // It finished in time.
            }
        }
        return try {
            process.inputStream.bufferedReader().readText()
        } finally {
            watchdog.interrupt()
        }
    }

    /** A login in progress. Its callbacks come on a thread of its own. */
    inner class Login(
        val agent: Agent,
        private val onStep: (LoginStep) -> Unit,
        private val onEnd: (ok: Boolean, lastLine: String) -> Unit,
    ) {
        private val process = run(agent.program, if (agent == Agent.CLAUDE) arrayOf("auth", "login", "--claudeai") else arrayOf("login", "--device-auth"))

        init {
            thread(name = "login", isDaemon = true) {
                val text = StringBuilder()
                var shown = false
                try {
                    val reader = process.inputStream.reader()
                    val buffer = CharArray(4096)
                    while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        text.append(buffer, 0, n)
                        if (!shown) loginStep(agent, text.toString())?.let { shown = true; onStep(it) }
                    }
                } catch (_: IOException) {
                    // Cancelled.
                }
                val last = text.replace(COLOURS, "").lines().lastOrNull(String::isNotBlank).orEmpty()
                onEnd(process.waitFor() == 0, last.substringAfter("prompted > ").trim())
            }
        }

        /** Hands Claude Code the code that its sign-in page showed. Doesn't block. */
        fun submit(code: String) {
            thread(isDaemon = true) {
                try {
                    process.outputStream.run {
                        write((code.trim() + "\n").toByteArray())
                        flush()
                    }
                } catch (_: IOException) {
                    // It has ended, which onEnd reports.
                }
            }
        }

        fun cancel() {
            process.destroyForcibly()
        }
    }
}
