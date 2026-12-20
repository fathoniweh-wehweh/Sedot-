package com.fathoni.sedot

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

enum class St { QUEUED, RUNNING, DONE, FAILED, CANCELED }

class Item(
    val id: Int,
    val url: String,
    val referer: String?,
    val cookie: String?,
    val ua: String,
    val baseName: String
) {
    @Volatile var state = St.QUEUED
    @Volatile var name = baseName
    @Volatile var total = -1L
    @Volatile var hls = false
    @Volatile var conns = 1
    @Volatile var message = ""
    val done = AtomicLong(0)
    @Volatile var job: Job? = null
}

class Probe(val total: Long, val ranged: Boolean, val type: String)

fun fmt(b: Long): String =
    if (b >= (1L shl 20)) String.format("%.1f MB", b / 1048576.0) else String.format("%d KB", b / 1024)

fun Item.status(): String = when (state) {
    St.QUEUED -> "Menunggu…"
    St.RUNNING -> when {
        message.isNotEmpty() -> message
        total > 0 && hls -> "${done.get() * 100 / total}% • ${done.get()}/$total segmen • $conns koneksi"
        total > 0 -> "${done.get() * 100 / total}% • ${fmt(done.get())} / ${fmt(total)} • $conns koneksi"
        else -> "${fmt(done.get())} diunduh"
    }
    St.DONE -> "Selesai • tersimpan di Movies/Sedot"
    St.FAILED -> "Gagal: $message"
    St.CANCELED -> "Dibatalkan"
}

object Downloads {
    val items = CopyOnWriteArrayList<Item>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile var listener: (() -> Unit)? = null
    var segments = 8
        private set

