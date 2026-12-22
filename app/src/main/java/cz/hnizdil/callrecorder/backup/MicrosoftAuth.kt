package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.BuildConfig
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.Service.ONEDRIVE
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.ServiceHttp
import cz.hnizdil.callrecorder.settings.SecretCipher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

class DeviceCode(val code: String, val url: String)

class MicrosoftLogin(val account: String, val encryptedRefresh: String)

private const val AAD = "onedrive:refresh"

/** Veřejný klient pro osobní účty. Kód zadává uživatel u Microsoftu v prohlížeči. */
class MicrosoftAuth(
    private val http: ServiceHttp,
    val drive: OneDrive,
    private val store: BackupSettingsStore,
    private val cipher: SecretCipher,
    private val clientId: String = BuildConfig.ONEDRIVE_CLIENT_ID,
) : DriveAuth {
    private val scope = "https://graph.microsoft.com/Files.ReadWrite.AppFolder offline_access"
    private val lock = Mutex()
    private var cached: String? = null
    private var owner = ""
    private var expires = 0L

    private suspend fun post(endpoint: String, vararg fields: Pair<String, String>) = http.send(
        ONEDRIVE, Request.Builder().url("https://login.microsoftonline.com/consumers/oauth2/v2.0/$endpoint")
            .post(FormBody.Builder().add("client_id", clientId).apply { fields.forEach { add(it.first, it.second) } }.build()).build(),
    ).also { if (it.code != 400 && it.code != 200) throw http.failure(ONEDRIVE, it.code) }

    private fun checkConfiguration() {
        if (clientId.isBlank()) throw ServiceException.Rejected(tr("V sestavení chybí ONEDRIVE_CLIENT_ID. Viz docs/onedrive.md."))
    }

    suspend fun login(show: (DeviceCode) -> Unit): MicrosoftLogin {
        checkConfiguration()
        val start = post("devicecode", "scope" to scope)
        if (start.code != 200) throw ServiceException.Rejected(tr("Zkontrolujte registraci aplikace v Microsoft Entra"))
        val challenge = start.json()
        var interval = challenge.number("interval").coerceAtLeast(1)
        val end = System.nanoTime() + challenge.number("expires_in") * 1_000_000_000
        val uri = challenge.string("verification_uri").toHttpUrlOrNull() ?: malformedResponse()
        if (!uri.isHttps || !(uri.host == "microsoft.com" || uri.host.endsWith(".microsoft.com") || uri.host == "aka.ms")) malformedResponse()
        show(DeviceCode(challenge.string("user_code"), uri.toString()))
        while (System.nanoTime() < end) {
            delay(interval * 1000)
            if (System.nanoTime() >= end) break
            val answer = try {
                post("token", "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "device_code" to challenge.string("device_code"))
            } catch (_: ServiceException.Temporary) {
                continue
            }
            val result = answer.json()
            if (answer.code == 200) {
                val account = drive.account(result.string("access_token"))
                return MicrosoftLogin(account, cipher.encrypt(result.string("refresh_token"), AAD))
            }
            when (result.string("error")) {
                "authorization_pending" -> continue
                "slow_down" -> interval += 5
                else -> break
            }
        }
        throw ServiceException.Rejected(tr("Přihlášení k Microsoftu nebylo dokončeno. Zkuste to znovu."))
    }

    override suspend fun clear(token: String) = lock.withLock {
        if (cached == token || token.isEmpty()) cached = null
    }

    override suspend fun token(account: String): String = lock.withLock {
        checkConfiguration()
        val settings = store.current()
        if (!settings.oneDrive || settings.account != account) throw signedOut()
        if (owner == settings.encryptedRefresh && System.nanoTime() < expires) cached?.let { return it }
        val refresh = cipher.decrypt(settings.encryptedRefresh, AAD) ?: throw signedOut()
        val answer = post("token", "grant_type" to "refresh_token", "refresh_token" to refresh, "scope" to scope)
        if (answer.code != 200) throw signedOut()
        val result = answer.json()
        val access = result.string("access_token")
        val updated = if ("refresh_token" in result) cipher.encrypt(result.string("refresh_token"), AAD) else settings.encryptedRefresh
        withContext(NonCancellable) {
            store.update {
                if (!it.oneDrive || it.account != account || it.encryptedRefresh != settings.encryptedRefresh) throw signedOut()
                it.copy(encryptedRefresh = updated)
            }
        }
        // Teprve po ověření disku smí token použít záloha nebo obnova.
        if (drive.account(access) != account) throw signedOut()
        val lifetime = result.number("expires_in")
        cached = access
        owner = updated
        expires = System.nanoTime() + (lifetime - 60) * 1_000_000_000
        access
    }
}
