package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.processing.ServiceHttp
import cz.hnizdil.callrecorder.settings.AesGcmCipher
import javax.crypto.spec.SecretKeySpec
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

/** Lokální simulace OAuth, Graphu a odděleného hostitele pro stahování. */
class FakeOneDrive : Interceptor {
    val files = mutableMapOf<String, String>()
    var afterWrite: (String) -> Unit = {}
    var failPoll = false
    var badAccountResponse = false
    var forbidden = false
    var lastRefresh = ""
    var expireDownload = false
    var failAfterWrite = false
    var driveId = "personal"
    private val http = ServiceHttp(OkHttpClient.Builder().addInterceptor(this).build())
    private val cipher = AesGcmCipher { SecretKeySpec(ByteArray(32), "AES") }
    fun auth(store: BackupSettingsStore, clientId: String = "test") = MicrosoftAuth(http, OneDrive(http), store, cipher, clientId)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        fun reply(code: Int, body: String = "", location: String? = null) =
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .apply { location?.let { header("Location", it) } }.body(body.toResponseBody()).build()
        if (request.url.host == "download.example") {
            if (request.header("Authorization") != null) return reply(403)
            if (expireDownload) {
                expireDownload = false
                return reply(403)
            }
            return reply(200, files.getValue(path.drop(1)))
        }
        if (path.endsWith("/devicecode")) return reply(200, """{"verification_uri":"https://www.microsoft.com/devicelogin","interval":1,"device_code":"test","user_code":"123","expires_in":30}""")
        if (path.endsWith("/token")) {
            val form = request.body as okhttp3.FormBody
            val params = (0 until form.size).associate { form.name(it) to form.value(it) }
            val refresh = params["refresh_token"]
            if (refresh == null && failPoll) {
                failPoll = false
                return reply(503)
            }
            if (refresh != null) {
                lastRefresh = refresh
                if (params["scope"] != "https://graph.microsoft.com/Files.ReadWrite.AppFolder offline_access") return reply(400)
            }
            val next = if (refresh == null) "initial" else "rotated"
            return reply(200, """{"access_token":"access","refresh_token":"$next","expires_in":3600}""")
        }
        if (badAccountResponse && path.endsWith("/approot")) return reply(200, "<html>")
        if (forbidden) return reply(403)
        if (request.header("Authorization") != "Bearer access") return reply(401)
        if (path.endsWith("/approot")) return reply(200, """{"parentReference":{"driveId":"$driveId"}}""")
        fun metadata(name: String) = """{"name":"$name","id":"$name","size":${files.getValue(name).toByteArray().size},"file":{}}"""
        if (path.endsWith("/children")) {
            val page = if (request.url.query == null) files.keys.take(1) else files.keys.drop(1)
            val next = if (request.url.query == null) ""","@odata.nextLink":"${request.url}?page=2"""" else ""
            return reply(200, """{"value":[${page.joinToString { metadata(it) }}]$next}""")
        }
        if (path.contains("/items/")) return reply(302, location = "https://download.example/" + path.substringAfter("/items/").substringBefore('/'))
        val name = path.substringAfter("approot:/").substringBefore(':')
        if (request.method == "PUT") {
            files[name] = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            afterWrite(name)
            if (failAfterWrite) {
                failAfterWrite = false
                return reply(503)
            }
            return reply(201, metadata(name))
        }
        return if (name in files) reply(200, metadata(name)) else reply(404)
    }
}
