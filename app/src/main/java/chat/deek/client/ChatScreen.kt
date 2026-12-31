package chat.deek.client

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: ChatViewModel) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var showUsers by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<Attachment?>(null) }

    // One draft per room, so switching rooms never sends text to the wrong place.
    val drafts = remember { mutableStateMapOf<Long, TextFieldValue>() }
    val picked = remember { mutableStateMapOf<Long, Map<Long, User>>() }

    val room = vm.room
    val roomId = room?.id ?: -1

    fun insert(text: String) {
        val v = drafts[roomId] ?: TextFieldValue()
        val new = v.text.replaceRange(v.selection.min, v.selection.max, text)
        drafts[roomId] = TextFieldValue(new, TextRange(v.selection.min + text.length))
    }

    fun mention(u: User) {
        picked[roomId] = picked[roomId].orEmpty() + (u.id to u)
        insert("@${u.name} ")
    }

    // Back never leaves the chat. The handlers after this one come first and close whatever is open.
    BackHandler {}

    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
    LaunchedEffect(vm.notice) { vm.notice?.let { snackbar.showSnackbar(it); vm.notice = null } }

    ModalNavigationDrawer(drawerState = drawer, drawerContent = {
        RoomDrawer(vm, onOpen = { vm.open(it); scope.launch { drawer.close() } })
    }) {
        Scaffold(
            contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.ime),
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Surface1),
                    navigationIcon = {
                        IconButton({ scope.launch { drawer.open() } }) {
                            BadgedBox({ val n = vm.rooms.sumOf { it.unread }; if (n > 0) Badge { Text("$n") } }) { Icon(Icons.Default.Menu, "Rooms") }
                        }
                    },
                    title = { Text(room?.name ?: "Cloaca", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = {
                        TextButton({ showUsers = true }) {
                            Icon(Icons.Default.People, "People online", Modifier.size(20.dp))
                            Text(" ${vm.online[roomId].orEmpty().size}")
                        }
                    },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
                ConnectionBar(vm)

                if (room == null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { Text("Open the menu to join a room", color = Muted) }
                } else key(roomId) {
                    MessageList(vm, roomId, Modifier.weight(1f), onReply = { insert(">>$it\n") }, onMention = ::mention, onOpenFile = { viewing = it })

                    if (room.dmPending) PendingDm(vm, room)
                    else Composer(
                        vm, roomId, drafts[roomId] ?: TextFieldValue(), { drafts[roomId] = it }, picked[roomId].orEmpty().values,
                        onPick = { picked[roomId] = picked[roomId].orEmpty() + (it.id to it) },
                        onEmoji = { insert(":$it: ") },
                    )
                }
            }
        }
    }

    if (showUsers) ModalBottomSheet({ showUsers = false }, containerColor = Surface1) {
        Text("Online", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)

        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            items(vm.online[roomId].orEmpty().sortedBy { it.name.lowercase() }, key = { it.id }) { u ->
                Row(
                    Modifier.fillMaxWidth().clickable { mention(u); showUsers = false }.padding(horizontal = 20.dp, vertical = 10.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) { Avatar(vm, u.name, u.color, u.profilePicture); Text(u.name, color = nameColor(u.color)) }
            }
        }
    }

    viewing?.let { FileViewer(vm, it) { viewing = null } }
}

@Composable
private fun ConnectionBar(vm: ChatViewModel) {
    if (vm.link == Link.ONLINE) return

    Row(Modifier.fillMaxWidth().background(Color(0xFF4A3510)).padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(if (vm.link == Link.STOPPED) "Disconnected by the server" else "Connecting…", style = MaterialTheme.typography.bodySmall)
        if (vm.link == Link.STOPPED) TextButton(vm::connect) { Text("Reconnect") }
    }
}

