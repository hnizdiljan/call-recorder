package cz.hnizdil.callrecorder.processing

import android.system.ErrnoException
import android.system.OsConstants
import cz.hnizdil.callrecorder.i18n.mark
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.cleanKey
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response

sealed class ServiceException(message: String) : Exception(message) {
    /** Výpadek sítě, přetížení nebo málo volné paměti – má smysl to zkusit znovu. */
    class Temporary(message: String) : ServiceException(message)
    /** Služba nepřečetla formát zvuku. */
    class BadAudio(message: String = tr("Azure nepřečetl nahrávku")) : ServiceException(message)
    /** Opakování nepomůže (klíč, adresa, požadavek). */
    class Rejected(message: String) : ServiceException(message)
    /** Klíč neplatí; do opravy by stejně dopadl každý další hovor. */
    class BadKey(message: String) : ServiceException(message)
    /** Klíč platí, účet ale službu teď nemůže použít (kredit, přístup k modelu); další hovor by dopadl stejně. */
    class NoAccess(message: String) : ServiceException(message)
    /** Přístup ke Google Disku vypršel nebo ho uživatel odvolal. */
    class SignedOut(message: String = tr("Přihlaste se znovu ke Google Disku")) : ServiceException(message)
    /** V telefonu došlo volné místo; opakování nepomůže. */
    class NoSpace(message: String = tr("V telefonu není dost volného místa")) : ServiceException(message)
}

/** Služba, se kterou aplikace mluví; tvary jména do hlášek. */
enum class Service(private val czech: String, private val toName: String, private val withName: String, private val refusal: String) {
    AZURE("Azure", mark("k Azure"), mark("s Azure"), mark("odmítl")),
    GEMINI("Gemini", mark("ke Gemini"), mark("s Gemini"), mark("odmítlo")),
    OPENAI("OpenAI", mark("k OpenAI"), mark("s OpenAI"), mark("odmítlo")),
    ONEDRIVE("OneDrive", mark("k OneDrivu"), mark("s OneDrivem"), mark("odmítl")),
    DRIVE(mark("Google Disk"), mark("ke Google Disku"), mark("s Google Diskem"), mark("odmítl"));

    val label: String get() = tr(czech)
    val dative: String get() = tr(toName)
    val instrumental: String get() = tr(withName)
    val refused: String get() = tr(refusal)
}

class ServiceAnswer(val code: Int, val text: String, val location: String?, val md5: String? = null)

/** Společné odesílání do služeb. Do chyb se nikdy nedostane klíč ani text odpovědi serveru. */
class ServiceHttp(baseClient: OkHttpClient = OkHttpClient()) {
    private val client = baseClient.newBuilder()
        // Přesměrování by mohlo obsah hovoru i klíč odeslat jinam.
        .followRedirects(false)
        .followSslRedirects(false)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .build()

    /** Vrátí tělo odpovědi 200. [explain] může pojmenovat odmítnutí, které zná jen volající. */
    suspend fun post(
        service: Service, url: String, keyHeader: String, rawKey: String, body: RequestBody,
        explain: (code: Int, text: String) -> ServiceException? = { _, _ -> null },
    ): String {
        // Nepovolený znak by OkHttp ohlásil výjimkou, která obsahuje celý klíč.
        val key = cleanKey(rawKey) ?: throw badKey(service)
        val answer = send(service, Request.Builder().url(url).header(keyHeader, key).post(body).build())
        if (answer.code == 200) return answer.text
        throw explain(answer.code, answer.text) ?: failure(service, answer.code)
    }

    fun badKey(service: Service) = ServiceException.BadKey(tr("Klíč {0} neplatí", service.dative))

    fun failure(service: Service, code: Int): ServiceException = when {
        code == 401 || code == 403 -> badKey(service)
        code == 404 -> ServiceException.Rejected(tr("Adresa {0} nesedí", service.label))
        code == 408 || code == 429 || code >= 500 -> ServiceException.Temporary(tr("{0} teď neodpovídá ({1})", service.label, code))
        else -> ServiceException.Rejected(tr("{0} požadavek {1} ({2})", service.label, service.refused, code))
    }

    suspend fun send(service: Service, request: Request): ServiceAnswer =
        execute(service, request) { ServiceAnswer(it.code, it.body.string(), it.header("Location")) }

    /** Úspěšnou odpověď uloží do [file] (s 64KB bufferem) a volitelně za letu spočítá MD5. */
    suspend fun download(service: Service, request: Request, file: File, computeMd5: Boolean = false): ServiceAnswer =
        execute(service, request) { response ->
            var digestHex: String? = null
            if (response.isSuccessful) {
                val digest = if (computeMd5) MessageDigest.getInstance("MD5") else null
                val buffered = BufferedOutputStream(file.outputStream(), DOWNLOAD_BUFFER_SIZE)
                val out = if (digest != null) DigestOutputStream(buffered, digest) else buffered
                out.use { sink ->
                    response.body.byteStream().use { input -> input.copyTo(sink, DOWNLOAD_BUFFER_SIZE) }
                }
                digestHex = digest?.digest()?.joinToString("") { "%02x".format(it) }
            }
            ServiceAnswer(response.code, if (response.isSuccessful) "" else response.body.string(), null, digestHex)
        }

    private suspend fun execute(
        service: Service, request: Request, read: (Response) -> ServiceAnswer,
    ): ServiceAnswer = suspendCancellableCoroutine { continuation ->
        continuation.context[BackupNetwork]?.check()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = fail(e)
            override fun onResponse(call: Call, response: Response) {
                val answer = try {
                    response.use(read)
                } catch (e: IOException) {
                    return fail(e)
                }
                continuation.resume(answer)
            }
            private fun fail(e: IOException) = continuation.resumeWith(
                Result.failure(
                    if (isNoSpace(e)) ServiceException.NoSpace()
                    else ServiceException.Temporary(tr("Spojení {0} se přerušilo", service.instrumental)),
                ),
            )
        })
    }

    companion object {
        private const val DOWNLOAD_BUFFER_SIZE = 64 * 1024

        /** Rozpozná plné úložiště (ENOSPC), aby se neopakovalo jako síťový výpadek. */
        internal fun isNoSpace(error: Throwable): Boolean {
            var current: Throwable? = error
            while (current != null) {
                val isEnospc = try {
                    current is ErrnoException && current.errno == OsConstants.ENOSPC
                } catch (_: LinkageError) {
                    false
                }
                if (isEnospc) return true
                val msg = current.message?.lowercase().orEmpty()
                if ("enospc" in msg || "no space left" in msg || "not enough space" in msg) return true
                current = current.cause
            }
            return false
        }
    }
}

/** Odesílání do Azure uživatele. */
class AzureHttp(private val http: ServiceHttp = ServiceHttp()) {
    suspend fun post(
        azure: AzureSettings, path: String, keyHeader: String, body: RequestBody,
        explain: (code: Int, text: String) -> ServiceException? = { _, _ -> null },
    ): String = http.post(Service.AZURE, azure.endpoint + path, keyHeader, azure.key, body, explain)
}