    private val main = Handler(Looper.getMainLooper())
    private val ids = AtomicInteger(0)
    private lateinit var prefs: SharedPreferences

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("sedot", Context.MODE_PRIVATE)
        segments = prefs.getInt("segments", 8)
    }

    fun setSegments(n: Int) {
        segments = n
        prefs.edit().putInt("segments", n).apply()
    }

    fun changed() {
        main.post { listener?.invoke() }
    }

    fun req(item: Item, url: String, range: String? = null): Request {
        val b = Request.Builder().url(url).header("User-Agent", item.ua)
        item.referer?.let { b.header("Referer", it) }
        val sameHost = url.toHttpUrlOrNull()?.host == item.url.toHttpUrlOrNull()?.host
        if (sameHost) item.cookie?.let { b.header("Cookie", it) }
        range?.let { b.header("Range", it) }
        return b.build()
    }

    fun start(ctx: Context, url: String, referer: String?, cookie: String?, ua: String, baseName: String) {
        val app = ctx.applicationContext
        val item = Item(ids.incrementAndGet(), url, referer, cookie, ua, baseName)
        items.add(item)
        ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        item.job = scope.launch { work(app, item) }
        changed()
    }

    fun cancel(item: Item) {
        item.job?.cancel()
    }

    private suspend fun work(ctx: Context, item: Item) {
        item.state = St.RUNNING
        changed()
        val tmp = File(ctx.getExternalFilesDir(null) ?: ctx.cacheDir, "tmp").apply { mkdirs() }
        val ticker = scope.launch {
            while (isActive) {
                delay(500)
                changed()
            }
        }
        try {
            val path = item.url.substringBefore('?').substringBefore('#').lowercase()
            var hls = path.endsWith(".m3u8")
            var pr: Probe? = null
            if (!hls) {
                val p = probe(item)
                pr = p
                if (p.type.contains("mpegurl")) hls = true
            }
            val produced: File
            val ext: String
            if (hls) {
                item.hls = true
                val r = Hls.fetch(item, tmp)
                produced = r.first
                ext = r.second
            } else {
                val p = pr!!
                produced = plain(item, tmp, p)
                ext = extFor(item.url, p.type)
            }
            item.message = "Menyimpan ke Movies/Sedot…"
            changed()
            val finalName = "${item.baseName}.$ext"
            save(ctx, produced, finalName, mimeOf(ext))
            item.name = finalName
            item.message = ""
            item.state = St.DONE
        } catch (e: CancellationException) {
            item.state = St.CANCELED
        } catch (e: Exception) {
            item.message = e.message ?: e.javaClass.simpleName
            item.state = St.FAILED
        } finally {
            ticker.cancel()
            tmp.listFiles()?.filter {
                it.name.startsWith("${item.id}.") || it.name.startsWith("${item.id}_")
            }?.forEach { it.delete() }
            changed()
        }
    }

    private fun probe(item: Item): Probe =
        client.newCall(req(item, item.url, "bytes=0-0")).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Server membalas HTTP ${r.code}")
            val type = (r.header("Content-Type") ?: "").lowercase()
            if (type.startsWith("text/html")) throw IOException("Link ini halaman web, bukan file video")
            if (r.code == 206) {
                val t = r.header("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull() ?: -1L
                Probe(t, t > 0, type)
            } else {
                Probe(r.header("Content-Length")?.toLongOrNull() ?: -1L, false, type)
            }
        }

    private suspend fun plain(item: Item, tmp: File, pr: Probe): File {
        val file = File(tmp, "${item.id}.part")
        item.total = pr.total
        if (!pr.ranged || pr.total <= 0) {
            item.conns = 1
            client.newCall(req(item, item.url)).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                if (item.total <= 0) item.total = r.body?.contentLength() ?: -1L
                r.body!!.byteStream().use { src ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = src.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            item.done.addAndGet(n.toLong())
                        }
                    }
                }
            }
            return file
        }
        // minimal 1 MB per segmen, maksimal sesuai pengaturan (4-16)
        val n = max(1, min(segments, (pr.total / (1024 * 1024)).toInt()))
        item.conns = n
        RandomAccessFile(file, "rw").use { it.setLength(pr.total) }
        val size = (pr.total + n - 1) / n
        coroutineScope {
            (0 until n).map { i ->
                val s = i * size
                val e = min(pr.total - 1, s + size - 1)
                async { range(item, file, s, e) }
            }.awaitAll()
        }
        return file
    }

    private suspend fun range(item: Item, file: File, start: Long, end: Long) {
        var pos = start
        var attempts = 0
        while (pos <= end) {
            try {
                client.newCall(req(item, item.url, "bytes=$pos-$end")).execute().use { r ->
                    if (r.code != 206) throw IOException("Server menolak Range (HTTP ${r.code})")
                    RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(pos)
                        val src = r.body!!.byteStream()
                        val buf = ByteArray(64 * 1024)
                        while (pos <= end) {
                            currentCoroutineContext().ensureActive()
                            val n = src.read(buf, 0, min(buf.size.toLong(), end - pos + 1).toInt())
                            if (n < 0) break
                            raf.write(buf, 0, n)
                            pos += n
                            item.done.addAndGet(n.toLong())
                        }
                    }
                }
                if (pos <= end) throw IOException("Koneksi terputus")
            } catch (e: IOException) {
                attempts++
                if (attempts > 5) throw e
                delay(1000L * attempts)
            }
        }
    }

    fun extFor(url: String, type: String): String {
        val p = url.substringBefore('?').substringBefore('#').lowercase().substringAfterLast('.', "")
        if (p in setOf("mp4", "webm", "mkv", "mov", "m4v")) return p
        return when {
            type.contains("webm") -> "webm"
            type.contains("matroska") -> "mkv"
            type.contains("quicktime") -> "mov"
            else -> "mp4"
        }
    }

    private fun mimeOf(ext: String) = when (ext) {
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "ts" -> "video/mp2t"
        else -> "video/mp4"
    }

    private fun save(ctx: Context, f: File, name: String, mime: String) {
        val v = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Sedot")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val res = ctx.contentResolver
        val uri = res.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)
            ?: throw IOException("Gagal membuat file di Movies")
        res.openOutputStream(uri)!!.use { o ->
            f.inputStream().use { it.copyTo(o, 256 * 1024) }
        }
        v.clear()
        v.put(MediaStore.Video.Media.IS_PENDING, 0)
        res.update(uri, v, null, null)
        f.delete()
    }
}

