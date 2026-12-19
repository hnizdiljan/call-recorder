package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.data.PrivacyRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** [number] je null u skrytého čísla. */
data class Caller(val number: String?, val name: String?)

/** Kdo je na druhém konci hovoru, dokud ještě trvá. */
interface CallerSource {
    /** Počká na číslo nejvýš [WAIT_MS]; null, když ho telefon neprozradil. */
    suspend fun identify(): Caller?
    /** Smí se hovor nahrát? Kdo to nechce, se nesmí nahrát ani zčásti. */
    suspend fun mayRecord(): Boolean
    /** Hovor skončil. */
    fun ended()

    companion object {
        const val WAIT_MS = 1_500L
    }
}

/**
 * Číslo z rozhlasu telefonu. Chodí každé oznámení dvakrát, jednou bez čísla a jednou s ním; u příchozího hovoru
 * už při zvonění, u odchozího se začátkem hovoru.
 */
class LiveCaller(
    private val ruleFor: suspend (number: String?, name: String?) -> PrivacyRule?,
    private val anyoneUnrecorded: suspend () -> Boolean,
    /** Dotaz do kontaktů; může trvat, proto se volá až mimo hlavní vlákno. */
    private val nameFor: (String) -> String?,
) : CallerSource {
    private data class Number(val value: String?)

    /** S kým hovor začal; kdo volá během něj, ho nepřepíše. */
    private val first = MutableStateFlow<Number?>(null)
    @Volatile private var latest: Number? = null

    /** Vrací true, když se ozval někdo nový. [idle] = telefon je v klidu. */
    fun onBroadcast(idle: Boolean, hasNumber: Boolean, number: String?): Boolean {
        if (idle) ended()
        if (idle || !hasNumber) return false
        val new = Number(number?.takeIf { it.isNotBlank() })
        if (new == latest) return false
        latest = new
        first.compareAndSet(null, new)
        return true
    }

    /** Kdo se ozval naposledy, třeba čekající hovor. */
    fun newest(): Caller? = latest?.let(::caller)

    private fun caller(number: Number) = Caller(number.value, number.value?.let { runCatching { nameFor(it) }.getOrNull() })

    override suspend fun identify(): Caller? = withTimeoutOrNull(CallerSource.WAIT_MS) { first.filterNotNull().first() }?.let(::caller)

    override suspend fun mayRecord(): Boolean {
        // Bez takového kontaktu se na číslo nečeká, ať nechybí začátek hovoru.
        if (!anyoneUnrecorded()) return true
        val caller = identify() ?: return true
        return ruleFor(caller.number, caller.name) != PrivacyRule.NO_RECORD
    }

    override fun ended() {
        latest = null
        first.value = null
    }
}
