package it.pidogalleria.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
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
            val db = AppDatabase.get(applicationContext)
            val previous = db.mediaDao().getAll().associateBy { it.uri }
            val token = System.currentTimeMillis()
            val found = MediaScanner.scan(applicationContext, previous, token)
            db.mediaDao().upsertAll(found)
            if (MediaScanner.hasImageAccess(applicationContext)) db.mediaDao().deleteNotSeen(token, "image")
            if (MediaScanner.hasAudioAccess(applicationContext)) db.mediaDao().deleteNotSeen(token, "audio")
            prefs.edit().putBoolean("running", false).putInt("last_count", found.size).putLong("last_scan", token).remove("last_error").apply()
            Result.success(workDataOf("count" to found.size))
        } catch (e: SecurityException) {
            prefs.edit().putBoolean("running", false).putString("last_error", "Permessi media non disponibili").apply()
            Result.failure()
        } catch (e: Exception) {
            prefs.edit().putBoolean("running", false).putString("last_error", e.message ?: "Errore di scansione").apply()
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC_NAME = "pido-periodic-scan"
        private const val MANUAL_NAME = "pido-manual-scan"

        fun scanNow(context: Context) {
            context.getSharedPreferences("scan", Context.MODE_PRIVATE)
                .edit().putBoolean("running", true).remove("last_error").apply()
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
            val request = PeriodicWorkRequestBuilder<ScanWorker>(12, TimeUnit.HOURS).setConstraints(constraints).build()
            work.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
