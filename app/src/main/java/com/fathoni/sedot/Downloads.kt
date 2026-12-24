package com.fathoni.sedot

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

enum class St { QUEUED, RUNNING, DONE, FAILED, CANCELED }

class Item(val id: String, val url: String, val referer: String?) {
    @Volatile var state = St.QUEUED
    @Volatile var name = url
    @Volatile var message = "Menyiapkan yt-dlp…"
    @Volatile var percent = 0f
    fun status(): String = when (state) {
        St.QUEUED -> "Menunggu…"
        St.RUNNING -> if (percent > 0) "${percent.toInt()}%" else message
        St.DONE -> "Selesai • tersimpan di Movies/Sedot"
        St.FAILED -> "Gagal: $message"
        St.CANCELED -> "Dibatalkan"
    }
}

object Downloads {
    val items = CopyOnWriteArrayList<Item>()
    @Volatile var listener: (() -> Unit)? = null
    private lateinit var app: Context
    private var ready = false
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    fun init(c: Context) { app = c }

    private fun changed() { ui.post { listener?.invoke() } }

    private fun prepare() {
        if (ready) return
        YoutubeDL.getInstance().init(app)
        FFmpeg.getInstance().init(app)
        ready = true
    }

    fun active() = items.any { it.state == St.QUEUED || it.state == St.RUNNING }

    fun start(c: Context, url: String, referer: String?) {
        val item = Item(System.nanoTime().toString(), url, referer)
        items.add(item)
        ContextCompat.startForegroundService(c, Intent(c, DownloadService::class.java))
        worker.execute { run(item) }
    }

    private fun run(item: Item) {
        if (item.state == St.CANCELED) return
        item.state = St.RUNNING
        changed()
        val dir = File(app.cacheDir, item.id)
        try {
            prepare()
            val r = YoutubeDLRequest(item.url)
            r.addOption("--no-playlist")
            r.addOption("--no-mtime")
            r.addOption("-f", "bv*+ba/b")
            r.addOption("-S", "vcodec:h264,res:1080,acodec:aac")
            r.addOption("--merge-output-format", "mp4")
            r.addOption("--recode-video", "mp4")
            r.addOption("-o", dir.absolutePath + "/%(title).60B.%(ext)s")
            item.referer?.let { r.addOption("--referer", it) }
            if (item.state == St.CANCELED) return
            YoutubeDL.getInstance().execute(r, item.id) { p, _, _ ->
                item.percent = p
                changed()
            }
            val f = dir.listFiles()?.maxByOrNull { it.length() } ?: error("File tidak ditemukan")
            save(f)
            item.name = f.name
            item.state = St.DONE
        } catch (e: Throwable) {
            if (item.state != St.CANCELED) {
                item.state = St.FAILED
                item.message = (e.message ?: "tidak diketahui").takeLast(200)
            }
        } finally {
            dir.deleteRecursively()
            changed()
        }
    }

    private fun save(f: File) {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Sedot")
        }
        val uri = app.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)
            ?: error("Gagal menyimpan")
        app.contentResolver.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
    }

    fun cancel(item: Item) {
        item.state = St.CANCELED
        YoutubeDL.getInstance().destroyProcessById(item.id)
        changed()
    }

    fun update(done: (String) -> Unit) {
        worker.execute {
            val msg = try {
                prepare()
                YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
                "yt-dlp sudah diperbarui"
            } catch (e: Throwable) {
                "Gagal memperbarui: ${e.message}"
            }
            ui.post { done(msg) }
        }
    }
}
