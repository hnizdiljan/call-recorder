package cz.hnizdil.callrecorder.direct

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkAddress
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

    /** Uživatel chce, aby se přímý záznam po restartu spouštěl sám. */
    val isOn: Boolean get() = wanted.exists()

    @Synchronized
    fun turnOn() { wanted.writeText("") }

    @Synchronized
    fun turnOff() { wanted.delete(); networks.delete() }

    /** Uživatel už rozhodl, jestli se má přímý záznam spouštět sám; znovu se ho aplikace neptá. */
    var answered: Boolean
        get() = asked.exists()
        set(yes) { if (yes) asked.writeText("") else asked.delete() }

    /** Na cizí Wi-Fi by se telefon ptal, jestli ladění povolit, a nemá tam co dělat; samo se zapíná jen tam, kde už záznam běžel. */
    @Synchronized
    fun knows(network: String): Boolean = isTrustedFingerprint(network) && network in saved()

    /** Ladění se na této síti právě spojilo; ukládají se jen verzované silné otisky (v2:). */
    @Synchronized
    fun connected(network: String?) {
        val strong = network?.takeIf(::isTrustedFingerprint)
        val current = saved()
        val updated = if (strong != null) (current - strong + strong).takeLast(MAX_NETWORKS) else current
        if (updated.isEmpty()) networks.delete() else networks.writeText(updated.joinToString("\n"))
    }

    /** True jen když existuje alespoň jeden platný v2 otisk (staré v1 otisky se ignorují). */
    val hasNetworks: Boolean get() = saved().isNotEmpty()

    /** Ladění zapnula aplikace a ještě ho nevypnula. Přežije i pád, aby ladění nezůstalo zapnuté. */
    var leftOn: Boolean
        get() = debugging.exists()
        set(on) { if (on) debugging.writeText("") else debugging.delete() }

    private fun saved() = if (networks.exists()) networks.readLines().filter(::isTrustedFingerprint) else emptyList()

    companion object {
        private const val MAX_NETWORKS = 10
        const val FINGERPRINT_VERSION = "v2:"
        const val WEAK_PREFIX = "weak:"

        fun isTrustedFingerprint(network: String): Boolean =
            network.startsWith(FINGERPRINT_VERSION) && network.length > FINGERPRINT_VERSION.length
    }
}

/** Co je v telefonu připravené pro zprovoznění přímého záznamu. */
data class PhoneCheck(val wifi: Boolean, val developer: Boolean, val usb: Boolean, val wireless: Boolean)

/** Přepínač bezdrátového ladění v telefonu. */
interface DebuggingSwitch {
    /** Má aplikace právo ladění zapínat? Dává jí ho pomocník. */
    val allowed: Boolean
    var isOn: Boolean
    /** Bez ladění přes USB skončí pomocník, jakmile se vypne bezdrátové. */
    val usbOn: Boolean
    /** Jsou zapnuté vývojářské možnosti? Některé telefony tvrdí, že ne, i když zapnuté jsou. */
    val developerOn: Boolean
    /** Platí pro spárovaná zařízení časový limit? Vypnout ho může jen uživatel ve vývojářských možnostech. */
    val pairingExpires: Boolean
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

    // Když telefon stav neprozradí, zbytečně se neupozorňuje.
    override val usbOn get() = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 1) == 1 }.getOrDefault(true)

    override val developerOn
        get() = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1 }.getOrDefault(false)

    override val pairingExpires
        get() = runCatching { Settings.Global.getLong(context.contentResolver, PAIRING_LIMIT, -1) != 0L }.getOrDefault(true)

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
     * Jméno Wi-Fi by chtělo oprávnění k poloze, síť se proto pozná podle plného otisku linky:
     * brány IPv4/IPv6, DHCP server, DNS servery, domény a síťové prefixy s délkou masky.
     * Tím se zabrání kolizím běžných domácích a veřejných routerů na 192.168.1.1.
     */
    private fun fingerprint(properties: LinkProperties): String? {
        val (v4, v6) = properties.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway }.partition { it is Inet4Address }
        if (v4.isEmpty()) return null
        val prefixes = properties.linkAddresses.mapNotNull(::linkPrefix)
        return wifiFingerprint(
            v4Gateways = v4,
            v6Gateways = v6,
            dhcpServer = properties.dhcpServerAddress,
            dnsServers = properties.dnsServers,
            domains = properties.domains,
            linkPrefixes = prefixes,
            privateDns = properties.privateDnsServerName,
            mtu = properties.mtu,
        )
    }

    private companion object {
        const val WIRELESS_DEBUGGING = "adb_wifi_enabled"
        const val PAIRING_LIMIT = "adb_allowed_connection_time"
    }
}

