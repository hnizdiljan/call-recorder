package cz.hnizdil.callrecorder.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AppSettingsStore
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

fun interface OverviewNotifier {
    fun showOverview(overview: Overview)
}

/** Ranní přehled úkolů. Budík je nepřesný, o pár minut může přijít později; šetří tím baterii a nepotřebuje povolení. */
class Reminders(
    private val context: Context,
    private val settings: AppSettingsStore,
    private val summaries: SummaryDao,
    private val notifier: OverviewNotifier,
    private val now: () -> ZonedDateTime = ZonedDateTime::now,
) {
    private val lock = Mutex()

    /** Nastaví jen příští budík bez čtení databáze, ať ho pomalé otevření úložiště nikdy neztratí. */
    suspend fun scheduleAlarmOnly() = lock.withLock {
        val s = settings.current()
        scheduleAlarm(s)
    }

    /** Nastaví příští budík podle nastavení, nebo ho zruší. Přehled, který dnes ráno nestihl přijít, doručí. Lze volat opakovaně. */
    suspend fun schedule() = lock.withLock {
        val s = settings.current()
        val now = now()
        val next = scheduleAlarm(s, now) ?: return@withLock
        val last = next.minusDays(1)
        val missed = last.toLocalDate() == now.toLocalDate()
        when {
            // Po instalaci se nic nedohání.
            s.overviewDay == null -> settings.update { it.copy(overviewDay = last.toLocalDate().toEpochDay()) }
            missed && now < last.plusHours(LATE_HOURS) -> show(s, now.toLocalDate())
        }
    }

    /** Budík zazvonil. */
    suspend fun ring() = lock.withLock { show(settings.current(), now().toLocalDate()) }

    private fun scheduleAlarm(s: AppSettings, current: ZonedDateTime = now()): ZonedDateTime? {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val alarm = PendingIntent.getBroadcast(
            context, 2, Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.SHOW), PendingIntent.FLAG_IMMUTABLE,
        )
        if (!s.reminders) {
            alarms.cancel(alarm)
            return null
        }
        val next = nextReminder(current, s.reminderMinute)
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), alarm)
        return next
    }

    private suspend fun show(s: AppSettings, today: LocalDate) {
        if (!s.reminders || (s.overviewDay ?: 0) >= today.toEpochDay()) return
        // Úkoly se načtou před označením dne za vyřízený: při výpadku nebo timeoutu se přehled ještě dožene.
        val tasks = summaries.openTasks()
        settings.update { it.copy(overviewDay = today.toEpochDay()) }
        overview(tasks, today)?.let(notifier::showOverview)
    }

    private companion object {
        /** Odpoledne už ranní přehled nemá smysl. */
        const val LATE_HOURS = 4L
    }
}

/** Ranní budík. Systém ho zapomene po restartu i aktualizaci a změna času ho posune, proto se pak nastaví znovu. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as CallRecorderApp).container
        val reminders = container.reminders
        val pending = goAsync()
        container.appScope.launch(Dispatchers.IO) {
            try {
                // Příští budík se nastaví nejdřív bez čtení Room, aby ani pomalá migrace nezastavila další dny.
                runTimed(ALARM_TIMEOUT_MS) { reminders.scheduleAlarmOnly() }
                if (intent.action == SHOW) {
                    runTimed(OVERVIEW_TIMEOUT_MS) { reminders.ring() }
                } else {
                    runTimed(OVERVIEW_TIMEOUT_MS) { reminders.schedule() }
                }
            } finally {
                pending.finish()
            }
        }
    }

    private suspend inline fun runTimed(timeoutMs: Long, crossinline block: suspend () -> Unit) {
        try {
            withTimeout(timeoutMs) { block() }
        } catch (_: TimeoutCancellationException) {
            // Systém dává přijímači jen omezený čas; přehled se dožene při dalším otevření.
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    companion object {
        const val SHOW = "cz.hnizdil.callrecorder.SHOW_OVERVIEW"
        /** Součet zůstává bezpečně pod 10s limitem systému pro BroadcastReceiver. */
        private const val ALARM_TIMEOUT_MS = 2_500L
        private const val OVERVIEW_TIMEOUT_MS = 5_500L
    }
}
