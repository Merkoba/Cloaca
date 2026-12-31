package chat.deek.client

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import okhttp3.CookieJar
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Runs the real screens and networking against a fake server that speaks the web client's protocol. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h820dp-xhdpi")
class ScreenTest {
    @get:Rule val compose = createComposeRule()
    private val server = MockWebServer()
    private val received = CopyOnWriteArrayList<JSONObject>()
    private val paths = CopyOnWriteArrayList<String>()
    private val uploads = CopyOnWriteArrayList<String>()
    private var caption by androidx.compose.runtime.mutableStateOf(androidx.compose.ui.text.input.TextFieldValue())
    @Volatile private var socket: WebSocket? = null
    @Volatile private var loggedIn = true
    private var vm: ChatViewModel? = null
    private lateinit var back: androidx.activity.OnBackPressedDispatcherOwner

    @Before fun setUp() {
        val now = System.currentTimeMillis() / 1000

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!; paths += "${request.method} $path"
                if (!loggedIn) return MockResponse().setResponseCode(401).setBody("Unauthorized")

                val body = when {
                    path == "/ws" -> return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) { socket = webSocket }
                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val o = JSONObject(text); received += o

                            if (o.getString("type") == "message") webSocket.send(
                                """{"type":"message","roomId":${o.getLong("roomId")},"userId":7,"data":{"id":900,"userId":7,"name":"me","text":${JSONObject.quote(o.getString("data"))},"files":null,"mentions":null}}""")
                        }
                    })
                    path.startsWith("/message/send/") -> { uploads += request.body.readUtf8(); "{}" }
                    path == "/storage/files/clip.mp4" -> "x".repeat(5000)
                    path == "/user" -> """{"id":7,"name":"me","color":"#8bd5ff","role":2}"""
                    path == "/rooms/fetch/subscribed" -> """[{"room":{"id":1,"name":"main","isRealtime":true}},{"room":{"id":2,"name":"music"}}]"""
                    path == "/user/blocked" -> """{"66":{"id":66,"name":"troll"}}"""
                    path == "/fetch/emojis" -> """{"emojis":{"birb":"birb.png"}}"""
                    path == "/message/fetch/1" -> """[
                        {"userId":5,"name":"toucan","color":"#ffb347","createdAt":${now - 600},"messages":[{"id":101,"text":"good morning birds","files":[]},{"id":102,"text":"&gt;waking up before noon\nwho does that https://deek.chat/","files":[]}]},
                        {"userId":66,"name":"troll","color":"#fff","createdAt":${now - 550},"messages":[{"id":103,"text":"BLOCKED TEXT","files":[]}]},
                        {"userId":8,"name":"shoebill","color":"#000040","createdAt":${now - 500},"messages":[{"id":104,"text":"&gt;&gt;101 morning &lt;@7&gt;","files":null,"mentions":[{"userId":7,"name":"me"}]}]}]"""
                    path.startsWith("/message/fetch/") -> "[]"
                    path.startsWith("/message/fetchPrevious/1/101") -> """[{"userId":5,"name":"toucan","color":"#ffb347","createdAt":${now - 9000},"messages":[{"id":90,"text":"an older message","files":[]}]}]"""
                    path.startsWith("/message/fetchPrevious") -> "null"
                    path.startsWith("/message/fetchMessagesAfterId/1/") -> """[{"userId":5,"name":"toucan","color":"#ffb347","createdAt":$now,"messages":[{"id":950,"text":"sent while away","files":[]}]}]"""
                    path.startsWith("/message/fetchMessagesAfterId/") -> "[]"
                    path.startsWith("/users/") -> """[{"id":5,"name":"toucan","color":"#ffb347"},{"id":8,"name":"shoebill","color":"#000040"},{"id":7,"name":"me","color":"#8bd5ff"}]"""
                    else -> return MockResponse().setResponseCode(404)
                }

                return MockResponse().setBody(body)
            }
        }

        server.start()
    }

    @After fun tearDown() { vm?.onHidden(); socket?.close(1000, null); server.shutdown() }

    private fun launch(): ChatViewModel {
        val vm = ChatViewModel(ApplicationProvider.getApplicationContext(), DeekApi(server.url("/").toString(), CookieJar.NO_COOKIES, "test"))

        compose.setContent {
            back = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!
            CloacaTheme { if (vm.screen == Screen.CHAT) ChatScreen(vm) }
        }

        this.vm = vm
        vm.metered = false
        vm.onVisible()
        return vm
    }

    private fun waitFor(condition: () -> Boolean) = compose.waitUntil(15_000) { shadowOf(Looper.getMainLooper()).idle(); condition() }
    private fun waitText(text: String) = waitFor { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun push(json: String) { socket!!.send(json) }

    private fun shot(name: String, last: Boolean = false) {
        val file = File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }
        val view = (compose.onAllNodes(isRoot()).let { if (last) it.onLast() else it.onFirst() }.fetchSemanticsNode().root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { view.draw(android.graphics.Canvas(bitmap)) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun chatRoundTrip() {
        val vm = launch()
        waitText("good morning birds"); waitText("an older message")
        compose.onNodeWithText("BLOCKED TEXT").assertDoesNotExist()
        waitFor { received.any { it.getString("type") == "userLoaded" } }
        assertEquals("joined", received.first().getString("type"))

        // Someone types live, then finishes.
        push("""{"type":"messageStart","roomId":1,"userId":5,"data":{"userId":5,"name":"toucan","text":"I am typ"}}""")
        waitText("I am typ")
        push("""{"type":"messageChange","roomId":1,"userId":5,"data":{"userId":5,"text":"I am typing this"}}""")
        waitText("I am typing this")
        shot("chat")
        push("""{"type":"messageEnd","roomId":1,"userId":5,"data":{"id":105,"userId":5,"name":"toucan","text":"I am done","files":null,"mentions":null}}""")
        waitText("I am done")
        compose.onNodeWithText("I am typing this", substring = true).assertDoesNotExist()

        // Unread count for the other room, then send with a mention picked from suggestions.
        push("""{"type":"message","roomId":2,"userId":5,"data":{"id":200,"userId":5,"name":"toucan","text":"song"}}""")
        waitFor { vm.rooms.first { it.id == 2L }.unread == 1 }
        compose.onNode(hasSetTextAction()).performTextInput("hi @shoe")
        compose.waitUntilAtLeastOneExists(hasText("shoebill") and hasClickAction() and hasAnyAncestor(hasScrollAction()), 5_000)
        compose.onAllNodes(hasText("shoebill") and hasClickAction()).onLast().performClick()
        compose.onNodeWithContentDescription("Send").performClick()
        waitFor { received.any { it.getString("type") == "message" } }
        assertEquals("hi <@8>", received.first { it.getString("type") == "message" }.getString("data"))
        waitFor { vm.messages[1L]!!.any { it.id == 900L } }

        compose.onNodeWithContentDescription("Rooms").performClick()
        waitText("Find rooms"); compose.waitForIdle(); shot("rooms")
    }

    @Test fun tappingAQuoteScrollsToItsMessage() {
        val vm = launch()
        waitText("good morning birds")

        fun say(id: Int, text: String) =
            push("""{"type":"message","roomId":1,"userId":5,"data":{"id":$id,"userId":5,"name":"toucan","text":"$text"}}""")

        for (i in 300..339) say(i, "filler $i")
        say(340, "&gt;good morning birds")
        say(341, "&gt;nobody said this")
        waitFor { vm.messages[1L]!!.any { it.id == 341L } }

        // A burst of messages can leave the list scrolled up.
        fun toBottom() {
            compose.waitForIdle()
            val button = compose.onAllNodesWithContentDescription("Newest messages")
            if (button.fetchSemanticsNodes().isNotEmpty()) button.onFirst().performClick()
            waitText("nobody said this")
        }

        fun tap(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).performTouchInput { click(centerLeft + androidx.compose.ui.geometry.Offset(20f, 0f)) }
        toBottom()
        compose.onNodeWithText("good morning birds").assertDoesNotExist()
        tap(">good morning birds")
        waitFor { compose.onAllNodesWithText("good morning birds").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        compose.onNodeWithText("good morning birds").assertIsDisplayed()
        assertNull(vm.notice)
        shot("quote-jump")
        toBottom()
        tap(">nobody said this")
        waitFor { vm.notice != null }
    }

    @Test fun tappingAMessageListsItsQuotes() {
        val vm = launch()
        waitText("good morning birds")
        waitText("No.101"); waitText("102")
        push("""{"type":"message","roomId":1,"userId":8,"data":{"id":340,"userId":8,"name":"shoebill","text":"&gt;good morning birds\nhello\n&gt;who does that\nme"}}""")
        waitText("No.340"); compose.waitForIdle()

        // The right end of the message is far from the quoted words.
        fun tap(text: String) = compose.onNodeWithText(text, substring = true).performTouchInput { click(centerRight - androidx.compose.ui.geometry.Offset(150f, 0f)) }
        tap("an older message")
        compose.onNodeWithText("Jump to quote").assertDoesNotExist()
        tap("No.340")
        waitText("Jump to quote"); compose.waitForIdle(); shot("quotes", last = true)
        compose.onNode(hasText(">who does that") and hasClickAction()).performClick()
        waitFor { compose.onAllNodesWithText("Jump to quote").fetchSemanticsNodes().isEmpty() }
        assertNull(vm.notice)
        shot("ids")
    }

    @Test fun reconnectFetchesMissedMessages() {
        val vm = launch()
        waitText("good morning birds")
        compose.runOnIdle { vm.onHidden() }
        compose.runOnIdle { assertEquals(Link.OFFLINE, vm.link); vm.onVisible() }
        waitText("sent while away")
        assertEquals(1, paths.count { it == "GET /message/fetch/1" })
    }

    @Test fun expiredSessionShowsLogin() {
        loggedIn = false
        val vm = launch()
        waitFor { vm.screen == Screen.LOGIN }
    }

    @Test fun filesAreUploaded() {
        val vm = launch()
        waitText("good morning birds")
        val file = File.createTempFile("bird", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        compose.runOnIdle { vm.sendFiles("look", listOf(android.net.Uri.fromFile(file))) {} }
        waitFor { paths.any { it == "POST /message/send/1" } }
    }

    @Test fun loginPageFillsTheScreen() {
        compose.setContent { CloacaTheme { LoginPage("test") {} } }
        compose.waitForIdle()

        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }

        val web = find((compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view)!!
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, web.layoutParams.height)

        // Robolectric's fake WebView never measures itself, so check the space it is given.
        assertTrue((web.parent as android.view.View).height > 1000)

        assertEquals("https://deek.chat/login", shadowOf(web).lastLoadedUrl)
    }

    @Test fun refusedSessionAfterLoginShowsAnError() {
        loggedIn = false
        val vm = launch()
        waitFor { vm.screen == Screen.LOGIN }
        compose.runOnIdle { vm.loggedIn() }
        waitFor { vm.loadError != null }
        assertEquals(Screen.LOADING, vm.screen)
    }

    /** Opens a file sent by someone and returns once the viewer has asked the server for it. */
    private fun openFile(name: String) {
        launch()
        waitText("good morning birds")
        val extension = "." + name.substringAfterLast('.')
        push("""{"type":"files","roomId":1,"userId":5,"data":{"id":300,"userId":5,"name":"toucan","text":"","files":[{"name":"$name","extension":"$extension"}]}}""")
        val node = if (extension == ".jpg") hasContentDescription("Image") else hasText(name)
        waitFor { compose.onAllNodes(node).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(node).performClick()
        waitFor { paths.any { it == "GET /storage/files/$name" } }
    }

    @Test fun missingVideoSaysWhy() {
        openFile("gone.mp4")
        waitText("no longer on the server"); compose.waitForIdle(); shot("viewer-error")
        compose.onNodeWithText("Try again").performClick()
        waitFor { paths.count { it == "GET /storage/files/gone.mp4" } >= 2 }
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Couldn't open this file").assertDoesNotExist()
    }

    @Test fun missingPictureSaysWhy() {
        openFile("gone.jpg")
        waitText("no longer on the server")
    }

    private fun receiveFile(name: String) =
        push("""{"type":"files","roomId":1,"userId":5,"data":{"id":300,"userId":5,"name":"toucan","text":"","files":[{"name":"$name","extension":".${name.substringAfterLast('.')}"}]}}""")

    private fun asked(path: String) = paths.count { it == "GET $path" }

    @Test fun gifsWaitForATapOnMobileData() {
        val vm = launch()
        waitText("good morning birds")
        compose.runOnIdle { vm.metered = true }
        receiveFile("party.gif")
        waitText("GIF · tap to load"); shot("tap-to-load")
        assertEquals(0, asked("/storage/files/party.gif"))
        compose.onNodeWithText("GIF · tap to load").performClick()
        waitFor { asked("/storage/files/party.gif") == 1 }
    }

    @Test fun gifsLoadAloneOnWifi() {
        launch()
        waitText("good morning birds")
        receiveFile("party.gif")
        waitFor { asked("/storage/files/party.gif") == 1 }
    }

    @Test fun dataSaverHoldsBackThumbnails() {
        val vm = launch()
        waitText("good morning birds")
        compose.onNodeWithContentDescription("Rooms").performClick()
        compose.onNodeWithContentDescription("Settings").performClick()
        waitText("Data saver")
        compose.onNodeWithText("Data saver").performClick()
        waitFor { vm.settings.dataSaver }
        compose.runOnIdle { vm.metered = true }
        compose.waitForIdle(); shot("settings", last = true)
        receiveFile("pic.jpg")
        waitText("JPG · tap to load")
        assertEquals(0, asked("/storage/thumbnails/pic.jpg"))
        assertTrue(Settings.load(ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("deek", 0)).dataSaver)
    }

    @Test fun playedMediaIsNotDownloadedTwice() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val cache = PlayedMedia.open(context, File(context.cacheDir, "test-played"))
        val source = PlayedMedia.source(okhttp3.OkHttpClient(), cache)

        fun play(): Int {
            val s = source.createDataSource()
            s.open(androidx.media3.datasource.DataSpec(android.net.Uri.parse(server.url("/storage/files/clip.mp4").toString())))
            return try { androidx.media3.datasource.DataSourceUtil.readToEnd(s).size } finally { s.close() }
        }

        assertEquals(5000, play()); assertEquals(5000, play())
        assertEquals(1, asked("/storage/files/clip.mp4"))
        cache.release()
    }

    private fun heard(words: String) = android.os.Bundle().apply {
        putStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(words))
    }

    @Test fun dictationWritesButNeverSends() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val service = android.content.ComponentName("speech", "Service")
        shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        shadowOf(app.packageManager).addServiceIfNotPresent(service)
        shadowOf(app.packageManager).addIntentFilterForService(service, android.content.IntentFilter("android.speech.RecognitionService"))
        android.provider.Settings.Secure.putString(app.contentResolver, "voice_recognition_service", service.flattenToString())
        launch()
        waitText("good morning birds")
        compose.onNode(hasSetTextAction()).performTextInput("so")
        compose.onNodeWithContentDescription("Dictate").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Stop dictating").fetchSemanticsNodes().isNotEmpty() }
        shadowOf(Looper.getMainLooper()).idle()
        val speech = shadowOf(org.robolectric.shadows.ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        speech.triggerOnPartialResults(heard("hello big"))
        waitText("so hello big")
        shot("dictation")
        speech.triggerOnResults(heard("hello big birds"))
        speech.triggerOnPartialResults(heard("how are you"))
        waitText("so hello big birds how are you")
        compose.onNodeWithContentDescription("Stop dictating").performClick()
        speech.triggerOnResults(heard("how are you today"))
        waitText("so hello big birds how are you today")

        // A reply added while dictating stays, and dictation stops.
        compose.onNodeWithContentDescription("Dictate").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithContentDescription("Reply").onFirst().performClick()
        waitFor { compose.onAllNodesWithContentDescription("Dictate").fetchSemanticsNodes().isNotEmpty() }
        waitText(">>")
        compose.onNode(hasSetTextAction()).performTextReplacement("so hello big birds how are you today")

        assertFalse(received.any { it.getString("type").startsWith("message") })
        compose.onNodeWithContentDescription("Send").performClick()
        waitFor { received.any { it.getString("type") == "message" && it.getString("data") == "so hello big birds how are you today" } }
    }

    @Test fun cameraPhotosAreShrunkTurnedAndLoseTheirLocation() {
        val file = Camera.newFile(ApplicationProvider.getApplicationContext())
        file.outputStream().use { Bitmap.createBitmap(5000, 3000, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }

        android.media.ExifInterface(file.path).apply {
            setAttribute("Orientation", "6")
            setAttribute("GPSLatitude", "9/1,55/1,0/1")
            setAttribute("GPSLatitudeRef", "N")
            saveAttributes()
        }

        assertNotNull(android.media.ExifInterface(file.path).getAttribute("GPSLatitude"))
        kotlinx.coroutines.runBlocking { Camera.prepare(file) }
        val size = android.graphics.BitmapFactory.decodeFile(file.path)
        assertEquals(2048, size.height)
        assertTrue(size.width in 1228..1229)
        assertNull(android.media.ExifInterface(file.path).getAttribute("GPSLatitude"))
    }

    @Test fun photosCanGetACaption() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val file = Camera.newFile(app).apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val vm = ChatViewModel(app, DeekApi(server.url("/").toString(), CookieJar.NO_COOKIES, "test"))
        this.vm = vm
        compose.setContent { CloacaTheme { if (vm.screen == Screen.CHAT) Composer(vm, 1, caption, { caption = it }, emptyList(), {}, {}, listOf(Camera.uri(app, file))) } }
        vm.onVisible()
        waitText("Add a caption")
        shot("caption")
        compose.onNode(hasSetTextAction()).performTextInput("my bird")
        compose.onNodeWithContentDescription("Send").performClick()
        waitFor { uploads.isNotEmpty() }
        assertTrue(uploads.single().contains("my bird")); assertTrue(uploads.single().contains(file.name))
    }

    @Test fun backClosesThingsButNeverLeavesTheChat() {
        val vm = launch()
        waitText("good morning birds")
        fun pressBack() = compose.runOnIdle { back.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithContentDescription("Emojis").performClick()
        compose.onNodeWithContentDescription("birb").assertExists()
        pressBack()
        compose.onNodeWithContentDescription("birb").assertDoesNotExist()
        compose.onNodeWithContentDescription("Rooms").performClick()
        waitFor { compose.onNodeWithText("Find rooms", substring = true).isDisplayed() }
        pressBack()
        waitFor { compose.onNodeWithText("Find rooms", substring = true).isNotDisplayed() }
        repeat(3) { pressBack() }
        compose.onNodeWithText("good morning birds").assertIsDisplayed()
        assertFalse((back as android.app.Activity).isFinishing)
        assertEquals(Link.ONLINE, vm.link)
    }
}