object Hls {
    suspend fun fetch(item: Item, tmp: File): Pair<File, String> {
        var url = item.url
        var text = text(item, url)

        if (text.contains("#EXT-X-STREAM-INF")) {
            val lines = text.lines()
            var best = -1L
            var bestUri: String? = null
            for (i in lines.indices) {
                val l = lines[i].trim()
                if (!l.startsWith("#EXT-X-STREAM-INF")) continue
                val bw = Regex("[:,]BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                var j = i + 1
                while (j < lines.size && (lines[j].isBlank() || lines[j].startsWith("#"))) j++
                if (j < lines.size && bw > best) {
                    best = bw
                    bestUri = lines[j].trim()
                }
            }
            val b = bestUri ?: throw IOException("Playlist HLS tidak valid")
            url = resolve(url, b)
            text = text(item, url)
        }

        if (!text.contains("#EXT-X-ENDLIST")) throw IOException("Siaran langsung (live) tidak didukung")
        if (Regex("#EXT-X-(SESSION-)?KEY:.*METHOD=(?!NONE)").containsMatchIn(text)) {
            throw IOException("Stream terenkripsi tidak didukung")
        }

        val lines = text.lines().map { it.trim() }
        val mapUri = lines.firstOrNull { it.startsWith("#EXT-X-MAP") }
            ?.let { Regex("URI=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            ?.let { resolve(url, it) }
        val segs = lines.filter { it.isNotEmpty() && !it.startsWith("#") }.map { resolve(url, it) }
        if (segs.isEmpty()) throw IOException("Tidak ada segmen video")

        val all = listOfNotNull(mapUri) + segs
        item.total = all.size.toLong()
        item.conns = min(Downloads.segments, all.size)
        val sem = Semaphore(item.conns)
        coroutineScope {
            all.mapIndexed { i, s ->
                async {
                    sem.withPermit {
                        getSeg(item, s, File(tmp, "${item.id}_$i"))
                        item.done.incrementAndGet()
                    }
                }
            }.awaitAll()
        }

        item.message = "Menggabungkan segmen…"
        Downloads.changed()
        val first = segs.first().substringBefore('?').lowercase()
        val fmp4 = mapUri != null || first.endsWith(".m4s") || first.endsWith(".mp4")
        val out = File(tmp, "${item.id}.${if (fmp4) "mp4" else "ts"}")
        out.outputStream().buffered(256 * 1024).use { o ->
            for (i in all.indices) {
                currentCoroutineContext().ensureActive()
                val f = File(tmp, "${item.id}_$i")
                f.inputStream().use { it.copyTo(o) }
                f.delete()
            }
        }
        if (fmp4) return out to "mp4"

        item.message = "Mengubah ke MP4…"
        Downloads.changed()
        val mp4 = File(tmp, "${item.id}.mp4")
        if (remux(out, mp4)) {
            out.delete()
            return mp4 to "mp4"
        }
        mp4.delete()
        return out to "ts"
    }

    private fun resolve(base: String, rel: String): String =
        base.toHttpUrlOrNull()?.resolve(rel)?.toString() ?: rel

    private fun text(item: Item, url: String): String =
        Downloads.client.newCall(Downloads.req(item, url)).execute().use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
            it.body!!.string()
        }

    private suspend fun getSeg(item: Item, url: String, f: File) {
        var a = 0
        while (true) {
            try {
                Downloads.client.newCall(Downloads.req(item, url)).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    r.body!!.byteStream().use { s -> f.outputStream().use { o -> s.copyTo(o) } }
                }
                return
            } catch (e: IOException) {
                a++
                if (a > 4) throw e
                delay(800L * a)
            }
        }
    }

    /** Ubah file MPEG-TS menjadi MP4 (H.264/AAC) tanpa re-encode. */
    private fun remux(inp: File, out: File): Boolean {
        val ex = MediaExtractor()
        var mux: MediaMuxer? = null
        try {
            ex.setDataSource(inp.absolutePath)
            mux = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val map = HashMap<Int, Int>()
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("video/") || m.startsWith("audio/")) {
                    try {
                        map[i] = mux.addTrack(f)
                        ex.selectTrack(i)
                    } catch (ignored: Exception) {
                    }
                }
            }
            if (map.isEmpty()) return false
            mux.start()
            val buf = ByteBuffer.allocate(2 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = ex.readSampleData(buf, 0)
                if (size < 0) break
                val key = (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                info.set(0, size, max(0L, ex.sampleTime), if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                val ti = map[ex.sampleTrackIndex]
                if (ti != null) mux.writeSampleData(ti, buf, info)
                ex.advance()
            }
            mux.stop()
            return true
        } catch (e: Exception) {
            return false
        } finally {
            ex.release()
            try {
                mux?.release()
            } catch (ignored: Exception) {
            }
        }
    }
}
