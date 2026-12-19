package tv.mazaj.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The films on the TV's storage: each film is a folder of 16 MB pieces plus a list of the byte ranges already
 * downloaded, so a film opened again goes on from what is there. The whole store is kept under [cap]: other films go
 * first (oldest first), then the parts of the film playing that are well behind the picture.
 */
object FilmStore {
    const val PIECE = 16L * 1024 * 1024
    private const val GB = 1024L * 1024 * 1024
    @Volatile private var capBytes = -1L

    fun dir(ctx: Context) = File(ctx.cacheDir, "films").apply { mkdirs() }

    /** 8 GB, or a third of the free space if that is less; 0 when the TV has too little room (films then stream). */
    fun cap(ctx: Context): Long {
        if (capBytes >= 0) return capBytes
        val d = dir(ctx)
        // The old store (3.10) is no longer used.
        File(ctx.cacheDir, "media").takeIf { it.exists() }?.deleteRecursively()
        val c = minOf(8 * GB, (d.usableSpace + size(ctx)) / 3)
        capBytes = if (c < 500L * 1024 * 1024) 0 else c
        return capBytes
    }

    /** The film's name on disk: from the path only, so the same film on another host of the subscription is the same file. */
    fun id(url: String): String {
        val key = runCatching { java.net.URI(url).rawPath }.getOrNull()?.takeIf { it.length > 1 } ?: url
        return sha(key)
    }

    private fun sha(s: String) =
        java.security.MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

    /** Films stored before 3.11.5 were named by the whole address: give such a film its new name, once. */
    fun adoptOld(ctx: Context, url: String) {
        val d = dir(ctx)
        val new = id(url)
        val old = sha(url)
        val oldMeta = File(d, "$old.ranges")
        if (old == new || !oldMeta.exists()) return
        // Keep whichever copy holds more of the film (another host may already have started a new one).
        val newMeta = File(d, "$new.ranges")
        if (newMeta.exists() && Film.storedIn(newMeta) >= Film.storedIn(oldMeta)) { delete(ctx, old); return }
        delete(ctx, new)
        if (File(d, old).renameTo(File(d, new))) oldMeta.renameTo(newMeta)
    }

    /** Bytes downloaded, all films together. */
    fun size(ctx: Context): Long = dir(ctx).listFiles { f -> f.name.endsWith(".ranges") }.orEmpty().sumOf { Film.storedIn(it) }

    fun clear(ctx: Context) { dir(ctx).listFiles()?.forEach { it.deleteRecursively() } }

    fun delete(ctx: Context, id: String) {
        File(dir(ctx), "$id.ranges").delete()
        File(dir(ctx), id).deleteRecursively()
    }

    /** Other films, oldest first, until everything fits under the cap. */
    fun trim(ctx: Context, keep: String, cap: Long) {
        val metas = dir(ctx).listFiles { f -> f.name.endsWith(".ranges") }.orEmpty().sortedBy { it.lastModified() }
        var total = metas.sumOf { Film.storedIn(it) }
        for (m in metas) {
            if (total <= cap) break
            val id = m.name.removeSuffix(".ranges")
            if (id == keep) continue
            total -= Film.storedIn(m)
            delete(ctx, id)
        }
    }
}

/** One film on the disk: its pieces and the ranges of bytes already there. Safe to use from the download and the player. */
class Film(private val base: File, val id: String) {
    private val folder = File(base, id).apply { mkdirs() }
    private val meta = File(base, "$id.ranges")
    private val ranges = java.util.TreeMap<Long, Long>()
    @Volatile var length = -1L

    private class Piece(val raf: RandomAccessFile) {
        var closed = false

        @Synchronized
        fun writeAt(inPiece: Long, buf: ByteArray, off: Int, take: Int): Boolean {
            if (closed) return false
            val ch = raf.channel
            // An interrupted thread closes the channel under us (ClosedByInterruptException): reopen the piece.
            if (!ch.isOpen) { close(); return false }
            val bb = ByteBuffer.wrap(buf, off, take)
            var w = inPiece
            try {
                while (bb.hasRemaining()) w += ch.write(bb, w)
            } catch (e: java.nio.channels.ClosedChannelException) {
                close()
                if (e is java.nio.channels.ClosedByInterruptException) throw e
                return false
            }
            return true
        }

