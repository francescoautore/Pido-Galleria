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
            if (!MediaScanner.hasStorageAccess(applicationContext)) {
                prefs.edit().putBoolean("running", false).putString("last_error", "Concedi l’accesso a tutti i file nelle Impostazioni").apply()
                return Result.failure()
            }
            runCatching { setForeground(Notifications.progressInfo(applicationContext, "Scansione locale dei file in corso")) }
            // Durante la scansione non si spostano file: l'analisi delle immagini riparte dopo.
            SensitiveWorker.cancel(applicationContext)
            val db = AppDatabase.get(applicationContext)
            // "Ricomincia da capo": si ricalcola tutto (impronte comprese), le spunte "Mantieni" restano.
            val full = inputData.getBoolean("full", false)
            val previous = db.mediaDao().getAll().associateBy({ it.uri }) { if (full) it.copy(sha256 = "") else it }
            val token = System.currentTimeMillis()
            val found = MediaScanner.scan(applicationContext, previous, token) { fraction, completed, total, stage ->
                prefs.edit()
                    .putFloat("progress_fraction", fraction)
                    .putInt("progress_current", completed)
                    .putInt("progress_total", total)
                    .putString("progress_stage", stage)
                    .apply()
            }
            // Un confronto avviato prima della scansione lavorerebbe su un catalogo vecchio.
            GroupsWorker.cancel(applicationContext)
            db.mediaDao().upsertAll(found)
            db.mediaDao().deleteNotSeen(token)
            prefs.edit()
                .putInt("last_count", found.size)
                .putFloat("progress_fraction", 1f)
                .putInt("progress_current", found.size)
                .putInt("progress_total", found.size)
                .putString("progress_stage", "Ricerca dei duplicati tra ${found.size} file…")
                .putBoolean("groups_running", true)
                .putLong("last_scan", token)
                .remove("last_error")
                .apply()
            // Il confronto prosegue qui, nello stesso lavoro in background: continua anche ad app
            // chiusa e al termine arriva una notifica.
            runCatching { setForeground(Notifications.progressInfo(applicationContext, "Ricerca dei duplicati tra ${found.size} file")) }
            val groups = runCatching { GroupsStore.computeAndSave(applicationContext) }.getOrNull()
            prefs.edit()
                .putBoolean("running", false)
                .putBoolean("groups_running", false)
                .putLong("groups_stamp", System.currentTimeMillis())
                .putString("progress_stage", "Scansione e confronto completati")
                .apply()
            if (groups != null) Notifications.comparisonDone(applicationContext, groups)
            else GroupsWorker.enqueue(applicationContext)
            // Poi la ricerca delle immagini sensibili (password, account, documenti).
            SensitiveWorker.enqueue(applicationContext)
            // E l'ascolto degli audio per trovare voci di bambini.
            ChildVoiceWorker.enqueue(applicationContext)
            // E la ricerca di immagini e video da buttare (meme, GIF, sfocate, video dei social…).
            JunkWorker.enqueue(applicationContext)
            Result.success(workDataOf("count" to found.size))
        } catch (e: SecurityException) {
            prefs.edit().putBoolean("running", false).putString("last_error", "Accesso ai file non disponibile: ${e.message ?: "permesso mancante"}").apply()
            Result.failure()
        } catch (e: Exception) {
            prefs.edit().putBoolean("running", false).putString("last_error", e.message ?: "Errore di scansione").apply()
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC_NAME = "pido-periodic-scan"
        private const val MANUAL_NAME = "pido-manual-scan"

        /** Ferma la scansione e le analisi in background (riprendono con la prossima scansione). */
        fun stopAll(context: Context) {
            val work = WorkManager.getInstance(context)
            work.cancelUniqueWork(MANUAL_NAME)
            GroupsWorker.cancel(context)
            SensitiveWorker.cancel(context)
            ChildVoiceWorker.cancel(context)
            JunkWorker.cancel(context)
            context.getSharedPreferences("scan", Context.MODE_PRIVATE).edit()
                .putBoolean("running", false)
                .putBoolean("groups_running", false)
                .putBoolean("sensitive_running", false)
                .putBoolean("child_running", false)
                .putBoolean("junk_running", false)
                .putBoolean("analyses_paused", true)
                .putFloat("progress_fraction", 0f)
                .putInt("progress_current", 0)
                .putInt("progress_total", 0)
                .putString("progress_stage", "Scansione fermata")
                .putString("sensitive_status", "Analisi fermata")
                .putString("child_status", "Ascolto fermato")
                .putString("junk_status", "Analisi fermata")
                .apply()
        }

        /** Ricomincia da capo: ferma tutto, cancella i risultati calcolati e riparte con una scansione completa. */
        suspend fun restartFromScratch(context: Context) {
            stopAll(context)
            listOf("groups-cache.bin", "child-voices.json", "junk.json").forEach { java.io.File(context.filesDir, it).delete() }
            // Le immagini sensibili già trovate restano; si rianalizzano tutte le altre.
            runCatching { SensitiveStore.update(context) { it.analyzed.clear() } }
            context.getSharedPreferences("scan", Context.MODE_PRIVATE).edit()
                .putLong("groups_stamp", System.currentTimeMillis())
                .putLong("child_stamp", System.currentTimeMillis())
                .putLong("junk_stamp", System.currentTimeMillis())
                .apply()
            scanNow(context, full = true)
        }

        fun scanNow(context: Context, full: Boolean = false) {
            context.getSharedPreferences("scan", Context.MODE_PRIVATE).edit()
                .putBoolean("analyses_paused", false)
                .putBoolean("running", true)
                .putFloat("progress_fraction", 0f)
                .putInt("progress_current", 0)
                .putInt("progress_total", 0)
                .putString("progress_stage", "Preparazione scansione")
                .remove("last_error")
                .apply()
            val request = OneTimeWorkRequestBuilder<ScanWorker>().setInputData(workDataOf("full" to full)).build()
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
