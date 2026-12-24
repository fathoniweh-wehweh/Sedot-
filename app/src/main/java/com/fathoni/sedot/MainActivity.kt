package com.fathoni.sedot

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import java.io.ByteArrayInputStream
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONTokener
import java.net.URLEncoder

class MainActivity : AppCompatActivity() {

    private class Tab(val web: WebView) {
        var title = DEFAULT_TITLE
        var url = ""
        var warned = false
        val media = LinkedHashSet<String>()
        lateinit var chip: LinearLayout
        lateinit var label: TextView
    }

    companion object {
        const val DEFAULT_TITLE = "Tab baru"
        const val HOME = "https://duckduckgo.com"
        val ADS = listOf("doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
            "adnxs.com", "taboola.com", "outbrain.com", "criteo.com", "popads.net", "popcash.net",
            "propellerads.com", "adsterra.com", "exoclick.com", "amazon-adsystem.com", "scorecardresearch.com")
        const val SEL = 0xFFCFE0FF.toInt()
        const val UNSEL = 0xFFEEEEEE.toInt()
        val EXTS = listOf(".mp4", ".webm", ".m3u8", ".mkv", ".mov", ".m4v")
        val BLOCKED = listOf("youtube.com", "youtu.be", "googlevideo.com", "youtube-nocookie.com")
        const val JS = "(function(){var r=[];document.querySelectorAll('video,audio,source').forEach(function(e){" +
            "var s=e.currentSrc||e.src;if(s&&s.indexOf('http')===0)r.push(s)});return JSON.stringify(r)})()"
        const val LEGAL = "Mengunduh video bisa melanggar hak cipta dan ketentuan layanan situs asalnya.\n\n" +
            "Gunakan hanya untuk video milikmu sendiri atau yang pemiliknya sudah memberi izin " +
            "(misalnya file sumber untuk kampanye clipping).\n\n" +
            "Jangan mengunggah ulang atau menyebarkan video yang tidak untuk publik. " +
            "Semua tanggung jawab ada padamu sebagai pengguna.\n\n" +
            "Aplikasi ini tidak mendukung YouTube. Minta file sumber ke kreator."
    }

