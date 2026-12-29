package chat.deek.client

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import coil.request.CachePolicy
import coil.request.ImageRequest
import okhttp3.OkHttpClient
import java.io.File

/** Keeps recently played video and audio, so playing it again doesn't download it again. */
@OptIn(UnstableApi::class)
object PlayedMedia {
    private const val LIMIT = 300L * 1024 * 1024
    private var cache: Cache? = null

    /** Only one cache may use the folder at a time, so it is shared for as long as the app runs. */
    @Synchronized
    fun cache(context: Context): Cache = cache ?: open(context, File(context.cacheDir, "played")).also { cache = it }

    fun open(context: Context, folder: File): Cache =
        SimpleCache(folder, LeastRecentlyUsedCacheEvictor(LIMIT), StandaloneDatabaseProvider(context.applicationContext))

    fun source(http: OkHttpClient, cache: Cache): DataSource.Factory = CacheDataSource.Factory()
        .setCache(cache)
        .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(http))
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
}

/** A picture that, without [download], is only shown when it is already on the phone. */
@Composable
fun picture(url: String, download: Boolean): ImageRequest {
    val context = LocalContext.current

    return remember(context, url, download) {
        ImageRequest.Builder(context).data(url).networkCachePolicy(if (download) CachePolicy.ENABLED else CachePolicy.DISABLED).build()
    }
}
