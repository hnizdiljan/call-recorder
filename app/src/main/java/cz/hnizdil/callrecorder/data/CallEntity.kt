package cz.hnizdil.callrecorder.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod

enum class CallStatus { RECORDING, FINALIZING, RECORDED, FAILED }

enum class CallDirection { INCOMING, OUTGOING, UNKNOWN }

@Entity(
    tableName = "calls",
    indices = [
        Index("startedAt"),
        Index("status"),
        Index("transcriptStatus"),
        Index("summaryStatus"),
        Index("backupStatus"),
    ],
)
data class CallEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long? = null,
    val durationSec: Int? = null,
    val phoneNumber: String? = null,
    val contactName: String? = null,
    val direction: CallDirection = CallDirection.UNKNOWN,
    val wavPath: String? = null,
    val audioPath: String? = null,
    val audioSource: AudioSourceOption,
    val speakerMethod: SpeakerMethod,
    val speakerApplied: Boolean = false,
    val status: CallStatus,
    val errorMessage: String? = null,
    val silentWarning: Boolean = false,
    /** Hlasitost v dBFS po sekundách, oddělená čárkami. */
    val levelsCsv: String? = null,
    /** Bezztrátová záloha původního zvuku (FLAC, výjimečně WAV). */
    val originalPath: String? = null,
    /** Skutečně použitý mikrofon; u hovorů ze starší verze chybí. */
    val micMode: MicMode? = null,
    /** Vstup, mikrofony a kanály, které při hovoru hlásil systém; podle vstupu se pozná [onlyMyVoice]. */
    val micDetail: String? = null,
    /** Hovor šel do sluchátek, druhá strana v nahrávce nejspíš chybí. */
    @ColumnInfo(defaultValue = "0") val headsetWarning: Boolean = false,
    @ColumnInfo(defaultValue = "NONE") val transcriptStatus: StepStatus = StepStatus.NONE,
    val transcriptError: String? = null,
    @ColumnInfo(defaultValue = "NONE") val summaryStatus: StepStatus = StepStatus.NONE,
    val summaryError: String? = null,
    /** Záloha do cloudu. */
    @ColumnInfo(defaultValue = "NONE") val backupStatus: StepStatus = StepStatus.NONE,
    val backupError: String? = null,
    /** Soukromý hovor: sám se nikam neposílá, ani k přepisu, ani do zálohy, ani do otázek. */
    @ColumnInfo(defaultValue = "0") val localOnly: Boolean = false,
    /** Uživatel soukromý hovor přesto sám poslal ke zpracování. */
    @ColumnInfo(defaultValue = "0") val sendApproved: Boolean = false,
    /** Balíček aplikace, přes kterou hovor šel (Teams, Messenger…); null = běžný hovor. */
    val app: String? = null,
    /** Předpočítaný proužek rozhovoru pro seznam hovorů; null = zatím nespočítán, prázdný = bez řeči. */
    val strip: String? = null,
)

/** Lehký řádek hovoru bez [CallEntity.levelsCsv] (kromě ověření ticha) a celého [CallEntity.micDetail]. */
data class CallListRow(
    val id: Long,
    val startedAt: Long,
    val durationSec: Int?,
    val phoneNumber: String?,
    val contactName: String?,
    val direction: CallDirection,
    val wavPath: String?,
    val audioPath: String?,
    val status: CallStatus,
    val errorMessage: String?,
    val silentWarning: Boolean,
    val silentLevelsCsv: String?,
    val micMode: MicMode?,
    val micInput: String?,
    val headsetWarning: Boolean,
    val transcriptStatus: StepStatus,
    val summaryStatus: StepStatus,
    val localOnly: Boolean,
    val app: String?,
    val strip: String?,
)

/** Lehký odkaz na hovor pro přiřazení pravidel soukromých kontaktů. */
data class CallContactRef(val id: Long, val phoneNumber: String?, val contactName: String?)

fun CallEntity.toListRow() = CallListRow(
    id = id,
    startedAt = startedAt,
    durationSec = durationSec,
    phoneNumber = phoneNumber,
    contactName = contactName,
    direction = direction,
    wavPath = wavPath,
    audioPath = audioPath,
    status = status,
    errorMessage = errorMessage,
    silentWarning = silentWarning,
    silentLevelsCsv = if (silentWarning) levelsCsv else null,
    micMode = micMode,
    micInput = micDetail?.take(24),
    headsetWarning = headsetWarning,
    transcriptStatus = transcriptStatus,
    summaryStatus = summaryStatus,
    localOnly = localOnly,
    app = app,
    strip = strip,
)

/** Hovor se nesmí odeslat, ani kdyby na to čekala dřív naplánovaná úloha. */
val CallEntity.mustNotLeave: Boolean get() = localOnly && !sendApproved

/**
 * Hovor nahrál mikrofon auta nebo sluchátek (vstup má místo jména bluetoothovou adresu). Druhou stranu z něj
 * telefon odečítá jako ozvěnu, takže každý hlas v nahrávce patří uživateli.
 */
val CallEntity.onlyMyVoice: Boolean get() = isBluetoothInput(micDetail)

fun isBluetoothInput(detail: String?): Boolean = detail?.let(BLUETOOTH_INPUT::containsMatchIn) ?: false

/** Začátek [CallEntity.micDetail], za kterým je adresa vstupu. Uložené hovory ho mají v sobě, proto se nesmí měnit. */
const val MIC_INPUT_PREFIX = "vstup "

/** Android část adresy skrývá za X. */
private val BLUETOOTH_INPUT = Regex("^$MIC_INPUT_PREFIX(?:[0-9A-FX]{2}:){5}[0-9A-FX]{2};")
