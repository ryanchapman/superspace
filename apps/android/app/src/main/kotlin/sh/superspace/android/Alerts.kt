package sh.superspace.android

/** One state from the host's /api/alerts/stream (server/alertFeed.ts): counters, never content. */
data class AlertState(
    val boot: String,
    val waiting: Int,
    val blockers: Int,
    val goals: Int,
    val goal: String?,
)

/** What a new state means for the phone, given the last one it saw (kept across restarts of the app). */
data class AlertChange(
    /** Show or refresh "needs your input", with a sound. */
    val needsYou: Boolean,
    /** Take "needs your input" away: it was answered, here or elsewhere. */
    val clear: Boolean,
    val goal: String?,
)

fun alertChange(last: AlertState?, now: AlertState): AlertChange {
    // After a host restart the counters start over. Whatever waits then may be new, so say so;
    // goals from before are not repeated.
    val sameHost = last?.boot == now.boot
    val newBlocker = if (sameHost) now.blockers > last!!.blockers else true
    return AlertChange(
        needsYou = now.waiting > 0 && newBlocker,
        clear = now.waiting == 0,
        goal = now.goal.takeIf { now.goals > (if (sameHost) last!!.goals else 0) },
    )
}

fun needsYouText(waiting: Int): String =
    if (waiting == 1) "An agent needs your input" else "$waiting agents need your input"

fun goalText(goal: String): String =
    if (goal == "finished") "A goal finished" else "A goal needs your attention"

/** Reads server-sent events one line at a time; returns (event, data) when one is complete. */
class EventParser {
    private var event = ""
    private val data = StringBuilder()

    fun line(line: String): Pair<String, String>? {
        when {
            line.isEmpty() -> {
                val done = if (event.isEmpty() && data.isEmpty()) null else event to data.toString()
                event = ""
                data.setLength(0)
                return done
            }
            line.startsWith("event:") -> event = line.substring(6).trim()
            line.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.substring(5).trim())
            }
        }
        return null
    }
}
