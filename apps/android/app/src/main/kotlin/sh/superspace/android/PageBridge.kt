package sh.superspace.android

import android.net.Uri
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import org.json.JSONException
import org.json.JSONObject

/**
 * The page's line to the app (web/src/android.ts). It is a message port given only to the host's
 * own top page: unlike addJavascriptInterface, frames holding agent-made content never see it.
 */
class PageBridge(private val web: WebView, private val actions: Actions) {

    interface Actions {
        /** Fingerprint or screen lock. Calls back with null when confirmed, else why not. */
        fun confirm(done: (error: String?) -> Unit)
        fun alertsOn(): Boolean
        fun setAlerts(on: Boolean, done: (error: String?) -> Unit)
        fun testAlert()
        fun signIn(agent: Agent)
    }

    private var port: WebMessagePort? = null

    fun connect(host: HostAddress) {
        disconnect()
        val (ours, theirs) = web.createWebMessageChannel()
        port = ours
        ours.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                message.data?.let { answer(port, it) }
            }
        })
        web.postWebMessage(WebMessage(HELLO, arrayOf(theirs)), Uri.parse(host.origin))
    }

    fun disconnect() {
        port?.close()
        port = null
    }

    private fun answer(from: WebMessagePort, text: String) {
        val (id, method) = try {
            JSONObject(text).let { it.getInt("id") to it.getString("method") }
        } catch (_: JSONException) {
            return
        }
        val reply = { error: String? ->
            // The page may have been reloaded while the user was deciding.
            if (from === port) {
                val body = JSONObject().put("id", id).put("ok", error == null).put("on", actions.alertsOn())
                if (error != null) body.put("error", error)
                from.postMessage(WebMessage(body.toString()))
            }
        }
        when (method) {
            "confirm" -> actions.confirm(reply)
            "alerts" -> reply(null)
            "alerts-on" -> actions.setAlerts(true, reply)
            "alerts-off" -> actions.setAlerts(false, reply)
            "alerts-test" -> {
                actions.testAlert()
                reply(null)
            }
            "sign-in-claude", "sign-in-codex" -> {
                actions.signIn(if (method == "sign-in-codex") Agent.CODEX else Agent.CLAUDE)
                reply(null)
            }
            else -> reply("This version of the app can’t do that. Update it.")
        }
    }

    private companion object {
        const val HELLO = "superspace:android"
    }
}
