package tv.mazaj.player

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import java.util.concurrent.Executors

/**
 * Puts a film or episode you stopped halfway into the TV home screen's "Continue watching" row
 * (Android TV "Watch Next"). One row per film, and one per series (its latest episode).
 */
object WatchNext {
    private val io = Executors.newSingleThreadExecutor()

    private fun idOf(m: Media) = if (m.kind == Kind.EPISODE && m.seriesId.isNotEmpty()) "series_${m.seriesId}" else m.key

    /** Call whenever a position is saved. Adds or updates the row, or removes it when the title is finished. */
    fun update(ctx: Context, m: Media, pos: Long, dur: Long, locked: Boolean = false) {
        if (locked) return
        if (m.kind != Kind.MOVIE && m.kind != Kind.EPISODE) return
        if (dur <= 0) return
        val app = ctx.applicationContext
        io.execute { runCatching { sync(app, m, pos, dur) }.onFailure { android.util.Log.w("Moky", "watch next failed", it) } }
    }

    private fun sync(ctx: Context, m: Media, pos: Long, dur: Long) {
        val id = idOf(m)
        val existing = find(ctx, id)
        val done = pos > dur * 0.95
        if (done || pos <= 30_000) {
            if (done && existing != null) ctx.contentResolver.delete(ContentUris.withAppendedId(TvContractCompat.WatchNextPrograms.CONTENT_URI, existing), null, null)
            return
        }
        val title = if (m.kind == Kind.EPISODE) m.seriesName.ifBlank { m.name } else m.name
        val sub = if (m.kind == Kind.EPISODE) "S${m.season} E${m.episode}" else m.year
        val play = Intent(ctx, PlayerActivity::class.java)
            .putExtra("media", m.toJson().toString()).putExtra("resume", true)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val b = WatchNextProgram.Builder()
            .setType(if (m.kind == Kind.EPISODE) TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE else TvContractCompat.WatchNextPrograms.TYPE_MOVIE)
            .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
            .setLastEngagementTimeUtcMillis(System.currentTimeMillis())
            .setTitle(title)
            .setDescription(sub)
            .setDurationMillis(dur.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            .setLastPlaybackPositionMillis(pos.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            .setInternalProviderId(id)
            .setIntent(play)
        (m.backdrop ?: m.image)?.takeIf { it.isNotBlank() }?.let { b.setPosterArtUri(Uri.parse(it)).setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9) }
        val values = b.build().toContentValues()
        if (existing != null) {
            ctx.contentResolver.update(ContentUris.withAppendedId(TvContractCompat.WatchNextPrograms.CONTENT_URI, existing), values, null, null)
        } else {
            val uri = ctx.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values)
            android.util.Log.i("Moky", "watch next added: $uri for $id")
        }
    }

    private fun find(ctx: Context, internalId: String): Long? {
        ctx.contentResolver.query(
            TvContractCompat.WatchNextPrograms.CONTENT_URI,
            arrayOf(TvContractCompat.WatchNextPrograms._ID, TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == internalId) return c.getLong(0)
        }
        return null
    }

    /** Clears every row this app put there (used on sign out / clear history). */
    fun clear(ctx: Context) {
        val app = ctx.applicationContext
        io.execute {
            runCatching {
                val ids = mutableListOf<Long>()
                app.contentResolver.query(TvContractCompat.WatchNextPrograms.CONTENT_URI, arrayOf(TvContractCompat.WatchNextPrograms._ID), null, null, null)
                    ?.use { c -> while (c.moveToNext()) ids += c.getLong(0) }
                ids.forEach { app.contentResolver.delete(ContentUris.withAppendedId(TvContractCompat.WatchNextPrograms.CONTENT_URI, it), null, null) }
            }
        }
    }
}
