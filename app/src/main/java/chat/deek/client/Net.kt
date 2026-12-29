package chat.deek.client

import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class HttpError(val code: Int, body: String) : IOException(body.take(200).ifBlank { "The server answered with error $code" })

/** Shares the login page's cookies with the rest of the app. */
object WebCookies : CookieJar {
    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        CookieManager.getInstance().getCookie(url.toString())?.split(";")
            ?.mapNotNull { Cookie.parse(url, it.trim()) }.orEmpty()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val manager = CookieManager.getInstance()
        cookies.forEach { manager.setCookie(url.toString(), it.toString()) }
        manager.flush()
    }
}

class Upload(val fileName: String, val body: RequestBody)

class DeekApi(baseUrl: String, cookies: CookieJar, userAgent: String) {
    val base: HttpUrl = baseUrl.toHttpUrl()

    val http: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookies)
        .addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent", userAgent).build()) }
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    // An expired session redirects to /guest; treat that as an error instead of following it.
    private val apiHttp = http.newBuilder().followRedirects(false).build()

    fun url(path: String): String = base.resolve(path)?.toString() ?: path

    private suspend fun call(path: String, body: RequestBody? = null): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url(path)).apply { if (body != null) post(body) }.build()

        apiHttp.newCall(request).execute().use { r ->
            if (r.isRedirect) throw HttpError(401, "Not logged in")
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw HttpError(r.code, text)
            text
        }
    }

    private fun array(text: String) = if (text.isBlank() || text.trim() == "null") JSONArray() else JSONArray(text)

    private fun form(key: String, value: Any): RequestBody =
        MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart(key, value.toString()).build()

    suspend fun me(): User = Json.user(JSONObject(call("/user")))

    suspend fun rooms(): List<Room> =
        Json.list(array(call("/rooms/fetch/subscribed"))) { it.optJSONObject("room")?.let(Json::room) }.filterNotNull()

    suspend fun publicRooms(): List<Room> = Json.list(array(call("/rooms/fetch/public")), Json::room)
    suspend fun history(room: Long): List<Message> = Json.history(array(call("/message/fetch/$room")))
    suspend fun before(room: Long, id: Long): List<Message> = Json.history(array(call("/message/fetchPrevious/$room/$id")))
    suspend fun after(room: Long, id: Long): List<Message> = Json.history(array(call("/message/fetchMessagesAfterId/$room/$id")))
    suspend fun online(room: Long): List<User> = Json.list(array(call("/users/$room")), Json::user)

    /** The server sends an object keyed by user id, or null when nobody is blocked. */
    suspend fun blocked(): Set<Long> = call("/user/blocked").trim().takeIf { it.startsWith("{") }
        ?.let { JSONObject(it).keys().asSequence().mapNotNull(String::toLongOrNull).toSet() }.orEmpty()

    /** Answers with a redirect to the login page, so this one is allowed to follow it. */
    suspend fun logout() = withContext(Dispatchers.IO) { http.newCall(Request.Builder().url(url("/logout")).build()).execute().close() }

    suspend fun join(room: Long) { call("/user/subscribe", form("roomId", room)) }
    suspend fun leave(room: Room) { call(if (room.isDm) "/dm/close" else "/user/unsubscribe", form("roomId", room.id)) }
    suspend fun acceptDm(room: Long) { call("/dm/accept", form("roomId", room)) }
    suspend fun declineDm(room: Long) { call("/dm/decline", form("roomId", room)) }

    /** Emoji name to image path, in the server's order. */
    suspend fun emojis(): List<Pair<String, String>> {
        val groups = JSONObject(call("/fetch/emojis"))

        return groups.keys().asSequence().flatMap { folder ->
            val group = groups.optJSONObject(folder) ?: return@flatMap emptySequence()
            group.keys().asSequence().map { it to "/images/emojis/$folder/${group.getString(it)}" }
        }.toList()
    }

    suspend fun sendFiles(room: Long, text: String, files: List<Upload>) {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("text", text)
        files.forEach { body.addFormDataPart("files[]", it.fileName, it.body) }
        call("/message/send/$room", body.build())
    }

    fun openSocket(listener: WebSocketListener): WebSocket {
        val request = Request.Builder().url(url("/ws")).header("Origin", base.toString().trimEnd('/')).build()
        return http.newBuilder().readTimeout(0, TimeUnit.SECONDS).build().newWebSocket(request, listener)
    }
}
