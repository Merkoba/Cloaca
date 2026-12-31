package chat.deek.client

sealed interface Piece {
    data class Text(val text: String, val quote: Boolean = false) : Piece
    data class Link(val url: String) : Piece
    data class Reply(val id: Long) : Piece
    data class Mention(val userId: Long?, val name: String) : Piece
    data class Emoji(val path: String, val label: String) : Piece
}

/** Words taken from another message, and the message they lead to, if it was found. */
data class Quoted(val target: Long?, val text: String)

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
                if (lineStart) { quote = isQuote(line); lineStart = false }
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

    /** Whether the line quotes someone's words. ">>12" is a reply to a message instead. */
    private fun isQuote(line: String) = line.startsWith(">") && !Regex("^>>\\d").containsMatchIn(line)

    fun plain(pieces: List<Piece>) = pieces.joinToString("") {
        when (it) {
            is Piece.Text -> it.text
            is Piece.Link -> it.url
            is Piece.Reply -> ">>${it.id}"
            is Piece.Mention -> "@${it.name}"
            is Piece.Emoji -> ":${it.label}:"
        }
    }

    /** The whole line that the piece at [index] is on. */
    private fun line(pieces: List<Piece>, index: Int) =
        plain(pieces.take(index)).substringAfterLast("\n") + plain(pieces.drop(index)).substringBefore("\n")

    fun hasQuotes(pieces: List<Piece>) = pieces.any { it is Piece.Reply || it is Piece.Text && it.quote }

    /** Everything a message quotes, in order. Lines that lead to the same message are put together. */
    fun quotes(pieces: List<Piece>, older: List<Message>): List<Quoted> {
        val out = mutableListOf<Quoted>()

        pieces.forEachIndexed { i, p ->
            val startsLine = i == 0 || plain(pieces.take(i)).endsWith("\n")

            val new = when {
                p is Piece.Reply -> Quoted(p.id, ">>${p.id}")
                p is Piece.Text && p.quote && startsLine -> Quoted(quoted(pieces, i, older), line(pieces, i).trim())
                else -> return@forEachIndexed
            }

            val same = out.indexOfFirst { new.target != null && it.target == new.target }
            if (same < 0) out += new else out[same] = new.copy(text = out[same].text + "\n" + new.text)
        }

        return out
    }

    /**
     * The message that the quoted text at [index] comes from. That is the ">>12" above it, if there is one.
     * Otherwise it's the newest of the [older] messages (newest first) that says the same.
     */
    fun quoted(pieces: List<Piece>, index: Int, older: List<Message>): Long? {
        pieces.take(index).lastOrNull { it is Piece.Reply }?.let { return (it as Piece.Reply).id }
        val words = line(pieces, index).removePrefix(">").trim()
        if (words.isEmpty()) return null
        var partial: Long? = null

        for (m in older) {
            if (m.live || m.id <= 0) continue
            val lines = plain(parse(m.text, m.mentions)).lines()
            if (lines.any { it.trim().equals(words, true) }) return m.id

            // Others may have quoted the same words, so their quotes don't count.
            if (partial == null && lines.any { !isQuote(it) && it.contains(words, true) }) partial = m.id
        }

        return partial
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
