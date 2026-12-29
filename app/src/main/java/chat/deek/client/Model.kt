package chat.deek.client

import org.json.JSONArray
import org.json.JSONObject

data class User(
    val id: Long,
    val name: String,
    val color: String = "",
    val profilePicture: String = "",
    val avatarState: Int = 0,
)

data class Room(
    val id: Long,
    val name: String,
    val isDm: Boolean = false,
    val dmPending: Boolean = false,
    val unread: Int = 0,
)

data class Attachment(val name: String, val extension: String) {
    val kind: Kind
        get() = when (extension.lowercase()) {
            ".png", ".gif", ".jpg", ".jpeg", ".webp", ".jfif", ".apng" -> Kind.IMAGE
            ".mp3", ".wav", ".flac", ".ogg", ".m4a" -> Kind.AUDIO
            ".webm", ".mp4", ".mkv", ".mov" -> Kind.VIDEO
            else -> Kind.OTHER
        }

    /** The server makes no thumbnails for these formats. */
    val hasThumbnail: Boolean
        get() = kind == Kind.IMAGE && extension.lowercase() !in setOf(".webp", ".gif", ".apng")

    enum class Kind { IMAGE, AUDIO, VIDEO, OTHER }
}

data class Message(
    val id: Long,
    val userId: Long,
    val name: String,
    val color: String,
    val profilePicture: String,
    val createdAt: Long, // epoch millis
    val text: String, // HTML-escaped by the server, may contain emoji <img> tags
    val files: List<Attachment> = emptyList(),
    val mentions: Map<Long, String> = emptyMap(),
    /** True while the author is still typing it. */
    val live: Boolean = false,
)

/** One frame received from the websocket. */
data class Frame(val type: String, val data: Any?, val userId: Long, val roomId: Long)

object Json {
    private fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key)

    fun <T> list(array: JSONArray?, map: (JSONObject) -> T): List<T> =
        (0 until (array?.length() ?: 0)).mapNotNull { array!!.optJSONObject(it) }.map(map)

    fun user(o: JSONObject) = User(o.optLong("id"), o.str("name"), o.str("color"), o.str("profilePicture"))

    fun room(o: JSONObject) = Room(
        id = o.optLong("id"),
        name = o.optJSONObject("dmUser")?.str("name")?.takeIf { it.isNotEmpty() } ?: o.str("name"),
        isDm = o.optBoolean("isDm"),
        dmPending = o.optBoolean("dmPending"),
    )

    fun message(o: JSONObject, author: User?, createdAt: Long): Message {
        val files = list(o.optJSONArray("files")) { f ->
            val name = f.str("name")
            Attachment(name, f.str("extension").ifEmpty { "." + name.substringAfterLast('.', "") })
        }

        return Message(
            id = o.optLong("id"),
            userId = author?.id ?: o.optLong("userId"),
            name = author?.name?.ifEmpty { null } ?: o.str("name").ifEmpty { "deleted user" },
            color = author?.color.orEmpty(),
            profilePicture = author?.profilePicture.orEmpty(),
            createdAt = createdAt,
            text = o.str("text"),
            files = files,
            mentions = list(o.optJSONArray("mentions")) { it.optLong("userId") to it.str("name") }.toMap(),
        )
    }

    /** History arrives grouped by author; flatten it to single messages. */
    fun history(groups: JSONArray): List<Message> = list(groups) { g ->
        val author = User(g.optLong("userId"), g.str("name"), g.str("color"), g.str("profilePicture"))
        val groupTime = g.optLong("createdAt")

        list(g.optJSONArray("messages")) { m ->
            message(m, author, m.optLong("createdAt", groupTime).let { if (it > 0) it else groupTime } * 1000)
        }
    }.flatten()

    fun frame(text: String): Frame {
        val o = JSONObject(text)
        return Frame(o.optString("type"), o.opt("data").takeIf { it != JSONObject.NULL }, o.optLong("userId"), o.optLong("roomId"))
    }

    fun outgoing(type: String, data: Any?, roomId: Long?): String =
        JSONObject().put("type", type).put("data", data ?: JSONObject.NULL).put("roomId", roomId ?: JSONObject.NULL).toString()
}

/** Pure operations on one room's message list (oldest first). Live messages are keyed by author. */
object Timeline {
    /** Adds finished messages, replacing any we already have. Live ones stay at the bottom. */
    fun add(list: List<Message>, new: List<Message>): List<Message> {
        val ids = new.mapNotNullTo(HashSet()) { m -> m.id.takeIf { it != 0L } }
        val (live, done) = list.filter { it.live || it.id !in ids }.partition { it.live }
        return done + new + live
    }

    fun prepend(list: List<Message>, older: List<Message>): List<Message> {
        val ids = list.mapTo(HashSet()) { it.id }
        return older.filter { it.id !in ids } + list
    }

    fun typing(list: List<Message>, message: Message): List<Message> {
        val i = list.indexOfFirst { it.live && it.userId == message.userId }

        return if (i < 0) list + message.copy(live = true)
        else list.toMutableList().also { it[i] = it[i].copy(text = message.text) }
    }

    fun finish(list: List<Message>, message: Message) = add(stopTyping(list, message.userId), listOf(message))
    fun stopTyping(list: List<Message>, userId: Long) = list.filterNot { it.live && it.userId == userId }
    fun remove(list: List<Message>, id: Long) = list.filterNot { it.id == id && !it.live }
}
