package chat.deek.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LogicTest {
    private fun msg(id: Long, user: Long = 1, text: String = "t$id") = Message(id, user, "u$user", "", "", 0, text)

    @Test fun historyIsFlattened() {
        val h = Json.history(JSONArray("""[{"userId":5,"name":"bird","color":"#f00","createdAt":1700000000,
            "messages":[{"id":1,"text":"a","files":null},{"id":2,"text":"","files":[{"name":"x.jpg","extension":".jpg"}]}]}]"""))

        assertEquals(listOf(1L, 2L), h.map { it.id })
        assertEquals("bird", h[1].name)
        assertEquals(1700000000000, h[0].createdAt)
        assertTrue(h[1].files.single().hasThumbnail)
    }

    @Test fun richText() {
        val p = RichText.parse("&gt;quoted\n&gt;&gt;12 hey &lt;@7&gt; https://a.b/?x=1&amp;y=2 <img src=\"/images/emojis/emojis/birb.png\" title=\"birb\"> &lt;b&gt;", mapOf(7L to "Bob"))

        assertEquals(listOf(
            Piece.Text(">quoted", true), Piece.Text("\n"), Piece.Reply(12), Piece.Text(" hey "), Piece.Mention(7, "Bob"), Piece.Text(" "),
            Piece.Link("https://a.b/?x=1&y=2"), Piece.Text(" "), Piece.Emoji("/images/emojis/emojis/birb.png", "birb"), Piece.Text(" <b>"),
        ), p)

        assertEquals(listOf(Piece.Text("<@9>")), RichText.parse("&lt;@9&gt;"))
        assertEquals(emptyList<Piece>(), RichText.parse(""))
    }

    @Test fun quotesLeadToTheirMessage() {
        val older = listOf(
            msg(5, text = "&gt;good morning\nsame"), msg(4, text = "&gt;&gt;1 Good morning birds"),
            msg(3, text = "see https://a.b/ now"), msg(2, text = "good morning"), msg(1, text = "hi"),
        )

        fun find(text: String, from: List<Message> = older): Long? {
            val p = RichText.parse(text)
            return RichText.quoted(p, p.indexOfLast { it is Piece.Text && it.quote }, from)
        }

        assertEquals(2L, find("&gt;good morning\nyes"))
        assertEquals(4L, find("&gt; morning birds"))
        assertEquals(5L, find("&gt;&gt;good morning"))
        assertEquals(3L, find("&gt;see https://a.b/ now"))
        assertEquals(1L, find("&gt;&gt;1\n&gt;good morning"))
        assertNull(find("&gt;never said"))
        assertNull(find("&gt;"))
        assertNull(find("&gt;typing", listOf(msg(0, text = "typing").copy(live = true))))
    }

    @Test fun quotesToTheSameMessageAreGrouped() {
        val older = listOf(msg(3, text = "blue\ngreen"), msg(2, text = "see https://a.b/ now"))
        val p = RichText.parse("&gt;blue\n&gt;green\nyes\n&gt;see https://a.b/ now\n&gt;lost\n&gt;gone\n&gt;&gt;1 &gt;&gt;2\nend")

        assertEquals(listOf(
            Quoted(3, ">blue\n>green"), Quoted(2, ">see https://a.b/ now\n>>2"), Quoted(null, ">lost"), Quoted(null, ">gone"), Quoted(1, ">>1"),
        ), RichText.quotes(p, older))

        assertTrue(RichText.hasQuotes(p))
        assertFalse(RichText.hasQuotes(RichText.parse("5 &gt; 4 https://a.b/")))
    }

    @Test fun mentionsAreSerialized() {
        val users = listOf(User(1, "bob"), User(2, "bob smith"))
        assertEquals("hi <@2>, <@1>! x@bob @bobby", RichText.serializeMentions("hi @bob smith, @bob! x@bob @bobby", users))
    }

    @Test fun liveMessagesStayLastAndBecomeFinal() {
        var l = Timeline.typing(listOf(msg(1)), msg(0, 2, "he"))
        l = Timeline.typing(l, msg(0, 2, "hello"))
        l = Timeline.add(l, listOf(msg(3, 1)))
        assertEquals(listOf("t1", "t3", "hello"), l.map { it.text })
        l = Timeline.finish(l, msg(4, 2, "hello!"))
        assertEquals(listOf(1L, 3L, 4L), l.map { it.id })
        assertFalse(l.any { it.live })
        assertEquals(3, Timeline.add(l, listOf(msg(4, 2))).size)
        assertEquals(listOf(1L, 4L), Timeline.remove(l, 3).map { it.id })
    }

    @Test fun outgoingMatchesTheWebClient() {
        val o = JSONObject(Json.outgoing("message", "hi", 3))
        assertEquals("message", o.getString("type")); assertEquals("hi", o.getString("data")); assertEquals(3, o.getInt("roomId"))
        assertTrue(JSONObject(Json.outgoing("ping", null, null)).isNull("roomId"))
    }

    @Test fun picturesFollowTheSettings() {
        val wifi = Settings()
        assertTrue(wifi.loadsAlone(big = true, metered = false)); assertFalse(wifi.loadsAlone(big = true, metered = true))
        assertTrue(wifi.loadsAlone(big = false, metered = true))
        assertTrue(Settings(FullSize.ALWAYS).loadsAlone(big = true, metered = true))
        assertFalse(Settings(FullSize.TAP).loadsAlone(big = true, metered = false))
        val saver = Settings(FullSize.ALWAYS, dataSaver = true)
        assertFalse(saver.loadsAlone(big = false, metered = true)); assertTrue(saver.loadsAlone(big = true, metered = false))
    }

    @Test fun dictatedWordsFitIntoTheText() {
        fun words(before: String, after: String) = Dictation.splice(before, "big bird", after)
        assertEquals("big bird", words("", "").text)
        assertEquals("a big bird", words("a", "").text)
        assertEquals("a big bird here", words("a ", "here").text)
        assertEquals("a big bird!", words("a ", "!").text)
        assertEquals(10, words("a", " here").selection.start)
    }

    @Test fun loginDetection() {
        assertTrue(isChatPage("https://deek.chat/"))
        assertFalse(isChatPage("https://deek.chat/guest")); assertFalse(isChatPage("https://deek.chat/captcha"))
        assertTrue(isChatScript("deek.chat", "/assets/index-abc.js")); assertFalse(isChatScript("deek.chat", "/js/jquery.js"))
    }
}
