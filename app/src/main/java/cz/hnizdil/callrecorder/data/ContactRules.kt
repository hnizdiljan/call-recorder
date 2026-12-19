package cz.hnizdil.callrecorder.data

import cz.hnizdil.callrecorder.backup.fileSafe
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Soukromé kontakty: co se s jejich hovory smí dít. */
class ContactRules(private val dao: ContactRuleDao, private val calls: CallDao) {
    val all: Flow<List<ContactRule>> = dao.observeAll()

    /** Nejpřísnější z pravidel, která člověku odpovídají. Jméno může být i z názvu souboru v záloze. */
    suspend fun ruleFor(number: String?, name: String?): PrivacyRule? =
        dao.all().filter { it.matches(number, name) || name != null && fileSafe(it.name) == name }.minOfOrNull { it.rule }

    /** Je někdo, koho aplikace nemá nahrávat vůbec? Jen pak má smysl zdržovat začátek nahrávání. */
    suspend fun anyoneUnrecorded(): Boolean = dao.all().any { it.rule == PrivacyRule.NO_RECORD }

    suspend fun any(): Boolean = dao.all().isNotEmpty()

    /**
     * Nastaví pravidlo člověku i jeho uloženým hovorům; null = zase se zpracovává všechno. Pravidla ostatních nechá být,
     * i když s ním mají společné číslo; platí pak to přísnější.
     */
    suspend fun set(name: String, numbers: List<String>, rule: PrivacyRule?) = withContext(NonCancellable) {
        val (old, others) = dao.all().partition { it.name == name }
        val person = ContactRule(name = name, numbers = (numbers + old.flatMap { it.numbers }).distinct(), rule = rule ?: PrivacyRule.LOCAL_ONLY)
        val theirs = calls.observeAll().first().filter { call ->
            person.matches(call.phoneNumber, call.contactName) && (rule != null || others.none { it.matches(call.phoneNumber, call.contactName) })
        }
        dao.replace(old, person.takeIf { rule != null }, theirs.map { it.id })
    }
}
