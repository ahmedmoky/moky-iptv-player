package tv.mazaj.player

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** The subscription usually allows one stream at a time: previews and thumbnails take turns. */
object Conn {
    val lock = Mutex()
}

/**
 * Real thumbnails for episodes whose server gives them all the same picture: one frame from
 * about a third into the episode, saved atomically and capped on disk.
 */
object Thumbs {
    private const val MAX_BYTES = 150L * 1024 * 1024
    private val cleaned = AtomicBoolean(false)
    private val safeName = Regex("[^A-Za-z0-9_-]")

    private fun dir(ctx: Context): File {
        if (cleaned.compareAndSet(false, true)) {
            val old = File(ctx.cacheDir, "thumbs")
            if (old.exists()) Thread { runCatching { old.deleteRecursively() } }.apply { isDaemon = true; start() }
        }
        return File(ctx.cacheDir, "thumbs2")
    }

    private fun file(ctx: Context, m: Media): File =
        File(dir(ctx), "${safeName.replace(m.id, "_")}.jpg")

    fun cached(ctx: Context, m: Media): String? = file(ctx, m).takeIf { it.length() > 0 }?.let { "file://${it.path}" }

    /** Keeps a frame the preview already decoded: no extra connection to the server. */
    suspend fun save(ctx: Context, m: Media, bmp: Bitmap): String? = withContext(Dispatchers.IO) {
        runCatching {
            val f = file(ctx, m)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".part")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) tmp.delete() }
            trim(f.parentFile)
            "file://${f.path}"
        }.getOrNull()
    }

    private fun trim(d: File?) {
        val files = d?.listFiles { f -> f.isFile && f.name.endsWith(".jpg") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_BYTES) return
        files.sortedBy { it.lastModified() }.forEach { f ->
            if (total <= MAX_BYTES * 3 / 4) return
            total -= f.length()
            f.delete()
        }
    }
}
