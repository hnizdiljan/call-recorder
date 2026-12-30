package cz.hnizdil.callrecorder.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.provider.Settings
import cz.hnizdil.callrecorder.MainActivity
import cz.hnizdil.callrecorder.R
import cz.hnizdil.callrecorder.backup.BackupNotifier
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.direct.DirectCodeReceiver
import cz.hnizdil.callrecorder.direct.DirectNotifier
import cz.hnizdil.callrecorder.i18n.counted
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.local.LOCAL_CHANNEL
import cz.hnizdil.callrecorder.processing.SummaryNotifier
import cz.hnizdil.callrecorder.processing.TranscriptNotifier
import cz.hnizdil.callrecorder.reminders.Overview
import cz.hnizdil.callrecorder.reminders.OverviewNotifier
import cz.hnizdil.callrecorder.ui.settings.SettingsPage
import cz.hnizdil.callrecorder.ui.who

/** Notifikace nahrávání. showRecording/hideRecording potřebují [service] (popředí s mikrofonem). */
class RecordingNotifications(
    private val context: Context,
    private val service: Service? = null,
    /** Se zapnutým zámkem aplikace se v upozorněních skrývají jména, názvy hovorů i texty úkolů. */
    private val isAppLocked: () -> Boolean = { false },
) : RecordingNotifier, TranscriptNotifier, SummaryNotifier, BackupNotifier, DirectNotifier, OverviewNotifier {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        nameChannels()
    }

    /** Názvy v nastavení telefonu; po změně jazyka se přejmenují i druhy, které vznikají až s prvním upozorněním. */
    fun nameChannels() {
        for ((id, name) in listOf(CHANNEL_DIRECT to tr("Párování přímého záznamu"), CHANNEL_REMINDERS to tr("Ranní přehled úkolů"), LOCAL_CHANNEL to tr("Přepis a stahování v telefonu"))) {
            manager.getNotificationChannel(id)?.let { channel -> manager.createNotificationChannel(channel.apply { setName(name) }) }
        }
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RECORDING, tr("Probíhající nahrávání"), NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, tr("Problémy s nahrávkou"), NotificationManager.IMPORTANCE_DEFAULT),
        )
        // Bez zvuku: přijde po každém hovoru.
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SUMMARIES, tr("Hotová shrnutí"), NotificationManager.IMPORTANCE_LOW),
        )
    }

    /** Záloha: se zapnutou službou usnadnění se kód píše na číselnici nad nastavením. */
    override fun askForCode() {
        if (CallRecorderAccessibilityService.instance != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_DIRECT, tr("Párování přímého záznamu"), NotificationManager.IMPORTANCE_HIGH),
        )
        // Systém do záměru doplní napsaný kód, proto musí být měnitelný; míří ale jen do této aplikace.
        val reply = PendingIntent.getBroadcast(
            context, 1, Intent(context, DirectCodeReceiver::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val input = RemoteInput.Builder(DirectCodeReceiver.CODE).setLabel(tr("Šestimístný kód")).build()
        val notification = Notification.Builder(context, CHANNEL_DIRECT)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setContentTitle(tr("Opište párovací kód"))
            .setContentText(tr("Okno s kódem nechte otevřené."))
            .setVisibility(Notification.VISIBILITY_SECRET)
            .addAction(Notification.Action.Builder(null, tr("Napsat kód"), reply).addRemoteInput(input).build())
            .build()
        manager.notify(ID_DIRECT, notification)
    }

    override fun showDirectResult(ok: Boolean, message: String, offerWifi: Boolean) {
        val title = if (ok) tr("Přímý záznam běží") else tr("Přímý záznam se nespustil")
        val icon = if (ok) R.drawable.ic_stat_call else R.drawable.ic_stat_problem
        manager.notify(ID_DIRECT, alert(title, message, openPage(SettingsPage.DIRECT), icon, wifi = offerWifi))
    }

    override fun showDirectPermissionKept() = manager.notify(
        ID_DIRECT,
        alert(
            tr("Přímý záznam je vypnutý"),
            tr("Aplikaci zůstalo právo zapínat bezdrátové ladění. Odebere se, když přímý záznam znovu spustíte a vypnete, nebo odinstalováním aplikace."),
            openPage(SettingsPage.DIRECT),
        ),
    )

    override fun showPortLeftOpen() = manager.notify(
        ID_PORT,
        alert(
            tr("Ladění telefonu může být otevřené"),
            tr("Spouštění bez Wi-Fi je vypnuté, ladění ale mohlo zůstat dostupné z okolní sítě. Aplikace ho zkusí zavřít znovu, jistotu dá restart telefonu."),
            openPage(SettingsPage.DIRECT),
        ),
    )

    override fun clearPortLeftOpen() = manager.cancel(ID_PORT)

    /** [startsAlone]: aplikace ho spustí, až bude telefon na známé Wi-Fi. [noWifi]: telefon na Wi-Fi není. */
    fun showDirectStopped(startsAlone: Boolean, noWifi: Boolean = false) = manager.notify(
        ID_DIRECT,
        alert(
            tr("Přímý záznam neběží"),
            if (startsAlone) tr("Hovory se zatím nahrávají mikrofonem. Spustí se automaticky na Wi-Fi, kde už běžel.") else tr("Hovory se nahrávají jen mikrofonem. Klepněte a spusťte ho znovu."),
            openPage(SettingsPage.DIRECT),
            // Jen když se spustí sám: jinak by po připojení stejně musel uživatel do aplikace.
            wifi = noWifi && startsAlone,
        ),
    )

    /** Trvalé upozornění, bez kterého by Android sledování hovorů bez služby usnadnění ukončil. */
    fun monitor(watch: DirectWatch?): Notification {
        val (title, text) = when (watch) {
            DirectWatch.READY -> tr("Přímý záznam je zapnutý") to tr("Běžné hovory se nahrávají samy.")
            DirectWatch.PAIRING -> tr("Zprovozňuje se přímý záznam") to tr("Dokončete párování v nastavení telefonu.")
            else -> tr("Přímý záznam se spouští") to tr("Může čekat na Wi-Fi, kde už běžel. Do té doby se hovory nenahrávají.")
        }
        return Notification.Builder(context, CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openPage(SettingsPage.DIRECT))
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setOngoing(true)
            .build()
    }

    fun update(watch: DirectWatch) = manager.notify(ID_MONITOR, monitor(watch))

    fun showAccessibilityOff() = manager.notify(
        ID_ACCESSIBILITY,
        alert(tr("Služba usnadnění je vypnutá"), tr("Hovory z aplikací se bez ní nenahrávají a mikrofon není v záloze. Klepněte a zapněte ji znovu."), openPage(SettingsPage.PHONE)),
    )

    fun clearAccessibilityOff() = manager.cancel(ID_ACCESSIBILITY)

    /** Bez služby usnadnění není čím přímý záznam zastoupit. */
    fun showDirectUnavailable(blocked: Boolean = false) = manager.notify(
        ID_UNAVAILABLE,
        alert(
            tr("Hovory se teď nenahrávají"),
            // Otevřením aplikace se nahrávání rozběhne samo.
            if (blocked) tr("Android aplikaci nenechal běžet na pozadí. Klepněte a nahrávání se obnoví. Příště tomu zabrání povolená Baterie bez omezení.")
            else tr("Přímý záznam neběží. Klepněte a spusťte ho znovu."),
            openPage(if (blocked) SettingsPage.PHONE else SettingsPage.DIRECT),
        ),
    )

    fun clearDirectUnavailable() = manager.cancel(ID_UNAVAILABLE)

    override fun clearDirect() = manager.cancel(ID_DIRECT)

    override fun showRecording(callId: Long) = synchronized(RECORDING_LOCK) {
        recording = true
        startRecording(recordingNotification(asksToDiscard = false))
    }

    /**
     * Zahození nejde vrátit, proto se na něj upozornění ještě zeptá; false = zase běžná podoba. Jen se vymění obsah,
     * popředí služby i nahrávání běží dál. Když hovor mezitím skončil, nestane se nic.
     */
    fun askToDiscard(ask: Boolean) = synchronized(RECORDING_LOCK) {
        if (recording) manager.notify(ID_RECORDING, recordingNotification(ask))
    }

    private fun recordingNotification(asksToDiscard: Boolean): Notification {
        fun action(label: String, action: String, needsOwner: Boolean = false): Notification.Action {
            val intent = PendingIntent.getBroadcast(context, 0, Intent(action, null, context, DiscardReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
            return Notification.Action.Builder(null, label, intent).setAuthenticationRequired(needsOwner).build()
        }
        val builder = Notification.Builder(context, CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_recording)
            .setContentTitle(if (asksToDiscard) tr("Opravdu zahodit nahrávku?") else tr("Nahrávám hovor"))
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setContentIntent(openApp(null))
        if (asksToDiscard) {
            // Ze zamčeného telefonu smí nahrávku zahodit jen ten, kdo ho odemkne.
            builder.addAction(action(tr("Zahodit"), DiscardReceiver.DISCARD, needsOwner = true)).addAction(action(tr("Nahrávat dál"), DiscardReceiver.KEEP))
        } else {
            builder.addAction(action(tr("Zahodit"), DiscardReceiver.ASK))
        }
        return builder.build()
    }

    private fun startRecording(notification: Notification) {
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

    override fun hideRecording() = synchronized(RECORDING_LOCK) {
        recording = false
        service?.let { runCatching { it.stopForeground(Service.STOP_FOREGROUND_REMOVE) } }
        manager.cancel(ID_RECORDING)
        manager.cancel(ID_HEADSET)
    }

    override fun showFailure(message: String, saved: Boolean) {
        manager.notify(ID_FAILURE, alert(if (saved) tr("Nahrávka není celá") else tr("Hovor se nenahrál"), message, openApp(null)))
    }

    override fun showSilent(callId: Long) {
        manager.notify(
            ID_SILENT_BASE + callId.toInt(),
            alert(tr("V nahrávce není zvuk"), tr("Zkontrolujte nahrávku a nastavení nahrávání."), openApp(callId)),
        )
    }

    override fun showHeadset() {
        manager.notify(
            ID_HEADSET,
            alert(tr("Hovor jde do sluchátek"), tr("Druhá strana v nahrávce nejspíš nebude. Přepněte hovor do telefonu."), openApp(null)),
        )
    }

    override fun showTranscriptFailed(callId: Long, message: String) {
        manager.notify(ID_TRANSCRIPT_BASE + callId.toInt(), alert(tr("Přepis hovoru se nepodařil"), message, openApp(callId)))
    }

    override fun showSummaryFailed(callId: Long, message: String) {
        manager.notify(ID_TRANSCRIPT_BASE + callId.toInt(), alert(tr("Shrnutí hovoru se nepodařilo"), message, openApp(callId)))
    }

    override fun showSummaryReady(call: CallEntity, title: String, myTasks: Int, contact: ContactDetails?) {
        val callId = call.id
        val suggested = contact?.title
        val who = if (suggested == null) call.who else tr("nejspíš {0}", suggested)
        val locked = isAppLocked()
        val tasks = if (myTasks > 0) counted(myTasks, "úkol", "úkoly", "úkolů") + tr(" pro vás") else null
        val contentTitle = if (locked) tr("Shrnutí hovoru je připraveno") else tr("Shrnutí hovoru: {0}", who)
        val contentText = if (locked) {
            if (myTasks > 0) tr("Otevřete aplikaci ({0})", counted(myTasks, "úkol", "úkoly", "úkolů")) else tr("Otevřete aplikaci pro zobrazení")
        } else {
            // Kontakt se zakládá až v hovoru, kde je vidět, co se do něj uloží.
            listOfNotNull(tr("Uložit do kontaktů?").takeIf { suggested != null }, tasks, title).joinToString(" · ")
        }
        val notification = Notification.Builder(context, CHANNEL_SUMMARIES)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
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
        manager.notify(ID_BACKUP, alert(tr("Záloha nahrávek nefunguje"), message, openPage(SettingsPage.BACKUP)))
    }

    /** Všechna hlášení k hovoru, který uživatel právě vidí nebo smazal. */
    fun clearAll(callId: Long) {
        clear(callId)
        manager.cancel(ID_SILENT_BASE + callId.toInt())
    }

    override fun showOverview(overview: Overview) {
        manager.createNotificationChannel(NotificationChannel(CHANNEL_REMINDERS, tr("Ranní přehled úkolů"), NotificationManager.IMPORTANCE_DEFAULT))
        val locked = isAppLocked()
        val builder = Notification.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setContentTitle(if (locked) tr("Ranní přehled úkolů") else overview.title)
            .setContentText(if (locked) tr("Otevřete aplikaci pro zobrazení úkolů") else overview.lines.first())
            .setContentIntent(open(REQUEST_TASKS, Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_TASKS, true)))
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
        if (!locked) builder.setStyle(Notification.BigTextStyle().bigText(overview.lines.joinToString("\n")))
        manager.notify(ID_OVERVIEW, builder.build())
    }

    private fun openPage(page: SettingsPage): PendingIntent {
        return open(-1 - page.ordinal, Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, page.name))
    }

    /** Různá čísla [request] drží záměry různých upozornění od sebe. */
    private fun open(request: Int, intent: Intent): PendingIntent = PendingIntent.getActivity(
        context, request, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** [wifi]: tlačítko otevře systémový panel Wi-Fi; přímý záznam se po připojení spustí sám. */
    private fun alert(title: String, text: String, intent: PendingIntent, icon: Int = R.drawable.ic_stat_problem, wifi: Boolean = false) =
        Notification.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(intent)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .apply { if (wifi) addAction(Notification.Action.Builder(null, tr("Připojit k Wi-Fi"), open(REQUEST_WIFI, Intent(Settings.Panel.ACTION_WIFI))).build()) }
            .build()

    private fun openApp(callId: Long?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
        if (callId != null) intent.putExtra(MainActivity.EXTRA_CALL_ID, callId)
        return open(callId?.toInt() ?: 0, intent)
    }

    companion object {
        const val CHANNEL_RECORDING = "recording"
        const val CHANNEL_ALERTS = "alerts"
        const val CHANNEL_SUMMARIES = "summaries"
        const val CHANNEL_DIRECT = "direct"
        const val CHANNEL_REMINDERS = "reminders"
        private const val REQUEST_TASKS = -1000
        /** Dotaz na zahození posílá [DiscardReceiver] přes vlastní instanci; po hovoru by upozornění nesmělo ožít. */
        private val RECORDING_LOCK = Any()
        private var recording = false
        private const val ID_RECORDING = 1
        private const val ID_FAILURE = 2
        private const val ID_HEADSET = 3
        private const val ID_BACKUP = 4
        private const val ID_DIRECT = 5
        private const val REQUEST_WIFI = -1000
        private const val ID_OVERVIEW = 6
        private const val ID_UNAVAILABLE = 7
        const val ID_MONITOR = 8
        private const val ID_ACCESSIBILITY = 9
        private const val ID_PORT = 10
        private const val ID_SILENT_BASE = 1000
        private const val ID_TRANSCRIPT_BASE = 1_000_000
    }
}
