package chat.deek.client

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.webkit.CookieManager
import android.webkit.WebSettings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject

const val SITE = "https://deek.chat"

class CloacaApp : Application(), ImageLoaderFactory {
    val userAgent: String by lazy { WebSettings.getDefaultUserAgent(this) + " Cloaca/${BuildConfig.VERSION_NAME}" }
    val api: DeekApi by lazy { DeekApi(SITE, WebCookies, userAgent) }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient { api.http }
        .components {
            add(if (android.os.Build.VERSION.SDK_INT >= 28) ImageDecoderDecoder.Factory() else GifDecoder.Factory())
        }
        .respectCacheHeaders(false) // shared files never change, so a saved copy is always good
        .crossfade(true)
        .build()
}

enum class Screen { LOADING, LOGIN, CHAT }
enum class Link { OFFLINE, CONNECTING, ONLINE, STOPPED }

class ChatViewModel(app: Application, private val api: DeekApi) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, (app as CloacaApp).api)
    private val prefs = app.getSharedPreferences("deek", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    var screen by mutableStateOf(Screen.LOADING); private set
    var link by mutableStateOf(Link.OFFLINE); private set
    var me by mutableStateOf<User?>(null); private set
    val rooms = mutableStateListOf<Room>()
    var publicRooms by mutableStateOf<List<Room>>(emptyList()); private set
    var currentRoom by mutableStateOf<Long?>(null); private set
    val messages = mutableStateMapOf<Long, List<Message>>()
    val online = mutableStateMapOf<Long, List<User>>()
    var blocked by mutableStateOf<Set<Long>>(emptySet()); private set
    var emojis by mutableStateOf<List<Pair<String, String>>>(emptyList()); private set
    var notice by mutableStateOf<String?>(null)
    var loadingOlder by mutableStateOf(false); private set
    var uploading by mutableStateOf(false); private set
    var loadError by mutableStateOf<String?>(null); private set
    var settings by mutableStateOf(Settings.load(prefs)); private set
    var metered by mutableStateOf(false); internal set
    private val wanted = mutableStateMapOf<String, Unit>()
    private val noMoreHistory = mutableSetOf<Long>()
    private var socket: WebSocket? = null
    private var visible = false
    private var heartbeat: Job? = null
    private var pongTimeout: Job? = null
    private var retry: Job? = null
    private var starting: Job? = null
    val room: Room? get() = rooms.firstOrNull { it.id == currentRoom }
    val http get() = api.http
    fun url(path: String) = api.url(path)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val limited = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            main.post { metered = limited }
        }
    }

    init {
        metered = connectivity.isActiveNetworkMetered
        connectivity.registerDefaultNetworkCallback(network)
    }

    fun change(new: Settings) {
        settings = new
        new.save(prefs)
    }

    /** Whether to download a picture now: the settings allow it, or the user tapped it. */
    fun mayLoad(big: Boolean = false, name: String? = null) = settings.loadsAlone(big, metered) || name != null && name in wanted

    fun want(name: String) { wanted[name] = Unit }

    // ---- Session ----

    /** Called when the login page let us through. */
    fun loggedIn() {
        if (starting?.isActive == true) return
        screen = Screen.LOADING
        start(justLoggedIn = true)
    }

    fun start(justLoggedIn: Boolean = false) {
        if (starting?.isActive == true) return
        loadError = null

        starting = viewModelScope.launch {
            try {
                me = api.me()
                val list = api.rooms()
                rooms.clear(); rooms.addAll(list)
                val saved = prefs.getLong("room", -1)
                currentRoom = (list.firstOrNull { it.id == saved } ?: list.firstOrNull())?.id
                screen = Screen.CHAT
                quietly { blocked = api.blocked() }
                quietly { emojis = api.emojis() }
                if (visible) connect()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val refused = e is HttpError && e.code in listOf(401, 403)

                loadError = when {
                    refused && !justLoggedIn -> { screen = Screen.LOGIN; null }
                    refused -> "Login worked, but the server didn't accept the session"
                    else -> "Can't load deek.chat\n${e.message ?: e.javaClass.simpleName}"
                }

                if (loadError != null) android.util.Log.w("Deek", e)
            }
        }
    }

    fun logout() {
        disconnect()

        viewModelScope.launch {
            quietly { api.logout() }
            CookieManager.getInstance().apply { removeAllCookies(null); flush() }
            me = null; rooms.clear(); messages.clear(); online.clear(); noMoreHistory.clear(); currentRoom = null
            link = Link.OFFLINE
            screen = Screen.LOGIN
        }
    }

    fun onVisible() {
        visible = true
        if (screen == Screen.CHAT) connect() else if (screen == Screen.LOADING) start()
    }

    fun onHidden() {
        visible = false
        disconnect()
    }

    // ---- Socket ----

    fun connect() {
        if (socket != null) return
        retry?.cancel()
        link = Link.CONNECTING

        val listener = object : WebSocketListener() {
            // OkHttp calls back on its own threads; ignore anything from a socket we already replaced.
            private fun onMain(ws: WebSocket, block: () -> Unit) { main.post { if (ws === socket) block() } }

            override fun onOpen(webSocket: WebSocket, response: Response) = onMain(webSocket) { opened() }

            override fun onMessage(webSocket: WebSocket, text: String) = onMain(webSocket) {
                try { receive(Json.frame(text)) } catch (e: org.json.JSONException) { android.util.Log.w("Deek", "Bad frame", e) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                onMain(webSocket) { dropped(code, reason) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = onMain(webSocket) {
                if (response?.code == 401) { drop(); screen = Screen.LOGIN } else dropped(0, "")
            }
        }

        socket = api.openSocket(listener)
    }

    private fun opened() {
        link = Link.ONLINE
        socket?.send("""{"type":"joined"}""")

        heartbeat = viewModelScope.launch {
            while (true) {
                delay(20_000)
                emit("ping", null, null)
                if (pongTimeout?.isActive != true) pongTimeout = launch { delay(10_000); dropped(0, "") }
            }
        }

        viewModelScope.launch {
            val current = currentRoom
            for (id in rooms.map { it.id }.sortedBy { it != current }) quietly { sync(id) }
        }

        emit("userLoaded", JSONObject().put("message", "userLoaded"))
        emit("avatar", 1)
    }

    /** Loads history the first time, and only what was missed after that. */
    private suspend fun sync(id: Long) {
        val had = messages[id].orEmpty().filterNot { it.live }
        if (id in messages) messages[id] = had // whoever was typing before a reconnect may be gone
        val last = had.lastOrNull { it.id > 0 }?.id
        val fresh = if (last == null) api.history(id) else try { api.after(id, last) } catch (e: HttpError) { api.history(id) }
        messages[id] = Timeline.add(messages[id].orEmpty(), fresh)
        if (online[id] == null) online[id] = api.online(id)
    }

    private fun drop() {
        heartbeat?.cancel(); pongTimeout?.cancel(); retry?.cancel()
        socket.also { socket = null }?.cancel()
    }

    private fun disconnect() {
        heartbeat?.cancel(); pongTimeout?.cancel(); retry?.cancel()
        socket.also { socket = null }?.close(1000, "Leaving page")
        link = Link.OFFLINE
    }

    private fun dropped(code: Int, reason: String) {
        drop()

        // The server closes with these codes when it does not want the client back (kicked, replaced...).
        if (code in listOf(1000, 1001, 1005, 1008)) {
            link = Link.STOPPED
            if (reason.isNotBlank()) notice = reason
        } else {
            link = Link.OFFLINE
            if (visible) retry = viewModelScope.launch { delay(5_000); connect() }
        }
    }

    private fun emit(type: String, data: Any?, room: Long? = currentRoom): Boolean =
        link == Link.ONLINE && socket?.send(Json.outgoing(type, data, room)) == true

    internal fun receive(f: Frame) {
        val data = f.data as? JSONObject
        fun edit(change: (List<Message>) -> List<Message>) { messages[f.roomId] = change(messages[f.roomId].orEmpty()) }

        when (f.type) {
            "pong" -> pongTimeout?.cancel()
            "message", "files" -> data?.let { d -> val m = incoming(d, f); edit { Timeline.add(it, listOf(m)) }; arrived(m, f.roomId) }
            "messageEnd" -> data?.let { d -> val m = incoming(d, f); edit { Timeline.finish(it, m) }; arrived(m, f.roomId) }
            "messageStart", "messageChange" -> data?.let { d -> edit { Timeline.typing(it, incoming(d, f)) } }
            "messageStartDirect" -> data?.optJSONObject("message")?.let { d -> edit { Timeline.typing(it, incoming(d, f)) } }
            "messageDelete", "initializeFile" -> edit { Timeline.stopTyping(it, f.userId) }
            "messageRemoved" -> data?.let { d -> edit { Timeline.remove(it, d.optLong("id")) } }
            "loadUsers" -> data?.let { d ->
                d.keys().forEach { k -> k.toLongOrNull()?.let { online[it] = Json.list(d.optJSONArray(k), Json::user) } }
            }
            "enter" -> data?.let { d ->
                val u = Json.user(d)
                online[f.roomId] = online[f.roomId].orEmpty().filterNot { it.id == u.id } + u
            }
            "exit" -> data?.optLong("id")?.let { id ->
                online[f.roomId] = online[f.roomId].orEmpty().filterNot { it.id == id }
                edit { Timeline.stopTyping(it, id) }
            }
            "avatar" -> (f.data as? Number)?.let { n -> user(f) { it.copy(avatarState = n.toInt()) } }
            "updateUsername" -> (f.data as? String)?.let { v -> user(f) { it.copy(name = v) } }
            "updateUserColor" -> (f.data as? String)?.let { v -> user(f) { it.copy(color = v) } }
            "updateProfilePicture" -> data?.let { d -> user(f) { it.copy(profilePicture = d.optString("profilePicture")) } }
            "joinRoom", "roomUpdated" -> data?.let { d ->
                val r = Json.room(d)
                val i = rooms.indexOfFirst { it.id == r.id }
                if (i >= 0) rooms[i] = r.copy(unread = rooms[i].unread) else rooms.add(r)

                if (f.type == "joinRoom") viewModelScope.launch {
                    quietly { sync(r.id) }
                    emit("userLoaded", JSONObject().put("message", "userLoaded"), r.id)
                }
            }
            "leaveRoom" -> (f.data as? Number)?.toLong()?.let(::forget)
            "refresh" -> viewModelScope.launch { quietly { messages[f.roomId] = api.history(f.roomId) } }
        }
    }

    private fun incoming(d: JSONObject, f: Frame): Message {
        val id = d.optLong("userId", f.userId).let { if (it != 0L) it else f.userId }
        val author = online[f.roomId]?.firstOrNull { it.id == id } ?: User(id, d.optString("name"))
        return Json.message(d, author, System.currentTimeMillis())
    }

    private fun arrived(m: Message, roomId: Long) {
        if (roomId == currentRoom || m.userId in blocked) return
        val i = rooms.indexOfFirst { it.id == roomId }
        if (i >= 0) rooms[i] = rooms[i].copy(unread = rooms[i].unread + 1)
    }

    private fun user(f: Frame, change: (User) -> User) {
        online[f.roomId] = online[f.roomId].orEmpty().map { if (it.id == f.userId) change(it) else it }
    }

    private fun forget(id: Long) {
        rooms.removeAll { it.id == id }
        messages.remove(id); online.remove(id); noMoreHistory.remove(id)
        if (currentRoom == id) currentRoom = rooms.firstOrNull()?.id
    }

    // ---- Actions ----

    fun open(id: Long) {
        currentRoom = id
        prefs.edit().putLong("room", id).apply()
        val i = rooms.indexOfFirst { it.id == id }
        if (i >= 0) rooms[i] = rooms[i].copy(unread = 0)
        if (messages[id].isNullOrEmpty()) attempt { sync(id) }
    }

    /** Returns true when the text was handed over, so the box can be cleared. */
    fun send(text: String, picked: Collection<User>): Boolean {
        val body = RichText.serializeMentions(text.trim(), picked)
        if (body.isEmpty()) return false
        if (emit("message", body)) return true
        notice = "Not connected, message not sent"
        return false
    }

    fun sendFiles(text: String, uris: List<Uri>, onSent: () -> Unit) {
        val id = currentRoom ?: return
        if (uploading) return
        uploading = true

        viewModelScope.launch {
            try {
                val uploads = uris.map(::upload)
                val bad = uploads.firstOrNull { it.fileName.substringAfterLast('.', "").lowercase() !in ALLOWED }
                if (bad != null) { notice = "deek.chat doesn't accept this file type: ${bad.fileName}"; return@launch }
                api.sendFiles(id, text.trim(), uploads)
                onSent()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = "Upload failed: ${e.message}"
            } finally {
                uploading = false
            }
        }
    }

    private fun upload(uri: Uri): Upload {
        val resolver = getApplication<Application>().contentResolver

        val (name, size) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) to (if (it.isNull(1)) -1L else it.getLong(1)) else null
        } ?: ((uri.lastPathSegment ?: "file") to -1L)

        return Upload(name ?: "file", object : RequestBody() {
            override fun contentType() = resolver.getType(uri)?.toMediaTypeOrNull()
            override fun contentLength() = size

            override fun writeTo(sink: BufferedSink) {
                val input = resolver.openInputStream(uri) ?: throw java.io.IOException("Can't read the file")
                input.source().use { sink.writeAll(it) }
            }
        })
    }

    fun loadOlder() {
        val id = currentRoom ?: return
        val first = messages[id].orEmpty().firstOrNull { it.id > 0 && !it.live } ?: return
        if (loadingOlder || id in noMoreHistory) return
        loadingOlder = true

        viewModelScope.launch {
            try {
                val older = api.before(id, first.id)
                val merged = Timeline.prepend(messages[id].orEmpty(), older)
                if (merged.size == messages[id].orEmpty().size) noMoreHistory += id
                messages[id] = merged
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = "Couldn't load older messages"
                delay(3_000)
            } finally {
                loadingOlder = false
            }
        }
    }

    fun loadPublicRooms() = attempt { publicRooms = api.publicRooms() }
    fun join(id: Long) = attempt { api.join(id) }
    fun leave(room: Room) = attempt { api.leave(room); forget(room.id) }
    fun declineDm(id: Long) = attempt { api.declineDm(id); forget(id) }

    fun acceptDm(id: Long) = attempt {
        api.acceptDm(id)
        val i = rooms.indexOfFirst { it.id == id }
        if (i >= 0) rooms[i] = rooms[i].copy(dmPending = false)
    }

    private fun attempt(block: suspend () -> Unit) {
        viewModelScope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { notice = e.message ?: "Something went wrong" }
        }
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Deek", e) }
    }

    override fun onCleared() {
        connectivity.unregisterNetworkCallback(network)
        disconnect()
    }

    companion object {
        val ALLOWED = setOf("png", "apng", "gif", "jpg", "jpeg", "webp", "jfif", "wav", "mpeg", "mp3", "ogg", "flac", "opus", "m4a", "mp4", "webm", "mkv", "mov", "pdf")
    }
}
