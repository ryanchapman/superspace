package sh.superspace.android

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Keeps one quiet connection to the host, on this phone or on the Mac, and tells the user when an
 * agent needs them. This replaces browser push, which on Android needs Google Play services. Notifications
 * never say which agent or what about, and the stream itself doesn't either.
 */
class AlertService : Service() {
    private lateinit var prefs: Prefs
    private lateinit var notifications: NotificationManager
    private lateinit var wakeLock: PowerManager.WakeLock

    private var worker: Thread? = null
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var lastHeard = 0L
    @Volatile private var stopped = false
    @Volatile private var shown = CONNECTING

    /** Released to end a wait between attempts early. */
    private val retryNow = Semaphore(0)

    private val networkBack = object : ConnectivityManager.NetworkCallback() {
        private var current: Network? = null

        override fun onAvailable(network: Network) {
            // The first call only names the network the worker is already using.
            if (current != null) reconnect()
            current = network
        }
    }

    private val phoneHostChanged = { state: PhoneHost.State -> if (state is PhoneHost.State.Ready) reconnect() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        prefs = Prefs(this)
        notifications = getSystemService(NotificationManager::class.java)
        createChannels(notifications)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "superspace:alerts")
        wakeLock.setReferenceCounted(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(WATCHING_ID, watching(shown), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (_: IllegalStateException) {
            // Android restarted the app in the background but its battery use is restricted.
            // Alerts come back when the app is next opened.
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker == null) {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkBack)
            PhoneHost.listen(phoneHostChanged)
            worker = Thread(::run, "alerts").apply { start() }
        } else if (SystemClock.elapsedRealtime() - lastHeard > QUIET_MS) {
            reconnect()
        }
        scheduleCheck()
        return START_STICKY
    }