        @Synchronized
        fun readAt(inPiece: Long, buf: ByteArray, off: Int, take: Int): Int {
            if (closed) return Int.MIN_VALUE
            val ch = raf.channel
            if (!ch.isOpen) { close(); return Int.MIN_VALUE }
            return try {
                ch.read(ByteBuffer.wrap(buf, off, take), inPiece)
            } catch (e: java.nio.channels.ClosedChannelException) {
                close()
                if (e is java.nio.channels.ClosedByInterruptException) throw e
                Int.MIN_VALUE
            }
        }

        @Synchronized
        fun close() {
            if (closed) return
            closed = true
            runCatching { raf.close() }
        }
    }

    private val open = object : LinkedHashMap<Long, Piece>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, Piece>?): Boolean =
            (size > 6).also { if (it) e?.value?.close() }
    }

    init {
        runCatching {
            val lines = meta.readLines()
            length = lines.firstOrNull()?.toLongOrNull() ?: -1
            lines.drop(1).forEach { l -> val p = l.split(' '); if (p.size == 2) ranges[p[0].toLong()] = p[1].toLong() }
            // A piece that is gone (cleared) takes its ranges with it.
            ranges.entries.toList().forEach { (a, b) ->
                var p = a / FilmStore.PIECE
                while (p * FilmStore.PIECE < b) { if (!File(folder, "$p").exists()) cut(p * FilmStore.PIECE, (p + 1) * FilmStore.PIECE); p++ }
            }
        }
    }

    /** Bytes there from [pos] on without a gap. */
    @Synchronized fun contiguous(pos: Long): Long {
        val e = ranges.floorEntry(pos) ?: return 0
        return if (e.value > pos) e.value - pos else 0
    }

    @Synchronized fun stored(): Long = ranges.entries.sumOf { it.value - it.key }

    @Synchronized fun add(s: Long, e: Long) {
        var start = s
        var end = e
        ranges.floorEntry(start)?.let { lo -> if (lo.value >= start) { start = lo.key; end = maxOf(end, lo.value); ranges.remove(lo.key) } }
        while (true) {
            val hi = ranges.ceilingEntry(start) ?: break
            if (hi.key > end) break
            end = maxOf(end, hi.value)
            ranges.remove(hi.key)
        }
        ranges[start] = end
    }

    @Synchronized private fun cut(s: Long, e: Long) {
        val all = ranges.entries.map { it.key to it.value }
        ranges.clear()
        for ((a, b) in all) {
            if (b <= s || a >= e) ranges[a] = b
            else { if (a < s) ranges[a] = s; if (b > e) ranges[e] = b }
        }
    }

    private fun piece(p: Long): Piece = synchronized(open) {
        open[p]?.takeIf { !it.closed } ?: Piece(RandomAccessFile(File(folder, "$p"), "rw")).also { open[p] = it }
    }

    fun write(pos: Long, buf: ByteArray, n: Int) {
        var at = pos
        var off = 0
        while (off < n) {
            val p = at / FilmStore.PIECE
            val inPiece = at - p * FilmStore.PIECE
            val take = minOf((n - off).toLong(), FilmStore.PIECE - inPiece).toInt()
            if (!piece(p).writeAt(inPiece, buf, off, take)) {
                if (!piece(p).writeAt(inPiece, buf, off, take)) throw IOException("piece $p closed")
            }
            off += take
            at += take
        }
    }

    /** Reads what is there at [pos] (call only within [contiguous]). */
    fun read(pos: Long, buf: ByteArray, off: Int, n: Int): Int {
        val p = pos / FilmStore.PIECE
        val inPiece = pos - p * FilmStore.PIECE
        val take = minOf(n.toLong(), FilmStore.PIECE - inPiece).toInt()
        var r = piece(p).readAt(inPiece, buf, off, take)
        if (r == Int.MIN_VALUE) r = piece(p).readAt(inPiece, buf, off, take)
        return if (r < 0) throw IOException("piece $p short") else r
    }

    /** The pieces entirely before [pos]: removed, to keep a film bigger than the store under its cap. */
    fun dropBefore(pos: Long) {
        val last = pos / FilmStore.PIECE
        if (last <= 0) return
        // Cut ranges first so readers never see a dropped piece as contiguous.
        cut(0, last * FilmStore.PIECE)
        for (p in 0 until last) {
            val f = File(folder, "$p")
            if (!f.exists()) continue
            synchronized(open) { open.remove(p) }?.close()
            f.delete()
        }
    }

    @Synchronized fun save() {
        runCatching {
            val tmp = File(meta.path + ".part")
            tmp.writeText(buildString { append(this@Film.length).append('\n'); ranges.forEach { (a, b) -> append(a).append(' ').append(b).append('\n') } })
            if (!tmp.renameTo(meta)) { meta.delete(); if (!tmp.renameTo(meta)) tmp.delete() }
        }
    }

    fun close() {
        save()
        val toClose = synchronized(open) { open.values.toList().also { open.clear() } }
        toClose.forEach { it.close() }
    }

    companion object {
        fun storedIn(meta: File): Long = runCatching {
            meta.readLines().drop(1).sumOf { l -> val p = l.split(' '); if (p.size == 2) p[1].toLong() - p[0].toLong() else 0L }
        }.getOrDefault(0L)
    }
}