@Composable
private fun PendingDm(vm: ChatViewModel, room: Room) = Row(
    Modifier.fillMaxWidth().background(Surface1).padding(12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
) {
    Text("${room.name} wants to message you", Modifier.weight(1f))
    TextButton({ vm.declineDm(room.id) }) { Text("Decline") }
    Button({ vm.acceptDm(room.id) }) { Text("Accept") }
}

@Composable
private fun RoomDrawer(vm: ChatViewModel, onOpen: (Long) -> Unit) = ModalDrawerSheet(drawerContainerColor = Surface1) {
    var browsing by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf<Room?>(null) }

    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp)) {
        fun section(title: String, list: List<Room>) {
            if (list.isEmpty()) return
            item { Text(title, Modifier.padding(16.dp, 12.dp), color = Muted, style = MaterialTheme.typography.labelLarge) }

            items(list, key = { it.id }) { r ->
                NavigationDrawerItem(
                    label = { Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    selected = r.id == vm.currentRoom,
                    onClick = { onOpen(r.id) },
                    badge = {
                        if (r.unread > 0) Badge { Text("${r.unread}") }
                        else if (r.id == vm.currentRoom) IconButton({ leaving = r }) { Icon(Icons.Default.Close, "Leave room", Modifier.size(18.dp)) }
                    },
                )
            }
        }

        section("Rooms", vm.rooms.filterNot { it.isDm })
        section("Private messages", vm.rooms.filter { it.isDm })

        item {
            TextButton({ browsing = !browsing; if (browsing) vm.loadPublicRooms() }) {
                Icon(if (browsing) Icons.Default.ExpandLess else Icons.Default.Add, null); Text(" Find rooms")
            }
        }

        if (browsing) items(vm.publicRooms.filter { p -> vm.rooms.none { it.id == p.id } }) { r ->
            ListItem(
                headlineContent = { Text(r.name) }, trailingContent = { TextButton({ vm.join(r.id) }) { Text("Join") } },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
        }
    }

    HorizontalDivider(color = Surface2)

    Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(vm.me?.name.orEmpty(), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = nameColor(vm.me?.color.orEmpty()), fontWeight = FontWeight.Bold)
        IconButton({ settings = true }) { Icon(Icons.Default.Settings, "Settings", tint = Muted) }
        TextButton(vm::logout) { Text("Log out") }
    }

    if (settings) SettingsSheet(vm) { settings = false }

    leaving?.let { r ->
        AlertDialog(
            onDismissRequest = { leaving = null },
            title = { Text(if (r.isDm) "Close this chat?" else "Leave ${r.name}?") },
            confirmButton = { TextButton({ vm.leave(r); leaving = null }) { Text(if (r.isDm) "Close" else "Leave") } },
            dismissButton = { TextButton({ leaving = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun MessageList(
    vm: ChatViewModel, roomId: Long, modifier: Modifier,
    onReply: (Long) -> Unit, onMention: (User) -> Unit, onOpenFile: (Attachment) -> Unit,
) {
    val all = vm.messages[roomId]
    val list = remember(all, vm.blocked) { all.orEmpty().filter { it.userId !in vm.blocked }.asReversed() }
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var highlighted by remember { mutableStateOf<Long?>(null) }
    var picking by remember { mutableStateOf<List<Quoted>?>(null) }
    val atBottom by remember { derivedStateOf { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset < 200 } }
    val nearTop by remember { derivedStateOf { (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= state.layoutInfo.totalItemsCount - 6 } }
    val newest = list.firstOrNull()?.let { it.id to it.live }
    LaunchedEffect(newest) { if (atBottom || state.firstVisibleItemIndex <= 1) state.scrollToItem(0) }
    LaunchedEffect(nearTop, list.size) { if (nearTop && list.isNotEmpty()) vm.loadOlder() }

    fun jump(target: Long?) {
        val index = list.indexOfFirst { it.id == target }

        if (index >= 0) { highlighted = target; scope.launch { state.animateScrollToItem(index) } }
        else vm.notice = "That message isn't loaded. Scroll up to load older ones."
    }

    picking?.let { quotes -> QuotePicker(quotes, list, onClose = { picking = null }) { picking = null; jump(it) } }

    Box(modifier.fillMaxWidth()) {
        when {
            all == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            list.isEmpty() -> Text("No messages yet", Modifier.align(Alignment.Center), color = Muted)
        }

        LazyColumn(Modifier.fillMaxSize(), state, reverseLayout = true, contentPadding = PaddingValues(vertical = 8.dp)) {
            itemsIndexed(list, key = { i, m -> if (m.live) "live${m.userId}" else if (m.id > 0) m.id else "x${list.size - i}" }) { i, m ->
                val previous = list.getOrNull(i + 1)
                val first = previous == null || previous.userId != m.userId || m.createdAt - previous.createdAt > 5 * 60_000

                MessageRow(
                    vm, m, first, m.id == highlighted, onReply, onMention, onOpenFile, ::jump,
                    onQuote = { pieces, piece -> jump(RichText.quoted(pieces, piece, list.drop(i + 1))) },
                    onPick = { picking = RichText.quotes(it, list.drop(i + 1)) },
                )
            }

            if (vm.loadingOlder) item { Box(Modifier.fillMaxWidth().padding(12.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) } }
        }

        if (!atBottom) SmallFloatingActionButton({ scope.launch { state.scrollToItem(0) } }, Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
            Icon(Icons.Default.KeyboardArrowDown, "Newest messages")
        }
    }
}

@Composable
private fun MessageRow(
    vm: ChatViewModel, m: Message, first: Boolean, highlighted: Boolean,
    onReply: (Long) -> Unit, onMention: (User) -> Unit, onOpenFile: (Attachment) -> Unit, onJump: (Long) -> Unit,
    onQuote: (List<Piece>, Int) -> Unit, onPick: (List<Piece>) -> Unit,
) {
    val me = vm.me?.id
    val pieces = remember(m.text, m.mentions) { RichText.parse(m.text, m.mentions) }
    val quotes = remember(pieces) { RichText.hasQuotes(pieces) }
    val hasId = m.id > 0 && !m.live

    val tint = when {
        highlighted -> Color(0x406CB0FF)
        me != null && me in m.mentions -> Color(0x30FFB300)
        else -> Color.Transparent
    }

    Row(
        Modifier.fillMaxWidth().background(tint).clickable(quotes, "Show quotes") { onPick(pieces) }.padding(start = 12.dp, end = 4.dp, top = if (first) 10.dp else 2.dp, bottom = 2.dp),
        Arrangement.spacedBy(10.dp),
    ) {
        // Messages without a header show their number in the space under the picture.
        Box(Modifier.width(36.dp)) {
            if (first) Avatar(vm, m.name, m.color, m.profilePicture)
            else if (hasId) Text("${m.id}", Modifier.align(Alignment.TopEnd), color = Muted.copy(alpha = .7f), fontSize = 9.sp, lineHeight = 21.sp, softWrap = false, overflow = TextOverflow.Visible)
        }

        Column(Modifier.weight(1f)) {
            if (first) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    m.name, Modifier.weight(1f, false).clickable { onMention(User(m.userId, m.name)) },
                    color = nameColor(m.color), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )

                Text(time(m.createdAt), color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                if (hasId) Text("No.${m.id}", color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }

            if (m.text.isNotEmpty() || m.live) MessageText(vm, m, pieces, onJump, onQuote)
            m.files.forEach { FilePreview(vm, it) { onOpenFile(it) } }
        }

        if (hasId) IconButton({ onReply(m.id) }, Modifier.size(32.dp)) {
            Icon(Icons.AutoMirrored.Filled.Reply, "Reply", Modifier.size(16.dp), tint = Muted.copy(alpha = .6f))
        }
    }
}

@Composable
private fun MessageText(vm: ChatViewModel, m: Message, pieces: List<Piece>, onJump: (Long) -> Unit, onQuote: (List<Piece>, Int) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val inline = mutableMapOf<String, InlineTextContent>()

    val text = buildAnnotatedString {
        pieces.forEachIndexed { i, p ->
            when (p) {
                is Piece.Text -> if (p.quote) withLink(LinkAnnotation.Clickable("quote", TextLinkStyles(SpanStyle(Quote))) { onQuote(pieces, i) }) { append(p.text) } else append(p.text)
                is Piece.Link -> withLink(LinkAnnotation.Url(p.url, TextLinkStyles(SpanStyle(accent, textDecoration = TextDecoration.Underline)))) { append(p.url) }
                is Piece.Reply -> withLink(LinkAnnotation.Clickable("reply", TextLinkStyles(SpanStyle(accent))) { onJump(p.id) }) { append(">>${p.id}") }
                is Piece.Mention -> withStyle(SpanStyle(if (p.userId == vm.me?.id) Color(0xFFFFC14D) else accent, fontWeight = FontWeight.Bold)) { append("@${p.name}") }
                is Piece.Emoji -> {
                    appendInlineContent(p.path, ":${p.label}:")

                    inline[p.path] = InlineTextContent(Placeholder(2.em, 2.em, PlaceholderVerticalAlign.TextCenter)) {
                        EmojiImage(vm, p)
                    }
                }
            }
        }

        if (m.live) withStyle(SpanStyle(accent)) { append(" ▍") }
    }

    Text(text, Modifier.alpha(if (m.live) .65f else 1f), inlineContent = inline, fontStyle = if (m.live) FontStyle.Italic else null, fontSize = 15.sp, lineHeight = 21.sp)
}

/** Lists what a message quotes, with big rows that are easy to tap. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuotePicker(quotes: List<Quoted>, list: List<Message>, onClose: () -> Unit, onPick: (Long?) -> Unit) = ModalBottomSheet(onClose, containerColor = Surface1) {
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
        item { Text("Jump to quote", Modifier.padding(20.dp, 0.dp, 20.dp, 8.dp), style = MaterialTheme.typography.titleLarge) }

        items(quotes) { q ->
            val target = q.target?.let { id -> list.firstOrNull { it.id == id } }

            Column(Modifier.fillMaxWidth().clickable { onPick(q.target) }.padding(20.dp, 14.dp), Arrangement.spacedBy(4.dp)) {
                Text(q.text, color = Quote, maxLines = 4, overflow = TextOverflow.Ellipsis)

                if (target == null) Text("Not loaded", color = Muted, style = MaterialTheme.typography.bodySmall)
                else {
                    val said = RichText.plain(RichText.parse(target.text, target.mentions)).ifBlank { target.files.joinToString { it.name } }

                    Text(buildAnnotatedString {
                        withStyle(SpanStyle(nameColor(target.color), fontWeight = FontWeight.Bold)) { append(target.name) }
                        append("  No.${target.id}\n$said")
                    }, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Falls back to the emoji's name when it can't be shown. */
@Composable
private fun EmojiImage(vm: ChatViewModel, emoji: Piece.Emoji) {
    val download = vm.mayLoad()
    var failed by remember(emoji.path, download) { mutableStateOf(false) }

    if (failed) Text(":${emoji.label}:", color = Muted, fontSize = 9.sp, lineHeight = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    else AsyncImage(picture(vm.url(emoji.path), download), emoji.label, Modifier.fillMaxSize(), onError = { failed = true })
}

@Composable
private fun FilePreview(vm: ChatViewModel, f: Attachment, onOpen: () -> Unit) {
    if (f.kind == Attachment.Kind.IMAGE) ImagePreview(vm, f, onOpen)
    else AssistChip(
        onClick = onOpen, label = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = {
            Icon(when (f.kind) { Attachment.Kind.VIDEO -> Icons.Default.PlayArrow; Attachment.Kind.AUDIO -> Icons.Default.MusicNote; else -> Icons.Default.Description }, null)
        },
    )
}

@Composable
private fun ImagePreview(vm: ChatViewModel, f: Attachment, onOpen: () -> Unit) {
    var full by remember { mutableStateOf(!f.hasThumbnail) }
    val download = vm.mayLoad(full, f.name)
    var failed by remember(full, download) { mutableStateOf(false) }

    if (failed) AssistChip(
        onClick = { if (download) onOpen() else vm.want(f.name) },
        label = { Text(if (download) "Couldn't load picture" else "${f.extension.drop(1).uppercase()} · tap to load") },
        leadingIcon = { Icon(if (download) Icons.Default.BrokenImage else Icons.Default.Download, null) },
    ) else AsyncImage(
        picture(vm.url((if (full) "/storage/files/" else "/storage/thumbnails/") + f.name), download), "Image",
        Modifier.padding(vertical = 4.dp).heightIn(min = 48.dp, max = 260.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).background(Surface2).clickable(onClick = onOpen),
        contentScale = ContentScale.Fit,
        // A missing thumbnail falls back to the full file, which follows the stricter rule for big ones.
        onError = { if (download && !full) full = true else failed = true },
    )
}

@Composable
private fun Avatar(vm: ChatViewModel, name: String, color: String, picture: String) = Box(
    Modifier.size(36.dp).clip(CircleShape).background(nameColor(color).copy(alpha = .25f)), Alignment.Center,
) {
    Text(name.take(1).uppercase(), color = nameColor(color), fontWeight = FontWeight.Bold)
    if (picture.isNotEmpty()) AsyncImage(picture(vm.url("/storage/profilePictures/$picture"), vm.mayLoad()), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}

/** The user's chosen colour, lightened when it would be unreadable on the dark background. */
fun nameColor(css: String): Color {
    val c = try { if (css.isEmpty()) Color.White else Color(android.graphics.Color.parseColor(expand(css))) } catch (e: IllegalArgumentException) { Color.White }
    var out = c.copy(alpha = 1f)
    while (out.luminance() < .18f) out = lerp(out, Color.White, .2f)
    return out
}

private fun expand(css: String) = if (Regex("#[0-9a-fA-F]{3}").matches(css)) "#" + css.drop(1).map { "$it$it" }.joinToString("") else css

@Composable
private fun time(millis: Long): String {
    if (millis <= 0) return ""
    val context = LocalContext.current
    val clock = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    val zone = java.time.ZoneId.systemDefault()
    val day = java.time.Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    val time = clock.format(java.util.Date(millis))

    return if (day == java.time.LocalDate.now(zone)) time
    else day.format(java.time.format.DateTimeFormatter.ofPattern("MMM d")) + ", " + time
}
