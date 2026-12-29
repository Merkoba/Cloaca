package chat.deek.client

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Photos taken from the message box. The phone's camera app takes them, so no camera permission is needed. */
object Camera {
    private const val LONGEST_SIDE = 2048
    private const val DAY = 86_400_000L

    fun newFile(context: Context): File {
        val folder = File(context.cacheDir, "camera").apply { mkdirs() }
        val now = System.currentTimeMillis()
        folder.listFiles()?.forEach { if (it.lastModified() < now - DAY) it.delete() }
        return File(folder, "photo-$now.jpg")
    }

    fun uri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /** Makes the photo a sensible size and writes it again without its hidden details, such as the location. */
    suspend fun prepare(file: File) = withContext(Dispatchers.IO) {
        val turn = when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(maxOf(bounds.outWidth, bounds.outHeight)) }
        val raw = BitmapFactory.decodeFile(file.path, options) ?: throw IOException("The photo can't be read")
        val scale = (LONGEST_SIDE.toFloat() / maxOf(raw.width, raw.height)).coerceAtMost(1f)
        val change = Matrix().apply { postScale(scale, scale); postRotate(turn) }
        val final = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, change, true)
        val clean = File(file.path + ".tmp")
        clean.outputStream().use { final.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        if (!clean.renameTo(file)) throw IOException("The photo can't be saved")
    }

    /** Reads huge photos at a half, a quarter... of their size, but never below the size we want. */
    private fun sampleSize(longest: Int): Int {
        var n = 1
        while (longest / (n * 2) >= LONGEST_SIDE) n *= 2
        return n
    }
}
