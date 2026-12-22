package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.Service
import cz.hnizdil.callrecorder.processing.ServiceAnswer
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.ServiceHttp
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class DriveFile(
    val id: String, val size: Long? = null, val md5Checksum: String? = null,
    val name: String = "", val mimeType: String = "", val appProperties: Map<String, String> = emptyMap(),
)

/** Složka vybraná uživatelem; [appProperties] má, jen když ji založila tato aplikace. */
@Serializable
data class DriveTarget(
    val id: String, val name: String, val mimeType: String,
    val appProperties: Map<String, String> = emptyMap(), val capabilities: Capabilities = Capabilities(),
) {
    val isFolder get() = mimeType == DriveClient.FOLDER_TYPE

    @Serializable data class Capabilities(val canAddChildren: Boolean = false)
}

/**
 * Google Disk přes REST. S rozsahem `drive.file` vidí jen soubory, které sama založila; pozná je
 * podle značek ([find]), takže je najde i po přeinstalaci, přejmenování nebo přesunu.
 */
class DriveClient(private val http: ServiceHttp, baseUrl: String = "https://www.googleapis.com") : RestoreSource {
    private val base = baseUrl.toHttpUrl()

    suspend fun email(token: String): String =
        send(token, url("drive/v3/about") { addQueryParameter("fields", "user(emailAddress)") }).read(About.serializer()).user.emailAddress

    /** Nejstarší soubor nebo složka se všemi značkami [tags], která není v koši. */
    suspend fun find(token: String, tags: Map<String, String>): DriveFile? {
        val query = tags.entries.joinToString(" and ") { (k, v) -> "appProperties has { key='${escape(k)}' and value='${escape(v)}' }" }
        val url = url("drive/v3/files") {
            addQueryParameter("q", "$query and trashed = false")
            addQueryParameter("orderBy", "createdTime")
            addQueryParameter("pageSize", FIND_PAGE_SIZE.toString())
            addQueryParameter("fields", "nextPageToken,files(id,name,size,md5Checksum)")
        }
        // Stránka může být prázdná, i když další stránka soubor má.
        var page = send(token, url).read(FileList.serializer())
        while (page.files.isEmpty() && page.nextPageToken != null) {
            page = send(token, url.newBuilder().addQueryParameter("pageToken", page.nextPageToken).build()).read(FileList.serializer())
        }
        return page.files.firstOrNull()
    }

    override suspend fun inventory(token: String) = coroutineScope {
        val data = async { list(token, BackupProcessor.DATA) }
        val audio = async { list(token, BackupProcessor.AUDIO) }
        BackupInventory(data.await(), audio.await())
    }

    /** Všechny soubory druhu [kind] mimo koš, nejstarší první. */
    suspend fun list(token: String, kind: String): List<DriveFile> {
        val url = url("drive/v3/files") {
            addQueryParameter("q", "appProperties has { key='kind' and value='${escape(kind)}' } and trashed = false")
            addQueryParameter("orderBy", "createdTime")
            addQueryParameter("pageSize", "1000")
            addQueryParameter("fields", "nextPageToken,files(id,size,md5Checksum,name,mimeType,appProperties)")
        }
        val all = ArrayList<DriveFile>()
        var next: String? = null
        do {
            val page = send(token, url.newBuilder().apply { next?.let { addQueryParameter("pageToken", it) } }.build()).read(FileList.serializer())
            all += page.files
            next = page.nextPageToken
        } while (next != null)
        return all
    }

    override suspend fun readText(token: String, id: String): String = send(token, content(id)).text

    /** Stáhne obsah do [file] a vrátí za letu spočítaný MD5 (hex). */
    override suspend fun download(token: String, id: String, file: File): String =
        check(http.download(Service.DRIVE, Request.Builder().url(content(id)).header("Authorization", "Bearer $token").build(), file, computeMd5 = true)).md5!!