/**
 * Films and episodes play from the TV's storage, like a download that can be watched while it loads.
 *
 * One connection (the subscription allows one) downloads the file onto the disk from where the player is, as fast as
 * the line allows, up to three quarters of the store ahead of it; the player reads only from the disk
 * ([DiskReadSource]) and keeps a small buffer in memory. A slow moment on the line is covered by what is already on
 * the disk, and pausing lets the download get further ahead. A jump to a part not there moves the download at once.
 */
@UnstableApi
class DiskPrefetch(ctx: Context, @Suppress("unused") private val meter: Any? = null) {
    private val app = ctx.applicationContext
    private val cap = FilmStore.cap(app)
    private val ahead = cap * 3 / 4
    val aheadCap: Long get() = ahead
    val ready get() = cap > 0

    @Volatile var key = ""; private set
    @Volatile var film: Film? = null; private set
    /** Where the player is reading in the file (bytes). */
    @Volatile var playerPos = 0L; private set
    val length get() = film?.length ?: -1L
    @Volatile var failed = false; private set
    @Volatile var lastProgress = 0L; private set
    /** The download's speed, bits per second: the last second, and a smoothed figure. */
    @Volatile var rateBps = 0L; private set
    @Volatile var avgBps = 0L; private set
    /** The film's bytes per second of picture (set by the player screen once the length of the film is known). */
    @Volatile var fileBytesPerSec = 0.0
    /** While the line is slower than the film: how far (0..100) the store has got before playing on; -1 otherwise. */
    @Volatile var holdPct = -1
    /** Seconds left before it plays on (an estimate from the line's speed). */
    @Volatile var holdEtaSec = 0L
    @Volatile private var alive: AtomicBoolean? = null
    @Volatile private var jump = false
    @Volatile private var reqFrom = 0L
    @Volatile private var reqAt = 0L
    private var thread: Thread? = null

    /** The player needs the file [u] from byte [pos] on: download from there if that part is not on the disk. */
    @Synchronized
    fun want(u: String, pos: Long, opening: Boolean = false) {
        if (!ready) return
        playerPos = pos
        // In the background (Home pressed) the player still reads ahead: do not start downloading again for it.
        if (paused) return
        // A download that gave up stays stopped while the player reads, so the player sees the error (and can move to
        // another host); it starts again when the player opens the film anew.
        if (u == key && failed && !opening) return
        if (u != key || alive?.get() != true) { start(u); return }
        val f = film ?: return
        // A jump outside what is stored and what is being fetched now: fetch from the new place instead.
        if (f.contiguous(pos) <= 0 && (pos < reqFrom || pos > reqAt + 2L * 1024 * 1024)) jump = true
    }