    private val tabs = mutableListOf<Tab>()
    private var current: Tab? = null
    private lateinit var content: FrameLayout
    private lateinit var strip: LinearLayout
    private lateinit var urlBar: EditText
    private lateinit var dlBtn: Button
    private lateinit var bar: ProgressBar
    private var legalOk = false
    private val ui = Handler(Looper.getMainLooper())

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Downloads.init(applicationContext)
        wipe()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.WHITE)
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
        }
        urlBar = EditText(this).apply {
            hint = "Cari atau ketik alamat"
            setSingleLine()
            textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    go(v.text.toString())
                    true
                } else false
            }
        }
        top.addView(urlBar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        fun btn(t: String, f: (View) -> Unit): Button = Button(this).apply {
            text = t
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { f(it) }
        }
        top.addView(btn("＋") { createTab(HOME) }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(44)))
        dlBtn = btn("⬇ 0") { showMedia() }
        top.addView(dlBtn, LinearLayout.LayoutParams(WRAP_CONTENT, dp(44)))
        top.addView(btn("⋮") { showMenu(it) }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(44)))
        root.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scroll.addView(strip)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        root.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(3)))

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        setContentView(root)
        createTab(HOME)
    }

    // ---------- Tab ----------

    @SuppressLint("SetJavaScriptEnabled")
    private fun createTab(url: String) {
        val wv = WebView(this)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, false)
        val tab = Tab(wv)

        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(6), dp(6))
        }
        val label = TextView(this).apply {
            text = tab.title
            maxWidth = dp(120)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            textSize = 13f
            setTextColor(Color.BLACK)
        }
        val close = TextView(this).apply {
            text = "  ✕"
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setOnClickListener { closeTab(tab) }
        }
        chip.addView(label)
        chip.addView(close)
        chip.setOnClickListener { select(tab) }
        tab.chip = chip
        tab.label = label

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val s = r.url.scheme ?: return true
                return !(s == "http" || s == "https")
            }

            override fun onPageStarted(v: WebView, u: String, f: Bitmap?) {
                tab.url = u
                tab.media.clear()
                if (tab === current) {
                    if (!urlBar.hasFocus()) urlBar.setText(u)
                    refreshBadge()
                }
                if (isBlocked(u) && !tab.warned) {
                    tab.warned = true
                    Toast.makeText(
                        this@MainActivity,
                        "YouTube tidak didukung. Minta file sumber ke kreator.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            override fun onPageFinished(v: WebView, u: String) {
                scan(tab)
                ui.postDelayed({ scan(tab) }, 3000)
            }

            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                val u = r.url.toString()
                val h = r.url.host ?: ""
                if (!r.isForMainFrame && ADS.any { h == it || h.endsWith(".$it") })
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                if (looksLikeMedia(u)) runOnUiThread { addMedia(tab, u) }
                return null
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) {
                if (tab === current) {
                    bar.progress = p
                    bar.visibility = if (p in 1..99) View.VISIBLE else View.GONE
                }
            }

            override fun onReceivedTitle(v: WebView, t: String?) {
                tab.title = t ?: ""
                label.text = if (tab.title.isBlank()) "Tab" else tab.title
            }
        }
        wv.setDownloadListener { dUrl, _, _, mime, _ ->
            if (mime.startsWith("video/") || looksLikeMedia(dUrl)) {
                confirmLegal { startDl(tab, dUrl) }
            } else {
                Toast.makeText(this, "Sedot hanya mengunduh video.", Toast.LENGTH_SHORT).show()
            }
        }

        tabs.add(tab)
        content.addView(wv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        strip.addView(chip)
        select(tab)
        wv.loadUrl(url)
    }

    private fun select(t: Tab) {
        current = t
        for (x in tabs) {
            x.web.visibility = if (x === t) View.VISIBLE else View.GONE
            x.chip.setBackgroundColor(if (x === t) SEL else UNSEL)
        }
        urlBar.setText(t.url)
        bar.visibility = View.GONE
        refreshBadge()
    }

    private fun closeTab(t: Tab) {
        if (tabs.size == 1) {
            t.web.loadUrl(HOME)
            return
        }
        val idx = tabs.indexOf(t)
        tabs.remove(t)
        content.removeView(t.web)
        strip.removeView(t.chip)
        t.web.destroy()
        if (current === t) select(tabs[minOf(idx, tabs.size - 1)])
    }

    private fun refreshBadge() {
        dlBtn.text = "⬇ ${current?.media?.size ?: 0}"
    }

    // ---------- Deteksi video ----------

    private fun isBlocked(u: String): Boolean {
        val host = Uri.parse(u).host?.lowercase() ?: return false
        return BLOCKED.any { host == it || host.endsWith(".$it") }
    }

    private fun looksLikeMedia(u: String): Boolean {
        if (!u.startsWith("http") || isBlocked(u)) return false
        val p = u.substringBefore('?').substringBefore('#').lowercase()
        return EXTS.any { p.endsWith(it) }
    }

    private fun addMedia(t: Tab, u: String) {
        if (!tabs.contains(t)) return
        if (t.media.add(u) && t === current) refreshBadge()
    }

    private fun scan(t: Tab) {
        if (!tabs.contains(t) || isBlocked(t.url)) return
        t.web.evaluateJavascript(JS) { v ->
            try {
                val s = JSONTokener(v).nextValue()
                if (s is String) {
                    val a = JSONArray(s)
                    for (i in 0 until a.length()) {
                        val u = a.getString(i)
                        if (!isBlocked(u)) addMedia(t, u)
                    }
                }
            } catch (e: Exception) {
            }
        }
    }

    // ---------- Dialog ----------

    private fun confirmLegal(onOk: () -> Unit) {
        if (legalOk) {
            onOk()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("⚠ Peringatan legalitas")
            .setMessage(LEGAL)
            .setPositiveButton("Saya mengerti, lanjut") { _, _ ->
                legalOk = true
                onOk()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showMedia() {
        val t = current ?: return
        val list = t.media.toList()
        val b = AlertDialog.Builder(this).setTitle("Video terdeteksi (${list.size})")
        b.setPositiveButton("Unduh halaman ini") { _, _ -> confirmLegal { startDl(t, t.url) } }
        if (list.isEmpty()) {
            b.setMessage("Tekan Unduh halaman ini. Untuk TikTok/Instagram, buka dulu halaman videonya.")
        } else {
            b.setItems(list.map { labelFor(it) }.toTypedArray()) { _, i ->
                confirmLegal { startDl(t, list[i]) }
            }
        }
        b.setNeutralButton("Unduhan (${Downloads.items.size})") { _, _ -> showDownloads() }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun labelFor(u: String): String {
        val p = Uri.parse(u)
        return "${(p.lastPathSegment ?: u).take(45)}\n${p.host ?: ""}"
    }

    private fun startDl(t: Tab, url: String) {
        if (isBlocked(url)) {
            Toast.makeText(this, "YouTube tidak didukung.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!url.startsWith("http")) return
        Downloads.start(this, url, if (url == t.url) null else t.url.ifBlank { null })
        Toast.makeText(this, "Unduhan dimulai", Toast.LENGTH_SHORT).show()
        showDownloads()
    }

    private fun showDownloads() {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val sv = ScrollView(this).apply { addView(list) }
        fun render() {
            list.removeAllViews()
            if (Downloads.items.isEmpty()) {
                list.addView(TextView(this).apply { text = "Belum ada unduhan." })
            }
            for (item in Downloads.items.reversed()) list.addView(row(item) { render() })
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Unduhan")
            .setView(sv)
            .setNegativeButton("Tutup", null)
            .create()
        Downloads.listener = { render() }
        dlg.setOnDismissListener { Downloads.listener = null }
        render()
        dlg.show()
    }

    private fun row(item: Item, rerender: () -> Unit): View {
        val l = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        l.addView(TextView(this).apply {
            text = item.name
            textSize = 14f
            maxLines = 2
            setTextColor(Color.BLACK)
        })
        l.addView(TextView(this).apply {
            text = item.status()
            textSize = 12f
            setTextColor(0xFF555555.toInt())
        })
        val running = item.state == St.RUNNING || item.state == St.QUEUED
        l.addView(Button(this).apply {
            isAllCaps = false
            text = if (running) "Batal" else "Hapus dari daftar"
            setOnClickListener {
                if (running) Downloads.cancel(item) else {
                    Downloads.items.remove(item)
                    rerender()
                }
            }
        })
        return l
    }

    private fun showMenu(anchor: View) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 0, "Perbarui yt-dlp")
        pm.menu.add(0, 2, 1, "Unduhan")
        pm.menu.add(0, 3, 2, "Legalitas & tentang")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> Downloads.update { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                2 -> showDownloads()
                3 -> AlertDialog.Builder(this).setTitle("Legalitas")
                    .setMessage(LEGAL).setPositiveButton("OK", null).show()
            }
            true
        }
        pm.show()
    }

    private fun wipe() {
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        WebView(this).apply { clearCache(true); destroy() }
    }

    // ---------- Navigasi ----------

    private fun go(raw: String) {
        val s = raw.trim()
        if (s.isEmpty()) return
        val u = when {
            s.startsWith("http://") || s.startsWith("https://") -> s
            !s.contains(' ') && s.contains('.') -> "https://$s"
            else -> "https://duckduckgo.com/?q=" + URLEncoder.encode(s, "UTF-8")
        }
        current?.web?.loadUrl(u)
        urlBar.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(urlBar.windowToken, 0)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val t = current
        when {
            t != null && t.web.canGoBack() -> t.web.goBack()
            tabs.size > 1 && t != null -> closeTab(t)
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        Downloads.listener = null
        tabs.forEach { it.web.destroy() }
        if (isFinishing) wipe()
        super.onDestroy()
    }
}