    override fun onDestroy() {
        stopped = true
        PhoneHost.forget(phoneHostChanged)
        getSystemService(AlarmManager::class.java).cancel(checkIntent())
        if (worker != null) getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkBack)
        reconnect()
        if (wakeLock.isHeld) wakeLock.release()
    }

    /** Drops the connection, if any, and tries again at once. */
    private fun reconnect() {
        retryNow.release()
        // Closing a socket is network work, which the main thread may not do.
        connection?.let { c -> Thread { c.disconnect() }.start() }
    }

    private fun run() {
        var wait = MIN_WAIT_S
        while (!stopped) {
            val host = prefs.host ?: break
            wakeLock.acquire(CONNECT_WAKE_MS)
            retryNow.drainPermits()
            val unreachable = if (host.isPhone) NOT_RUNNING else UNREACHABLE
            val problem = try {
                if (listen(host) { wait = MIN_WAIT_S }) unreachable else OLD_HOST
            } catch (_: IOException) {
                unreachable
            } catch (_: SecurityException) {
                // GrapheneOS: the owner took away the app's Network permission.
                NO_NETWORK_PERMISSION
            }
            if (stopped) break
            show(problem)
            if (wakeLock.isHeld) wakeLock.release()
            if (retryNow.tryAcquire(wait, TimeUnit.SECONDS)) wait = MIN_WAIT_S else wait = minOf(wait * 2, MAX_WAIT_S)
        }
    }

    /** Follows the stream until it breaks. False if the host has no such stream (it needs an update). */
    private fun listen(host: HostAddress, onConnected: () -> Unit): Boolean {
        val phone = PhoneHost.state as? PhoneHost.State.Ready
        if (host.isPhone && phone == null) throw IOException("not running")
        val c = URL(host.origin + "/api/alerts/stream").openConnection() as HttpURLConnection
        connection = c
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = QUIET_MS.toInt()
            c.setRequestProperty("Accept", "text/event-stream")
            if (host.isPhone) c.setRequestProperty("Cookie", readCookie(phone!!.pairingKey))
            if (c.responseCode == 404) return false
            if (c.responseCode != 200) throw IOException("status ${c.responseCode}")
            onConnected()
            show(if (host.isPhone) WATCHING else CONNECTED)
            val parser = EventParser()
            c.inputStream.bufferedReader().use { reader ->
                while (!stopped) {
                    val line = reader.readLine() ?: return true
                    lastHeard = SystemClock.elapsedRealtime()
                    // The phone may be asleep: stay awake long enough to handle what woke it.
                    wakeLock.acquire(EVENT_WAKE_MS)
                    val (event, data) = parser.line(line) ?: continue
                    if (event == "alerts") readAlertState(data)?.let(::handle)
                }
            }
            return true
        } finally {
            connection = null
            c.disconnect()
        }
    }

    private fun handle(state: AlertState) {
        val change = alertChange(prefs.lastAlert, state)
        prefs.lastAlert = state
        if (change.clear) notifications.cancel(NEEDS_YOU_ID)
        if (change.needsYou) notifications.notify(NEEDS_YOU_ID, alert(this, needsYouText(state.waiting)))
        change.goal?.let { notifications.notify(GOAL_ID, alert(this, goalText(it))) }
    }

    private fun show(text: String) {
        shown = text
        if (!stopped) notifications.notify(WATCHING_ID, watching(text))
    }

    private fun watching(text: String): Notification = Notification.Builder(this, WATCHING_CHANNEL)
        .setSmallIcon(R.drawable.ic_alert)
        .setContentTitle(text)
        .setContentIntent(openApp(this))
        .setOngoing(true)
        .setShowWhen(false)
        .build()

    /** Timers stand still while the phone sleeps, so an alarm checks now and then that the connection is alive. */
    private fun scheduleCheck() {
        getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + CHECK_MS,
            checkIntent(),
        )
    }

    private fun checkIntent(): PendingIntent = PendingIntent.getForegroundService(
        this, 0, Intent(this, AlertService::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val WATCHING_CHANNEL = "watching"
        private const val ALERTS_CHANNEL = "alerts"
        private const val WATCHING_ID = 1
        private const val NEEDS_YOU_ID = 2
        private const val GOAL_ID = 3

        private const val CONNECTING = "Connecting"
        private const val CONNECTED = "Connected to your Mac"
        private const val WATCHING = "Watching for agents that need you"
        private const val NOT_RUNNING = "Superspace isn’t running on this phone"
        private const val UNREACHABLE = "Can’t reach your Mac. Check Tailscale."
        private const val OLD_HOST = "Update Superspace on your Mac to get alerts"
        private const val NO_NETWORK_PERMISSION = "Superspace isn’t allowed to use the network"

        /** The host pings every 4 minutes (ALERT_PING_MS in server/main.ts). */
        private const val QUIET_MS = 5 * 60_000L
        private const val CHECK_MS = 15 * 60_000L
        private const val MIN_WAIT_S = 5L
        private const val MAX_WAIT_S = 15 * 60L
        private const val CONNECT_WAKE_MS = 30_000L
        private const val EVENT_WAKE_MS = 5_000L

        /** Starts or stops the service to match the settings. */
        fun sync(context: Context) {
            val prefs = Prefs(context)
            val intent = Intent(context, AlertService::class.java)
            if (prefs.alertsOn && prefs.host != null) {
                try {
                    context.startForegroundService(intent)
                } catch (_: IllegalStateException) {
                    // Not allowed from the background right now; opening the app does it.
                }
            } else {
                context.stopService(intent)
            }
        }

        fun test(context: Context) {
            val notifications = context.getSystemService(NotificationManager::class.java)
            createChannels(notifications)
            notifications.notify(NEEDS_YOU_ID, alert(context, "Alerts work on this phone"))
        }

        fun createChannels(notifications: NotificationManager) {
            notifications.createNotificationChannel(
                NotificationChannel(ALERTS_CHANNEL, "Agents that need you", NotificationManager.IMPORTANCE_HIGH),
            )
            notifications.createNotificationChannel(
                NotificationChannel(WATCHING_CHANNEL, "Connection for alerts", NotificationManager.IMPORTANCE_MIN),
            )
        }

        private fun alert(context: Context, text: String): Notification =
            Notification.Builder(context, ALERTS_CHANNEL)
                .setSmallIcon(R.drawable.ic_alert)
                .setContentTitle(text)
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                // Nothing in it is private, so it may show on the lock screen.
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build()
    }
}
