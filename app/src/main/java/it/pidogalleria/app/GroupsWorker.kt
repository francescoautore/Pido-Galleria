package it.pidogalleria.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters

/**
 * Confronto dei file (ricerca dei duplicati) in background. Continua anche quando l'app viene
 * chiusa e al termine invia una notifica.
 */
class GroupsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("scan", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("groups_running", true).apply()
        // Il servizio in primo piano tiene vivo il confronto ad app chiusa. Se Android non lo
        // consente in questo momento, il lavoro prosegue comunque come attività normale.
        runCatching { setForeground(Notifications.progressInfo(applicationContext, "Ricerca dei duplicati in corso")) }
        return try {
            val result = GroupsStore.computeAndSave(applicationContext)
            prefs.edit().putBoolean("groups_running", false).putLong("groups_stamp", System.currentTimeMillis()).apply()
            Notifications.comparisonDone(applicationContext, result)
            Result.success()
        } catch (e: Exception) {
            prefs.edit().putBoolean("groups_running", false).apply()
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        Notifications.progressInfo(applicationContext, "Ricerca dei duplicati in corso")

    companion object {
        const val NAME = "pido-groups"

        fun enqueue(context: Context) {
            context.getSharedPreferences("scan", Context.MODE_PRIVATE).edit().putBoolean("groups_running", true).apply()
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<GroupsWorker>().build()
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}

internal object Notifications {
    private const val PROGRESS_CHANNEL = "pido-file-scan"
    private const val RESULT_CHANNEL = "pido-results"
    const val PROGRESS_ID = 4102
    private const val RESULT_ID = 4103
    const val SENSITIVE_ID = 4104
    const val CHILD_ID = 4105
    const val JUNK_ID = 4106

    private fun channels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(PROGRESS_CHANNEL, "Scansione Pido Galleria", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(RESULT_CHANNEL, "Risultati del confronto", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun progressInfo(context: Context, text: String): ForegroundInfo {
        channels(context)
        val notification = NotificationCompat.Builder(context, PROGRESS_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Pido Galleria")
            .setContentText(text)
            .setProgress(0, 0, true)
            .setContentIntent(openApp(context))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        return ForegroundInfo(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    fun comparisonDone(context: Context, result: GroupsResult) {
        val duplicates = result.groups.filter { it.type != GroupType.SCREENSHOTS && it.type != GroupType.SOCIAL_VIDEOS }
        val files = duplicates.sumOf { it.files.size }
        val text = if (duplicates.isEmpty()) "Nessun duplicato trovato. Tocca per aprire."
        else "Trovati ${duplicates.size} gruppi di duplicati ($files file). Tocca per rivederli."
        show(context, "Confronto completato", text)
    }

    fun show(context: Context, title: String, text: String, id: Int = RESULT_ID) {
        channels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val notification = NotificationCompat.Builder(context, RESULT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }
}
