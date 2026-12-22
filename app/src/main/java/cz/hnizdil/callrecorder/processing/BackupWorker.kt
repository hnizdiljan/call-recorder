package cz.hnizdil.callrecorder.processing

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.backup.BackupScheduler
import cz.hnizdil.callrecorder.backup.BackupStart
import cz.hnizdil.callrecorder.i18n.tr
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Jediná úloha zálohy: projde celou frontu hovorů. */
class BackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val backup = (applicationContext as CallRecorderApp).container.backup
        driveWork(backup::run, backup::giveUp) {
            driveScheduler<BackupWorker>(applicationContext, "backup", WIFI_RETRY_S).enqueue(BackupStart.APPEND, true)
        }
    }
}

/** Obnova hovorů z Disku; záloha na ni nečeká. */
class RestoreWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val restore = (applicationContext as CallRecorderApp).container.restore
        driveWork(restore::run, restore::giveUp) {
            driveScheduler<RestoreWorker>(applicationContext, "restore", WIFI_RETRY_S).enqueue(BackupStart.APPEND, true)
        }
    }
}

private const val MAX_ATTEMPTS = 8
/** I s běhy, které zastavil systém (limit 10 minut, výpadek sítě). */
private const val MAX_RUNS = 20

/** Síť vypadla uprostřed úlohy; kratší čekání by na nespolehlivé Wi-Fi telefon budilo pořád dokola. */
private const val WIFI_RETRY_S = 600L

/** Omezení platí i při změně výchozí sítě uvnitř jedné úlohy. */
internal class BackupNetwork(val available: () -> Boolean) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BackupNetwork>
    var interrupted = false
        private set

    fun check() {
        if (!available()) {
            interrupted = true
            throw ServiceException.Temporary(tr("Čeká se na Wi-Fi s přístupem k internetu"))
        }
    }
}

private suspend fun CoroutineWorker.driveWork(
    run: suspend () -> Outcome, giveUp: suspend () -> Unit, waitForWifi: () -> Unit,
): ListenableWorker.Result {
    val store = (applicationContext as CallRecorderApp).container.backupStore
    val target = store.current()
    val requested = if (this is BackupWorker) target.enabled else target.restore != null
    if (!requested || target.account.isEmpty()) return ListenableWorker.Result.success()
    // Nahrávka, která se na pomalé síti nevejde do limitu jednoho běhu, by se posílala od začátku donekonečna.
    if (runAttemptCount >= MAX_RUNS) return ListenableWorker.Result.success().also { giveUp() }
    val manager = applicationContext.getSystemService(ConnectivityManager::class.java)
    val network = BackupNetwork {
        val active = manager?.getNetworkCapabilities(manager.activeNetwork)
        active != null && active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            active.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            active.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
    val outcome = when {
        !target.wifiOnly -> run()
        !network.available() -> {
            waitForWifi()
            return ListenableWorker.Result.success()
        }
        else -> withContext(network) { run() }
    }
    if (outcome != Outcome.RETRY) return ListenableWorker.Result.success()
    if (target.wifiOnly && (network.interrupted || !network.available())) {
        // Nová odložená úloha, čekání na síť nespotřebuje pokusy o přenos.
        waitForWifi()
        return ListenableWorker.Result.success()
    }
    if (runAttemptCount + 1 < MAX_ATTEMPTS) return ListenableWorker.Result.retry()
    // Neúspěch je zapsaný v aplikaci. Úloha sama skončí dobře, jinak by shodila i ty zařazené za ní.
    val current = store.current()
    if (current.account == target.account && current.oneDrive == target.oneDrive) giveUp()
    return ListenableWorker.Result.success()
}

/** Neměřená Wi-Fi s ověřeným internetem, i když přes ni běží VPN (ta se jinak v požadavku na síť vynechává). */
fun freeWifi(): NetworkRequest = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    .build()

/** Plánuje úlohu, která pracuje s Diskem; pod jedním jménem [name] běží vždy jen jedna. */
inline fun <reified W : CoroutineWorker> driveScheduler(context: Context, name: String, delaySeconds: Long = 0) = object : BackupScheduler {
    override fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(name)
    }

    override fun enqueue(mode: BackupStart, wifiOnly: Boolean) {
        val constraints = Constraints.Builder().apply {
            if (wifiOnly) {
                setRequiredNetworkRequest(freeWifi(), NetworkType.UNMETERED)
            } else setRequiredNetworkType(NetworkType.CONNECTED)
        }.build()
        val request = OneTimeWorkRequestBuilder<W>()
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        val policy = when (mode) {
            BackupStart.APPEND -> ExistingWorkPolicy.APPEND_OR_REPLACE
            BackupStart.RESTART -> ExistingWorkPolicy.REPLACE
            BackupStart.KEEP -> ExistingWorkPolicy.KEEP
        }
        WorkManager.getInstance(context).enqueueUniqueWork(name, policy, request)
    }
}
