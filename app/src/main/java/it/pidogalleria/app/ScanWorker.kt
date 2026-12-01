package it.pidogalleria.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.Constraints
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("scan", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("running", true).apply()
        return try {
            if (!MediaScanner.hasStorageAccess(applicationContext)) {
                prefs.edit().putBoolean("running", false).putString("last_error", "Concedi l’accesso a tutti i file nelle Impostazioni").apply()
                return Result.failure()
            }
            setForeground(createForegroundInfo())
            val db = AppDatabase.get(applicationContext)
            val previous = db.mediaDao().getAll().associateBy { it.uri }
            val token = System.currentTimeMillis()
            val found = MediaScanner.scan(applicationContext, previous, token) { fraction, completed, total, stage ->
                prefs.edit()
                    .putFloat("progress_fraction", fraction)
                    .putInt("progress_current", completed)
                    .putInt("progress_total", total)
                    .putString("progress_stage", stage)
                    .apply()
            }
            db.mediaDao().upsertAll(found)
            db.mediaDao().deleteNotSeen(token)
            prefs.edit()
                .putBoolean("running", false)
                .putInt("last_count", found.size)
                .putFloat("progress_fraction", 1f)
                .putInt("progress_current", found.size)
                .putInt("progress_total", found.size)
                .putString("progress_stage", "Scansione completata")
                .putLong("last_scan", token)
                .remove("last_error")
                .apply()
            Result.success(workDataOf("count" to found.size))
        } catch (e: SecurityException) {
            prefs.edit().putBoolean("running", false).putString("last_error", "Accesso ai file non disponibile: ${e.message ?: "permesso mancante"}").apply()
            Result.failure()
        } catch (e: Exception) {
            prefs.edit().putBoolean("running", false).putString("last_error", e.message ?: "Errore di scansione").apply()
            Result.retry()
        }
    }

    private fun createForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Scansione Pido Galleria", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Pido Galleria")
            .setContentText("Scansione locale dei file in corso")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        private const val CHANNEL_ID = "pido-file-scan"
        private const val NOTIFICATION_ID = 4102
        private const val PERIODIC_NAME = "pido-periodic-scan"
        private const val MANUAL_NAME = "pido-manual-scan"

        fun scanNow(context: Context) {
            context.getSharedPreferences("scan", Context.MODE_PRIVATE).edit()
                .putBoolean("running", true)
                .putFloat("progress_fraction", 0f)
                .putInt("progress_current", 0)
                .putInt("progress_total", 0)
                .putString("progress_stage", "Preparazione scansione")
                .remove("last_error")
                .apply()
            val request = OneTimeWorkRequestBuilder<ScanWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(MANUAL_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun setBackgroundEnabled(context: Context, enabled: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!enabled) {
                work.cancelUniqueWork(PERIODIC_NAME)
                return
            }
            val constraints = Constraints.Builder().setRequiresBatteryNotLow(true).build()
            val request = PeriodicWorkRequestBuilder<ScanWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            work.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
