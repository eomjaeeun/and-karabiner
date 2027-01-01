package dev.andkarabiner.app.direct

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import dev.andkarabiner.app.MainActivity
import dev.andkarabiner.app.R
import dev.andkarabiner.app.Store

/** Takes the pairing code in a notification, because the system's dialog closes when the user leaves it for this app. */
class PairingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(CODE)?.toString() ?: return
        Store.init(context)
        Direct.init(context)
        show(context, context.getString(R.string.pairing_working), asks = false)
        val pending = goAsync()
        Direct.pair(code) {
            val problem = Direct.problem
            val text = if (problem == null) context.getString(R.string.pairing_done) else context.problemText(problem)
            show(context, text, asks = problem != null)
            pending.finish()
        }
    }

    companion object {
        private const val CODE = "code"
        private const val CHANNEL = "pairing"
        private const val ID = 1

        fun ask(context: Context) = show(context, context.getString(R.string.pairing_ask), asks = true)

        private fun show(context: Context, text: String, asks: Boolean) {
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.pairing_channel), NotificationManager.IMPORTANCE_HIGH),
            )
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
            if (asks) {
                val intent = Intent(context, PairingReceiver::class.java)
                // Mutable, as the system adds the typed text.
                val reply = PendingIntent.getBroadcast(context, 1, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val label = context.getString(R.string.pairing_enter)
                notification.addAction(
                    Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_notification), label, reply)
                        .addRemoteInput(RemoteInput.Builder(CODE).setLabel(label).build()).build(),
                )
            }
            manager.notify(ID, notification.build())
        }
    }
}

fun Context.problemText(problem: Direct.Problem): String = getString(
    when (problem) {
        Direct.Problem.NO_WIFI -> R.string.problem_no_wifi
        Direct.Problem.NO_PAIRING_PORT -> R.string.problem_no_pairing_port
        Direct.Problem.WRONG_CODE -> R.string.problem_wrong_code
        Direct.Problem.NO_DEBUGGING -> R.string.problem_no_debugging
        Direct.Problem.NOT_PAIRED -> R.string.problem_not_paired
        Direct.Problem.NOT_STARTED -> R.string.problem_not_started
    },
)

/** After a reboot, starts again once the phone is on Wi-Fi, if the user allowed that. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Store.init(context)
        Direct.init(context)
        if (!Direct.wanted || !Direct.startsAfterReboot) return
        val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        context.getSystemService(JobScheduler::class.java)
            .schedule(JobInfo.Builder(1, ComponentName(context, StartJob::class.java)).setRequiredNetwork(wifi).build())
    }
}

class StartJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Store.init(this)
        Direct.init(this)
        Direct.resume { jobFinished(params, Direct.status != Direct.Status.ON) }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
