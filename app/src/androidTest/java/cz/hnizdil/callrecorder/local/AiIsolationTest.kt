package cz.hnizdil.callrecorder.local

import android.app.ActivityManager
import android.os.Process
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.data.*
import cz.hnizdil.callrecorder.settings.*
import java.io.File
import java.time.ZonedDateTime
import cz.hnizdil.callrecorder.processing.SummaryRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only on a dedicated emulator with two synthetic, interleaved audio tracks. */
class AiIsolationTest {
    @Test fun recoverPrivateCall() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("isolation") == "true" && android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val app = (ctx.applicationContext as CallRecorderApp).container
        val old = app.azureStore.current()
        check(old.key.isBlank() && old.geminiKey.isBlank() && app.callDao.observeAll().first().isEmpty())
        val model = Model.valueOf(args.getString("model") ?: "CZECH")
        val audio = File(ctx.noBackupFilesDir, "models/clean.wav")
        check(model.ready(ctx) && app.storage.sidesFor(audio).all { it.exists() })
        val id = app.callDao.insert(CallEntity(startedAt = System.currentTimeMillis(), durationSec = 44,
            audioPath = audio.path, audioSource = AudioSourceOption.VOICE_RECOGNITION,
            speakerMethod = SpeakerMethod.OFF, micMode = MicMode.DIRECT, localOnly = true, status = CallStatus.RECORDED))
        try {
            app.azureStore.update { it.copy(transcriptMode = StepMode.LOCAL, transcriptModel = model,
                summaryMode = StepMode.LOCAL, summaryModel = Model.GEMMA_E2B, autoSummary = false) }
            val main = Process.myPid()
            app.transcription.request(id)
            if (args.getString("kill") == "true") {
                val manager = ctx.getSystemService(ActivityManager::class.java)
                withTimeout(90000) {
                    while (!ctx.aiProgress(id).walk().any { it.isFile && it.extension != "tmp" }) delay(50)
                    val pid = manager.runningAppProcesses.single { it.processName == "${ctx.packageName}:ai" }.pid
                    check(pid != main)
                    Log.i("AiIsolation", "killing ai=$pid after checkpoint, main=$main")
                    Process.killProcess(pid)
                    app.callDao.observeById(id).first { it?.transcriptStatus == StepStatus.QUEUED && it.transcriptError != null }
                    check(Process.myPid() == main)
                    Log.i("AiIsolation", "main alive; waiting for WorkManager retry")
                }
            }
            withTimeout(240000) {
                app.callDao.observeById(id).first {
                    check(it?.transcriptStatus != StepStatus.FAILED) { it?.transcriptError.orEmpty() }
                    it?.transcriptStatus == StepStatus.DONE
                }
            }
            val phrases = app.database.transcriptDao().getPhrases(id)
            Log.i("AiIsolation", "$model " + phrases.joinToString { "${it.isMe}@${it.startMs}+${it.durationMs} ${it.text}" })
            check(phrases.map { it.isMe }.distinct().size == 2 && phrases.all { it.durationMs > 0 })
            check(phrases.zipWithNext().all { (a,b) -> a.startMs <= b.startMs })
            check(phrases.zipWithNext().count { (a,b) -> a.isMe != b.isMe } >= 4)
            if (args.getString("summary") == "true") {
                app.summaries.request(id)
                withTimeout(240000) {
                    app.callDao.observeById(id).first {
                        check(it?.summaryStatus != StepStatus.FAILED) { it?.summaryError.orEmpty() }
                        it?.summaryStatus == StepStatus.DONE
                    }
                }
                check(app.database.summaryDao().hasSummary(id))
            }
            check(!app.callDao.getById(id)!!.sendApproved)
        } finally {
            app.azureStore.update { old }
            app.callDao.delete(app.callDao.getById(id)!!)
        }
    }

    @Test fun interruptedLongSummary() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("stress") == "true" &&
            android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val text = buildList {
            add(true to "Za opravu vrat nabízím cenu osmnáct tisíc korun. Pošlu smlouvu do úterý a zavolám revizákovi ve středu v devět.")
            add(false to "Dobře, já objednám zámečníka na středu do devíti.")
            for (room in 1..36) {
                add(false to "V místnosti číslo $room máme původní dřevěné dveře. Podle technika se na nich časem projeví změny počasí, a proto je vhodné kontrolovat, jestli se dobře otevírají. Na fotce je vidět odřený roh.")
                add(true to "Díky, podklady k místnosti $room už mám. Zárubně jsme zkontrolovali při prohlídce. Barvu ponecháme původní a jiné stavební práce zde neplánujeme.")
            }
            add(false to "Změna dohody. Středu rušíme, zámečníka vůbec neobjednám a revizákovi nikdo volat nebude. Konečná cena opravy vrat je patnáct tisíc korun včetně daně.")
            add(true to "Souhlasím s částkou 15 000 korun včetně daně. Místo úterý pošlu já smlouvu ve čtvrtek 24. prosince 2026 do 14:30. To je jediný zbývající úkol.")
        }
        val request = SummaryRequest(CallDirection.OUTGOING, null, "", ZonedDateTime.parse("2026-12-21T09:00:00+01:00"), text)
        val progress = ctx.aiProgress(-7)
        progress.deleteRecursively()
        try {
            val result = async(AiCall(-7)) {
                AiClient(ctx).summarizer.summarize(request, AzureSettings(summaryMode = StepMode.LOCAL, summaryModel = Model.GEMMA_E2B))
            }
            withTimeout(120000) {
                while (!progress.walk().any { it.isFile && it.extension == "json" }) delay(100)
            }
            AiClient.callActive.value = true
            delay(2500)
            check(!result.isCompleted)
            AiClient.callActive.value = false
            val summary = withTimeout(360000) { result.await() }
            Log.i("AiIsolation", "synthetic input=${text.sumOf { it.second.length }} chars, output=$summary")
            check(summary.summary.isNotBlank())
        } finally {
            AiClient.callActive.value = false
            progress.deleteRecursively()
        }
    }
}
