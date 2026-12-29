package sh.superspace.android

import android.content.Context
import org.json.JSONObject

/** What the app itself remembers. The pairing key isn't here: only the page's own storage has it. */
class Prefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("superspace", Context.MODE_PRIVATE)

    var host: HostAddress?
        get() = prefs.getString("host", null)?.let(::HostAddress)
        set(value) = prefs.edit().putString("host", value?.origin).remove("lastAlert").apply()

    /** The accounts screen comes up by itself once, before the first session on this phone. */
    var accountsShown: Boolean
        get() = prefs.getBoolean("accountsShown", false)
        set(value) = prefs.edit().putBoolean("accountsShown", value).apply()

    var alertsOn: Boolean
        get() = prefs.getBoolean("alertsOn", false)
        set(value) = prefs.edit().putBoolean("alertsOn", value).apply()

    var lastAlert: AlertState?
        get() = prefs.getString("lastAlert", null)?.let(::readAlertState)
        set(value) = prefs.edit().putString("lastAlert", value?.let(::writeAlertState)).apply()
}

fun readAlertState(json: String): AlertState? = try {
    val o = JSONObject(json)
    AlertState(
        boot = o.getString("boot"),
        waiting = o.getInt("waiting"),
        blockers = o.getInt("blockers"),
        goals = o.getInt("goals"),
        goal = if (o.has("goal")) o.getString("goal") else null,
    )
} catch (_: org.json.JSONException) {
    null
}

private fun writeAlertState(s: AlertState): String = JSONObject()
    .put("boot", s.boot).put("waiting", s.waiting).put("blockers", s.blockers)
    .put("goals", s.goals).put("goal", s.goal).toString()
