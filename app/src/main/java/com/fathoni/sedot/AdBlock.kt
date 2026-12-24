package com.fathoni.sedot

import android.content.Context
import java.io.File
import java.net.URL
import kotlin.concurrent.thread

object AdBlock {
    private val base = setOf("doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "google-analytics.com", "adnxs.com", "taboola.com", "outbrain.com", "criteo.com", "popads.net",
        "popcash.net", "propellerads.com", "adsterra.com", "exoclick.com", "amazon-adsystem.com")

    @Volatile private var hosts: Set<String> = base
    private var started = false

    // daftar blokir publik StevenBlack, diperbarui tiap 7 hari
    fun load(c: Context) {
        if (started) return
        started = true
        thread {
            val f = File(c.filesDir, "hosts.txt")
            fun read() {
                if (f.exists()) hosts = base + f.readLines()
                    .filter { it.startsWith("0.0.0.0 ") }
                    .map { it.substring(8).substringBefore(' ').trim() }
            }
            try {
                read()
                if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 7 * 86400000L) {
                    val tmp = File(c.filesDir, "hosts.tmp")
                    URL("https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts")
                        .openStream().use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    tmp.renameTo(f)
                    read()
                }
            } catch (e: Exception) {
            }
        }
    }

    fun blocked(host: String): Boolean {
        var h = host.lowercase()
        while (h.contains('.')) {
            if (h in hosts) return true
            h = h.substringAfter('.')
        }
        return false
    }

    // sembunyikan kotak iklan, dan lompati iklan video YouTube
    const val JS = """(function(){if(window.__ab)return;window.__ab=1;
var s=document.createElement('style');
s.textContent='.adsbygoogle,[id^="google_ads"],[id^="div-gpt-ad"],ytm-promoted-sparkles-web-renderer,ytm-companion-slot,ytd-ad-slot-renderer{display:none!important}';
document.documentElement.appendChild(s);
if(/(^|\.)youtube\.com$/.test(location.hostname))setInterval(function(){
var b=document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');if(b)b.click();
var v=document.querySelector('.ad-showing video');if(v&&isFinite(v.duration))v.currentTime=v.duration;
},500)})()"""
}
