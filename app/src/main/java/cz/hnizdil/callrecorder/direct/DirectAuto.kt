package cz.hnizdil.callrecorder.direct

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.provider.Settings
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Co si aplikace pamatuje o spouštění přímého záznamu bez uživatele. */
class DirectAuto(folder: File) {
    private val wanted = File(folder, "direct.auto")
    private val networks = File(folder, "direct.networks")
    private val debugging = File(folder, "direct.debugging")
    private val asked = File(folder, "direct.asked")
    private val withoutWifi = File(folder, "direct.offline")
    private val opened = File(folder, "direct.port")

    /** Uživatel chce, aby se přímý záznam po restartu spouštěl sám. */
    val isOn: Boolean get() = wanted.exists()

    @Synchronized
    fun turnOn() { wanted.writeText("") }

    /** Hned vypne samotné spouštění; známé sítě zůstanou, dokud se neuklidí všechno přes [turnOff]. */
    @Synchronized
    fun stopWanting() { wanted.delete() }

    @Synchronized
    fun turnOff() { wanted.delete(); networks.delete(); withoutWifi.delete() }

    /** Uživatel chce přímý záznam spouštět i bez Wi-Fi, přes pevný port ladění [OFFLINE_PORT]. */
    var offline: Boolean
        get() = withoutWifi.exists()
        set(on) { if (on) withoutWifi.writeText("") else withoutWifi.delete() }

    /** Kolikáté zapnutí telefonu to bylo, když aplikace otevřela [OFFLINE_PORT]; null = neotevřela ho. */
    var portOpenedIn: Int?
        get() = if (opened.exists()) opened.readText().toIntOrNull() else null
        set(boot) { if (boot != null) opened.writeText("$boot") else opened.delete() }

    /** Uživatel už rozhodl, jestli se má přímý záznam spouštět sám; znovu se ho aplikace neptá. */
    var answered: Boolean
        get() = asked.exists()
        set(yes) { if (yes) asked.writeText("") else asked.delete() }

    /** Na cizí Wi-Fi by se telefon ptal, jestli ladění povolit, a nemá tam co dělat; samo se zapíná jen tam, kde už záznam běžel. */
    @Synchronized
    fun knows(network: String): Boolean = saved().any { it == network || "/" !in it && it == network.substringBefore('/') }

    /** Ladění se na této síti právě spojilo. */
    @Synchronized
    fun connected(network: String?) = networks.writeText((saved() - setOfNotNull(network) + listOfNotNull(network)).takeLast(MAX_NETWORKS).joinToString("\n"))

    val hasNetworks: Boolean get() = networks.exists()

    /** Ladění zapnula aplikace a ještě ho nevypnula. Přežije i pád, aby ladění nezůstalo zapnuté. */
    var leftOn: Boolean
        get() = debugging.exists()
        set(on) { if (on) debugging.writeText("") else debugging.delete() }

    private fun saved() = if (networks.exists()) networks.readLines().filter { it.isNotBlank() } else emptyList()

    private companion object {
        const val MAX_NETWORKS = 10
    }
}

/** Co je v telefonu připravené pro zprovoznění přímého záznamu. [usb] null = telefon stav ladění přes USB skrývá. */
data class PhoneCheck(val wifi: Boolean, val developer: Boolean, val usb: Boolean?, val wireless: Boolean)

/**
 * Ladění přes USB podle nastavení; null = neznámé. Android 17 na Pixelu aplikacím hlásí vypnuté vývojářské
 * možnosti i ladění, i když zapnuté jsou. Vypnutému se dá věřit, jen když jsou vývojářské možnosti vidět zapnuté.
 */
fun usbState(developer: Int?, adb: Int?): Boolean? = when {
    // Zapnuté se omylem nehlásí; některé telefony ho hlásí, i když vývojářské možnosti zapírají.
    adb == 1 -> true
    developer == 1 && adb == 0 -> false
    else -> null
}

/** Přepínač bezdrátového ladění v telefonu. */
interface DebuggingSwitch {
    /** Má aplikace právo ladění zapínat? Dává jí ho pomocník. */
    val allowed: Boolean
    var isOn: Boolean
    /** Bez ladění přes USB skončí pomocník, jakmile se vypne bezdrátové. null = telefon stav neprozradí. */
    val usbOn: Boolean?
    /** Jsou zapnuté vývojářské možnosti? Některé telefony tvrdí, že ne, i když zapnuté jsou. */
    val developerOn: Boolean
    /** Platí pro spárovaná zařízení časový limit? Vypnout ho může jen uživatel ve vývojářských možnostech. */
    val pairingExpires: Boolean
    /** Kolikrát se telefon zapnul. */
    val bootCount: Int
    /** Otisk Wi-Fi, ke které je telefon připojený; null = žádná. */
    fun network(): String?
    /** Otisk pokaždé, když se Wi-Fi změní. */
    val networks: Flow<String?>
}

class PhoneDebuggingSwitch(private val context: Context) : DebuggingSwitch {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override val allowed get() = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    override var isOn: Boolean
        get() = runCatching { Settings.Global.getInt(context.contentResolver, WIRELESS_DEBUGGING, 0) == 1 }.getOrDefault(false)
        set(on) { Settings.Global.putInt(context.contentResolver, WIRELESS_DEBUGGING, if (on) 1 else 0) }

    override val usbOn get() = usbState(global(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED), global(Settings.Global.ADB_ENABLED))

    private fun global(name: String) = runCatching { Settings.Global.getString(context.contentResolver, name)?.toIntOrNull() }.getOrNull()

    override val developerOn
        get() = global(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED) == 1

    override val pairingExpires
        get() = runCatching { Settings.Global.getLong(context.contentResolver, PAIRING_LIMIT, -1) != 0L }.getOrDefault(true)

    override val bootCount get() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)

    @Suppress("DEPRECATION") // Wi-Fi nemusí být výchozí síť, třeba se zapnutou VPN.
    override fun network(): String? = connectivity.allNetworks
        .firstOrNull { connectivity.getNetworkCapabilities(it).let { c -> c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) } }
        ?.let(connectivity::getLinkProperties)?.let(::fingerprint)

    override val networks: Flow<String?> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) { trySend(fingerprint(properties)) }
            override fun onLost(network: Network) { trySend(network()) }
        }
        connectivity.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.conflate()

    /**
     * Jméno Wi-Fi by chtělo oprávnění k poloze, síť se proto pozná podle adres. Samotná adresa 192.168.1.1 je všude stejná,
     * za lomítkem je proto i adresa IPv6 routeru, pokud ji má; telefon ji zjistí o chvilku později.
     */
    private fun fingerprint(properties: LinkProperties): String? {
        val (v4, v6) = properties.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway }.partition { it is Inet4Address }
        if (v4.isEmpty()) return null
        fun List<InetAddress>.text() = map { it.hostAddress.orEmpty().substringBefore('%') }.sorted()
        val home = hash(v4.text() + properties.dhcpServerAddress?.hostAddress.orEmpty() + properties.domains.orEmpty())
        return if (v6.isEmpty()) home else home + "/" + hash(v6.text())
    }

    private fun hash(parts: List<String>): String {
        val text = parts.joinToString(" ")
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val WIRELESS_DEBUGGING = "adb_wifi_enabled"
        const val PAIRING_LIMIT = "adb_allowed_connection_time"
    }
}
