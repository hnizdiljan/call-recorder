package cz.hnizdil.callrecorder.settings

/**
 * Zdroj zvuku, kterým byl hovor nahraný (MediaRecorder.AudioSource). Nahrává se jen přes
 * VOICE_RECOGNITION – do ostatních Android službě usnadnění při hovoru zvuk nepustí;
 * zůstávají kvůli starším záznamům.
 */
enum class AudioSourceOption(val androidSource: Int) {
    VOICE_RECOGNITION(6),
    MIC(1),
    CAMCORDER(5),
    UNPROCESSED(9),
    VOICE_COMMUNICATION(7),
}

/** Kterým mikrofonem byl hovor nahraný. */
enum class MicMode {
    /** Jeden mikrofon podle výběru systému (na Pixelu spodní); záloha, když nejde STEREO. */
    DEFAULT,
    /** Jen starší záznamy z testu; Android při hovoru stejně použil spodní mikrofon. */
    BACK,
    /** Dva mikrofony najednou, každý ve svém kanálu. Takhle se nahrává. */
    STEREO,
    /** Hovor přímo z telefonu přes pomocníka: 1. kanál uživatel, 2. druhá strana. */
    DIRECT,
}

/** Způsob automatického zapnutí hlasitého odposlechu. */
enum class SpeakerMethod {
    OFF,
    /** Na Pixelu nefunguje; zůstává jen kvůli starším záznamům. */
    AUDIO_MANAGER,
    DIALER_CLICK;

    companion object {
        val SELECTABLE = listOf(OFF, DIALER_CLICK)
    }
}

data class RecordingSettings(
    val enabled: Boolean = true,
    val speakerMethod: SpeakerMethod = SpeakerMethod.OFF,
    /** U sluchátka telefonu zvýšit hlasitost hovoru na maximum, ať je druhá strana lépe slyšet. */
    val maxCallVolume: Boolean = true,
)
