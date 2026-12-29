package sh.superspace.android

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText

/** Shown when there's no page to show: before a host is chosen, while it starts, or when it can't be reached. */
class StartView(context: Context, private val actions: Actions) : ColumnView(context) {

    interface Actions {
        fun runHere()
        fun scan()
        fun connect(address: String)
        fun retry()
        fun chooseAgain()
    }

    private val title = title()
    private val note = note()
    private val primary = button(filled = true)
    private val address = EditText(context).apply {
        hint = "your-mac.tailnet.ts.net"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO
        setSingleLine()
        setOnEditorActionListener { _, _, _ -> actions.connect(text.toString()); true }
    }
    private val connect = button(filled = false).apply {
        text = "Connect"
        setOnClickListener { actions.connect(address.text.toString()) }
    }
    private val secondary = button(filled = false)

    init {
        add(title, 0)
        add(note, 10)
        add(primary, 28)
        add(address, 24)
        add(connect, 8)
        add(secondary, 12)
    }

    fun showChoice() = show(
        "Superspace",
        "Agents can run on this phone, with your own Claude and ChatGPT plans. Or use this phone as a remote for Superspace on your Mac.",
        "Run on this phone" to actions::runHere,
        "Connect to a Mac" to { showPairing() },
    )

    fun showPairing(message: String? = null, typed: String = "") {
        show(
            "Connect to your Mac",
            message ?: "Turn on Tailscale on this phone. On your Mac, open Superspace, then Settings → Pair a device, and scan the code.",
            "Scan the code" to actions::scan,
            "Back" to actions::chooseAgain,
        )
        address.setText(typed)
        address.show(true)
        connect.show(true)
    }

    fun showUnreachable(host: HostAddress) = show(
        "Can’t reach your Mac",
        "Check that Tailscale is on, on this phone and on your Mac, and that the Mac is awake.\n\n" +
            host.origin.substringAfter("://"),
        "Try again" to actions::retry,
    )

    fun showPhone(state: PhoneHost.State) = when (state) {
        PhoneHost.State.Installing -> show("Getting ready", "Unpacking what the agents need. After an install or an update this takes a minute or two.")
        PhoneHost.State.Stopped -> show("Superspace is stopped", "Your sessions and files are still on this phone.", "Start" to actions::retry)
        is PhoneHost.State.Failed -> show("Superspace couldn’t start", state.why, "Try again" to actions::retry)
        else -> show("Starting", "Superspace is starting on this phone.")
    }

    private fun show(
        heading: String,
        text: String,
        first: Pair<String, () -> Unit>? = null,
        second: Pair<String, () -> Unit>? = null,
    ) {
        title.text = heading
        note.text = text
        for ((button, action) in listOf(primary to first, secondary to second)) {
            button.show(action != null)
            button.text = action?.first
            button.setOnClickListener { action?.second?.invoke() }
        }
        address.show(false)
        connect.show(false)
    }
}
