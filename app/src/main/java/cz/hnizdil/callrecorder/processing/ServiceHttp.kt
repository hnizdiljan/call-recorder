package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.cleanKey
import java.io.File
import java.io.IOException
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
    class BadAudio : ServiceException("Azure nepřečetl nahrávku")
    /** Opakování nepomůže (klíč, adresa, požadavek). */
    class Rejected(message: String) : ServiceException(message)
    /** Přístup ke Google Disku vypršel nebo ho uživatel odvolal. */
    class SignedOut(message: String = "Přihlaste se znovu ke Google Disku") : ServiceException(message)
}

/** Služba, se kterou aplikace mluví; tvary jména do hlášek. */
enum class Service(val label: String, val dative: String, val instrumental: String, val refused: String) {
    AZURE("Azure", "k Azure", "s Azure", "odmítl"),
    GEMINI("Gemini", "ke Gemini", "s Gemini", "odmítlo"),
    ONEDRIVE("OneDrive", "k OneDrivu", "s OneDrivem", "odmítl"),
    DRIVE("Google Disk", "ke Google Disku", "s Google Diskem", "odmítl"),
}

class ServiceAnswer(val code: Int, val text: String, val location: String?)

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

    fun badKey(service: Service) = ServiceException.Rejected("Klíč ${service.dative} neplatí")

    fun failure(service: Service, code: Int): ServiceException = when {
        code == 401 || code == 403 -> badKey(service)
        code == 404 -> ServiceException.Rejected("Adresa ${service.label} nesedí")
        code == 408 || code == 429 || code >= 500 -> ServiceException.Temporary("${service.label} teď neodpovídá ($code)")
        else -> ServiceException.Rejected("${service.label} požadavek ${service.refused} ($code)")
    }

    suspend fun send(service: Service, request: Request): ServiceAnswer =
        execute(service, request) { ServiceAnswer(it.code, it.body.string(), it.header("Location")) }

    /** Úspěšnou odpověď uloží do [file] a vrátí bez textu. */
    suspend fun download(service: Service, request: Request, file: File): ServiceAnswer = execute(service, request) { response ->
        if (response.isSuccessful) file.outputStream().use { out -> response.body.byteStream().use { it.copyTo(out) } }
        ServiceAnswer(response.code, if (response.isSuccessful) "" else response.body.string(), null)
    }

    private suspend fun execute(
        service: Service, request: Request, read: (Response) -> ServiceAnswer,
    ): ServiceAnswer = suspendCancellableCoroutine { continuation ->
        continuation.context[BackupNetwork]?.check()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = fail()
            override fun onResponse(call: Call, response: Response) {
                val answer = try {
                    response.use(read)
                } catch (e: IOException) {
                    return fail()
                }
                continuation.resume(answer)
            }
            private fun fail() = continuation.resumeWith(
                Result.failure(ServiceException.Temporary("Spojení ${service.instrumental} se přerušilo")),
            )
        })
    }
}

/** Odesílání do Azure uživatele. */
class AzureHttp(private val http: ServiceHttp = ServiceHttp()) {
    suspend fun post(
        azure: AzureSettings, path: String, keyHeader: String, body: RequestBody,
        explain: (code: Int, text: String) -> ServiceException? = { _, _ -> null },
    ): String = http.post(Service.AZURE, azure.endpoint + path, keyHeader, azure.key, body, explain)
}
