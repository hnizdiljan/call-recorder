package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.i18n.mark
import cz.hnizdil.callrecorder.settings.AzureSettings
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Otázka s tím, na co se uživatel ptal před ní. */
data class Question(val text: String, val previous: List<Pair<String, String>>, /** Dnešní den a čas, ať jde spočítat „minulý týden“. */ val now: String, val userName: String, /** V jakém jazyku odpovědět. */ val language: String = "cs")

/** Kam se podívat; [answer] je rovnou odpověď, když stačila shrnutí. */
data class Lead(val calls: List<Long>, val words: List<String>, val answer: String?)

/** Místo v přepisu: hovor a pořadí věty. */
data class Place(val callId: Long, val phrase: Int)

data class Reply(val text: String, val places: List<Place>)

interface Assistant {
    /** Podle seznamu hovorů se shrnutím vybere ty, které je potřeba přečíst. */
    suspend fun choose(question: Question, index: String, azure: AzureSettings): Lead
    /** Odpoví z přepisů. */
    suspend fun answer(question: Question, transcripts: String, azure: AzureSettings): Reply
}

class AzureAssistant(http: AzureHttp) : Assistant {
    private val chat = AzureChat(http)

    // Podklady jsou před otázkou: další otázka má stejný začátek a Azure ho z mezipaměti počítá levněji.
    override suspend fun choose(question: Question, index: String, azure: AzureSettings): Lead {
        val result = chat.ask<LeadAnswer>(azure, question.words.chooseCalls, "${question.words.calls}:\n" + index + "\n\n" + describe(question), "lead", LEAD_SCHEMA, errors())
        return Lead(result.calls, result.words.filter { it.isNotBlank() }, result.answer?.trim()?.ifEmpty { null })
    }

    override suspend fun answer(question: Question, transcripts: String, azure: AzureSettings): Reply {
        val result = chat.ask<ReplyAnswer>(azure, question.words.answerFromCalls, "${question.words.transcripts}:\n" + transcripts + "\n\n" + describe(question), "reply", REPLY_SCHEMA, errors())
        return Reply(result.answer.trim(), result.sources.map { Place(it.call, it.sentence) })
    }

    private val Question.words get() = PromptWords.of(language)

    private fun describe(question: Question) = buildString {
        val words = question.words
        append("${words.now}: ${question.now}\n")
        if (question.userName.isNotBlank()) append("${words.user}: ${question.userName}\n")
        if (question.previous.isNotEmpty()) append("\n${words.history}:\n")
        question.previous.forEach { (asked, answered) -> append("${words.question}: $asked\n${words.answer}: $answered\n") }
        append("\n${words.question}: ${question.text}")
    }

    private fun errors() = ChatErrors(
        filteredText = mark("Azure otázku nebo hovory odmítl (filtr obsahu)"), tooLongText = mark("Hovorů k otázce je moc, zeptejte se přesněji"),
        refusedText = mark("Model na otázku odmítl odpovědět"), incompleteText = mark("Azure vrátil neúplnou odpověď"),
    )

    @Serializable private data class LeadAnswer(val calls: List<Long>, val words: List<String>, val answer: String? = null)
    @Serializable private data class ReplyAnswer(val answer: String, val sources: List<Source>)
    @Serializable private data class Source(val call: Long, @SerialName("sentence") val sentence: Int)

    private companion object {
        val LEAD_SCHEMA: JsonObject = Json.decodeFromString(
            """
            {"type":"object","additionalProperties":false,"required":["calls","words","answer"],"properties":{
              "calls":{"type":"array","items":{"type":"integer"}},
              "words":{"type":"array","items":{"type":"string"}},
              "answer":{"type":["string","null"]}}}
            """,
        )
        val REPLY_SCHEMA: JsonObject = Json.decodeFromString(
            """
            {"type":"object","additionalProperties":false,"required":["answer","sources"],"properties":{
              "answer":{"type":"string"},
              "sources":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["call","sentence"],"properties":{
                "call":{"type":"integer"},"sentence":{"type":"integer"}}}}}}
            """,
        )

    }
}
