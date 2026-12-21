package cz.hnizdil.callrecorder.processing

import android.net.NetworkCapabilities
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupNetworkTest {
    /** Se zapnutou VPN je výchozí síť VPN; požadavek na síť „bez VPN“ by zálohu nikdy nepustil. */
    @Test
    fun vpnOverWifiIsAllowed() = assertFalse(freeWifi().hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))

    /** Wi-Fi bez internetu (hotelová přihlašovací stránka) úlohu nespustí, jinak by telefon budila pořád dokola. */
    @Test
    fun wifiWithoutInternetDoesNotStartTheJob() {
        assertTrue(freeWifi().hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        assertTrue(freeWifi().hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertTrue(freeWifi().hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
    }
}
