package cz.hnizdil.callrecorder.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import cz.hnizdil.callrecorder.MainActivity
import cz.hnizdil.callrecorder.R
import cz.hnizdil.callrecorder.backup.BackupNotifier
import cz.hnizdil.callrecorder.processing.SummaryNotifier
import cz.hnizdil.callrecorder.processing.TranscriptNotifier
import cz.hnizdil.callrecorder.ui.counted

/** Notifikace nahrávání. showRecording/hideRecording potřebují [service] (popředí s mikrofonem). */
class RecordingNotifications(private val context: Context, private val service: Service? = null) : RecordingNotifier, TranscriptNotifier, SummaryNotifier, BackupNotifier {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RECORDING, "Probíhající nahrávání", NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Problémy s nahrávkou", NotificationManager.IMPORTANCE_DEFAULT),
        )
        // Bez zvuku: přijde po každém hovoru.
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SUMMARIES, "Hotová shrnutí", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun showRecording(callId: Long) {
        val discard = PendingIntent.getBroadcast(
            context, 0, Intent(context, DiscardReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle("Nahrávám hovor")
            .setOngoing(true)
            .setContentIntent(openApp(null))
            .addAction(Notification.Action.Builder(null, "Zahodit", discard).build())
            .build()
        val s = service
        if (s == null) {
            manager.notify(ID_RECORDING, notification)
            return
        }
        try {
            s.startForeground(ID_RECORDING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            // Popředí nemusí být povoleno – nahrávání zkusíme i tak, jen ukážeme běžnou notifikaci.
            manager.notify(ID_RECORDING, notification)
        }
    }

    override fun hideRecording() {
        service?.let { runCatching { it.stopForeground(Service.STOP_FOREGROUND_REMOVE) } }
        manager.cancel(ID_RECORDING)
        manager.cancel(ID_HEADSET)
    }

    override fun showFailure(message: String) {
        manager.notify(ID_FAILURE, alert("Hovor se nenahrál", message, openApp(null)))
    }

    override fun showSilent(callId: Long) {
        manager.notify(
            ID_SILENT_BASE + callId.toInt(),
            alert("V nahrávce není zvuk", "Zkontrolujte nahrávku a službu usnadnění.", openApp(callId)),
        )
    }

    override fun showHeadset() {
        manager.notify(
            ID_HEADSET,
            alert("Hovor jde do sluchátek", "Druhá strana v nahrávce nejspíš nebude. Přepněte hovor do telefonu.", openApp(null)),
        )
    }

    override fun showTranscriptFailed(callId: Long, message: String) {
        manager.notify(ID_TRANSCRIPT_BASE + callId.toInt(), alert("Přepis hovoru se nepodařil", message, openApp(callId)))
    }

    override fun showSummaryFailed(callId: Long, message: String) {
        manager.notify(ID_TRANSCRIPT_BASE + callId.toInt(), alert("Shrnutí hovoru se nepodařilo", message, openApp(callId)))
    }

    override fun showSummaryReady(callId: Long, who: String, title: String, myTasks: Int) {
        val tasks = if (myTasks > 0) counted(myTasks, "úkol", "úkoly", "úkolů") + " pro vás" else null
        val notification = Notification.Builder(context, CHANNEL_SUMMARIES)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle("Shrnutí hovoru: $who")
            .setContentText(listOfNotNull(tasks, title).joinToString(" · "))
            .setContentIntent(openApp(callId))
            .setAutoCancel(true)
            // Jméno a obsah hovoru nepatří na zamčenou obrazovku.
            .setVisibility(Notification.VISIBILITY_SECRET)
            .build()
        manager.notify(ID_TRANSCRIPT_BASE + callId.toInt(), notification)
    }

    override fun clear(callId: Long) = manager.cancel(ID_TRANSCRIPT_BASE + callId.toInt())

    override fun showBackupProblem(message: String?) {
        if (message == null) return manager.cancel(ID_BACKUP)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_BACKUP, true)
        val open = PendingIntent.getActivity(context, -1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(ID_BACKUP, alert("Záloha nahrávek nefunguje", message, open))
    }

    /** Všechna hlášení k hovoru, který uživatel právě vidí nebo smazal. */
    fun clearAll(callId: Long) {
        clear(callId)
        manager.cancel(ID_SILENT_BASE + callId.toInt())
    }

    private fun alert(title: String, text: String, intent: PendingIntent) =
        Notification.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(intent)
            .setAutoCancel(true)
            .build()

    private fun openApp(callId: Long?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (callId != null) intent.putExtra(MainActivity.EXTRA_CALL_ID, callId)
        return PendingIntent.getActivity(
            context, callId?.toInt() ?: 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        const val CHANNEL_RECORDING = "recording"
        const val CHANNEL_ALERTS = "alerts"
        const val CHANNEL_SUMMARIES = "summaries"
        private const val ID_RECORDING = 1
        private const val ID_FAILURE = 2
        private const val ID_HEADSET = 3
        private const val ID_BACKUP = 4
        private const val ID_SILENT_BASE = 1000
        private const val ID_TRANSCRIPT_BASE = 1_000_000
    }
}
