package sh.superspace.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.WindowInsets
import android.widget.EditText
import java.io.IOException
import kotlin.concurrent.thread

/** Signs the agents on this phone in and out, each through its own official login. */
class AccountsActivity : Activity() {
    private lateinit var accounts: Accounts
    private lateinit var view: AccountsView
    private var login: Accounts.Login? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val runtime = Runtime(this)
        accounts = Accounts { name, args -> runtime.agent(PhoneHost.proxy, name, *args) }
        view = AccountsView()
        view.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(view)
        if (PhoneHost.state !is PhoneHost.State.Ready) {
            view.message.text = "Superspace isn’t running on this phone. Open it first."
            return
        }
        Prefs(this).accountsShown = true
        for (agent in Agent.entries) check(agent)
        intent.getStringExtra(AGENT)?.let { signIn(Agent.valueOf(it)) }
    }

    override fun onDestroy() {
        login?.cancel()
        super.onDestroy()
    }

    /** Asks the agent off the main thread and shows the answer. */
    private fun check(agent: Agent, before: () -> Unit = {}) {
        val row = view.rows.getValue(agent)
        row.checking()
        thread {
            val signedIn = try {
                before()
                accounts.signedIn(agent)
            } catch (_: IOException) {
                null
            }
            runOnUiThread { row.show(signedIn) }
        }
    }

    private fun signIn(agent: Agent) {
        login?.cancel()
        view.message.text = "Starting ${agent.label}’s sign-in…"
        view.hideStep()
        lateinit var mine: Accounts.Login
        mine = try {
            accounts.Login(
                agent,
                onStep = { step -> runOnUiThread { if (login === mine) view.showStep(agent, step) } },
                onEnd = { ok, last ->
                    runOnUiThread {
                        if (login !== mine) return@runOnUiThread
                        login = null
                        view.hideStep()
                        view.message.text = if (ok) "${agent.label} is signed in." else "${agent.label} didn’t sign in. $last"
                        check(agent)
                    }
                },
            )
        } catch (e: IOException) {
            view.message.text = "${agent.label} could not be started: ${e.message}"
            return
        }
        login = mine
    }

    private fun openPage(step: LoginStep) {
        step.code?.let { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Codex sign-in code", it)) }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(step.url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            view.message.text = "No browser on this phone. Open ${step.url}"
        }
    }

    private inner class AccountsView : ColumnView(this@AccountsActivity) {
        val message = note()
        val rows: Map<Agent, Row>
        private val open = button(filled = true)
        private val code = EditText(context).apply {
            hint = "Code from the page"
            // The code is as good as a password for a moment: keep it out of the keyboard's memory.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setSingleLine()
        }
        private val submit = button(filled = false).apply {
            text = "Finish signing in"
            setOnClickListener {
                if (code.text.isBlank()) return@setOnClickListener
                login?.submit(code.text.toString())
                code.text.clear()
                message.text = "Checking the code…"
            }
        }

        init {
            add(title().apply { text = "Accounts on this phone" }, 0)
            add(note().apply { text = "Agents use your own Claude and ChatGPT plans. Each signs in through its own program, which keeps the login on this phone. Superspace never reads it." }, 10)
            rows = Agent.entries.associateWith(::Row)
            add(message, 28)
            add(open, 16)
            add(code, 12)
            add(submit, 8)
            add(button(filled = false).apply { text = "Done"; setOnClickListener { finish() } }, 28)
            hideStep()
        }

        fun showStep(agent: Agent, step: LoginStep) {
            message.text = if (agent == Agent.CLAUDE) {
                "Sign in on Claude’s page, then copy the code it shows and paste it here."
            } else {
                "Your code is ${step.code}. It is copied when you open the page; enter it there, and this screen follows."
            }
            open.text = "Open the sign-in page"
            open.setOnClickListener { openPage(step) }
            open.show(true)
            code.show(agent == Agent.CLAUDE)
            submit.show(agent == Agent.CLAUDE)
        }

        fun hideStep() {
            open.show(false)
            code.show(false)
            submit.show(false)
        }

        inner class Row(private val agent: Agent) {
            private val status = note()
            private val action = button(filled = false)

            init {
                add(heading().apply { text = agent.label }, 24)
                add(status, 2)
                add(action, 8)
                action.show(false)
            }

            fun checking() {
                status.text = "Checking…"
                action.show(false)
            }

            fun show(signedIn: Boolean?) {
                status.text = when (signedIn) {
                    true -> "Signed in"
                    false -> "Not signed in"
                    null -> "It could not be started"
                }
                action.show(signedIn != null)
                action.text = if (signedIn == true) "Sign out" else "Sign in"
                action.setOnClickListener {
                    if (signedIn == true) check(agent) { accounts.signOut(agent) } else signIn(agent)
                }
            }
        }
    }

    companion object {
        /** The name of the agent to sign in right away. */
        const val AGENT = "agent"
    }
}
