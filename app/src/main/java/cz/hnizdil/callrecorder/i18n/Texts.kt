package cz.hnizdil.callrecorder.i18n

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import cz.hnizdil.callrecorder.R
import cz.hnizdil.callrecorder.data.AppDatabase
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Jazyk aplikace. Čeština je přímo v kódu, ostatní jsou v resources/i18n/texty.tsv. */
enum class AppLanguage(val tag: String, val title: String) {
    CZECH("cs", "Čeština"), ENGLISH("en", "English"), POLISH("pl", "Polski");

    val locale: Locale = Locale.forLanguageTag(tag)
}

/** Text v jazyku aplikace; [czech] je český text a zároveň klíč do překladů, {0}, {1}… nahradí [args]. */
fun tr(czech: String, vararg args: Any?): String {
    val pattern = Texts.find(czech)
    return if (args.isEmpty()) pattern else PLACE.replace(pattern) { args[it.groupValues[1].toInt()].toString() }
}

/** Označí text, který přeloží až [tr] v místě použití; hodí se tam, kde text vzniká jednou při startu. */
fun mark(czech: String): String = czech

/** Počet se správným tvarem slova: 1 úkol, 2 úkoly, 5 úkolů. V překladech je klíčem „úkol|úkoly|úkolů“. */
fun counted(count: Int, one: String, few: String, many: String): String {
    val forms = if (Texts.language == AppLanguage.CZECH) listOf(one, few, many) else Texts.find("$one|$few|$many").split('|')
    return "$count ${forms[pluralForm(count, Texts.language)]}"
}

internal fun pluralForm(count: Int, language: AppLanguage): Int = when {
    count == 1 -> 0
    language == AppLanguage.ENGLISH -> 2
    language == AppLanguage.CZECH -> if (count in 2..4) 1 else 2
    // Polsky „22 zadania“, ale „12 zadań“.
    else -> if (count % 10 in 2..4 && count % 100 !in 12..14) 1 else 2
}

/** Datum nebo čas ve tvaru obvyklém v jazyku aplikace. */
fun dateFormat(czechPattern: String): DateTimeFormatter =
    FORMATS.getOrPut(Texts.language to czechPattern) { DateTimeFormatter.ofPattern(tr(czechPattern), Texts.language.locale) }

private val PLACE = Regex("""\{(\d)\}""")
private val FORMATS = ConcurrentHashMap<Pair<AppLanguage, String>, DateTimeFormatter>()

object Texts {
    @Volatile
    var language: AppLanguage = AppLanguage.CZECH
        internal set

    /** V jakém jazyku mají být shrnutí a úkoly: zvolený jazyk aplikace, jinak první jazyk telefonu, i když do něj aplikace přeložená není. */
    @Volatile
    var output: Locale = AppLanguage.CZECH.locale
        internal set

    /** Český text a překlady v pořadí [AppLanguage]. */
    internal val table: Map<String, List<String>> by lazy {
        val lines = Texts::class.java.getResourceAsStream("/i18n/texty.tsv")!!.bufferedReader().use { it.readLines() }
        lines.filter { it.isNotEmpty() }.associate { line -> line.replace("\\n", "\n").split('\t').let { it[0] to it } }
    }

    internal fun find(czech: String): String =
        if (language == AppLanguage.CZECH) czech else table[czech]?.getOrNull(language.ordinal)?.ifEmpty { null } ?: czech

    /** Český text ve všech jazycích; pro čtení toho, co aplikace uložila v jiném jazyku. */
    fun everyFormOf(czech: String): Set<String> = table[czech].orEmpty().toSet() + czech

    /** Volá se při startu každého procesu a po každé změně jazyka. */
    fun load(context: Context) {
        // Hned po volbě jazyka vrací zdroje ještě starý jazyk, proto má volba přednost.
        val tag = context.getString(R.string.language)
        language = chosen(context) ?: AppLanguage.entries.first { it.tag == tag }
        val manager = context.getSystemService(LocaleManager::class.java)
        output = listOf(manager.applicationLocales, manager.systemLocales).firstOrNull { !it.isEmpty }?.get(0) ?: language.locale
    }

    /** Null = jazyk podle telefonu. Android si volbu pamatuje sám a obrazovku znovu vytvoří. */
    fun choose(context: Context, language: AppLanguage?) {
        context.getSystemService(LocaleManager::class.java).applicationLocales =
            language?.let { LocaleList(it.locale) } ?: LocaleList.getEmptyLocaleList()
    }

    fun chosen(context: Context): AppLanguage? {
        val chosen = context.getSystemService(LocaleManager::class.java).applicationLocales
        return if (chosen.isEmpty) null else AppLanguage.entries.firstOrNull { it.tag == chosen[0].language }
    }

    /** Do verze 0.9.0 uměla aplikace jen česky. Kdo ji už používal a aktualizuje, tomu zůstane čeština, i když má telefon v jiném jazyku. */
    fun keepCzechAfterUpdate(context: Context) {
        val asked = File(context.noBackupFilesDir, "language")
        if (asked.exists()) return
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val used = context.getDatabasePath(AppDatabase.NAME).exists()
        if (used && info.lastUpdateTime > info.firstInstallTime && chosen(context) == null) choose(context, AppLanguage.CZECH)
        asked.createNewFile()
    }
}
