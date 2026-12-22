package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.data.alsoCalled
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.io.File
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingFinalizerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dao = FakeCallDao()
    private val notifier = FakeNotifier()
    private var info = CallInfo("+420777", "Jan Novák", CallDirection.INCOMING)
    private var onLookup: () -> Unit = {}
    private var lookupError: Exception? = null
    private val rules = mutableMapOf<String?, PrivacyRule>()
    private val nameRules = mutableMapOf<String?, PrivacyRule>()
    private val encoder = object : AudioEncoder {
        var failWith: Exception? = null
        var onEncode: () -> Unit = {}
        var beforeRead: () -> Unit = {}
        var samples = shortArrayOf()
        override fun encode(source: PcmSource, out: File) {
            failWith?.let { throw it }
            beforeRead()
            samples = source.readAll()
            onEncode()
            out.writeBytes(byteArrayOf(1, 2, 3))
        }
    }
    private val backup = object : AudioEncoder {
        var fail = false
        var samples = shortArrayOf()
        var channels = 0
        override fun encode(source: PcmSource, out: File) {
            if (fail) throw IOException("flac")
            samples = source.readAll(); channels = source.channels
            out.writeBytes(byteArrayOf(4, 5))
        }
    }
    private var split = false
    private val sides = mutableListOf<ShortArray>()
    private var sideError: Exception? = null
    private val sideEncoder = object : AudioEncoder {
        override fun encode(source: PcmSource, out: File) {
            sides += source.readAll()
            out.writeBytes(byteArrayOf(6))
            if (sides.size == 2) sideError?.let { throw it }
        }
    }
    private var enhancerError: Exception? = null

    private fun PcmSource.readAll(): ShortArray {
        val buf = ShortArray(1_000_000)
        return buf.copyOf(read(buf))
    }
    private val finalizer by lazy {
        RecordingFinalizer(dao, CallStorage(tmp.root), encoder, backup, { _, _, _ -> onLookup(); lookupError?.let { throw it }; info }, notifier, { number, name -> listOfNotNull(rules[number], nameRules[name]).minOrNull() }, { rules.isNotEmpty() || nameRules.isNotEmpty() }, sideEncoder, { split }, enhance = { wav, powers, direct, sides -> enhancerError?.let { e -> throw e }; SpeechEnhancer.prepareAll(wav, powers, direct, sides) }, clock = { 9_999L })
    }

    private suspend fun insertCall(wav: File, levels: String?, status: CallStatus = CallStatus.FINALIZING, endedAt: Long? = 61_000L) =
        dao.insert(
            CallEntity(
                startedAt = 1_000L, endedAt = endedAt, wavPath = wav.path, levelsCsv = levels,
                audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = status,
            ),
        )

    private fun loudWav(name: String = "a.wav") = File(tmp.root, name).also { f ->
        WavWriter(f).use { it.write(sine(32_000, amplitude = 8000), 32_000) }
    }

    @Test
    fun success_encodesDeletesWavAndMarksRecorded() = runTest {
        val wav = loudWav()
        val id = insertCall(wav, "-20,-20")
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.RECORDED, row.status)
        assertFalse(wav.exists())
        assertNull(row.wavPath)
        assertEquals(File(tmp.root, "a.m4a").path, row.audioPath)
        assertEquals("+420777", row.phoneNumber)
        assertEquals("Jan Novák", row.contactName)
        assertEquals(CallDirection.INCOMING, row.direction)
        assertFalse(row.silentWarning)
        assertTrue(notifier.silent.isEmpty())
    }

    @Test
    fun success_encodesEnhancedAudioAndKeepsOriginalLosslessly() = runTest {
        val original = sine(16_000, amplitude = 5) + sine(16_000, amplitude = 300) // pauza, řeč
        val wav = File(tmp.root, "q.wav").also { f -> WavWriter(f).use { it.write(original, original.size) } }
        val id = insertCall(wav, "-44,-44")
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(File(tmp.root, "q.flac").path, row.originalPath)
        assertTrue(File(row.originalPath!!).exists())
        assertTrue("původní zvuk beze změny", original.contentEquals(backup.samples))
        assertTrue("upravený je hlasitější", encoder.samples.max() > 5 * original.max())
        assertFalse(wav.exists())
    }

    @Test
    fun stereoRecording_backsUpBothChannels() = runTest {
        val wav = File(tmp.root, "s.wav").also { f -> WavWriter(f, 16_000, 2).use { it.write(sine(32_000), 32_000) } }
        val id = insertCall(wav, "-20")
        finalizer.finalize(id)
        assertEquals(2, backup.channels)
        assertEquals(32_000, backup.samples.size)
        assertEquals(16_000, encoder.samples.size)
    }

    @Test
    fun writesChannelLevelsNextToRecording() = runTest {
        val wav = File(tmp.root, "l.wav").also { f -> WavWriter(f, 16_000, 2).use { it.write(sine(32_000), 32_000) } }
        finalizer.finalize(insertCall(wav, "-20"))
        assertEquals(2, ChannelLevels.read(File(tmp.root, "l.lev"))!!.channels)
    }

    @Test
    fun failedLevelsDoNotStopRecording() = runTest {
        File(tmp.root, "a.lev").mkdir() // zápis do složky selže
        val id = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(id)
        assertEquals(CallStatus.RECORDED, dao.getById(id)!!.status)
    }

    private fun directWav(wav: File, other: Int = 8_000, seconds: Int = 2) = File(tmp.root, wav.nameWithoutExtension + ".direct").also { f ->
        WavWriter(f, 16_000, 2).use { out ->
            val mine = sine(16_000 * seconds, amplitude = 8_000)
            out.write(ShortArray(mine.size * 2) { if (it % 2 == 0) mine[it / 2] else (mine[it / 2] * other / 8_000).toShort() }, mine.size * 2)
        }
    }

    /** Aplikace spadla uprostřed hovoru: přímý záznam má obě strany, mikrofon byl jen záloha. */
    @Test
    fun directRecordingLeftByCrashReplacesMicrophone() = runTest {
        val wav = loudWav()
        directWav(wav)
        val id = insertCall(wav, null, CallStatus.RECORDING, endedAt = null)
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.RECORDED, row.status)
        assertEquals(MicMode.DIRECT, row.micMode)
        assertFalse(File(tmp.root, "a.direct").exists())
    }

    @Test
    fun shortOrOneSidedDirectRecordingIsNotUsedAfterCrash() = runTest {
        for ((other, seconds) in listOf(8_000 to 1, 0 to 2)) {
            val wav = loudWav()
            directWav(wav, other, seconds)
            val id = insertCall(wav, null, CallStatus.RECORDING, endedAt = null)
            finalizer.finalize(id)
            assertEquals(CallStatus.RECORDED, dao.getById(id)!!.status)
            assertNull(dao.getById(id)!!.micMode)
            assertFalse(File(tmp.root, "a.direct").exists())
        }
    }

    /** Mikrofon skončil dřív; i jednostranný přímý záznam celého hovoru je lepší než jeho kousek. */
    @Test
    fun longerDirectRecordingWinsAfterCrash() = runTest {
        val wav = loudWav()
        directWav(wav, other = 0, seconds = 30)
        val id = insertCall(wav, null, CallStatus.RECORDING, endedAt = null)
        finalizer.finalize(id)
        assertEquals(MicMode.DIRECT, dao.getById(id)!!.micMode)
    }

    @Test
    fun enhancerFails_usesOriginalAudio() = runTest {
        enhancerError = IllegalStateException("úprava")
        val id = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(id)
        assertEquals(CallStatus.RECORDED, dao.getById(id)!!.status)
        assertTrue(sine(32_000, amplitude = 8000).contentEquals(encoder.samples))
    }

    @Test
    fun backupFails_keepsWavAsOriginal() = runTest {
        backup.fail = true
        val wav = loudWav()
        val id = insertCall(wav, "-20,-20")
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.RECORDED, row.status)
        assertTrue(wav.exists())
        assertEquals(wav.path, row.originalPath)
        assertNull(row.wavPath)
    }

    @Test
    fun callDeletedDuringFinalization_leavesNoFiles() = runTest {
        val id = insertCall(loudWav(), "-20,-20")
        encoder.onEncode = { dao.rows.remove(id) }
        finalizer.finalize(id)
        assertEquals(emptyList<String>(), tmp.root.list()!!.toList())
        assertTrue(notifier.silent.isEmpty())
    }

    @Test
    fun callDeletedDuringLookup_leavesNoFiles() = runTest {
        val id = insertCall(loudWav(), "-90,-90")
        onLookup = { dao.rows.remove(id) }
        finalizer.finalize(id)
        assertEquals(emptyList<String>(), tmp.root.list()!!.toList())
        assertTrue(notifier.silent.isEmpty())
    }

    /** Nepřijatý hovor nezanechá nahrávku ani řádek, takže se nepřepisuje, neshrnuje ani nezálohuje. */
    @Test
    fun missingOrEmptyAudioStillHonorsCallPrivacyAndUnansweredCalls() = runTest {
        rules["+420777"] = PrivacyRule.NO_RECORD
        val missing = insertCall(File(tmp.root, "missing.wav"), "")
        finalizer.finalize(missing)
        assertNull(dao.getById(missing))
        rules.clear()
        info = info.copy(unanswered = true)
        val empty = insertCall(File(tmp.root, "empty.wav").apply { createNewFile() }, "")
        finalizer.finalize(empty)
        assertNull(dao.getById(empty))
        assertTrue(tmp.root.listFiles().isNullOrEmpty())
    }

    @Test
    fun unansweredCall_leavesNothing() = runTest {
        info = CallInfo("+420777", "Jan Novák", CallDirection.OUTGOING, unanswered = true)
        val id = insertCall(loudWav(), "-90,-90")
        finalizer.finalize(id)
        assertNull(dao.getById(id))
        assertEquals(emptyList<String>(), tmp.root.list()!!.toList())
        assertTrue(notifier.silent.isEmpty())
        assertEquals("zvuk se zbytečně nepřevádí", 0, encoder.samples.size)
    }

    /** Výpis se může zapsat až během převodu zvuku. */
    @Test
    fun lateCallLogEntryIsStillUsed() = runTest {
        val known = info
        info = CallInfo(null, null, CallDirection.UNKNOWN)
        encoder.onEncode = { info = known }
        val id = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(id)
        assertEquals("Jan Novák", dao.getById(id)!!.contactName)
    }

    @Test
    fun unansweredCallWithWavBackup_leavesNothing() = runTest {
        info = CallInfo("+420777", null, CallDirection.OUTGOING, unanswered = true)
        backup.fail = true
        val id = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(id)
        assertNull(dao.getById(id))
        assertEquals(emptyList<String>(), tmp.root.list()!!.toList())
    }

    @Test
    fun hiddenNumber_stillRecorded() = runTest {
        info = CallInfo(null, null, CallDirection.UNKNOWN)
        val id = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.RECORDED, row.status)
        assertNull(row.phoneNumber)
        assertEquals(CallDirection.UNKNOWN, row.direction)
    }

    @Test
    fun encoderFails_keepsWavAndMarksFailed() = runTest {
        encoder.failWith = IOException("kodek")
        val wav = loudWav()
        val id = insertCall(wav, "-20,-20")
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.FAILED, row.status)
        assertEquals("Převod zvuku se nepovedl (IOException)", row.errorMessage)
        assertTrue(wav.exists())
        assertEquals(wav.path, row.wavPath)
    }

    @Test
    fun crashRecovery_noEndedAtNoLevels() = runTest {
        val wav = File(tmp.root, "c.wav").writeCrashedWav(64_000)
        val id = insertCall(wav, levels = null, status = CallStatus.RECORDING, endedAt = null)
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.RECORDED, row.status)
        assertNotNull(row.endedAt)
        assertEquals(2, row.levelsCsv!!.parseLevelsCsv().size)
        assertNotNull(row.durationSec)
    }

    @Test
    fun silentRecording_setsWarningAndNotifies() = runTest {
        val id = insertCall(loudWav(), "-90,-90,-90")
        finalizer.finalize(id)
        assertTrue(dao.getById(id)!!.silentWarning)
        assertEquals(listOf(id), notifier.silent)
    }

    @Test
    fun emptyWav_marksFailed() = runTest {
        val wav = File(tmp.root, "e.wav").writeCrashedWav(0)
        val id = insertCall(wav, null)
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.FAILED, row.status)
        assertEquals("Nahrávka je prázdná", row.errorMessage)
        assertFalse(wav.exists())
        assertNull(row.wavPath)
    }

    @Test
    fun corruptWav_deletesUnrecoverableFileAndMarksFailed() = runTest {
        val wav = File(tmp.root, "bad.wav").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val direct = File(tmp.root, "bad.direct").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val id = insertCall(wav, null)
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.FAILED, row.status)
        assertEquals("Nahrávka je prázdná", row.errorMessage)
        assertFalse(wav.exists())
        assertFalse(direct.exists())
        assertNull(row.wavPath)
    }

    @Test
    fun lookupThrows_keepsAudioAndRecords() = runTest {
        lookupError = SecurityException("call log")
        val id = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.RECORDED, row.status)
        assertNull(row.phoneNumber)
        assertEquals(CallDirection.UNKNOWN, row.direction)
        assertTrue(File(row.audioPath!!).exists())
    }

    @Test
    fun wavMissingButM4aExists_isSuccess() = runTest {
        val wav = File(tmp.root, "g.wav")
        File(tmp.root, "g.m4a").writeBytes(byteArrayOf(1, 2, 3))
        File(tmp.root, "g.flac").writeBytes(byteArrayOf(1, 2, 3))
        val id = insertCall(wav, "-20,-20")
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.RECORDED, row.status)
        assertEquals(File(tmp.root, "g.m4a").path, row.audioPath)
        assertEquals(File(tmp.root, "g.flac").path, row.originalPath)
    }

    @Test
    fun interruptedRecording_keepsWarning() = runTest {
        val id = insertCall(loudWav(), "-20,-20")
        dao.update(dao.getById(id)!!.copy(errorMessage = "Nahrávání se přerušilo: x"))
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.RECORDED, row.status)
        assertEquals("Nahrávání se přerušilo: x", row.errorMessage)
    }

    @Test
    fun markFailed_setsFailedUnlessRecorded() = runTest {
        val a = insertCall(loudWav("h.wav"), "-20")
        val b = insertCall(loudWav("i.wav"), "-20", status = CallStatus.RECORDED)
        finalizer.markFailed(a, "Zpracování selhalo")
        finalizer.markFailed(b, "Zpracování selhalo")
        assertEquals(CallStatus.FAILED, dao.getById(a)!!.status)
        assertEquals("Zpracování selhalo", dao.getById(a)!!.errorMessage)
        assertEquals(CallStatus.RECORDED, dao.getById(b)!!.status)
    }

    @Test
    fun failedRowCanBeRetried() = runTest {
        encoder.failWith = IOException("kodek")
        val id = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(id)
        encoder.failWith = null
        finalizer.finalize(id)
        assertEquals(CallStatus.RECORDED, dao.getById(id)!!.status)
    }

    /** Proces skončil po zápisu výsledku, ale před smazáním WAV; WorkManager úlohu zopakuje. */
    @Test
    fun repeatedAfterCommit_removesLeftoverWav() = runTest {
        val id = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(id)
        val leftover = loudWav()
        finalizer.finalize(id)
        assertFalse(leftover.exists())
        assertTrue(File(dao.getById(id)!!.originalPath!!).exists())
    }

    @Test
    fun alreadyRecorded_isNoOp() = runTest {
        val wav = loudWav()
        val id = insertCall(wav, "-20", status = CallStatus.RECORDED)
        finalizer.finalize(id)
        assertTrue(wav.exists())
    }

    /** Jméno má být vidět hned po zavěšení, ne až po převodu zvuku. */
    @Test
    fun nameIsSavedBeforeEncoding() = runTest {
        val id = insertCall(loudWav(), "-20,-20")
        var during: CallEntity? = null
        encoder.onEncode = { during = dao.rows[id] }
        finalizer.finalize(id)
        assertEquals("Jan Novák", during!!.contactName)
        assertEquals(CallStatus.FINALIZING, during!!.status)
        assertEquals(CallDirection.INCOMING, during!!.direction)
    }

    /** Když telefon číslo při hovoru neprozradil, nahrávka soukromého kontaktu se smaže po něm. */
    @Test
    fun unrecordedContactIsDeletedAfterTheCall() = runTest {
        rules["+420777"] = PrivacyRule.NO_RECORD
        finalizer.finalize(insertCall(loudWav(), "-20,-20"))
        assertTrue(dao.rows.isEmpty())
        assertTrue(tmp.root.listFiles().isNullOrEmpty())
    }

    @Test
    fun uncertainCallLogEntryDeletesNothing() = runTest {
        rules["+420777"] = PrivacyRule.NO_RECORD
        info = info.copy(certain = false)
        val id = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(id)
        assertTrue(dao.getById(id)!!.localOnly)
    }

    /** Číslo z průběhu hovoru má přednost před výpisem, kde může být ještě předchozí hovor. */
    @Test
    fun numberKnownDuringTheCallDecides() = runTest {
        rules["+420777"] = PrivacyRule.NO_RECORD
        info = CallInfo("+420777", null, CallDirection.OUTGOING, certain = false)
        val id = insertCall(loudWav(), "-20,-20")
        dao.update(dao.getById(id)!!.copy(phoneNumber = "+420888"))
        finalizer.finalize(id)
        assertEquals(CallStatus.RECORDED, dao.getById(id)!!.status)
        assertFalse(dao.getById(id)!!.localOnly)
    }

    @Test
    fun privateCallStaysInThePhone() = runTest {
        rules["+420777"] = PrivacyRule.LOCAL_ONLY
        val id = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(id)
        assertTrue(dao.getById(id)!!.localOnly)
        info = CallInfo("+420111", null, CallDirection.INCOMING, others = listOf(Caller("+420777", null)))
        val mixed = insertCall(loudWav("b.wav"), "-20,-20")
        finalizer.finalize(mixed)
        assertTrue("během hovoru se mluvilo i se soukromým kontaktem", dao.getById(mixed)!!.localOnly)
    }

    /** Uživatel mluví první sekundu, druhá strana další. */
    private fun directWav(): File {
        val silence = ShortArray(16_000)
        val me = sine(16_000, amplitude = 3_000) + silence
        val other = silence + sine(16_000, amplitude = 3_000)
        val stereo = ShortArray(64_000) { if (it % 2 == 0) me[it / 2] else other[it / 2] }
        return File(tmp.root, "d.wav").also { f -> WavWriter(f, 16_000, 2).use { it.write(stereo, stereo.size) } }
    }

    @Test
    fun directRecordingKeepsEachSideApart() = runTest {
        split = true
        val id = insertCall(directWav(), "-20")
        dao.update(dao.getById(id)!!.copy(micMode = MicMode.DIRECT))
        finalizer.finalize(id)
        val (me, other) = sides
        fun ShortArray.peak(from: Int, to: Int) = copyOfRange(from, to).maxOf { kotlin.math.abs(it.toInt()) }
        assertEquals("časy sedí s nahrávkou", 32_000, me.size)
        assertTrue(me.peak(2_000, 14_000) > 2_000 && me.peak(20_000, 30_000) < 50)
        assertTrue(other.peak(18_000, 30_000) > 2_000 && other.peak(2_000, 12_000) < 50)
        assertTrue(File(tmp.root, "d.me.m4a").exists() && File(tmp.root, "d.other.m4a").exists())
    }

    @Test
    fun failedSidesDoNotStopTheRecording() = runTest {
        split = true; sideError = IOException("kodek")
        val id = insertCall(directWav(), "-20")
        dao.update(dao.getById(id)!!.copy(micMode = MicMode.DIRECT))
        finalizer.finalize(id)
        assertEquals(CallStatus.RECORDED, dao.getById(id)!!.status)
        assertFalse(File(tmp.root, "d.me.m4a").exists())
    }

    /** Ve výpisu je zatím jen čekající hovor se soukromým kontaktem, nahrávka ale obsahuje i jeho. */
    @Test
    fun differentLoggedNumberCountsAsAnotherPerson() = runTest {
        rules["+420777"] = PrivacyRule.NO_RECORD
        val id = insertCall(loudWav(), "-20,-20")
        dao.update(dao.getById(id)!!.copy(phoneNumber = "+420888"))
        finalizer.finalize(id)
        val row = dao.getById(id)!!
        assertTrue(row.localOnly)
        assertEquals("+420888", row.phoneNumber)
    }

    /** Kdo má soukromé kontakty, tomu neznámý hovor sám neodejde. */
    @Test
    fun unidentifiedCallStaysWhenRulesExist() = runTest {
        info = CallInfo(null, null, CallDirection.UNKNOWN)
        val free = insertCall(loudWav(), "-20,-20")
        finalizer.finalize(free)
        assertFalse(dao.getById(free)!!.localOnly)
        rules["+420999"] = PrivacyRule.LOCAL_ONLY
        val kept = insertCall(loudWav("b.wav"), "-20,-20")
        finalizer.finalize(kept)
        assertTrue(dao.getById(kept)!!.localOnly)
        info = CallInfo(null, null, CallDirection.INCOMING)
        val hidden = insertCall(loudWav("c.wav"), "-20,-20")
        finalizer.finalize(hidden)
        assertFalse("skryté číslo je jistě někdo jiný", dao.getById(hidden)!!.localOnly)
    }

    /** Dlouhý hovor se musí dokončit, i když ho systém při prvním pokusu zastavil. */
    @Test
    fun repeatedAttemptSkipsTheSides() = runTest {
        split = true
        val id = insertCall(directWav(), "-20")
        dao.update(dao.getById(id)!!.copy(micMode = MicMode.DIRECT))
        finalizer.finalize(id, again = true)
        assertEquals(CallStatus.RECORDED, dao.getById(id)!!.status)
        assertTrue(sides.isEmpty())
    }

    /** Volal přes WhatsApp, číslo telefon nezná: rozhoduje jméno z oznámení, i když výpis ukazuje jen starší hovor. */
    @Test
    fun unrecordedContactFromAppIsDeleted() = runTest {
        nameRules["Maminka"] = PrivacyRule.NO_RECORD
        info = CallInfo("+420111", null, CallDirection.INCOMING, certain = false)
        val id = insertCall(loudWav(), "-20,-20")
        dao.update(dao.getById(id)!!.copy(app = "com.whatsapp", contactName = "Maminka"))
        finalizer.finalize(id)
        assertTrue(dao.rows.isEmpty())
        assertTrue(tmp.root.listFiles().isNullOrEmpty())
    }

    /** Do hovoru přes WhatsApp se přidal běžný hovor s někým jiným: nahrávka obsahuje oba, nesmí tedy odejít ani se smazat. */
    @Test
    fun appCallOverlappedByAnotherStaysInThePhone() = runTest {
        for (rule in PrivacyRule.entries) {
            nameRules["Maminka"] = rule
            info = CallInfo("+420111", "Kolega", CallDirection.INCOMING)
            val id = insertCall(loudWav("$rule.wav"), "-20,-20")
            dao.update(dao.getById(id)!!.copy(app = "com.whatsapp", contactName = "Maminka"))
            finalizer.finalize(id)
            assertTrue("$rule", dao.getById(id)!!.localOnly)
        }
    }

    /** Nenahrávaný kontakt jen zazvonil během schůzky (nebo hovoru ze skrytého čísla): nahrávka patří někomu jinému. */
    @Test
    fun ringingContactDoesNotDeleteAnotherCall() = runTest {
        nameRules["Maminka"] = PrivacyRule.NO_RECORD
        suspend fun finalized(name: String, found: CallInfo, change: (CallEntity) -> CallEntity): CallEntity? {
            info = found
            val id = insertCall(loudWav("$name.wav"), "-20,-20")
            dao.update(change(dao.getById(id)!!).copy(app = "com.whatsapp"))
            finalizer.finalize(id)
            return dao.getById(id)
        }
        val nothing = CallInfo(null, null, CallDirection.UNKNOWN)
        val meeting = finalized("a", nothing) { it.copy(contactName = "Maminka", otherCallers = "Porada týmu") }
        assertTrue("schůzka zůstane v telefonu", meeting!!.localOnly)
        val hidden = finalized("b", CallInfo(null, null, CallDirection.INCOMING)) { it.copy(contactName = "Maminka") }
        assertTrue("hovor ze skrytého čísla", hidden!!.localOnly)
        val renamed = finalized("c", CallInfo(null, null, CallDirection.INCOMING)) { it.copy(contactName = "Kolega", otherCallers = "Maminka") }
        assertTrue("soukromý hovor přejmenovalo další zvonění", renamed!!.localOnly)
        nameRules.clear()
        val free = finalized("d", nothing) { it.copy(contactName = "Kolega", otherCallers = "Porada týmu") }
        assertFalse("bez pravidel se nic nemění", free!!.localOnly)
    }

    /** Volal nenahrávaný kontakt a do hovoru se přidal Petr: jeho část se nesmí smazat s ní. */
    @Test
    fun unrecordedContactJoinedByAnotherIsKept() = runTest {
        rules["+420777"] = PrivacyRule.NO_RECORD
        info = CallInfo("+420777", null, CallDirection.INCOMING, others = listOf(Caller("+420888", "Petr")))
        val logged = insertCall(loudWav("a.wav"), "-20,-20")
        finalizer.finalize(logged)
        assertTrue(dao.getById(logged)!!.localOnly)
        info = CallInfo("+420777", null, CallDirection.INCOMING)
        val fromApp = insertCall(loudWav("b.wav"), "-20,-20")
        dao.update(dao.getById(fromApp)!!.copy(phoneNumber = "+420777", otherCallers = "Petr"))
        finalizer.finalize(fromApp)
        assertTrue(dao.getById(fromApp)!!.localOnly)
    }

    /** Kdo se přidal podle výpisu hovorů, se uloží: pravidlo pro něj může přibýt nebo se změnit až po hovoru. */
    @Test
    fun peopleFromCallLogAreRemembered() = runTest {
        info = CallInfo("+420777", "Jan", CallDirection.INCOMING, others = listOf(Caller("+420888", "Maminka"), Caller(null, null)))
        val id = insertCall(loudWav(), "-20,-20")
        dao.update(dao.getById(id)!!.copy(app = "com.whatsapp", contactName = "Eva"))
        finalizer.finalize(id)
        assertEquals("Jan", dao.getById(id)!!.contactName)
        assertEquals(listOf("Maminka", "+420888", "Eva"), dao.getById(id)!!.alsoCalled)
    }

    /** Během schůzky v Teams se krátce mluvilo s nenahrávaným kontaktem: schůzka se kvůli tomu nesmí smazat. */
    @Test
    fun phoneCallDuringMeetingDoesNotDeleteTheMeeting() = runTest {
        rules["+420111"] = PrivacyRule.NO_RECORD
        info = CallInfo("+420111", null, CallDirection.INCOMING)
        val id = insertCall(loudWav(), "-20,-20")
        dao.update(dao.getById(id)!!.copy(app = "com.microsoft.teams", contactName = "Porada týmu"))
        finalizer.finalize(id)
        assertTrue(dao.getById(id)!!.localOnly)
    }

    /** Pravidlo přidané až po hovoru dosavadní nahrávky nemaže; platí to i při opakovaném zpracování. */
    @Test
    fun laterRuleDoesNotDeleteOldAppCall() = runTest {
        nameRules["Maminka"] = PrivacyRule.NO_RECORD
        info = CallInfo(null, null, CallDirection.UNKNOWN)
        val id = insertCall(loudWav(), "-20,-20")
        dao.update(dao.getById(id)!!.copy(app = "com.whatsapp", contactName = "Maminka", localOnly = true))
        finalizer.finalize(id)
        assertEquals(CallStatus.RECORDED, dao.getById(id)!!.status)
    }

    /** Zastavená úloha nesmí dál převádět zvuk na pozadí vedle nového pokusu. */
    @Test
    fun cancelledFinalizationStopsReading() = runTest {
        val wav = loudWav()
        val id = insertCall(wav, "-20,-20")
        val job = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { finalizer.finalize(id) }
        encoder.beforeRead = { job.cancel() }
        job.join()
        assertTrue("převod k poslechu dál nečte", encoder.samples.isEmpty())
        assertTrue(wav.exists())
        assertEquals(CallStatus.FINALIZING, dao.getById(id)!!.status)
        assertTrue("záloha se už nepřevádí", backup.samples.isEmpty())
    }

    /** Výchozí sloučený průchod WAV vytvoří stejnou nahrávku, strany i ChannelLevels jako oddělené průchody. */
    @Test
    fun defaultMergedPipelineProducesValidMainMixSidesAndChannelLevels() = runTest {
        split = true
        val wav = directWav()
        val expectedLevels = ChannelLevels.measure(wav)
        val mergedFinalizer = RecordingFinalizer(
            dao, CallStorage(tmp.root), encoder, backup, { _, _, _ -> info }, notifier,
            sideEncoder = sideEncoder, splitSides = { split }, clock = { 9_999L },
        )
        val id = insertCall(wav, levels = null, status = CallStatus.RECORDING, endedAt = null)
        dao.update(dao.getById(id)!!.copy(micMode = MicMode.DIRECT))
        mergedFinalizer.finalize(id)
        val row = dao.getById(id)!!
        assertEquals(CallStatus.RECORDED, row.status)
        assertEquals("LevelMeter se změří v témže průchodu", 2, row.levelsCsv!!.parseLevelsCsv().size)
        assertEquals(32_000, encoder.samples.size)
        val (me, other) = sides
        fun ShortArray.peak(from: Int, to: Int) = copyOfRange(from, to).maxOf { kotlin.math.abs(it.toInt()) }
        assertEquals(32_000, me.size)
        assertTrue(me.peak(2_000, 14_000) > 2_000 && me.peak(20_000, 30_000) < 50)
        assertTrue(other.peak(18_000, 30_000) > 2_000 && other.peak(2_000, 12_000) < 50)
        val written = ChannelLevels.read(File(tmp.root, "d.lev"))!!
        assertEquals(expectedLevels.channels, written.channels)
        assertEquals(expectedLevels.meanDb(0, listOf(0L..2_000L))!!, written.meanDb(0, listOf(0L..2_000L))!!, 0.01)
        assertEquals(expectedLevels.meanDb(1, listOf(0L..2_000L))!!, written.meanDb(1, listOf(0L..2_000L))!!, 0.01)
    }

    @Test
    fun finalizationsNeverOverlapEvenWhenSuspended() = runTest {
        val events = mutableListOf<Int>()
        val jobs = (1..2).map { id ->
            launch {
                FinalizeRecordingWorker.serially {
                    events.add(id)
                    delay(10)
                    events.add(-id)
                }
            }
        }
        jobs.forEach { it.join() }
        assertEquals(listOf(1, -1, 2, -2), events)
    }
}