    fun at(pos: Long) { playerPos = pos }

    /** Bytes stored on the disk in front of the player. */
    fun aheadBytes(): Long = film?.contiguous(playerPos) ?: 0

    fun stack(): String = thread?.stackTrace?.take(14)?.joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" } ?: "none"

    private fun start(u: String) {
        // Another host for the same film (same path): keep the stored copy open instead of opening it twice.
        val prevFilm = if (u != key && film?.id != FilmStore.id(u)) film else null
        val prevThread = stopInternal()
        if (prevFilm != null) {
            Thread {
                runCatching { prevThread?.join(1500) }
                prevFilm.close()
            }.apply { isDaemon = true; start() }
        }
        key = u
        failed = false
        val f = if (prevFilm == null && film != null) film!! else {
            runCatching { FilmStore.adoptOld(app, u) }
            Film(FilmStore.dir(app), FilmStore.id(u))
        }
        film = f
        android.util.Log.i("Moky", "film on disk: ${f.stored() shr 20} MB of ${f.length shr 20} MB")
        lastProgress = System.currentTimeMillis()
        val on = AtomicBoolean(true)
        alive = on
        thread = Thread { run(f, u, on) }.apply { isDaemon = true; name = "disk-download"; start() }
    }

    private fun stopInternal(): Thread? {
        alive?.set(false)
        alive = null
        val t = thread
        t?.interrupt()
        thread = null
        film?.save()
        return t
    }

    @Synchronized
    fun stop() {
        stopInternal()
    }

    /** True while the player is in the background: nothing is downloaded until [resume]. */
    @Volatile var paused = false; private set

    /** Stops downloading while the app is in the background (Home pressed). */
    @Synchronized
    fun hold() {
        paused = true
        stopInternal()
    }

    /** Starts downloading again after [hold] (back from the Home screen), from where the player is. */
    @Synchronized
    fun resume() {
        paused = false
        val u = key
        if (!ready || u.isEmpty() || film == null || alive?.get() == true) return
        start(u)
    }

    /** Stops downloading and closes open file handles cleanly (call when leaving the player). */
    @Synchronized
    fun release() {
        val f = film
        film = null
        val t = stopInternal()
        if (f != null) {
            Thread {
                runCatching { t?.join(1500) }
                f.close()
            }.apply { isDaemon = true; start() }
        }
    }

    /** The film was watched to the end: its stored copy is of no use any more. */
    @Synchronized
    fun drop() {
        val f = film
        film = null
        val t = stopInternal()
        if (f != null) {
            Thread {
                runCatching { t?.join(2000) }
                f.close()
                FilmStore.delete(app, f.id)
            }.apply { isDaemon = true; start() }
        }
    }

