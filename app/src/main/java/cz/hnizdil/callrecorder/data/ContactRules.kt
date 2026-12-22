package cz.hnizdil.callrecorder.data

import cz.hnizdil.callrecorder.backup.fileSafe
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** Soukromé kontakty: co se s jejich hovory smí dít. */
class ContactRules(
    private val dao: ContactRuleDao, private val calls: CallDao,
    /** Hovory přestaly být soukromé, může je převzít záloha. */
    private val onReleased: suspend () -> Unit = {},
    private val inPhone: suspend () -> InPhone = { InPhone() },
) {
    /** Co se dělá v telefonu, takže to smí i soukromý hovor. */
    class InPhone(val transcripts: Boolean = false, val summaries: Boolean = false)

    val all: Flow<List<ContactRule>> = dao.observeAll()

    /** Nejpřísnější z pravidel, která člověku odpovídají. Jméno může být i z názvu souboru v záloze. */
    suspend fun ruleFor(number: String?, name: String?): PrivacyRule? =
        dao.all().filter { it.matches(number, name) || name != null && fileSafe(it.name) == name }.minOfOrNull { it.rule }

    /** Je někdo, koho aplikace nemá nahrávat vůbec? Jen pak má smysl zdržovat začátek nahrávání. */
    suspend fun anyoneUnrecorded(): Boolean = dao.hasUnrecorded()

    suspend fun any(): Boolean = dao.hasAny()

    private fun ContactRule.concerns(call: CallContact) =
        matches(call.phoneNumber, call.contactName) || alsoCalled(call.otherCallers).any { matches(it, it) }

    /**
     * Číslo mezitím dostalo jméno v kontaktech; dostanou ho i jeho starší hovory. Když patří soukromému kontaktu, platí
     * jeho pravidlo i pro ně, a to dřív, než se kvůli jménu zařadí do zálohy.
     */
    suspend fun nameCalls(number: String, name: String) = withContext(NonCancellable) {
        if (ruleFor(number, name) != null) {
            val local = runCatching { inPhone() }.getOrDefault(InPhone())
            val theirs = calls.contacts().filter { it.phoneNumber == number && it.contactName == null }.map { it.id }
            theirs.chunked(MAX_IDS).forEach { dao.keepLocal(it, local.transcripts, local.summaries) }
        }
        calls.setContactName(number, name)
    }

    private companion object {
        /** SQLite bere jen omezený počet hodnot najednou. */
        const val MAX_IDS = 500
    }

    /** Zruší soukromí člověka, i když platilo přes jiný kontakt se stejným číslem. */
    suspend fun release(name: String, numbers: List<String>) = withContext(NonCancellable) {
        dao.all().filter { it.concerns(name, numbers) }.map { it.name }.distinct().forEach { set(it, emptyList(), null) }
    }

    /**
     * Nastaví pravidlo člověku i jeho uloženým hovorům; null = zase se zpracovává všechno. Pravidla ostatních nechá být,
     * i když s ním mají společné číslo; platí pak to přísnější.
     */
    suspend fun set(name: String, numbers: List<String>, rule: PrivacyRule?) = withContext(NonCancellable) {
        val (old, others) = dao.all().partition { it.name == name }
        val person = ContactRule(name = name, numbers = (numbers + old.flatMap { it.numbers }).distinct(), rule = rule ?: PrivacyRule.LOCAL_ONLY)
        val theirs = calls.contacts().filter { call ->
            // U hovoru, do kterého se ohlásil někdo neznámý, může platit pravidlo kohokoli.
            person.concerns(call) && (rule != null || others.none { it.concerns(call) || "" in alsoCalled(call.otherCallers) })
        }
        val local = runCatching { inPhone() }.getOrDefault(InPhone())
        dao.replace(old, person.takeIf { rule != null }, theirs.map { it.id }, local.transcripts, local.summaries)
        if (rule == null && theirs.isNotEmpty()) runCatching { onReleased() }
    }
}
