package app.musaclio

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** What the update feed (version.json) describes: the newest build on offer. */
data class UpdateFeed(
    val versionCode: Int,
    val versionName: String,
    /** Absolute URL of the APK to download. */
    val apkUrl: String,
    val notes: String
)

/**
 * The in-app updater's plumbing: turn the user's update-source text into a
 * feed URL, fetch and parse the feed, and download an APK with progress.
 * Plain HttpURLConnection — no new dependencies. All calls block; callers
 * run them on a background thread.
 */
object Updater {

    /**
     * The source may be a folder/base URL or a direct link to the JSON.
     * A value ending in .json is used as-is; anything else gets
     * "version.json" appended. Blank means updates are off.
     */
    fun feedUrl(source: String): String? {
        val s = source.trim()
        if (s.isEmpty()) return null
        return if (s.endsWith(".json")) s else s.trimEnd('/') + "/version.json"
    }

    /** Fetches and parses the feed at [feedUrl]. Throws on any failure. */
    fun fetchFeed(feedUrl: String): UpdateFeed {
        val o = JSONObject(httpGetText(feedUrl))
        val apk = o.getString("apk")
        // The apk field is either an absolute URL or a file name resolved
        // against the folder the feed itself lives in.
        val apkUrl = if (apk.startsWith("http://") || apk.startsWith("https://")) {
            apk
        } else {
            feedUrl.substringBeforeLast('/') + "/" + apk.trimStart('/')
        }
        return UpdateFeed(
            versionCode = o.getInt("versionCode"),
            versionName = o.optString("versionName", ""),
            apkUrl = apkUrl,
            notes = o.optString("notes", "")
        )
    }

    /**
     * Downloads [url] to [dest], reporting percent progress (0-100) when the
     * server gives a length. [isCancelled] is polled between chunks; a true
     * result aborts with InterruptedException.
     */
    fun downloadApk(
        url: String,
        dest: File,
        onProgress: (Int) -> Unit,
        isCancelled: () -> Boolean
    ) {
        val conn = open(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw Exception("HTTP $code")
            val total = conn.contentLength
            conn.inputStream.use { ins ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    var lastPct = -1
                    while (true) {
                        if (isCancelled()) throw InterruptedException("cancelled")
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        if (total > 0) {
                            val pct = (read * 100 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpGetText(url: String): String {
        val conn = open(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw Exception("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "MusaClio-Updater")
        return c
    }
}
