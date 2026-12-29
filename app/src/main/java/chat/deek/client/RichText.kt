package chat.deek.client

sealed interface Piece {
    data class Text(val text: String, val quote: Boolean = false) : Piece
    data class Link(val url: String) : Piece
    data class Reply(val id: Long) : Piece
    data class Mention(val userId: Long?, val name: String) : Piece
    data class Emoji(val path: String, val label: String) : Piece
}

/** Turns the server's message HTML into pieces the UI can draw. Unknown tags are dropped. */
object RichText {
    private val tag = Regex("""<(/?[a-zA-Z][^>]*)>""")
    private val attr = Regex("""([a-zA-Z-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val entity = Regex("""&(#x[0-9a-fA-F]+|#\d+|amp|lt|gt|quot|apos|nbsp);""")
    private val special = Regex("""(https?://[^\s<]+)|>>(\d+)|<@(\d+)>|@"(.*?)"""")

    fun parse(html: String, mentions: Map<Long, String> = emptyMap()): List<Piece> {
        val out = mutableListOf<Piece>()
        var lineStart = true
        var quote = false

        fun text(s: String) {
            if (s.isEmpty()) return
            val last = out.lastOrNull()

            if (last is Piece.Text && last.quote == quote) out[out.lastIndex] = last.copy(text = last.text + s)
            else out += Piece.Text(s, quote)
        }

        fun run(raw: String) {
            decode(raw).split("\n").forEachIndexed { i, line ->
                if (i > 0) { quote = false; text("\n"); lineStart = true }
                if (line.isEmpty()) return@forEachIndexed
                if (lineStart) { quote = line.startsWith(">") && !Regex("^>>\\d").containsMatchIn(line); lineStart = false }
                var pos = 0

                for (m in special.findAll(line)) {
                    text(line.substring(pos, m.range.first))
                    val (url, reply, mentionId, mentionName) = m.destructured

                    when {
                        url.isNotEmpty() -> out += Piece.Link(url)
                        reply.isNotEmpty() -> reply.toLongOrNull()?.let { out += Piece.Reply(it) } ?: text(m.value)
                        mentionId.isNotEmpty() -> {
                            val id = mentionId.toLongOrNull()
                            val name = mentions[id]
                            if (name != null) out += Piece.Mention(id, name) else text(m.value)
                        }
                        else -> {
                            val hit = mentions.entries.firstOrNull { it.value == mentionName }
                            if (hit != null) out += Piece.Mention(hit.key, hit.value) else text(m.value)
                        }
                    }

                    pos = m.range.last + 1
                }

                text(line.substring(pos))
            }
        }

        var pos = 0

        for (m in tag.findAll(html)) {
            run(html.substring(pos, m.range.first))
            val body = m.groupValues[1]

            when (body.trimStart('/').takeWhile { it.isLetterOrDigit() }.lowercase()) {
                "img" -> {
                    val a = attr.findAll(body).associate { it.groupValues[1].lowercase() to decode(it.groupValues[2] + it.groupValues[3]) }
                    val src = a["src"].orEmpty()

                    if (src.isNotEmpty()) {
                        out += Piece.Emoji(src, a["title"] ?: a["alt"] ?: src.substringAfterLast('/').substringBeforeLast('.'))
                        lineStart = false
                    }
                }
                "br" -> run("\n")
            }

            pos = m.range.last + 1
        }

        run(html.substring(pos))
        return out
    }

    fun decode(s: String): String = entity.replace(s) {
        when (val e = it.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> "\u00a0"
            else -> {
                val code = if (e.startsWith("#x")) e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull()
                if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else it.value
            }
        }
    }

    /** "@name" becomes "<@id>" for people picked from the suggestions, as the web client does. */
    fun serializeMentions(text: String, picked: Collection<User>): String =
        picked.sortedByDescending { it.name.length }.fold(text) { acc, u ->
            Regex("""(?<!\S)@${Regex.escape(u.name)}(?=$|[\s.,!?:;)])""").replace(acc) { "<@${u.id}>" }
        }
}
