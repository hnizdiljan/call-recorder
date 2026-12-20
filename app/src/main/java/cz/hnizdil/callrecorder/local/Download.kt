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
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request

fun foreground(ctx: Context, id: UUID, title: String): ForegroundInfo {
    val channel = "models"
    ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(channel, "Místní zpracování", NotificationManager.IMPORTANCE_LOW)
    )
    val notification = NotificationCompat.Builder(ctx, channel).setContentTitle(title)
        .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).build()
    return ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
}

fun Model.enqueue(ctx: Context, wifi: Boolean) {
    val request = OneTimeWorkRequestBuilder<ModelWorker>()
        .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
        .setInputData(workDataOf("model" to name, "wifi" to wifi)).build()
    WorkManager.getInstance(ctx).enqueueUniqueWork(workName, ExistingWorkPolicy.KEEP, request)
}

class ModelWorker(private val ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val model = Model.valueOf(inputData.getString("model")!!)
        model.download.withLock {
            if (model.ready(ctx)) return@withLock Result.success()
            val manager = ctx.getSystemService(ConnectivityManager::class.java)
            val client = OkHttpClient.Builder().followSslRedirects(false)
            if (inputData.getBoolean("wifi", true)) {
                val network = manager.activeNetwork
                if (network == null || manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
                    return@withLock Result.retry()
                }
                client.socketFactory(network.socketFactory).dns { network.getAllByName(it).toList() }
            }
            if (!model.fits(ctx)) return@withLock failure("Málo místa, uvolněte alespoň 256 MB navíc.")
            try {
                setForeground(foreground(ctx, id, "Stahování · ${model.title}"))
                val part = model.partial(ctx)
                part.parentFile!!.mkdirs()
                if (part.length() < model.bytes) {
                    transfer(client.build(), "https://huggingface.co/${model.source}", part, model.bytes)
                }
                if (!verified(part, model.bytes, model.sha)) {
                    part.delete()
                    return@withLock failure("Kontrolní součet nesouhlasí. Stáhněte model znovu.")
                }
                ensureActive()
                if (!part.renameTo(model.file(ctx))) throw IOException()
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                if (runAttemptCount < 5) Result.retry() else failure("Stahování přerušeno. Zkuste pokračovat.")
            } catch (_: IllegalStateException) {
                failure("Android stahování nepovolil. Spusťte ho znovu z aplikace.")
            }
        }
    }

    private fun failure(reason: String) = Result.failure(workDataOf("reason" to reason))
}

internal suspend fun transfer(client: OkHttpClient, url: String, part: File, bytes: Long) {
    val start = part.length()
    val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
    if (start > 0) request.header("Range", "bytes=$start-")
    client.newCall(request.build()).execute().use { response ->
        val append = response.code == 206
        if (append) {
            if (response.header("Content-Range") != "bytes $start-${bytes - 1}/$bytes") throw IOException()
        } else if (response.code != 200) throw IOException()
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