    private fun run(f: Film, u: String, on: AtomicBoolean) {
        val buf = ByteArray(256 * 1024)
        var fails = 0
        var refused = 0
        var winBytes = 0L
        var winStart = System.currentTimeMillis()
        while (on.get()) {
            var call: okhttp3.Call? = null
            try {
                val len = f.length
                val pos = playerPos
                val have = f.contiguous(pos)
                if ((len > 0 && pos + have >= len) || have >= ahead) { rateBps = 0; Thread.sleep(500); continue }
                val from = pos + have
                reqFrom = from
                reqAt = from
                jump = false
                FilmStore.trim(app, f.id, cap)
                if (f.stored() > cap * 9 / 10) f.dropBefore(maxOf(0, pos - 64L * 1024 * 1024))
                android.util.Log.i("Moky", "dl from ${from shr 20} MB (player ${pos shr 20} MB, have ${have shr 20} MB, len ${len shr 20} MB)")
                val req = okhttp3.Request.Builder().url(u).header("User-Agent", UA).header("Range", "bytes=$from-").build()
                call = PlayerFactory.client.newCall(req)
                call.execute().use { r ->
                    if (r.code == 416) {
                        val total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                        if (total != null && total > 0) { f.length = total; f.save() }
                        Thread.sleep(500)
                        return@use
                    }
                    if (!r.isSuccessful) {
                        // Refused or not there (403, 404...): asking again will not help, so give up soon and let the
                        // player move to another host of the subscription.
                        if (r.code in 400..499) refused++
                        throw IOException("HTTP ${r.code}")
                    }
                    val body = r.body ?: throw IOException("no body")
                    val total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                        ?: body.contentLength().takeIf { it > 0 }?.let { if (r.code == 206) from + it else it }
                    if (total != null && total > 0 && f.length != total) { f.length = total; f.save() }
                    val src = body.byteStream()
                    // The server ignored the range: read & discard exact bytes to avoid partial skip() corruption.
                    if (r.code == 200 && from > 0) {
                        var s = from
                        while (s > 0 && on.get() && !jump) {
                            val k = src.read(buf, 0, minOf(buf.size.toLong(), s).toInt())
                            if (k < 0) break
                            s -= k
                        }
                        if (s > 0 || !on.get() || jump) return@use
                    }
                    var at = from
                    var sinceSave = 0L
                    while (on.get() && !jump) {
                        val n = src.read(buf)
                        if (n < 0) break
                        f.write(at, buf, n)
                        f.add(at, at + n)
                        at += n
                        reqAt = at
                        fails = 0
                        lastProgress = System.currentTimeMillis()
                        winBytes += n
                        val now = lastProgress
                        if (now - winStart >= 1000) {
                            rateBps = winBytes * 8000 / (now - winStart)
                            avgBps = if (avgBps == 0L) rateBps else (avgBps * 4 + rateBps) / 5
                            winBytes = 0; winStart = now
                        }
                        sinceSave += n
                        if (sinceSave >= 8L * 1024 * 1024) { f.save(); sinceSave = 0 }
                        if (at - playerPos >= ahead) break
                        // The player moved elsewhere (a jump, or a resume after this started): fetch from there.
                        val edge = playerPos + f.contiguous(playerPos)
                        if (at < playerPos || at > edge + 2L * 1024 * 1024) break
                        // Reached a part already on the disk: carry on after it.
                        if (f.contiguous(at) > 0) break
                    }
                    f.save()
                }
            } catch (e: InterruptedException) {
                if (!on.get()) return
            } catch (e: InterruptedIOException) {
                if (!on.get()) return
            } catch (e: Exception) {
                if (!on.get()) return
                android.util.Log.w("Moky", "download: ${e.javaClass.simpleName} ${e.message}")
                rateBps = 0
                if (++fails > 20 || refused >= 3) { failed = true; on.set(false); return }
                try { Thread.sleep(minOf(1000L * fails, 5000L)) } catch (_: InterruptedException) { return }
            } finally {
                call?.cancel()
            }
        }
    }
}

/**
 * What the player reads a film through: the disk only. A part not there yet is waited for (the download is told
 * where the player is), so the player never opens a second connection of its own.
 */
@UnstableApi
class DiskReadSource(private val feed: DiskPrefetch) : BaseDataSource(/* isNetwork = */ false) {
    private var uri: Uri? = null
    private var pos = 0L
    private var end = 0L
    private var opened = false
    private var served = 0L
    /** After the picture ran out of stored film: wait for a larger piece instead of stopping every few seconds. */
    private var refill = false

