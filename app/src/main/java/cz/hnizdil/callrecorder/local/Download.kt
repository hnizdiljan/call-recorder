package cz.hnizdil.callrecorder.local

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.app.NotificationCompat
import androidx.work.*
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request

fun foreground(ctx: Context, id: UUID, title: String, percent: Int? = null): ForegroundInfo {
    val channel = "models"
    ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(channel, "Místní zpracování", NotificationManager.IMPORTANCE_LOW)
    )
    val notification = NotificationCompat.Builder(ctx, channel).setContentTitle(title)
        .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).setOnlyAlertOnce(true)
        .apply {
            if (percent != null) {
                setProgress(100, percent, percent >= 100)
                setContentText(if (percent >= 100) "Ověřuji soubory…" else "$percent %")
                addAction(android.R.drawable.ic_menu_close_clear_cancel, "Zrušit", WorkManager.getInstance(ctx).createCancelPendingIntent(id))
            }
        }.build()
    return ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
}

fun Model.enqueue(ctx: Context, wifi: Boolean) {
    val request = OneTimeWorkRequestBuilder<ModelWorker>()
        .addTag(if (wifi) "model-wifi" else "model-any")
        .setConstraints(Constraints(requiredNetworkType = if (wifi) NetworkType.UNMETERED else NetworkType.CONNECTED))
        .setInputData(workDataOf("model" to name, "wifi" to wifi)).build()
    WorkManager.getInstance(ctx).enqueueUniqueWork(workName, ExistingWorkPolicy.KEEP, request)
}

class ModelWorker(private val ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val model = Model.entries.firstOrNull { it.name == inputData.getString("model") }
            ?: return@withContext failure("Tento model už není v nabídce.")
        model.download.withLock {
            if (model.ready(ctx)) return@withLock Result.success()
            val manager = ctx.getSystemService(ConnectivityManager::class.java)
            val client = OkHttpClient.Builder().followSslRedirects(false).readTimeout(60, TimeUnit.SECONDS)
            if (inputData.getBoolean("wifi", true)) {
                val network = manager.activeNetwork
                if (network == null || manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
                    return@withLock Result.retry()
                }
                client.socketFactory(network.socketFactory).dns { network.getAllByName(it).toList() }
            }
            if (!model.fits(ctx)) return@withLock failure("Málo místa, uvolněte alespoň 256 MB navíc.")
            try {
                suspend fun notifyProgress() {
                    val library = model.runtime?.takeIf { model.downloaded(ctx) == model.bytes && !it.ready(ctx) }
                    val percent = if (library != null) library.downloaded(ctx) * 100 / library.packed
                        else model.downloaded(ctx) * 100 / model.bytes
                    setForeground(foreground(ctx, id, "Stahování · ${library?.title ?: model.title}", percent.toInt()))
                }
                notifyProgress()
                val http = client.build()
                suspend fun trackDownload(block: suspend () -> Unit) {
                    val updates = launch {
                        while (isActive) {
                            delay(1500)
                            notifyProgress()
                        }
                    }
                    try {
                        block()
                    } finally {
                        updates.cancelAndJoin()
                    }
                    notifyProgress()
                }
                if (model.onnx != null) {
                    val store = ModelStore(File(ctx.noBackupFilesDir, "models"))
                    trackDownload { ModelDownloader(store, http).download(model.onnx) }
                } else {
                    val part = model.parts(ctx).single()
                    if (!part.ready) {
                        val temp = part.partial
                        temp.parentFile!!.mkdirs()
                        if (temp.length() > part.bytes && !temp.delete()) throw IOException()
                        if (temp.length() < part.bytes) {
                            trackDownload { transfer(http, "https://huggingface.co/${part.source}", temp, part.bytes) }
                        }
                        if (!verified(temp, part.bytes, part.sha)) {
                            temp.delete()
                            throw ModelCorruptedException(part.target.name)
                        }
                        ensureActive()
                        if (!temp.renameTo(part.target)) throw IOException()
                    }
                }
                model.runtime?.let { runtime ->
                    model.withRuntimeLock { trackDownload { runtime.install(ctx, http) } }
                }
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeIntegrityException) {
                failure("Knihovna neprošla kontrolou. Zkuste stažení znovu.")
            } catch (_: ModelCorruptedException) {
                failure("Kontrolní součet nesouhlasí. Stáhněte model znovu.")
            } catch (_: IOException) {
                if (runAttemptCount < 5) Result.retry() else failure("Stahování přerušeno. Zkuste pokračovat.")
            } catch (_: IllegalStateException) {
                failure("Android stahování nepovolil. Spusťte ho znovu z aplikace.")
            }
        }
    }

    private fun failure(reason: String) = Result.failure(workDataOf("reason" to reason))
}

internal suspend fun transfer(client: OkHttpClient, url: String, part: File, bytes: Long,
    offset: Long = 0, archiveSize: Long = bytes,
) {
    val start = part.length()
    val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
    if (offset > 0) request.header("Range", "bytes=${offset + start}-${offset + bytes - 1}")
    else if (start > 0) request.header("Range", "bytes=$start-")
    client.newCall(request.build()).execute().use { response ->
        if (response.code == 416 && start > 0) {
            response.close()
            if (!part.delete()) throw IOException()
            return transfer(client, url, part, bytes, offset, archiveSize)
        }
        val append = response.code == 206
        if (append) {
            if (response.header("Content-Range") != "bytes ${offset + start}-${offset + bytes - 1}/$archiveSize") throw IOException()
        } else if (offset != 0L || response.code != 200) throw IOException()
        var size = if (append) start else 0L
        val source = response.body.byteStream()
        java.io.FileOutputStream(part, append).use { output ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = source.read(buffer)
                if (count < 0) break
                size += count
                if (size > bytes) throw IOException()
                output.write(buffer, 0, count)
            }
            if (size != bytes) throw IOException()
        }
    }
}

internal suspend fun verified(file: File, bytes: Long, sha: String): Boolean {
    if (file.length() != bytes) return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(256 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().toHexString() == sha
}
