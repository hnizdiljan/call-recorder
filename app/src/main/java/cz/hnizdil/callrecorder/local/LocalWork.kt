package cz.hnizdil.callrecorder.local

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.R
import cz.hnizdil.callrecorder.i18n.tr
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal const val LOCAL_CHANNEL = "local"
private const val TAG = "model"

/** Oznámení, se kterým dlouhá práce běží na popředí: systém ji jinak po 10 minutách zastaví. */
internal fun Context.foreground(id: Int, title: String, progress: Int? = null, processing: Boolean): ForegroundInfo {
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel(LOCAL_CHANNEL, tr("Přepis a stahování v telefonu"), NotificationManager.IMPORTANCE_LOW))
    val notification = Notification.Builder(this, LOCAL_CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_call)
        .setContentTitle(title)
        .setOngoing(true)
        .apply { if (progress != null) setProgress(100, progress, false) }
        .build()
    val type = when {
        !processing -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        Build.VERSION.SDK_INT >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    }
    return ForegroundInfo(id, notification, type)
}

/** Stav stahování jednoho modelu pro nastavení. */
data class DownloadState(val running: Boolean, val done: Long, val total: Long, val error: String?) {
    val percent: Int get() = if (total > 0) (done * 100 / total).toInt() else 0
}

/** Stahování modelů na pozadí, přes Wi-Fi; přerušené naváže, kde skončilo. */
class ModelDownloads(private val context: Context, private val store: ModelStore) {
    private val work get() = WorkManager.getInstance(context)

    fun start(model: LocalModel, restart: Boolean = true) {
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL to model.id))
            .setConstraints(Constraints(requiredNetworkType = NetworkType.UNMETERED, requiresStorageNotLow = true))
            .addTag(TAG).addTag("$TAG:${model.id}")
            .build()
        work.enqueueUniqueWork("$TAG-${model.id}", if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
    }

    fun cancel(model: LocalModel) {
        work.cancelUniqueWork("$TAG-${model.id}")
    }

    fun delete(model: LocalModel) {
        cancel(model)
        store.delete(model)
    }

    /** Stahování podle id modelu; hotová a zrušená v mapě nejsou, chyba zůstane do dalšího pokusu. */
    val states: Flow<Map<String, DownloadState>> = WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG).map { infos ->
        infos.mapNotNull { info ->
            val id = info.tags.firstOrNull { it.startsWith("$TAG:") }?.removePrefix("$TAG:") ?: return@mapNotNull null
            val model = LocalModels.byId(id) ?: return@mapNotNull null
            when (info.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED -> id to DownloadState(
                    info.state == WorkInfo.State.RUNNING,
                    info.progress.getLong(ModelDownloadWorker.KEY_DONE, store.downloadedBytes(model)), store.totalBytes(model), null,
                )
                WorkInfo.State.FAILED -> id to DownloadState(
                    false, store.downloadedBytes(model), store.totalBytes(model),
                    info.outputData.getString(ModelDownloadWorker.KEY_ERROR) ?: tr("Stažení se nepovedlo"),
                )
                else -> null
            }
        }.toMap()
    }
}

class ModelDownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as CallRecorderApp).container
        val model = LocalModels.byId(inputData.getString(KEY_MODEL).orEmpty()) ?: return Result.failure()
        val title = tr("Stahuje se model {0}", model.name)
        runCatching { setForeground(applicationContext.foreground(NOTIFICATION, title, 0, processing = false)) }
        var shown = -1
        return try {
            container.modelDownloader.download(model) { done, total ->
                val percent = (done * 100 / total).toInt()
                if (percent != shown) {
                    shown = percent
                    setProgressAsync(workDataOf(KEY_DONE to done))
                    runCatching { setForegroundAsync(applicationContext.foreground(NOTIFICATION, title, percent, processing = false)) }
                }
            }
            // První stažený model se rovnou použije.
            container.azureStore.update {
                when {
                    model.family == ModelFamily.GEMMA -> if (container.modelStore.isReady(it.summaryModel)) it else it.copy(summaryModel = model.id)
                    container.modelStore.isReady(it.localModel) -> it
                    else -> it.copy(localModel = model.id)
                }
            }
            // Hovory čekající na model se teď přepíšou.
            val settings = container.azureStore.current()
            if (settings.transcribesLocally) runCatching { container.transcription.reroute() }
            if (settings.summarizesInPhone) runCatching { container.summaries.reroute() }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelCorruptedException) {
            Result.failure(workDataOf(KEY_ERROR to tr("Soubor se nestáhl správně. Zkuste to znovu.")))
        } catch (e: NoSpaceException) {
            Result.failure(workDataOf(KEY_ERROR to tr("V telefonu je málo místa. Něco smažte a zkuste to znovu.")))
        } catch (e: IOException) {
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry()
            else Result.failure(workDataOf(KEY_ERROR to tr("Stahování se opakovaně přerušilo.")))
        }
    }

    companion object {
        const val KEY_MODEL = "model"
        const val KEY_DONE = "done"
        const val KEY_ERROR = "error"
        private const val NOTIFICATION = 7_001
        private const val MAX_ATTEMPTS = 10
    }
}