/** Z adresy rozhraní nechá jen síťový prefix a délku masky (např. 192.168.1.0/24 nebo 2001:db8::/64). */
internal fun linkPrefix(address: LinkAddress): String? =
    networkPrefix(address.address, address.prefixLength)

internal fun networkPrefix(address: InetAddress, prefixLength: Int): String? {
    val raw = address.address.copyOf()
    val bits = raw.size * 8
    val len = prefixLength.coerceIn(0, bits)
    for (bit in len until bits) {
        val idx = bit / 8
        val mask = (1 shl (7 - (bit % 8))).inv()
        raw[idx] = (raw[idx].toInt() and mask).toByte()
    }
    return runCatching { InetAddress.getByAddress(raw).hostAddress?.substringBefore('%') + "/$len" }.getOrNull()
}

private val COMMON_RFC1918_GATEWAYS = setOf(
    "192.168.0.1", "192.168.1.1", "192.168.1.254", "192.168.0.254", "10.0.0.1", "10.0.0.138", "172.16.0.1",
)
private val GENERIC_PUBLIC_DNS = setOf("8.8.8.8", "8.8.4.4", "1.1.1.1", "1.0.0.1", "9.9.9.9", "149.112.112.112")

/**
 * Otisk Wi-Fi sítě z vlastností linky (brány, DHCP, DNS, domény, prefixy podsítí, privátní DNS, MTU).
 * Vrací `v2:<hash>` pro rozlišitelnou síť, nebo `weak:<hash>` pro příliš obecnou IPv4 síť (výchozí
 * router 192.168.1.1/24 bez IPv6, bez domény a bez vlastního DNS) — ruční spuštění na Wi-Fi funguje dál,
 * ale automatické spouštění bez uživatele takovou síť nikdy neuloží ani neuzná.
 */
internal fun wifiFingerprint(
    v4Gateways: List<InetAddress>,
    v6Gateways: List<InetAddress>,
    dhcpServer: InetAddress?,
    dnsServers: List<InetAddress>,
    domains: String?,
    linkPrefixes: List<String>,
    privateDns: String? = null,
    mtu: Int = 0,
): String? {
    if (v4Gateways.isEmpty()) return null
    fun List<InetAddress>.clean() = mapNotNull { it.hostAddress?.substringBefore('%')?.takeIf(String::isNotBlank) }.distinct().sorted()
    val v4 = v4Gateways.clean()
    val v6 = v6Gateways.clean()
    val dhcp = dhcpServer?.hostAddress?.substringBefore('%').orEmpty()
    val dom = domains.orEmpty().trim()
    val dns = dnsServers.clean()
    val pfx = linkPrefixes.distinct().sorted()
    val privDns = privateDns.orEmpty().trim()
    val parts = listOf(
        "v4=" + v4.joinToString(","),
        "dhcp=$dhcp",
        "dom=$dom",
        "dns=" + dns.joinToString(","),
        "pfx=" + pfx.joinToString(","),
        "v6=" + v6.joinToString(","),
        "pdns=$privDns",
        "mtu=${if (mtu > 0) mtu else 0}",
    )
    val digest = MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\n").toByteArray(Charsets.UTF_8))
    val hash = digest.take(16).joinToString("") { "%02x".format(it) }
    val hasIpv6 = v6.isNotEmpty() || pfx.any { ":" in it && !it.startsWith("fe80:", ignoreCase = true) }
    val hasCustomDomain = dom.isNotEmpty()
    val hasCustomDns = dns.any { it !in v4 && it != dhcp && it !in GENERIC_PUBLIC_DNS }
    val hasUnusualSubnet = v4.any { it !in COMMON_RFC1918_GATEWAYS } || pfx.any { "." in it && !it.endsWith("/24") }
    val strong = hasIpv6 || hasCustomDomain || hasCustomDns || hasUnusualSubnet
    return (if (strong) DirectAuto.FINGERPRINT_VERSION else DirectAuto.WEAK_PREFIX) + hash
}
