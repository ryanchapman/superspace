package sh.superspace.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Brings the phone's host and alerts back after the phone restarts or the app is updated. */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            HostService.sync(context)
            AlertService.sync(context)
        }
    }
}
