package cz.hnizdil.callrecorder.ui

import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.ServiceHttp
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Očistí text výjimky pro zobrazení uživateli (v upozornění nebo v chybě u hovoru):
 * běžné síťové a úložišťové chyby převádí na srozumitelnou češtinu a z ostatních zpráv
 * odstraní adresy URL, tokeny, JSON tajné položky, cesty k souborům a víceřádkový stacktrace.
 */
fun safeErrorDetail(error: Throwable): String =
    knownErrorDetail(error) ?: sanitizeErrorText(error.message) ?: error.javaClass.simpleName

fun safeErrorMessage(prefix: String, error: Throwable): String = "$prefix: ${safeErrorDetail(error)}"

private fun knownErrorDetail(error: Throwable): String? = when {
    ServiceHttp.isNoSpace(error) -> tr("v telefonu není volné místo")
    error is UnknownHostException -> tr("server není dostupný")
    error is SocketTimeoutException -> tr("vypršel čas spojení")
    error is ConnectException -> tr("nepodařilo se připojit")
    error is SSLException -> tr("chyba zabezpečeného spojení")
    else -> null
}

internal fun sanitizeErrorText(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val firstLine = raw.lineSequence().map(String::trim).firstOrNull { it.isNotEmpty() } ?: return null
    var text = firstLine
        .replace(URL_REGEX, "")
        .replace(BEARER_REGEX, "")
        .replace(JSON_SECRET_REGEX, "")
        .replace(SECRET_KV_REGEX, "")
        .replace(PATH_REGEX, "")
        .replace(LONG_TOKEN_REGEX, "")
        .replace(STACK_FRAME_REGEX, "")
        .replace(JAVA_PREFIX_REGEX, "")
        .replace(WHITESPACE_REGEX, " ")
        .trim()
        .trimEnd(':', ';', '-', ',', '(', '{')
        .trim()
    if (text.length > MAX_LENGTH) text = text.take(MAX_LENGTH).trimEnd()
    return text.takeIf { it.isNotEmpty() }
}

private const val MAX_LENGTH = 120
private val URL_REGEX = Regex("""https?://\S+|file://\S+""", RegexOption.IGNORE_CASE)
private val BEARER_REGEX = Regex("""\bBearer\s+\S+""", RegexOption.IGNORE_CASE)
private val JSON_SECRET_REGEX = Regex(""""(?:api[-_]?key|token|secret|password|authorization|key)"\s*:\s*"[^"]*"""", RegexOption.IGNORE_CASE)
private val SECRET_KV_REGEX = Regex("""\b(api[-_]?key|token|secret|authorization|password|key)\s*[:=]\s*\S+""", RegexOption.IGNORE_CASE)
private val PATH_REGEX = Regex("""(?<!\S)/(?:data|storage|sdcard|proc|sys|system|vendor|mnt)/\S+""")
private val LONG_TOKEN_REGEX = Regex("""\b[A-Za-z0-9+/_=-]{32,}\b""")
private val STACK_FRAME_REGEX = Regex("""\bat\s+[a-zA-Z0-9_.$]+\([^)]*\)""")
private val JAVA_PREFIX_REGEX = Regex("""^(?:[a-z][a-z0-9_]*\.){2,}[A-Za-z0-9_$]+:\s*""")
private val WHITESPACE_REGEX = Regex("""\s+""")
