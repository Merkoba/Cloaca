package chat.deek.client

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.network.HttpException

/** Shows a picture, video or audio file over the whole screen. Other files open in another app. */
@Composable
fun FileViewer(vm: ChatViewModel, f: Attachment, onClose: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val url = vm.url("/storage/files/" + f.name)

    if (f.kind == Attachment.Kind.OTHER) {
        LaunchedEffect(f) {
            try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            catch (e: ActivityNotFoundException) { vm.notice = "No app can open this file" }

            onClose()
        }

        return
    }

    var error by remember(f) { mutableStateOf<String?>(null) }
    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) { focus.clearFocus() }

    // The empty pointer input keeps touches from reaching the chat underneath.
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {}, Alignment.Center) {
        val message = error

        if (message != null) Column(Modifier.padding(32.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Text("Couldn't open this file", color = Color.White, style = MaterialTheme.typography.titleMedium)
            Text(message, color = Muted, textAlign = TextAlign.Center)
            Button({ error = null }) { Text("Try again") }
        } else if (f.kind == Attachment.Kind.IMAGE) Picture(vm, f, url) { error = it }
        else MediaPlayer(vm, url) { error = it }

        IconButton(onClose, Modifier.align(Alignment.TopEnd).systemBarsPadding().padding(8.dp).background(Color(0x66000000), androidx.compose.foundation.shape.CircleShape)) {
            Icon(Icons.Default.Close, "Close", tint = Color.White)
        }
    }
}

@Composable
private fun Picture(vm: ChatViewModel, f: Attachment, url: String, onError: (String) -> Unit) {
    var loading by remember { mutableStateOf(true) }
    var scale by remember { mutableFloatStateOf(1f) }
    var x by remember { mutableFloatStateOf(0f) }
    var y by remember { mutableFloatStateOf(0f) }

    val zoom = Modifier.fillMaxSize().pointerInput(Unit) {
        detectTransformGestures { _, pan, change, _ ->
            scale = (scale * change).coerceIn(1f, 8f)
            val maxX = size.width * (scale - 1) / 2
            val maxY = size.height * (scale - 1) / 2
            x = (x + pan.x).coerceIn(-maxX, maxX)
            y = (y + pan.y).coerceIn(-maxY, maxY)
        }
    }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = x; translationY = y }

    Box(zoom, Alignment.Center) {
        // The small version is already on the phone, so show it until the full one arrives.
        if (loading && f.hasThumbnail) AsyncImage(vm.url("/storage/thumbnails/" + f.name), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)

        AsyncImage(
            url, "Image", Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
            onState = {
                loading = it is AsyncImagePainter.State.Loading || it is AsyncImagePainter.State.Empty
                if (it is AsyncImagePainter.State.Error) onError(describe(it.result.throwable))
            },
        )
    }

    if (loading) CircularProgressIndicator()
}

/** Plays through the app's own HTTP client, so the server sees the logged-in session. */
@OptIn(UnstableApi::class)
@Composable
private fun MediaPlayer(vm: ChatViewModel, url: String, onError: (String) -> Unit) {
    val context = LocalContext.current

    val player = remember {
        ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(vm.http)).setLoadErrorHandlingPolicy(FailFast))
            .build()
    }

    DisposableEffect(player) {
        player.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) = onError(describe(e))
        })

        player.setMediaItem(MediaItem.fromUri(url))
        player.playWhenReady = true
        player.prepare()
        onDispose { player.release() }
    }

    LifecycleStartEffect(player) { onStopOrDispose { player.pause() } }

    AndroidView(
        { c -> (LayoutInflater.from(c).inflate(R.layout.player, null) as PlayerView).also { it.player = player } },
        Modifier.fillMaxSize().systemBarsPadding(), onRelease = { it.player = null },
    )
}

/** Retries a shaky connection as usual, but not when the server has clearly refused the file. */
@OptIn(UnstableApi::class)
private object FailFast : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val status = (info.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0
        return if (status in 400..499) C.TIME_UNSET else super.getRetryDelayMsFor(info)
    }
}

/** Says what went wrong in enough detail to act on. */
@OptIn(UnstableApi::class)
internal fun describe(e: Throwable): String {
    val causes = generateSequence(e) { it.cause }.take(8).toList()

    val status = causes.firstNotNullOfOrNull {
        (it as? HttpException)?.response?.code ?: (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode
    }

    return when {
        status == 404 -> "It's no longer on the server (404)"
        status != null -> "The server answered with error $status"
        e is PlaybackException -> "${e.errorCodeName}\n${causes.last().message.orEmpty()}".trim()
        else -> causes.last().message ?: e.javaClass.simpleName
    }
}
