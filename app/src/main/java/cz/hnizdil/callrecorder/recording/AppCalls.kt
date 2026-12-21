package cz.hnizdil.callrecorder.recording

/** Hovor z aplikace pro volání (Teams, Messenger…), jak ho ohlásilo její upozornění. [name] = volající nebo název schůzky,
 * [ongoing] = aplikace říká, že hovor už probíhá, ne že jen zvoní. */
data class AppCall(val app: String, val name: String?, val ongoing: Boolean = false)

/**
 * Hovory přes internet Android ohlásí jako běžný hovor, jen bez čísla a bez toho, která aplikace volá.
 * Pozná se to z upozornění „probíhající hovor“, které aplikace během hovoru ukazuje.
 */
object AppCalls {
    /**
     * Známé aplikace pro volání: balíček a název pro lidi. Služba usnadnění dostává upozornění jen od nich
     * (seznam je i v accessibility_service_config.xml); hovor z jiné aplikace zůstane bez jména.
     */
    val KNOWN = linkedMapOf(
        "com.microsoft.teams" to "Teams",
        "com.facebook.orca" to "Messenger",
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "org.telegram.messenger" to "Telegram",
        "org.telegram.messenger.web" to "Telegram",
        "org.thoughtcrime.securesms" to "Signal",
        "com.google.android.apps.tachyon" to "Google Meet",
        "us.zoom.videomeetings" to "Zoom",
        "com.skype.raider" to "Skype",
        "com.viber.voip" to "Viber",
        "com.discord" to "Discord",
        "com.Slack" to "Slack",
        "com.instagram.android" to "Instagram",
        "ch.threema.app" to "Threema",
    )

    private const val MAX_NAME = 80

    fun label(app: String): String = KNOWN[app] ?: app.substringAfterLast('.').replaceFirstChar(Char::uppercase)

    /**
     * Hovor z upozornění; null, když upozornění o hovoru není (zprávy apod. se hned zahodí).
     * [isCall] = kategorie „hovor“ nebo styl upozornění na hovor; [person] = volající ze stylu hovoru, [title] = nadpis.
     */
    fun from(app: String, isCall: Boolean, person: CharSequence?, title: CharSequence?, ongoing: Boolean = false): AppCall? {
        if (!isCall || app !in KNOWN) return null
        val name = listOf(person, title).firstNotNullOfOrNull { text ->
            text?.toString()?.trim()?.replace(SPACES, " ")?.takeIf { it.isNotEmpty() && !it.equals(label(app), ignoreCase = true) }
        }
        return AppCall(app, name?.take(MAX_NAME), ongoing)
    }
}

private val SPACES = Regex("""\s+""")
