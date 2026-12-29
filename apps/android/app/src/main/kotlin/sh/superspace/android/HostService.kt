package sh.superspace.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.thread

/** The host inside this app, as the screens and [AlertService] see it. */
object PhoneHost {
    sealed interface State {
        data object Stopped : State
        data object Installing : State
        data object Starting : State

        /** The host this app started is the one that has the port. Only then may anything be sent there. */
        data class Ready(val pairingKey: String) : State
        data class Failed(val why: String) : State
    }

    @Volatile var state: State = State.Stopped
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(State) -> Unit>()

    /** One for the app's whole life: sessions keep its address when the host itself restarts. */
    val proxy: NetworkProxy by lazy { NetworkProxy() }

    fun set(now: State) {
        state = now
        main.post { for (listener in listeners) listener(now) }
    }

    /** Calls [listener] on the main thread with every change from now on. */
    fun listen(listener: (State) -> Unit) = listeners.add(listener)
    fun forget(listener: (State) -> Unit) = listeners.remove(listener)
}

/** Runs the Superspace host, and with it the agents, while the app isn't on screen. */
class HostService : Service() {
    private lateinit var runtime: Runtime
    private lateinit var wakeLock: PowerManager.WakeLock
    private var worker: Thread? = null
    @Volatile private var host: Process? = null
    @Volatile private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        current = this
        runtime = Runtime(this)
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "superspace:agents")
        wakeLock.setReferenceCounted(false)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Running on this phone", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (_: IllegalStateException) {
            // Started in the background while the app's battery use is restricted. Opening the app starts it.
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker == null) worker = thread(name = "host") { run() }
        return START_STICKY
    }

    override fun onDestroy() {
        stopping = true
        if (current === this) current = null
        if (PhoneHost.state !is PhoneHost.State.Failed) PhoneHost.set(PhoneHost.State.Stopped)
        host?.destroy()
        worker?.interrupt()
        // The worker may be about to start one more, so it goes first. A service that was started
        // again meanwhile cleans up by itself.
        thread {
            worker?.join(5000)
            if (current == null) runtime.stopAll()
        }
        if (wakeLock.isHeld) wakeLock.release()
    }

    private fun run() {
        try {
            // Leftovers of an earlier run would hold the port and the state folder.
            runtime.stopAll()
            PhoneHost.set(PhoneHost.State.Installing)
            runtime.install(assets::open)
        } catch (e: IOException) {
            return fail("It could not be unpacked: ${e.message}")
        } catch (e: android.system.ErrnoException) {
            return fail("It could not be unpacked: ${e.message}")
        }
        var quickFailures = 0
        while (!stopping) {
            PhoneHost.set(PhoneHost.State.Starting)
            val began = System.nanoTime()
            val last = try {
                follow(runtime.host(PhoneHost.proxy))
            } catch (e: IOException) {
                e.message.orEmpty()
            }
            if (stopping) return
            if (wakeLock.isHeld) wakeLock.release()
            val ranFor = (System.nanoTime() - began) / 1_000_000_000
            quickFailures = if (ranFor < 60) quickFailures + 1 else 1
            if (quickFailures >= 3) return fail(last)
            PhoneHost.set(PhoneHost.State.Starting)
            try {
                Thread.sleep(1000L * quickFailures)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    /** Follows the host until it ends; returns the last thing it said. */
    private fun follow(process: Process): String {
        host = process
        if (stopping) process.destroy()
        var last = ""
        var error: String? = null
        try {
            process.outputStream.close()
            process.inputStream.bufferedReader().forEachLine { line ->
                when {
                    line.startsWith("Superspace: http://") -> PhoneHost.set(PhoneHost.State.Ready(runtime.pairingKey()))
                    line == "Superspace agents: working" -> wakeLock.acquire(LONGEST_TURN_MS)
                    line == "Superspace agents: idle" -> if (wakeLock.isHeld) wakeLock.release()
                    "Error: " in line -> error = line.trim()
                    line.isNotBlank() -> last = line.trim()
                }
            }
        } catch (_: IOException) {
            // Stopped.
        }
        host = null
        val said = error ?: last.ifEmpty { "It ended without a message." }
        // Java reports a signal as 128 and its number. 31 is Android refusing a system call.
        val code = process.waitFor()
        val how = if (code > 128) "signal ${code - 128}" else "exit code $code"
        // Only the host's own start-up output, which never holds anything from a session.
        if (!stopping) Log.w("Superspace", "The host ended with $how: $said")
        return "$said ($how)"
    }

    private fun fail(why: String) {
        PhoneHost.set(PhoneHost.State.Failed(why.take(300)))
        stopSelf()
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(
            this, 0, Intent(this, HostService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_alert)
            .setContentTitle("Superspace is running on this phone")
            .setContentIntent(openApp(this))
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "host"
        private const val NOTIFICATION = 10
        private const val ACTION_STOP = "stop"

        @Volatile private var current: HostService? = null

        /** In case the host never says it is idle again. */
        private const val LONGEST_TURN_MS = 6 * 3_600_000L

        /** Runs the host if the phone is where the agents run, and stops it otherwise. */
        fun sync(context: Context) {
            val service = Intent(context, HostService::class.java)
            if (Prefs(context).host?.isPhone != true) {
                context.stopService(service)
                return
            }
            try {
                context.startForegroundService(service)
            } catch (_: IllegalStateException) {
                // Not allowed from the background right now; opening the app does it.
            }
        }
    }
}

fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
    context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
)