    private fun content(id: String) = url("drive/v3/files", id) { addQueryParameter("alt", "media") }

    /** Založí složku a vrátí její id. */
    suspend fun createFolder(token: String, name: String, parent: String?, tags: Map<String, String>): String {
        val body = metadata(name, FOLDER_TYPE, parent, tags)
        return send(token, url("drive/v3/files") { addQueryParameter("fields", "id") }, "POST", body).read(DriveFile.serializer()).id
    }

    /** Podrobnosti o složce, kterou uživatel vybral v okně Googlu. */
    suspend fun target(token: String, id: String): DriveTarget =
        send(token, url("drive/v3/files", id) { addQueryParameter("fields", "id,name,mimeType,appProperties,capabilities(canAddChildren)") }, refused = NOT_USABLE)
            .read(DriveTarget.serializer())

    /** Přesune složku i s obsahem do [parent]; když už tam je, nic nedělá. */
    suspend fun move(token: String, id: String, parent: String) {
        val old = send(token, url("drive/v3/files", id) { addQueryParameter("fields", "parents") }).read(Parents.serializer()).parents
        if (old == listOf(parent)) return
        val target = url("drive/v3/files", id) {
            addQueryParameter("addParents", parent)
            if (old.isNotEmpty()) addQueryParameter("removeParents", old.joinToString(","))
            addQueryParameter("fields", "id")
        }
        send(token, target, "PATCH", "{}".toRequestBody(JSON_TYPE), NOT_USABLE)
    }

    /** Soubor se na Disku objeví až po nahrání celého obsahu. Vrací id souboru. */
    suspend fun create(token: String, name: String, mime: String, parent: String?, tags: Map<String, String>, content: RequestBody, checkConsent: suspend () -> Unit = {}): String =
        upload(token, null, "POST", metadata(name, mime, parent, tags), content, checkConsent, tags)

    /** Přepíše obsah souboru; jméno i umístění, které mohl uživatel změnit, zůstanou. */
    suspend fun replaceContent(token: String, id: String, content: RequestBody, checkConsent: suspend () -> Unit = {}) {
        upload(token, id, "PATCH", "{}".toRequestBody(JSON_TYPE), content, checkConsent)
    }

    private suspend fun upload(
        token: String, id: String?, method: String, metadata: RequestBody, content: RequestBody,
        checkConsent: suspend () -> Unit, tags: Map<String, String>? = null,
    ): String {
        val path = "upload/drive/v3/files"
        checkConsent()
        val len = runCatching { content.contentLength() }.getOrDefault(-1L)
        if (len in 0..MULTIPART_LIMIT) {
            val multipart = MultipartBody.Builder()
                .setType(MULTIPART_RELATED)
                .addPart(metadata)
                .addPart(content)
                .build()
            val url = url(path, id) {
                addQueryParameter("uploadType", "multipart")
                addQueryParameter("fields", "id")
            }
            val answer = send(token, url, method, multipart)
            return resolveUploadedId(token, answer, tags, id)
        }
        val started = send(token, url(path, id) { addQueryParameter("uploadType", "resumable") }, method, metadata)
        val target = started.location?.toHttpUrlOrNull()
        if (target == null || target.host != base.host || target.scheme != base.scheme || target.port != base.port) {
            throw ServiceException.Temporary(tr("Google Disk nepřijal začátek nahrávání"))
        }
        checkConsent()
        // Adresa nahrávání je sama jednorázovým klíčem, token už nepotřebuje.
        val done = check(http.send(Service.DRIVE, Request.Builder().url(target).put(content).build()))
        return resolveUploadedId(token, done, tags, id)
    }

