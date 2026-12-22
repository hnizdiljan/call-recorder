package cz.hnizdil.callrecorder.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.sameNumber
import kotlin.math.abs
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

data class CallLogEntry(val number: String?, val type: Int, val date: Long, val durationSec: Int)

data class CallInfo(
    val number: String?,
    val contactName: String?,
    val direction: CallDirection,
    /** Volaný hovor nepřijal, nahrávka obsahuje jen vyzvánění. */
    val unanswered: Boolean = false,
    /** Záznam ve výpisu určitě patří k nahrávce, ne k hovoru těsně před ní. */
    val certain: Boolean = true,
    /** Další lidé, se kterými se během nahrávky mluvilo (čekající nebo konferenční hovor). */
    val others: List<Caller> = emptyList(),
)

object CallLogMatcher {
    private const val BEFORE_MS = 60_000L
    /** Nahrávka mohla začít až uprostřed hovoru, třeba po aktualizaci aplikace. */
    private const val LONGEST_CALL_MS = 12 * 3_600_000L
    private const val AFTER_MS = 5_000L
    private const val SAME_CALL_MS = 3_000L
    private const val MAX_RINGING_MS = 120_000L
    private const val ATTEMPTS = 3
    private const val RETRY_MS = 1_000L

    private val IGNORED_TYPES = setOf(
        CallLog.Calls.MISSED_TYPE, CallLog.Calls.VOICEMAIL_TYPE, CallLog.Calls.REJECTED_TYPE, CallLog.Calls.BLOCKED_TYPE,
    )

    /** V tomto rozmezí hledá [find] ve výpisu. */
    fun searched(startedAt: Long, endedAt: Long): LongRange = (startedAt - LONGEST_CALL_MS)..(endedAt + AFTER_MS)

    /** Záznam, který začal nejblíž začátku nahrávky; přednost má ten, který trval během ní, a v něm číslo [number]. */
    fun match(entries: List<CallLogEntry>, startedAt: Long, endedAt: Long, number: String? = null): CallLogEntry? {
        val near = entries.filter {
            it.type !in IGNORED_TYPES && (it.date in (startedAt - BEFORE_MS)..(endedAt + AFTER_MS) || overlaps(it, startedAt, endedAt))
        }
        return near.filter { it.isFrom(number) }.ifEmpty { near }.let { some -> some.filter { overlaps(it, startedAt, endedAt) }.ifEmpty { some } }
            .minByOrNull { abs(it.date - startedAt) }
    }

    private fun CallLogEntry.isFrom(known: String?) = known != null && number != null && sameNumber(known, number)

    /**
     * Odchozí hovor, který nikdo nepřijal: výpis u něj má nulovou dobu hovoru. Protože se podle toho nahrávka maže,
     * musí záznam patřit právě tomuto hovoru, během něj nesmí být přijatý žádný jiný a nahrávka nesmí být delší
     * než vyzvánění.
     */
    fun isUnanswered(entry: CallLogEntry, entries: List<CallLogEntry>, startedAt: Long, endedAt: Long): Boolean =
        entry.type == CallLog.Calls.OUTGOING_TYPE && entry.durationSec == 0 &&
            abs(entry.date - startedAt) <= SAME_CALL_MS && endedAt - startedAt <= MAX_RINGING_MS &&
            entries.none { it.durationSec > 0 && it.date + it.durationSec * 1_000L > startedAt }

    /** Mluvilo se v tomhle hovoru během nahrávky? U příchozího je začátek ve výpisu už první zazvonění. */
    fun overlaps(entry: CallLogEntry, startedAt: Long, endedAt: Long): Boolean =
        entry.durationSec > 0 && entry.date < endedAt && entry.date + entry.durationSec * 1_000L > startedAt

    /** Najde záznam hovoru a řekne, jestli zůstal nepřijatý. Telefon zapisuje výpis chvíli po zavěšení, proto víc pokusů. */
    suspend fun find(startedAt: Long, endedAt: Long, number: String? = null, query: () -> List<CallLogEntry>): Pair<CallLogEntry, Boolean>? {
        var found: Pair<CallLogEntry, Boolean>? = null
        repeat(ATTEMPTS) { attempt ->
            val entries = query()
            val entry = match(entries, startedAt, endedAt, number)
            val unanswered = entry != null && isUnanswered(entry, entries, startedAt, endedAt)
            // Nepřijatý, nejistý nebo cizí záznam platí, až když ho potvrdí i poslední pohled; do té doby mohl přibýt ten pravý.
            val sure = entry != null && !unanswered && overlaps(entry, startedAt, endedAt) && (number == null || entry.isFrom(number))
            if (sure) return entry to false
            found = entry?.let { it to unanswered }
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
    /** [number] je číslo, které telefon ukázal během hovoru. */
    suspend fun lookup(startedAt: Long, endedAt: Long, number: String?): CallInfo
}

/** Číslo a směr z výpisu hovorů, jméno z kontaktů. Bez oprávnění vrací prázdné údaje. */
class AndroidCallInfoProvider(private val context: Context) : CallInfoProvider {
    override suspend fun lookup(startedAt: Long, endedAt: Long, number: String?): CallInfo {
        if (context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return UNKNOWN
        var entries = emptyList<CallLogEntry>()
        val (entry, unanswered) = CallLogMatcher.find(startedAt, endedAt, number) {
            queryCallLog(startedAt, endedAt).also { entries = it }
        } ?: return UNKNOWN
        fun person(entry: CallLogEntry) = entry.number?.takeIf { it.isNotBlank() }.let { Caller(it, it?.let { n -> contactName(context, n) }) }
        val (logged, name) = person(entry)
        return CallInfo(
            logged, name, CallLogMatcher.direction(entry.type), unanswered,
            certain = CallLogMatcher.overlaps(entry, startedAt, endedAt),
            others = entries.filter { it != entry && CallLogMatcher.overlaps(it, startedAt, endedAt) }.map(::person),
        )
    }

    private fun queryCallLog(startedAt: Long, endedAt: Long): List<CallLogEntry> {
        val projection = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION)
        val selection = "${CallLog.Calls.DATE} BETWEEN ? AND ?"
        val window = CallLogMatcher.searched(startedAt, endedAt)
        val args = arrayOf(window.first.toString(), window.last.toString())
        return context.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, selection, args, null)
            ?.use { c ->
                buildList {
                    while (c.moveToNext()) add(CallLogEntry(c.getString(0), c.getInt(1), c.getLong(2), c.getInt(3)))
                }
            }.orEmpty()
    }

    private companion object {
        val UNKNOWN = CallInfo(null, null, CallDirection.UNKNOWN)
    }
}

/** Hned jednou a pak při každé změně kontaktů; víc změn najednou splyne. */
fun contactChanges(context: Context): Flow<Unit> = callbackFlow {
    val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) { trySend(Unit) }
    }
    trySend(Unit)
    // Bez přístupu ke kontaktům není co sledovat.
    runCatching { context.contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer) }
    awaitClose { context.contentResolver.unregisterContentObserver(observer) }
}.conflate()

/** Jméno z kontaktů; null, když číslo v kontaktech není nebo k nim aplikace nesmí. */
fun contactName(context: Context, number: String): String? {
    if (number.isBlank() || context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
    val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
    return context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
}
