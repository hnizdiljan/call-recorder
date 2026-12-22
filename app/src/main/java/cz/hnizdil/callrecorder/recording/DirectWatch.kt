package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.direct.DirectState

/** Proč má [DirectCallService] běžet. */
enum class DirectWatch {
    /** Hovory nahrává služba usnadnění, nebo se nenahrávají vůbec. */
    OFF,
    /** Uživatel opisuje kód v nastavení telefonu; aplikaci na pozadí by Android mezitím uspal. */
    PAIRING,
    /** Pomocník se spouští nebo čeká na Wi-Fi. */
    WAITING,
    READY,
}

/** Vše, na čem záleží, kdo hovory bez služby usnadnění nahraje. */
data class DirectConditions(
    val helper: DirectState,
    val recordingEnabled: Boolean,
    val accessibility: Boolean,
    /** Povolený stav telefonu, bez něj se o hovoru neví. */
    val phoneAllowed: Boolean,
    val isSetUp: Boolean,
    /** Aplikace smí pomocníka spustit sama. */
    val startsAlone: Boolean,
    /** Samostatné spouštění ještě nevyčerpalo pokusy. */
    val starting: Boolean,
) {
    private val wanted = recordingEnabled && phoneAllowed && isSetUp && !accessibility
    private val stopped = helper == DirectState.Off || helper is DirectState.Failed

    /** null = o pomocníkovi se ještě nic neví, nic se nemění. */
    val watch: DirectWatch?
        get() = when {
            accessibility -> DirectWatch.OFF
            helper == DirectState.WaitingForCode || helper == DirectState.EnterCode -> DirectWatch.PAIRING
            // Pomocník se rozbíhá i při prvním párování, kdy ještě uložený není.
            helper == DirectState.Starting || (helper as? DirectState.Failed)?.needsWifi == true -> DirectWatch.WAITING
            !wanted -> DirectWatch.OFF
            helper == DirectState.Unknown -> null
            helper == DirectState.Running -> DirectWatch.READY
            starting || helper == DirectState.Off && startsAlone -> DirectWatch.WAITING
            else -> DirectWatch.OFF
        }

    /** Pomocníka má kdo spustit, ale nikdo to teď nezkouší. */
    val canStartAlone: Boolean
        get() = wanted && startsAlone && !starting && (helper == DirectState.Off || (helper as? DirectState.Failed)?.needsWifi == true)

    /** Hovory se nahrávat mají, ale nemá je kdo nahrát. */
    val recordsNothing: Boolean get() = wanted && stopped
}