    private fun pause() {
        try { Thread.sleep(30) } catch (e: InterruptedException) { throw InterruptedIOException() }
    }

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val u = dataSpec.uri.toString()
        if (u != openedUri) {
            openedUri = u
            moovEnd = -1L
            patches = null
        }
        uri = dataSpec.uri
        pos = dataSpec.position
        served = 0
        refill = false
        feed.holdPct = -1
        feed.want(u, pos, opening = true)
        android.util.Log.i("Moky", "open at ${pos shr 20} MB (${pos}) len ${dataSpec.length}")
        // The length is kept with the stored film; without it (a first play) reading starts anyway: the server's first
        // answer can take 15 seconds, and the part asked for may already be on the disk.
        val len = feed.length
        end = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> if (len > 0) minOf(len, pos + dataSpec.length) else pos + dataSpec.length
            len > 0 -> len
            else -> Long.MAX_VALUE
        }

        opened = true
        transferStarted(dataSpec)
        return if (end == Long.MAX_VALUE) C.LENGTH_UNSET.toLong() else (end - pos).coerceAtLeast(0)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (end == Long.MAX_VALUE && feed.length > 0) end = feed.length
        if (pos >= end) return C.RESULT_END_OF_INPUT
        val u = uri.toString()
        val t0 = System.currentTimeMillis()
        var told = false
        while (true) {
            val f = feed.film?.takeIf { feed.key == u }
            val n = f?.contiguous(pos) ?: 0
            // The film's index (moov) is handed over only once all of it is on the disk, so it can be checked first.
            if (n > 0 && refill) {
                val want = refillBytes()
                if (n < want && pos + n < end) {
                    feed.holdPct = (n * 100 / want).toInt().coerceIn(0, 99)
                    feed.holdEtaSec = if (feed.avgBps > 0) (want - n) * 8 / feed.avgBps else 0
                    feed.want(u, pos)
                    if (feed.failed) throw IOException("download failed")
                    val now = System.currentTimeMillis()
                    if (!feed.paused && now - t0 > 45_000 && now - feed.lastProgress > 45_000) throw IOException("download stalled")
                    pause()
                    continue
                }
                refill = false
                feed.holdPct = -1
                android.util.Log.i("Moky", "refilled ${n shr 20} MB, playing on")
            }
            if (n > 0 && n >= indexNeed(f!!)) {
                val r = f.read(pos, buffer, offset, minOf(length.toLong(), n, end - pos).toInt())
                patches?.let { p -> if (pos < moovEnd) applyPatches(p, pos, buffer, offset, r) }
                pos += r
                served += r
                feed.at(pos)
                bytesTransferred(r)
                return r
            }
            feed.want(u, pos)
            // Ran dry in the middle of the film (not at a start or a jump).
            if (!refill && served > 4L * 1024 * 1024) { refill = true; android.util.Log.i("Moky", "ran dry at ${pos shr 20} MB, refilling ${refillBytes() shr 20} MB") }
            if (feed.failed) throw IOException("download failed")
            val now = System.currentTimeMillis()
            if (!told && now - t0 > 3000) { told = true; android.util.Log.i("Moky", "read waits at ${pos shr 20} MB") }
            if (!feed.paused && now - t0 > 45_000 && now - feed.lastProgress > 45_000) throw IOException("download stalled")
            pause()
        }
    }

    /**
     * How much film to store before playing on after running dry: when the line is slower than the film, enough to
     * play to the end without another stop, but at least 30 seconds and at most 2 minutes of picture (more would mean
     * very long waits on a slow line).
     */
    private fun refillBytes(): Long {
        val cap = (feed.aheadCap * 3 / 4).coerceAtLeast(8L * 1024 * 1024)
        val bps = feed.fileBytesPerSec
        if (bps <= 0) return minOf(8L * 1024 * 1024, cap)
        val r = feed.avgBps / 8.0
        val deficit = if (r >= bps) 0.0 else (end - pos) * (1 - r / bps)
        return minOf(deficit.coerceIn(30 * bps, 120 * bps).toLong(), cap)
    }

    /** Where the film's index ends; -1 not known yet, -2 no index near the start (it is then left alone). */
    private var openedUri: String? = null
    private var moovEnd = -1L
    private var patches: List<Patch>? = null

    private fun u32(f: Film, at: Long, b: ByteArray): Long {
        f.read(at, b, 0, 4)
        return ((b[0].toLong() and 0xff) shl 24) or ((b[1].toLong() and 0xff) shl 16) or ((b[2].toLong() and 0xff) shl 8) or (b[3].toLong() and 0xff)
    }

    private fun type(f: Film, at: Long, b: ByteArray): String { f.read(at + 4, b, 0, 4); return String(b, 0, 4, Charsets.ISO_8859_1) }

    /** How many bytes from [pos] must be on the disk before any is handed to the player. */
    private fun indexNeed(f: Film): Long {
        if (moovEnd == -2L || (moovEnd > 0 && pos >= moovEnd)) return 1
        val b = ByteArray(8)
        if (moovEnd == -1L) {
            // If playback opened mid-file and byte 0 is not on disk, do not stall waiting for byte 0.
            if (pos > 0L && f.contiguous(0) < 16) return 1
            var i = 0L
            while (true) {
                if (i > 64L * 1024 * 1024) { moovEnd = -2; return 1 }
                if (f.contiguous(i) < 16) return if (pos > 0L) 1 else Long.MAX_VALUE
                var size = u32(f, i, b)
                val t = type(f, i, b)
                if (size == 1L) size = (u32(f, i + 8, b) shl 32) or u32(f, i + 12, b)
                if (t == "moov" && size >= 8) {
                    val endOfMoov = i + size
                    if (feed.aheadCap > 0 && endOfMoov > feed.aheadCap) { moovEnd = -2; return 1 }
                    moovEnd = endOfMoov
                    break
                }
                if (size < 8 || t == "mdat") { moovEnd = -2; return 1 }
                i += size
            }
            if (pos >= moovEnd) return 1
        }
        val need = minOf(moovEnd, end) - pos
        if (patches == null && f.contiguous(0) >= moovEnd) patches = findBrokenKeyframeLists(f)
        return need.coerceAtLeast(1)
    }

    private class Patch(val at: Long, val bytes: ByteArray)

    /**
     * Some films (HEVC remuxed by newer tools) list only their first frame as a keyframe and keep the others (CRA
     * frames) in a "sync" or "rap " sample group the player does not read, so a resume or a jump would read the whole film from
     * the beginning. The real list is rebuilt from that group and handed to the player in the group's place.
     */
    private fun findBrokenKeyframeLists(f: Film): List<Patch> {
        val b = ByteArray(8)
        val out = ArrayList<Patch>()
        var secs = 0L
        fun box(at: Long, size: Long): ByteArray {
            val a = ByteArray(size.toInt())
            var k = 0
            while (k < a.size) k += f.read(at + k, a, k, a.size - k)
            return a
        }
        fun int(a: ByteArray, p: Int): Long =
            ((a[p].toLong() and 0xff) shl 24) or ((a[p + 1].toLong() and 0xff) shl 16) or ((a[p + 2].toLong() and 0xff) shl 8) or (a[p + 3].toLong() and 0xff)
        fun fixStbl(a: Long, z: Long) {
            var stss = -1L; var stssN = 0L
            var sgpd = -1L; var sgpdSize = 0L
            var sbgp = -1L; var sbgpSize = 0L
            var group = ""
            var i = a
            var guard = 0
            while (i + 16 <= z && guard++ < 64) {
                val size = u32(f, i, b)
                if (size < 8 || i + size > z) return
                when (type(f, i, b)) {
                    "stss" -> { stss = i; stssN = u32(f, i + 12, b) }
                    "sgpd" -> type(f, i + 8, b).let { if (it == "sync" || it == "rap ") { sgpd = i; sgpdSize = size; group = it } }
                    "sbgp" -> if (type(f, i + 8, b) == group || (group == "" && type(f, i + 8, b).let { it == "sync" || it == "rap " })) { sbgp = i; sbgpSize = size }
                }
                i += size
            }
            if (stss < 0 || stssN > 1 || secs <= 600) return
            if (sgpd < 0 || sbgp < 0 || type(f, sbgp + 8, b) != group || sgpdSize > 1_000_000 || sbgpSize > 8_000_000) return
            val g = box(sgpd, sgpdSize)
            if (g.size < 20) return
            val v = g[8].toInt() and 0xff
            var p = 16
            val defLen = if (v == 1) { if (p + 4 > g.size) return; int(g, p).also { p += 4 } } else 0L
            if (v >= 2) p += 4
            if (p + 4 > g.size) return
            val n = int(g, p).toInt(); p += 4
            if (n !in 1..100_000) return
            val nal = IntArray(n)
            for (e in 0 until n) {
                val len = if (v == 1 && defLen == 0L) {
                    if (p + 4 > g.size) return
                    int(g, p).toInt().also { p += 4 }
                } else if (v == 1) defLen.toInt() else 1
                if (len < 1 || p + len > g.size) return
                // "sync": the frame's NAL type (16..21 are the ones a picture can start from); "rap ": all of them can.
                nal[e] = if (group == "rap ") 21 else g[p].toInt() and 0x3f
                p += len
            }
            val s = box(sbgp, sbgpSize)
            if (s.size < 20) return
            p = if ((s[8].toInt() and 0xff) == 1) 20 else 16
            if (p + 4 > s.size) return
            val runs = int(s, p).toInt(); p += 4
            if (runs !in 1..1_000_000 || p + runs.toLong() * 8L > s.size) return
            val keys = ArrayList<Long>()
            keys += 1L
            var sample = 1L
            for (r in 0 until runs) {
                val cnt = int(s, p); val idx = int(s, p + 4).toInt(); p += 8
                if (idx in 1..n && nal[idx - 1] in 16..21) {
                    var k = sample
                    while (k < sample + cnt && keys.size < 500_000) { if (k != 1L) keys += k; k++ }
                }
                sample += cnt
            }
            val newSize = 16L + 4L * keys.size
            val rest = sbgpSize - newSize
            if (keys.size < 2 || rest < 0 || rest in 1..7) return
            val bb = java.nio.ByteBuffer.allocate(sbgpSize.toInt())
            bb.putInt(newSize.toInt()).put("stss".toByteArray(Charsets.ISO_8859_1)).putInt(0).putInt(keys.size)
            keys.forEach { bb.putInt(it.toInt()) }
            if (rest >= 8) bb.putInt(rest.toInt()).put("free".toByteArray(Charsets.ISO_8859_1))
            // Only replace the original stss once the rebuilt table is validated and ready.
            out += Patch(stss + 4, "free".toByteArray(Charsets.ISO_8859_1))
            out += Patch(sbgp, bb.array())
            android.util.Log.i("Moky", "keyframe list rebuilt from the '$group' group: ${keys.size} keyframes")
        }
        fun walk(a: Long, z: Long, depth: Int) {
            var i = a
            var guard = 0
            while (i + 16 <= z && guard++ < 64) {
                var size = u32(f, i, b)
                var header = 8L
                if (size == 1L && i + 16 <= z) {
                    size = (u32(f, i + 8, b) shl 32) or u32(f, i + 12, b)
                    header = 16L
                }
                if (size < header || i + size > z) return
                when (type(f, i, b)) {
                    "moov", "trak", "mdia", "minf" -> if (depth < 4) walk(i + header, i + size, depth + 1)
                    "mdhd" -> {
                        f.read(i + 8, b, 0, 1)
                        secs = if ((b[0].toInt() and 0xff) == 1) { val ts = u32(f, i + 28, b); val d = (u32(f, i + 32, b) shl 32) or u32(f, i + 36, b); if (ts > 0) d / ts else 0 }
                        else { val ts = u32(f, i + 20, b); if (ts > 0) u32(f, i + 24, b) / ts else 0 }
                    }
                    "stbl" -> fixStbl(i + header, i + size)
                }
                i += size
            }
        }
        runCatching { walk(0, moovEnd, 0) }.onFailure { android.util.Log.w("Moky", "index check: $it") }
        return out
    }

    private fun applyPatches(p: List<Patch>, from: Long, buf: ByteArray, off: Int, n: Int) {
        for (x in p) {
            val a = maxOf(from, x.at)
            val z = minOf(from + n, x.at + x.bytes.size)
            if (a < z) System.arraycopy(x.bytes, (a - x.at).toInt(), buf, off + (a - from).toInt(), (z - a).toInt())
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (opened) { opened = false; transferEnded() }
    }
}
