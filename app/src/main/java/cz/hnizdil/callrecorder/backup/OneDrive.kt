package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.data.audioMimeType
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.Service.ONEDRIVE
import cz.hnizdil.callrecorder.processing.ServiceAnswer
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.ServiceHttp
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody


internal fun signedOut() = ServiceException.SignedOut(tr("Přihlaste se znovu k OneDrivu"))
internal fun malformedResponse(): Nothing = throw ServiceException.Temporary(tr("Microsoft vrátil nečitelnou odpověď"))
internal fun ServiceAnswer.json() = try {
    Json.parseToJsonElement(text) as? JsonObject ?: malformedResponse()
} catch (_: kotlinx.serialization.SerializationException) {
    malformedResponse()
}

internal fun JsonObject.string(key: String) =
    (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: malformedResponse()
internal fun JsonObject.number(key: String) = string(key).toLongOrNull() ?: malformedResponse()

/** Jméno závisí jen na začátku hovoru. PUT po ztrátě odpovědi míří na stejný soubor. */
class OneDrive(private val http: ServiceHttp, baseUrl: String = "https://graph.microsoft.com/v1.0/me/drive/") : RestoreSource {
    private val base = baseUrl.toHttpUrl()

    private fun request(token: String, path: String): Request.Builder {
        val url = base.resolve(path) ?: malformedResponse()
        if (url.scheme != base.scheme || url.host != base.host || url.port != base.port) malformedResponse()
        return Request.Builder().url(url).header("Authorization", "Bearer $token")
    }

    private fun checked(answer: ServiceAnswer): ServiceAnswer = when (val code = answer.code) {
        in 200..299 -> answer
        401 -> throw signedOut()
        403 -> when {
            "quotaLimitReached" in answer.text -> throw ServiceException.Rejected(tr("Na OneDrivu není volné místo"))
            "activityLimitReached" in answer.text -> throw ServiceException.Temporary(tr("OneDrive je přetížený"))
            else -> throw ServiceException.Rejected(tr("OneDrive nepovolil přístup k souboru nebo složce"))
        }
        409, 423 -> throw ServiceException.Temporary(tr("Soubor na OneDrivu je právě zamčený"))
        507 -> throw ServiceException.Rejected(tr("Na OneDrivu není volné místo"))
        else -> throw http.failure(ONEDRIVE, code)
    }

    private suspend fun get(token: String, path: String) = http.send(ONEDRIVE, request(token, path).build())

    suspend fun account(token: String): String =
        (checked(get(token, "special/approot")).json()["parentReference"] as? JsonObject)?.string("driveId") ?: malformedResponse()

    suspend fun save(token: String, time: Long, audio: File?, data: String, text: String?, checkConsent: suspend () -> Unit) {
        suspend fun put(name: String, body: RequestBody, preserve: ((JsonObject) -> Boolean)?) {
            val path = "special/approot:/$time.$name"
            if (preserve != null) {
                val old = get(token, path)
                if (old.code != 404 && preserve(checked(old).json())) return
            }
            if (body.contentLength() > 250_000_000) throw ServiceException.Rejected(tr("Soubor přesahuje limit 250 MB pro OneDrive"))
            checkConsent()
            checked(http.send(ONEDRIVE, request(token, "$path:/content").put(body).build()))
        }
        if (audio != null) {
            val extension = audio.extension.takeIf { it in listOf("wav", "flac") } ?: "m4a"
            put(extension, audio.asRequestBody(audioMimeType(audio).toMediaType())) { it.number("size") == audio.length() }
        }
        // I při obnově z jiného zařízení může být místní přepis dosud prázdný.
        put("json", data.toRequestBody("application/json".toMediaType()), { _: JsonObject -> true }.takeIf { text == null })
        if (text != null) put("txt", text.toRequestBody("text/plain".toMediaType()), preserve = null)
    }

    override suspend fun inventory(token: String): BackupInventory {
        val data = mutableListOf<DriveFile>()
        val audio = mutableListOf<DriveFile>()
        var next: String? = "special/approot/children"
        while (next != null) {
            val page = checked(get(token, next)).json()
            for (entry in page["value"] as? JsonArray ?: malformedResponse()) {
                val item = entry as? JsonObject ?: malformedResponse()
                if ("file" !in item) continue
                val name = item.string("name")
                val time = name.substringBefore('.').toLongOrNull() ?: continue
                val extension = name.substringAfter('.', "")
                val files = when (extension) {
                    "json" -> data
                    "wav", "flac", "m4a" -> audio
                    else -> continue
                }
                files.add(DriveFile(item.string("id"), item.number("size"), name = name,
                    mimeType = audioMimeType(File(name)), appProperties = mapOf("call" to time.toString())))
            }
            next = if ("@odata.nextLink" in page) page.string("@odata.nextLink") else null
        }
        return BackupInventory(data, audio)
    }

    // Graph vrátí krátkodobý odkaz. Token k němu nikdy nepřikládáme.
    private suspend fun content(token: String, id: String): Request {
        val path = base.newBuilder().addPathSegment("items").addPathSegment(id).addPathSegment("content").build()
        val response = get(token, path.toString())
        if (response.code != 302) checked(response)
        val url = response.location?.toHttpUrlOrNull()
        if (url == null || !url.isHttps) throw ServiceException.Temporary(tr("OneDrive nevrátil odkaz na soubor"))
        return Request.Builder().url(url).build()
    }

    private fun downloaded(answer: ServiceAnswer): ServiceAnswer {
        // Odkaz pro stažení může vypršet nezávisle na přihlášení ke Graphu.
        if (answer.code == 401 || answer.code == 403) throw ServiceException.Temporary(tr("Odkaz ke stažení už neplatí"))
        return checked(answer)
    }

    override suspend fun readText(token: String, id: String) = downloaded(http.send(ONEDRIVE, content(token, id))).text

    override suspend fun download(token: String, id: String, file: File): String? {
        downloaded(http.download(ONEDRIVE, content(token, id), file))
        return null
    }
}
