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

    /** Číslo upozornění, pod kterým Telegram ukazuje běžící hovor. */
    private const val TELEGRAM_CALL = 201
    private val TELEGRAM = setOf("org.telegram.messenger", "org.telegram.messenger.web")

    /** Slova, z nichž aplikace skládají obecný nadpis hovoru („Probíhající hlasový hovor“). */
    private val GENERIC = setOf(
        "hovor", "hovoru", "volání", "videohovor", "videohovoru", "hlasový", "video", "probíhá", "probíhající", "příchozí", "odchozí", "aktivní",
        "vyzvánění", "vyzvání", "připojování", "přes", "v", "call", "calling", "voice", "audio", "ongoing", "incoming", "outgoing", "active", "current",
        "in", "ringing", "connecting", "via", "on",
        "połączenie", "połączenia", "rozmowa", "rozmowy", "głosowe", "głosowa", "wideo", "wideorozmowa", "przychodzące", "przychodząca", "wychodzące",
        "wychodząca", "trwa", "trwające", "trwająca", "aktywne", "aktywna", "dzwoni", "dzwonienie", "łączenie", "przez", "z", "w",
    )

    fun isTelegramCall(app: String, id: Int?): Boolean = id == TELEGRAM_CALL && app in TELEGRAM

    /** Nadpis, který jen říká, že jde o hovor, a jméno v něm není. */
    private fun isGeneric(text: String, app: String): Boolean =
        text.lowercase().split(NOT_LETTERS).filter { it.isNotEmpty() }.all { it in GENERIC || it.startsWith(label(app).lowercase().substringBefore(' ')) }

    fun label(app: String): String = KNOWN[app] ?: app.substringAfterLast('.').replaceFirstChar(Char::uppercase)

    /**
     * Hovor z upozornění; null, když upozornění o hovoru není (zprávy apod. se hned zahodí).
     * [isCall] = kategorie „hovor“ nebo styl upozornění na hovor; [person] = volající ze stylu hovoru, [title] = nadpis,
     * [text] = řádek pod ním; jméno se v něm hledá, jen když je nadpis obecný.
     */
    fun from(app: String, isCall: Boolean, person: CharSequence?, title: CharSequence?, ongoing: Boolean = false, text: CharSequence? = null): AppCall? {
        if (!isCall || app !in KNOWN) return null
        fun CharSequence?.clean() = this?.toString()?.trim()?.replace(SPACES, " ").orEmpty()
        val name = listOf(person.clean(), title.clean(), if (title.clean().isEmpty()) "" else text.clean()).firstOrNull { it.isNotEmpty() && !isGeneric(it, app) }
        return AppCall(app, name?.take(MAX_NAME), ongoing)
    }
}

private val SPACES = Regex("""\s+""")
private val NOT_LETTERS = Regex("""[^\p{L}\p{N}]+""")
