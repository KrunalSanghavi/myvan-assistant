package io.github.krunalsanghavi.myvan.service.logger

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.bluetooth.BluetoothDevice
import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Trigger 1, the primary one (section 3): Android wakes the app when the paired adapter appears.
 * The app asks to be told after the owner picks the adapter (`startObservingDevicePresence`).
 */
class AdapterPresenceService : CompanionDeviceService() {
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        LoggerController.autoStart(this, "the adapter appeared")
    }
}

/**
 * Trigger 2 (section 3): the phone joined the van's own Bluetooth (HandsFreeLink). `ACL_CONNECTED` is one of
 * the few broadcasts an app can still receive in the background, so this costs no battery.
 */
class HeadUnitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        val unit = LoggerController.config?.headUnit ?: return
        if (device.address.equals(unit.address, ignoreCase = true)) LoggerController.autoStart(context, "joined ${unit.name}")
    }
}

/**
 * Trigger 3, for a van whose USB port is off when the van is (section 3, van test item 8). "Charger connected"
 * can't be received in the background, so a job that runs once the phone is charging stands in for it. It may
 * run a minute or two after charging starts.
 */
class ChargingJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        LoggerController.autoStart(this, "the phone started charging")
        return false
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val ID = 85

        /**
         * Waits for charging. After a session it waits 30 minutes first, so a port that is always on
         * doesn't start a new session as soon as the last one ends.
         */
        fun schedule(context: Context, afterSession: Boolean = false) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            val job = JobInfo.Builder(ID, ComponentName(context, ChargingJob::class.java))
                .setRequiresCharging(true)
                .apply { if (afterSession) setMinimumLatency(30 * 60 * 1000L) }
                .build()
            js.schedule(job)
        }

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java)?.cancel(ID)
        }
    }
}
