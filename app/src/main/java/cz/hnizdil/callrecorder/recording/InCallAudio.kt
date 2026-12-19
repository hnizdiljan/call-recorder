package cz.hnizdil.callrecorder.recording

/** Kam jde zvuk hovoru. */
enum class CallRoute { EARPIECE, SPEAKER, HEADSET, CAR, UNKNOWN }

/** Zvukový výstup hovoru; odděluje logiku od systémového AudioManageru. */
interface CallAudioOutput {
    /** Trasa probíhajícího hovoru; mimo hovor UNKNOWN. */
    val route: CallRoute
    /** Výstup, kterého se týká [volume]; na rozdíl od [route] platí i těsně po zavěšení. */
    val volumeRoute: CallRoute
    var volume: Int
    val maxVolume: Int
    /** Hlasitost před zvýšením; trvale uložená, dokud se nevrátí (přežije i restart telefonu). */
    var savedVolume: Int?
    fun observe(onChange: () -> Unit)
    fun stopObserving()
}

/** Péče o zvuk po dobu nahrávaného hovoru. */
interface InCallAudio {
    /** [onHeadset] se zavolá nejvýš jednou, když hovor jde do sluchátek. */
    fun start(raiseVolume: Boolean, onHeadset: () -> Unit)
    fun stop()
    /** Vrátí hlasitost, kterou nestihl vrátit předchozí běh aplikace. */
    fun restoreLeftoverVolume()
}

/**
 * U sluchátka telefonu zvýší hlasitost hovoru na maximum a po hovoru ji vrátí; do sluchátek
 * na uších nikdy nezasahuje, jen na ně upozorní. Hlasitost se vztahuje k právě používanému
 * výstupu – když hovor skončí jinde, původní hodnota počká na příští hovor u ucha.
 */
class DefaultInCallAudio(private val output: CallAudioOutput) : InCallAudio {
    private var active = false
    private var raise = false
    private var warned = false
    private var onHeadset: () -> Unit = {}

    @Synchronized
    override fun start(raiseVolume: Boolean, onHeadset: () -> Unit) {
        active = true
        raise = raiseVolume
        warned = false
        this.onHeadset = onHeadset
        output.observe(::update)
        update()
    }

    @Synchronized
    override fun stop() {
        if (!active) return
        active = false
        output.stopObserving()
        restoreVolume()
    }

    @Synchronized
    override fun restoreLeftoverVolume() {
        if (!active) restoreVolume()
    }

    private fun restoreVolume() {
        val before = output.savedVolume ?: return
        if (output.volumeRoute != CallRoute.EARPIECE) return
        // Když si hlasitost během hovoru změnil uživatel, platí jeho volba.
        if (output.volume == output.maxVolume) output.volume = before
        output.savedVolume = null
    }

    @Synchronized
    private fun update() {
        if (!active) return
        when (output.route) {
            CallRoute.EARPIECE -> if (raise && output.savedVolume == null && output.volume < output.maxVolume) {
                output.savedVolume = output.volume
                output.volume = output.maxVolume
            }
            CallRoute.HEADSET -> if (!warned) {
                warned = true
                onHeadset()
            }
            CallRoute.SPEAKER, CallRoute.CAR, CallRoute.UNKNOWN -> Unit
        }
    }
}
