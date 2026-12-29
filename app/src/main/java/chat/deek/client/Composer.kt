package chat.deek.client

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

private const val MAX_FILES = 10
private const val MAX_TEXT = 5000

@Composable
fun Composer(
    vm: ChatViewModel, roomId: Long, value: TextFieldValue, onChange: (TextFieldValue) -> Unit, picked: Collection<User>,
    onPick: (User) -> Unit, onEmoji: (String) -> Unit, attached: List<Uri> = emptyList(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var files by rememberSaveable { mutableStateOf(attached) }
    var photo by rememberSaveable { mutableStateOf<String?>(null) }
    var showEmoji by remember { mutableStateOf(false) }
    val write by rememberUpdatedState(onChange)
    val current by rememberUpdatedState(value)

    fun attach(new: List<Uri>) {
        if (new.isEmpty()) return
        if ((files + new).distinct().size > MAX_FILES) vm.notice = "You can send up to $MAX_FILES files at a time"
        files = (files + new).distinct().take(MAX_FILES)
        focus.requestFocus()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { attach(it) }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = photo?.let(::File)

        if (taken && file != null) scope.launch {
            try {
                Camera.prepare(file)
                attach(listOf(Camera.uri(context, file)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.notice = e.message ?: "The photo can't be read"
            }
        }
    }

    val dictation = remember { Dictation(context, { if (it.text.length <= MAX_TEXT) write(it) }, { vm.notice = it }) }

    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) dictation.start(current) else vm.notice = "Dictation needs permission to use the microphone"
    }

    // Never keep listening after leaving the room or the app.
    LifecycleStartEffect(dictation) { onStopOrDispose { dictation.cancel() } }

    BackHandler(showEmoji) { showEmoji = false }
    LaunchedEffect(value.text) { dictation.check(value.text) }

    fun send() {
        dictation.cancel()

        if (files.isNotEmpty()) vm.sendFiles(RichText.serializeMentions(value.text, picked), files) { files = emptyList(); write(TextFieldValue()) }
        else if (vm.send(value.text, picked)) onChange(TextFieldValue())
    }

    Column(Modifier.fillMaxWidth().background(Surface1)) {
        MentionSuggestions(vm, roomId, value, onChange, onPick)
        if (files.isNotEmpty()) Previews(files, !vm.uploading) { files = files - it }
        if (vm.uploading) LinearProgressIndicator(Modifier.fillMaxWidth())

        TextField(
            value,
            {
                // Typing takes over from dictation; just moving the cursor doesn't.
                if (it.text != value.text) dictation.cancel()

                if (it.text.length <= MAX_TEXT) onChange(it)
            },
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp).focusRequester(focus),
            placeholder = { Text(if (dictation.listening) "Listening…" else if (files.isNotEmpty()) "Add a caption" else "Message") },
            maxLines = 6, shape = RoundedCornerShape(22.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                focusedContainerColor = Surface2, unfocusedContainerColor = Surface2,
            ),
        )

        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ picker.launch("*/*") }, enabled = !vm.uploading) { Icon(Icons.Default.AttachFile, "Attach files", tint = Muted) }

            IconButton({
                val file = Camera.newFile(context)
                photo = file.path

                try { camera.launch(Camera.uri(context, file)) }
                catch (e: ActivityNotFoundException) { vm.notice = "This phone has no camera app" }
            }, enabled = !vm.uploading) { Icon(Icons.Default.PhotoCamera, "Take a photo", tint = Muted) }

            IconButton({ showEmoji = !showEmoji }) { Icon(Icons.Default.EmojiEmotions, "Emojis", tint = Muted) }

            MicrophoneButton(dictation) {
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) dictation.start(value)
                else microphone.launch(Manifest.permission.RECORD_AUDIO)
            }

            Spacer(Modifier.weight(1f))
            FilledIconButton(::send, enabled = !vm.uploading && (value.text.isNotBlank() || files.isNotEmpty())) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }

        if (showEmoji) LazyVerticalGrid(GridCells.Adaptive(48.dp), Modifier.height(220.dp), contentPadding = PaddingValues(8.dp)) {
            items(vm.emojis) { (name, path) ->
                AsyncImage(vm.url(path), name, Modifier.size(48.dp).clickable { dictation.cancel(); onEmoji(name) }.padding(6.dp))
            }
        }
    }
}

/** Turns red and glows with the user's voice while listening. */
@Composable
private fun MicrophoneButton(dictation: Dictation, onStart: () -> Unit) {
    val red = Color(0xFFE5484D)

    if (dictation.listening) IconButton(dictation::stop, Modifier.background(red.copy(alpha = .25f + dictation.level * .5f), CircleShape)) {
        Icon(Icons.Default.Stop, "Stop dictating", tint = Color.White)
    } else IconButton(onStart) { Icon(Icons.Default.Mic, "Dictate", tint = Muted) }
}

@Composable
private fun Previews(files: List<Uri>, canRemove: Boolean, onRemove: (Uri) -> Unit) = LazyRow(
    contentPadding = PaddingValues(12.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    items(files) { uri ->
        Box(Modifier.size(if (files.size == 1) 160.dp else 110.dp).clip(RoundedCornerShape(12.dp)).background(Surface2), Alignment.Center) {
            Icon(Icons.Default.Description, null, tint = Muted)
            AsyncImage(uri, "Attached file", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)

            IconButton({ onRemove(uri) }, Modifier.align(Alignment.TopEnd), enabled = canRemove) {
                Icon(Icons.Default.Close, "Remove", Modifier.background(Color(0xAA000000), CircleShape).padding(6.dp).size(16.dp), tint = Color.White)
            }
        }
    }
}

@Composable
private fun MentionSuggestions(vm: ChatViewModel, roomId: Long, value: TextFieldValue, onChange: (TextFieldValue) -> Unit, onPick: (User) -> Unit) {
    // The word being typed right before the cursor, if it starts with "@".
    val query = Regex("""(?<!\S)@(\S*)$""").find(value.text.take(value.selection.min)) ?: return

    val matches = vm.online[roomId].orEmpty()
        .filter { it.name.contains(query.groupValues[1], ignoreCase = true) && it.id != vm.me?.id }.take(8)

    if (matches.isNotEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(matches, key = { it.id }) { u ->
            SuggestionChip({
                onPick(u)
                val start = query.range.first
                val new = value.text.replaceRange(start, value.selection.min, "@${u.name} ")
                onChange(TextFieldValue(new, TextRange(start + u.name.length + 2)))
            }, { Text(u.name, color = nameColor(u.color)) })
        }
    }
}
