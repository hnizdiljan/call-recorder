package cz.hnizdil.callrecorder.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService

enum class CallStatus { RECORDING, FINALIZING, RECORDED, FAILED }

enum class CallDirection { INCOMING, OUTGOING, UNKNOWN }

@Entity(
    tableName = "calls",
    indices = [Index("startedAt"), Index("status"), Index("transcriptStatus"), Index("summaryStatus"), Index("backupStatus")],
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
    /** Uživatel dovolil poslat text soukromého hovoru ke shrnutí službě [textTo]. Zvuk má vlastní souhlas [audioTo]. */
    @ColumnInfo(defaultValue = "0") val sendApproved: Boolean = false,
    /** Balíček aplikace, přes kterou hovor šel (Teams, Messenger…); null = běžný hovor. */
    val app: String? = null,
    /** Služba, které uživatel dovolil poslat zvuk soukromého hovoru; pro jinou službu se aplikace zeptá znovu. */
    val audioTo: TranscriptService? = null,
    /** Viz [alsoCalled], po řádcích. */
    val otherCallers: String? = null,
    /** Hovor označený záložkou; jen v telefonu, záloha ho nenese. */
    @ColumnInfo(defaultValue = "0") val favorite: Boolean = false,
    /** Služba, které uživatel dovolil poslat text soukromého hovoru; null = Azure, dřív jiná nebyla. */
    val textTo: SummaryService? = null,
)

/**
 * Kdo další mohl být v nahrávce: jména a čísla z upozornění aplikací pro volání a z výpisu hovorů; prázdné = neví se
 * kdo. Jestli byl opravdu slyšet, se vždy nepozná: nahrávka se proto kvůli pravidlu jednoho z nich nemaže a nikam sama neodejde.
 */
val CallEntity.alsoCalled: List<String> get() = alsoCalled(otherCallers)

fun alsoCalled(otherCallers: String?): List<String> = otherCallers?.split('\n').orEmpty()

fun CallEntity.withAlsoCalled(names: List<String>): CallEntity =
    copy(otherCallers = names.distinct().joinToString("\n").takeIf { names.isNotEmpty() })

/**
 * Smí text hovoru shrnout [service]? Souhlas u soukromého platí jen pro službu, kterou uživatel viděl v dotazu, a platí
 * i pro dřív naplánovanou úlohu.
 */
fun CallEntity.mayRead(service: SummaryService): Boolean =
    service == SummaryService.LOCAL || !localOnly || sendApproved && (textTo ?: SummaryService.AZURE) == service

/**
 * Hovor nahrál mikrofon auta nebo sluchátek (vstup má místo jména bluetoothovou adresu). Druhou stranu z něj
 * telefon odečítá jako ozvěnu, takže každý hlas v nahrávce patří uživateli.
 */
val CallEntity.onlyMyVoice: Boolean get() = micDetail?.let(BLUETOOTH_INPUT::containsMatchIn) ?: false

/** Začátek [CallEntity.micDetail], za kterým je adresa vstupu. Uložené hovory ho mají v sobě, proto se nesmí měnit. */
const val MIC_INPUT_PREFIX = "vstup "

/** Android část adresy skrývá za X. */
private val BLUETOOTH_INPUT = Regex("^$MIC_INPUT_PREFIX(?:[0-9A-FX]{2}:){5}[0-9A-FX]{2};")
