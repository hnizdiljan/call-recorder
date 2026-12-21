package cz.hnizdil.callrecorder.direct

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter

/** UsbManager.ACTION_USB_STATE; konstanta je skrytá, rozhlas ale dostane každá aplikace. */
internal const val USB_STATE = "android.hardware.usb.action.USB_STATE"

/**
 * Ohlásí každou změnu USB. Když telefon přepne jeho režim (Android Auto přes kabel, spacedesk, přenos souborů),
 * restartuje se ladění a Android s ním ukončí i pomocníka přímého záznamu.
 */
fun usbChanges(context: Context): Flow<Unit> = callbackFlow {
    // Službě, která mezitím skončila, Android příjemce odebere sám a odhlášení by pak spadlo.
    val app = context.applicationContext
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { if (!isInitialStickyBroadcast) trySend(Unit) }
    }
    app.registerReceiver(receiver, IntentFilter(USB_STATE), Context.RECEIVER_NOT_EXPORTED)
    awaitClose { app.unregisterReceiver(receiver) }
}.conflate()

/** Než se po přepnutí USB znovu rozběhne ladění. */
private const val USB_SETTLE_MS = 3_000L

/**
 * Změny USB, při kterých pomocník běžel, až po ustálení ladění. Na pomocníka, který neběžel už předtím, by se jinak
 * upozorňovalo při každém připojení nabíječky. Stav se čte hned, během čekání ho může změnit otevřené nastavení aplikace.
 */
fun Flow<Unit>.whileRunning(state: StateFlow<DirectState>): Flow<Unit> =
    filter { (state.value == DirectState.Running).also { if (it) delay(USB_SETTLE_MS) } }
