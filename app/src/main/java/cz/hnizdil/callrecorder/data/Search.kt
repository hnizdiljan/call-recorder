package cz.hnizdil.callrecorder.data

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import java.text.Normalizer

/** Fulltext nad větami přepisu; nerozlišuje velikost písmen ani diakritiku. Obsah v něm udržuje Room. */
@Entity(tableName = "phrases_fts")
@Fts4(contentEntity = PhraseEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
data class PhraseFts(val text: String, val correctedText: String?)

/** Fulltext nad shrnutími a jejich body; nerozlišuje velikost písmen ani diakritiku. Obsah v něm udržuje Room. */
@Entity(tableName = "summaries_fts")
@Fts4(contentEntity = SummaryEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
data class SummaryFts(val title: String, val summary: String, val keyPoints: List<String>)

/** Úsek řeči jednoho mluvčího pro proužek rozhovoru. */
data class SpeechSegment(val startMs: Long, val durationMs: Long, val isMe: Boolean)

data class CallText(val callId: Long, val text: String)

data class OpenTaskCount(val callId: Long, val count: Int)

private val SEPARATORS = Regex("""[^\p{L}\p{N}]+""")
private val ACCENTS = Regex("""\p{Mn}+""")

/** Slova hledaného textu; malými písmeny a bez diakritiky. */
fun searchWords(text: String): List<String> = foldForSearch(text).split(SEPARATORS).filter { it.isNotEmpty() }

fun foldForSearch(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(ACCENTS, "").lowercase()

/** Dotaz pro FTS: všechna slova, každé stačí začátkem. Malá písmena zaručí, že OR a NOT zůstanou slovy. Null bez slov. */
fun ftsQuery(text: String): String? = searchWords(text).takeIf { it.isNotEmpty() }?.joinToString(" ") { "$it*" }