    /** Nikdy nevrací prázdné id do cache: při chybějícím id v odpovědi zkusí dohledání přes find(), jinak hlásí chybu. */
    private suspend fun resolveUploadedId(
        token: String,
        answer: ServiceAnswer,
        tags: Map<String, String>?,
        existingId: String?,
    ): String {
        val parsed = runCatching { answer.read(DriveFile.serializer()).id }.getOrNull()?.takeIf(String::isNotBlank)
        if (parsed != null) return parsed
        if (existingId != null) return existingId
        if (tags != null) find(token, tags)?.id?.takeIf(String::isNotBlank)?.let { return it }
        throw ServiceException.Temporary(tr("Google Disk vrátil nečitelnou odpověď"))
    }

    private suspend fun send(token: String, url: HttpUrl, method: String = "GET", body: RequestBody? = null, refused: String? = null): ServiceAnswer =
        check(http.send(Service.DRIVE, Request.Builder().url(url).header("Authorization", "Bearer $token").method(method, body).build()), refused)

    /** [refused] = co říct, když Disk požadavek odmítne bez zvláštního důvodu. */
    private fun check(answer: ServiceAnswer, refused: String? = null): ServiceAnswer {
        val code = answer.code
        if (code in 200..299) return answer
        fun says(vararg reasons: String) = reasons.any { "\"$it\"" in answer.text }
        throw when {
            code == 401 || says("insufficientPermissions", "insufficientScopes") -> ServiceException.SignedOut()
            code == 403 && says("rateLimitExceeded", "userRateLimitExceeded") -> ServiceException.Temporary(tr("Google Disk je přetížený"))
            code == 403 && says("storageQuotaExceeded") -> ServiceException.Rejected(tr("Na Google Disku není volné místo"))
            code == 403 && says("accessNotConfigured", "SERVICE_DISABLED") ->
                ServiceException.Rejected(tr("V projektu Google není zapnuté Google Drive API"))
            code == 403 || code == 404 -> ServiceException.Rejected(refused ?: tr("Google Disk zálohu odmítl ({0})", code))
            else -> http.failure(Service.DRIVE, code)
        }
    }

    private fun <T> ServiceAnswer.read(type: DeserializationStrategy<T>): T = try {
        JSON.decodeFromString(type, text)
    } catch (e: SerializationException) {
        throw ServiceException.Temporary(tr("Google Disk vrátil nečitelnou odpověď"))
    }

    private fun url(path: String, id: String? = null, configure: HttpUrl.Builder.() -> Unit) =
        base.newBuilder().addPathSegments(path).apply {
            if (id != null) addPathSegment(validId(id))
            configure()
        }.build()

    private fun validId(id: String): String {
        require(FILE_ID.matches(id)) { tr("Neplatné ID souboru na Google Disku") }
        return id
    }

    private fun metadata(name: String, mime: String, parent: String?, tags: Map<String, String>) =
        JSON.encodeToString(Metadata(name, mime, parent?.let(::listOf), tags)).toRequestBody(JSON_TYPE)

    private fun escape(text: String) = text.replace("\\", "\\\\").replace("'", "\\'")

    @Serializable private data class Parents(val parents: List<String> = emptyList())
    @Serializable private data class About(val user: User)
    @Serializable private data class User(val emailAddress: String)
    @Serializable private data class FileList(val files: List<DriveFile>, val nextPageToken: String? = null)
    @Serializable
    private data class Metadata(val name: String, val mimeType: String, val parents: List<String>?, val appProperties: Map<String, String>)

    companion object {
        const val FOLDER_TYPE = "application/vnd.google-apps.folder"
        const val FIND_PAGE_SIZE = 20
        /** Malé soubory (.json, .txt, krátké .m4a) jdou jedním požadavkem; větší přes resumable. */
        const val MULTIPART_LIMIT = 512L * 1024
        private val NOT_USABLE: String get() = tr("Do této složky nejde zálohovat, vyberte jinou na svém Disku")
        private val FILE_ID = Regex("^[A-Za-z0-9_-]+$")
        private val JSON = Json { ignoreUnknownKeys = true; explicitNulls = false }
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val MULTIPART_RELATED = "multipart/related".toMediaType()
    }
}
