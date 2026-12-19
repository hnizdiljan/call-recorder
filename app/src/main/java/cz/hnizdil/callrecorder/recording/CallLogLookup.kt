package cz.hnizdil.callrecorder.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import cz.hnizdil.callrecorder.data.CallDirection
import kotlin.math.abs
import kotlinx.coroutines.delay

data class CallLogEntry(val number: String?, val type: Int, val date: Long, val durationSec: Int)

data class CallInfo(
    val number: String?,
    val contactName: String?,
    val direction: CallDirection,
    /** Volaný hovor nepřijal, nahrávka obsahuje jen vyzvánění. */
    val unanswered: Boolean = false,
)

object CallLogMatcher {
    private const val BEFORE_MS = 60_000L
    private const val AFTER_MS = 5_000L
    private const val SAME_CALL_MS = 3_000L
    private const val MAX_RINGING_MS = 120_000L
    private const val ATTEMPTS = 3
    private const val RETRY_MS = 1_000L

    private val IGNORED_TYPES = setOf(
        CallLog.Calls.MISSED_TYPE, CallLog.Calls.VOICEMAIL_TYPE, CallLog.Calls.REJECTED_TYPE, CallLog.Calls.BLOCKED_TYPE,
    )

    /** V tomto rozmezí se hledá záznam hovoru. */
    fun window(startedAt: Long, endedAt: Long): LongRange = (startedAt - BEFORE_MS)..(endedAt + AFTER_MS)

    /** Záznam z výpisu hovorů, jehož čas spadá do okna hovoru a je nejblíž jeho začátku. */
    fun match(entries: List<CallLogEntry>, startedAt: Long, endedAt: Long): CallLogEntry? =
        entries.filter { it.type !in IGNORED_TYPES && it.date in window(startedAt, endedAt) }
            .minByOrNull { abs(it.date - startedAt) }

    /**
     * Odchozí hovor, který nikdo nepřijal: výpis u něj má nulovou dobu hovoru. Protože se podle toho nahrávka maže,
     * musí záznam patřit právě tomuto hovoru, během něj nesmí být přijatý žádný jiný a nahrávka nesmí být delší
     * než vyzvánění.
     */
    fun isUnanswered(entry: CallLogEntry, entries: List<CallLogEntry>, startedAt: Long, endedAt: Long): Boolean =
        entry.type == CallLog.Calls.OUTGOING_TYPE && entry.durationSec == 0 &&
            abs(entry.date - startedAt) <= SAME_CALL_MS && endedAt - startedAt <= MAX_RINGING_MS &&
            entries.none { it.durationSec > 0 && it.date + it.durationSec * 1_000L > startedAt }

    /** Najde záznam hovoru a řekne, jestli zůstal nepřijatý. Telefon zapisuje výpis chvíli po zavěšení, proto víc pokusů. */
    suspend fun find(startedAt: Long, endedAt: Long, query: () -> List<CallLogEntry>): Pair<CallLogEntry, Boolean>? {
        var found: Pair<CallLogEntry, Boolean>? = null
        repeat(ATTEMPTS) { attempt ->
            val entries = query()
            val entry = match(entries, startedAt, endedAt)
            val unanswered = entry != null && isUnanswered(entry, entries, startedAt, endedAt)
            // Nepřijatý hovor platí, až když ho potvrdí i poslední pohled; do té doby mohl přibýt ten pravý.
            if (entry != null && !unanswered) return entry to false
            found = entry?.let { it to true }
            if (attempt < ATTEMPTS - 1) delay(RETRY_MS)
        }
        return found
    }

    fun direction(type: Int): CallDirection = when (type) {
        CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> CallDirection.INCOMING
        CallLog.Calls.OUTGOING_TYPE -> CallDirection.OUTGOING
        else -> CallDirection.UNKNOWN
    }
}

fun interface CallInfoProvider {
    suspend fun lookup(startedAt: Long, endedAt: Long): CallInfo
}

/** Číslo a směr z výpisu hovorů, jméno z kontaktů. Bez oprávnění vrací prázdné údaje. */
class AndroidCallInfoProvider(private val context: Context) : CallInfoProvider {
    override suspend fun lookup(startedAt: Long, endedAt: Long): CallInfo {
        if (!granted(Manifest.permission.READ_CALL_LOG)) return UNKNOWN
        val (entry, unanswered) = CallLogMatcher.find(startedAt, endedAt) { queryCallLog(startedAt, endedAt) } ?: return UNKNOWN
        val number = entry.number?.takeIf { it.isNotBlank() }
        return CallInfo(number, number?.let(::contactName), CallLogMatcher.direction(entry.type), unanswered)
    }

    private fun queryCallLog(startedAt: Long, endedAt: Long): List<CallLogEntry> {
        val projection = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION)
        val selection = "${CallLog.Calls.DATE} BETWEEN ? AND ?"
        val window = CallLogMatcher.window(startedAt, endedAt)
        val args = arrayOf(window.first.toString(), window.last.toString())
        return context.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, selection, args, null)
            ?.use { c ->
                buildList {
                    while (c.moveToNext()) add(CallLogEntry(c.getString(0), c.getInt(1), c.getLong(2), c.getInt(3)))
                }
            }.orEmpty()
    }

    private fun contactName(number: String): String? {
        if (!granted(Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }

    private fun granted(permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        val UNKNOWN = CallInfo(null, null, CallDirection.UNKNOWN)
    }
}
