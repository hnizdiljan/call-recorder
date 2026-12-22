package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.i18n.dateFormat
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.formatDuration
import cz.hnizdil.callrecorder.ui.taskLine
import cz.hnizdil.callrecorder.ui.who
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm")
private val READABLE_TIME get() = dateFormat("d. M. yyyy H:mm")
private val UNSAFE = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

fun fileSafe(name: String): String = name.replace(UNSAFE, "-")

/** Jméno souborů hovoru bez přípony; bez znaků, které vadí ve Windows. */
fun backupName(call: CallEntity, zone: ZoneId): String =
    Instant.ofEpochMilli(call.startedAt).atZone(zone).format(FILE_TIME) + " " + fileSafe(call.who)

/** Shrnutí, úkoly a přepis jako prostý text. Jestli je úkol splněný, záloha neuvádí – nezůstalo by to pravda. */
fun backupText(call: CallEntity, summary: SummaryEntity?, tasks: List<TaskEntity>, phrases: List<PhraseEntity>, zone: ZoneId): String = buildString {
    summary?.let { appendLine(it.title) }
    val kind = when (call.direction) {
        CallDirection.INCOMING -> tr("příchozí hovor")
        CallDirection.OUTGOING -> tr("odchozí hovor")
        CallDirection.UNKNOWN -> tr("hovor")
    }
    append("${call.who}, $kind ${Instant.ofEpochMilli(call.startedAt).atZone(zone).format(READABLE_TIME)}")
    formatDuration(call.durationSec).ifEmpty { null }?.let { append(tr(", délka {0}", it)) }
    appendLine()
    if (summary != null) {
        appendLine("\n${summary.summary}")
        if (summary.keyPoints.isNotEmpty()) appendLine()
        summary.keyPoints.forEach { appendLine("• $it") }
        if (tasks.isNotEmpty()) appendLine(tr("\nÚkoly:"))
        tasks.forEach { appendLine("• " + taskLine(it, call.who)) }
    }
    if (phrases.isNotEmpty()) appendLine(tr("\nPřepis:"))
    for (phrase in phrases) {
        val time = formatDuration((phrase.startMs / 1000).toInt())
        appendLine("$time ${if (phrase.isMe) tr("Já") else call.who}: ${phrase.shownText}${if (phrase.uncertain) tr(" (nejisté)") else ""}")
    }
}
