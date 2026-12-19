package cz.hnizdil.callrecorder.backup

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

/** Google Disk v paměti: hledání podle značek, složky a nahrávání na dva kroky. */
class FakeDrive(private val server: MockWebServer) : Dispatcher() {
    class Item(val id: String, var name: String, val mime: String, var parent: String?, val tags: Map<String, String>, var content: ByteArray = ByteArray(0))

    val items = mutableListOf<Item>()
    val tokens = mutableSetOf("token")
    val requests = mutableListOf<String>()
    /** Vrátí odpověď místo Disku, nebo null. */
    var intercept: (RecordedRequest) -> MockResponse? = { null }
    private val sessions = mutableMapOf<String, Pair<Item, Boolean>>()

    /** Soubory pro uživatele; data pro obnovu leží zvlášť. */
    fun files() = items.filter { it.mime != FOLDER && it.tags["kind"] != "data" }
    fun data() = items.filter { it.tags["kind"] == "data" }
    fun folders() = items.count { it.mime == FOLDER && it.tags["kind"] != "data-folder" }
    /** Disk vrací dlouhé seznamy po částech. */
    var pageSize = 2
    fun path(item: Item): String = (item.parent?.let { p -> path(items.first { it.id == p }) + "/" }.orEmpty()) + item.name

    private fun respond(body: String = "{}", code: Int = 200) = MockResponse.Builder().code(code).body(body).build()

    @Synchronized
    override fun dispatch(request: RecordedRequest): MockResponse {
        requests += "${request.method} ${request.url.encodedPath}"
        intercept(request)?.let { return it }
        sessions[request.url.queryParameter("session")]?.let { (item, isNew) ->
            item.content = request.body!!.toByteArray()
            if (isNew) items += item
            return respond("""{"id":"${item.id}"}""")
        }
        if (request.headers["Authorization"]?.removePrefix("Bearer ") !in tokens) return respond("tajny text", 401)
        val path = request.url.encodedPath
        return when {
            path == "/drive/v3/about" -> respond("""{"user":{"emailAddress":"jan@example.com"}}""")
            path == "/drive/v3/files" && request.method == "GET" -> find(request.url.queryParameter("q")!!, request.url.queryParameter("pageSize")!!.toInt(), request.url.queryParameter("pageToken")?.toInt() ?: 0)
            path == "/drive/v3/files" -> respond("""{"id":"${item(request).also { items += it }.id}"}""")
            path.startsWith("/drive/v3/files/") -> item(path.substringAfterLast('/'), request)
            path == "/upload/drive/v3/files" -> session(item(request), true)
            path.startsWith("/upload/drive/v3/files/") -> session(items.first { it.id == path.substringAfterLast('/') }, false)
            else -> respond(code = 404)
        }
    }

    /** Složka založená uživatelem; aplikace ji vidí, až když ji vybere v okně Googlu. */
    fun userFolder(name: String, parent: String? = null, mime: String = FOLDER) = Item("u${items.size}", name, mime, parent, emptyMap()).also { items += it }
    var canAddChildren = true

    private fun item(id: String, request: RecordedRequest): MockResponse {
        val item = items.find { it.id == id } ?: return respond("""{"error":{"errors":[{"reason":"notFound"}]}}""", 404)
        if (request.url.queryParameter("alt") == "media") return MockResponse.Builder().body(okio.Buffer().write(item.content)).build()
        if (request.method == "PATCH") {
            val old = request.url.queryParameter("removeParents").orEmpty()
            check(old == (item.parent ?: "root")) { "odebírá se $old" }
            item.parent = request.url.queryParameter("addParents")!!
        }
        val tags = item.tags.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" }
        return respond(
            """{"id":"$id","name":"${item.name}","mimeType":"${item.mime}","parents":["${item.parent ?: "root"}"],"appProperties":{$tags},"capabilities":{"canAddChildren":$canAddChildren}}""",
        )
    }

    private fun session(item: Item, isNew: Boolean): MockResponse {
        val id = "s${sessions.size}"
        sessions[id] = item to isNew
        return MockResponse.Builder().addHeader("Location", server.url("/upload?session=$id")).build()
    }

    private fun find(q: String, size: Int, from: Int): MockResponse {
        check("trashed = false" in q)
        val wanted = Regex("""appProperties has \{ key='([^']*)' and value='([^']*)' \}""").findAll(q).associate { it.groupValues[1] to it.groupValues[2] }
        check(wanted.isNotEmpty())
        val all = items.filter { i -> wanted.all { (k, v) -> i.tags[k] == v } }
        val to = from + minOf(size, pageSize)
        val found = all.drop(from).take(to - from).joinToString(",") {
            val tags = it.tags.entries.joinToString(",") { t -> "\"${t.key}\":\"${t.value}\"" }
            """{"id":"${it.id}","size":"${it.content.size}","md5Checksum":"${md5(it.content)}","name":"${it.name}","mimeType":"${it.mime}","appProperties":{$tags}}"""
        }
        val next = if (size > 1 && to < all.size) ",\"nextPageToken\":\"$to\"" else ""
        return respond("""{"files":[$found]$next}""")
    }

    private fun item(request: RecordedRequest): Item {
        val json = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        return Item(
            "id${items.size}-${requests.size}", json.getValue("name").jsonPrimitive.content, json.getValue("mimeType").jsonPrimitive.content,
            json["parents"]?.jsonArray?.single()?.jsonPrimitive?.content,
            json.getValue("appProperties").jsonObject.mapValues { it.value.jsonPrimitive.content },
        )
    }

    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        fun error(code: Int, reason: String) =
            MockResponse.Builder().code(code).body("""{"error":{"code":$code,"message":"podrobnosti","errors":[{"reason":"$reason"}]}}""").build()
    }
}
