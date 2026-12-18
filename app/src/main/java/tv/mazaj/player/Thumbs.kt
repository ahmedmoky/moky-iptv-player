package tv.mazaj.player

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Real thumbnails for episodes whose server gives them all the same picture: one frame from
 * about a fifth into the episode, made once (one at a time) and kept on disk.
 */
/** The subscription usually allows one stream at a time: previews and thumbnails take turns. */
object Conn {
    val lock = Mutex()
}

object Thumbs {
    private val failed = HashSet<String>()

    // "thumbs2": frames from a third of the way in. The old folder held frames from the opening titles (alike for every
    // episode) and is removed once.
    @Volatile private var cleaned = false
    private fun file(ctx: Context, m: Media): File {
        if (!cleaned) { cleaned = true; runCatching { File(ctx.cacheDir, "thumbs").deleteRecursively() } }
        return File(ctx.cacheDir, "thumbs2/${m.id}.jpg")
    }

    fun cached(ctx: Context, m: Media): String? = file(ctx, m).takeIf { it.length() > 0 }?.let { "file://${it.path}" }

    /** Keeps a frame the preview already decoded: no extra connection to the server. */
    suspend fun save(ctx: Context, m: Media, bmp: Bitmap): String? = withContext(Dispatchers.IO) {
        runCatching {
            val f = file(ctx, m)
            f.parentFile?.mkdirs()
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            "file://${f.path}"
        }.getOrNull()
    }

    suspend fun make(ctx: Context, m: Media, url: String): String? {
        cached(ctx, m)?.let { return it }
        if (m.key in failed) return null
        return run {
            cached(ctx, m) ?: withContext(Dispatchers.IO) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(url, mapOf("User-Agent" to UA))
                    // The server streams the file from the start, so an early frame is far quicker than one
                    // minutes in: ~50 s (past most intros), or a tenth of a short video.
                    val t0 = System.currentTimeMillis()
                    val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    val atUs = if (durMs in 1..500_000) durMs * 100 else 50_000_000L
                    val bmp: Bitmap? = if (Build.VERSION.SDK_INT >= 27) {
                        r.getScaledFrameAtTime(atUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC, 480, 270)
                    } else {
                        r.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC)
                    }
                    android.util.Log.i("Moky", "thumb in ${System.currentTimeMillis() - t0} ms")
                    if (bmp == null) { failed += m.key; return@withContext null }
                    val f = file(ctx, m)
                    f.parentFile?.mkdirs()
                    f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                    "file://${f.path}"
                } catch (e: Exception) {
                    failed += m.key
                    android.util.Log.w("Moky", "thumb failed: ${e.javaClass.simpleName}")
                    null
                } finally {
                    runCatching { r.release() }
                }
            }
        }
    }
}
