package com.glass.player

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One search result of an online catalog. */
data class WebTrack(
    val id: String,           // "jm123" or "ia<identifier>"
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Int,
    val source: String,       // "Jamendo" | "Internet Archive"
    val license: String,
    val audioUrl: String,     // Jamendo: direct file; Internet Archive: resolved at download time
    val imageUrl: String?,
    val pageUrl: String = "",                       // "Store" results: page in the official store
    val fallbackUrls: List<String> = emptyList()    // other official addresses of the same file
)

class DlState(val progress: Float = 0f, val done: Boolean = false, val error: String? = null)

/**
 * Online music search + download. Only catalogs whose tracks are free to download
 * (Jamendo: Creative Commons music, Internet Archive: items that carry a license) are used.
 */
object WebMusic {
    private val io = Executors.newFixedThreadPool(4).asCoroutineDispatcher()
    private val images = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    class Saved(val uri: Uri, val title: String)
    private class RemoteFile(val url: String, val title: String, val ext: String)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun encPath(s: String) = s.split('/').joinToString("/") { enc(it).replace("+", "%20") }

    private fun open(url: String, ms: Int = 20000): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = ms
        c.readTimeout = ms
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "GlassPlayer/2.0 (Android)")
        return c
    }

    private fun getText(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) throw IOException("Server answered ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    fun licenseLabel(u: String?): String {
        if (u.isNullOrBlank()) return "License unknown"
        val s = u.lowercase()
        return when {
            "publicdomain/zero" in s -> "CC0"
            "publicdomain" in s -> "Public domain"
            "creativecommons.org/licenses/" in s -> {
                val p = s.substringAfter("/licenses/").trim('/').split('/')
                "CC " + p[0].uppercase() + (p.getOrNull(1)?.let { " $it" } ?: "")
            }
            else -> "See license"
        }
    }

    // ------------------------------------------------------------------ search
    private fun norm(s: String) = s.lowercase().replace('ي', 'ی').replace('ك', 'ک').replace('\u200c', ' ')
        .replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()

    /** Keeps only results that contain every searched word, best title matches first. */
    private fun List<WebTrack>.relevant(q: String): List<WebTrack> {
        val query = norm(q)
        val words = query.split(' ').filter { it.isNotEmpty() }
        return mapNotNull { t ->
            val title = norm(t.title)
            val all = norm("${t.title} ${t.artist} ${t.album}")
            if (words.any { !all.contains(it) }) return@mapNotNull null
            var score = words.count { title.contains(it) } * 5
            score += when {
                title == query -> 100
                title.startsWith(query) -> 60
                title.contains(query) -> 40
                else -> 0
            }
            t to score
        }.sortedByDescending { it.second }.map { it.first }
    }

    private fun jamendo(clientId: String, filter: String): List<WebTrack> {
        val url = "https://api.jamendo.com/v3.0/tracks/?client_id=${enc(clientId)}&format=json&limit=50" +
            "&imagesize=200&audioformat=mp32&$filter"
        val root = JSONObject(getText(url))
        root.optJSONObject("headers")?.let { h ->
            if (h.optString("status") == "failed") throw IOException(h.optString("error_message", "Jamendo refused the request"))
        }
        val arr = root.optJSONArray("results") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            // only tracks whose artist allows downloading
            .filter { it.optBoolean("audiodownload_allowed", false) }
            .map { t ->
                val id = t.optString("id")
                WebTrack(
                    id = "jm$id",
                    title = t.optString("name"),
                    artist = t.optString("artist_name"),
                    album = t.optString("album_name"),
                    durationSec = t.optInt("duration"),
                    source = "Jamendo",
                    license = licenseLabel(t.optString("license_ccurl")),
                    audioUrl = t.optString("audiodownload"),
                    imageUrl = t.optString("image").takeIf { it.isNotEmpty() },
                    fallbackUrls = listOf(
                        "https://api.jamendo.com/v3.0/tracks/file/?client_id=${enc(clientId)}&id=$id&audioformat=mp32&action=download",
                        t.optString("audio")
                    ).filter { it.isNotEmpty() }
                )
            }
    }

    suspend fun searchJamendo(clientId: String, q: String): List<WebTrack> = withContext(io) {
        (jamendo(clientId, "namesearch=${enc(q)}") + jamendo(clientId, "search=${enc(q)}"))
            .distinctBy { it.id }.relevant(q)
    }

    private fun firstText(v: Any?): String = when (v) {
        is JSONArray -> if (v.length() > 0) v.optString(0) else ""
        null -> ""
        else -> v.toString()
    }

    suspend fun searchArchive(q: String): List<WebTrack> = withContext(io) {
        val words = norm(q).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return@withContext emptyList<WebTrack>()
        // every word must be in the title or the creator; no audiobooks / radio shows; only licensed items
        val query = words.joinToString(" AND ") { "(title:$it OR creator:$it)" } +
            " AND mediatype:audio AND licenseurl:[* TO *]" +
            " AND NOT collection:(librivoxaudio OR oldtimeradio OR audio_bookspoetry OR podcasts OR radioprograms)"
        val url = "https://archive.org/advancedsearch.php?q=${enc(query)}" +
            "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=licenseurl" +
            "&rows=40&page=1&output=json&sort%5B%5D=downloads+desc"
        val docs = JSONObject(getText(url)).optJSONObject("response")?.optJSONArray("docs") ?: JSONArray()
        (0 until docs.length()).map { docs.getJSONObject(it) }.map { d ->
            val ident = d.optString("identifier")
            WebTrack(
                id = "ia$ident",
                title = firstText(d.opt("title")).ifBlank { ident },
                artist = firstText(d.opt("creator")),
                album = "",
                durationSec = 0,
                source = "Internet Archive",
                license = licenseLabel(firstText(d.opt("licenseurl"))),
                audioUrl = "",
                imageUrl = "https://archive.org/services/img/$ident"
            )
        }.relevant(q)
    }

    /** Accurate catalog of commercial music (Apple's public search). Opens the official page; no download. */
    suspend fun searchStore(q: String): List<WebTrack> = withContext(io) {
        val url = "https://itunes.apple.com/search?term=${enc(q)}&media=music&entity=song&limit=30"
        val arr = JSONObject(getText(url)).optJSONArray("results") ?: JSONArray()
        (0 until arr.length()).map { arr.getJSONObject(it) }.map { t ->
            WebTrack(
                id = "it" + t.optString("trackId"),
                title = t.optString("trackName"),
                artist = t.optString("artistName"),
                album = t.optString("collectionName"),
                durationSec = (t.optLong("trackTimeMillis") / 1000).toInt(),
                source = "Store",
                license = t.optString("collectionName"),
                audioUrl = "",
                imageUrl = t.optString("artworkUrl100").takeIf { it.isNotEmpty() },
                pageUrl = t.optString("trackViewUrl")
            )
        }
    }

    // ------------------------------------------------------------------ images
    fun cachedImage(url: String?): Bitmap? = if (url == null) null else images.get(url)

    suspend fun image(url: String): Bitmap? = withContext(io) {
        images.get(url) ?: try {
            val c = open(url, 12000)
            try {
                c.inputStream.use { BitmapFactory.decodeStream(it) }?.also { images.put(url, it) }
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            null
        }
    }

    suspend fun downloadImage(url: String, dest: File): String? = withContext(io) {
        try {
            dest.parentFile?.mkdirs()
            val c = open(url, 15000)
            try {
                c.inputStream.use { i -> FileOutputStream(dest).use { o -> i.copyTo(o) } }
            } finally {
                c.disconnect()
            }
            dest.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ download
    private fun archiveFiles(t: WebTrack): List<RemoteFile> {
        val ident = t.id.removePrefix("ia")
        val files = JSONObject(getText("https://archive.org/metadata/${enc(ident)}")).optJSONArray("files")
            ?: throw IOException("No files in this item")
        val all = (0 until files.length()).map { files.getJSONObject(it) }
        var chosen = all.filter { it.optString("name").endsWith(".mp3", true) }
        val vbr = chosen.filter { it.optString("format").contains("VBR", true) }
        if (vbr.isNotEmpty()) chosen = vbr
        if (chosen.isEmpty()) chosen = all.filter { it.optString("name").endsWith(".ogg", true) }
        if (chosen.isEmpty()) throw IOException("No audio files in this item")
        return chosen.sortedBy { it.optString("name") }.take(40).map { f ->
            val name = f.getString("name")
            RemoteFile(
                "https://archive.org/download/${enc(ident)}/${encPath(name)}",
                f.optString("title").ifBlank { name.substringBeforeLast('.') },
                name.substringAfterLast('.').lowercase()
            )
        }
    }

    private fun mimeFor(ext: String) = when (ext) {
        "mp3" -> "audio/mpeg"
        "ogg", "oga" -> "audio/ogg"
        "flac" -> "audio/flac"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/x-wav"
        else -> "audio/mpeg"
    }

    private fun clean(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").trim()

    /** Downloads the track (or every audio file of an Internet Archive item) into Music/GlassPlayer. */
    suspend fun download(ctx: Context, t: WebTrack, onProgress: (Float) -> Unit): List<Saved> = withContext(io) {
        val files = if (t.source == "Jamendo") {
            if (t.audioUrl.isEmpty()) throw IOException("The artist does not allow downloading this track")
            listOf(RemoteFile(t.audioUrl, t.title, "mp3"))
        } else archiveFiles(t)
        val out = ArrayList<Saved>()
        var failure: IOException? = null
        files.forEachIndexed { i, f ->
            val urls = listOf(f.url) + if (t.source == "Jamendo") t.fallbackUrls else emptyList()
            try {
                val uri = saveFirstWorking(ctx, urls, f, t) { p -> onProgress((i + p) / files.size) }
                out += Saved(uri, f.title)
            } catch (e: IOException) {
                failure = e   // keep the other files of an album
            }
        }
        if (out.isEmpty()) throw failure ?: IOException("Download failed")
        out
    }

    private fun saveFirstWorking(
        ctx: Context, urls: List<String>, f: RemoteFile, t: WebTrack, progress: (Float) -> Unit
    ): Uri {
        var last: IOException? = null
        for (u in urls) {
            for (attempt in 0 until 2) {
                try {
                    return saveFile(ctx, RemoteFile(u, f.title, f.ext), t, progress)
                } catch (e: IOException) {
                    last = e
                    Thread.sleep(900)
                }
            }
        }
        throw last ?: IOException("Download failed")
    }

    /** Follows redirects, also between http and https (which the system does not do by itself). */
    private fun openFollow(url: String): HttpURLConnection {
        var current = url
        for (i in 0 until 6) {
            val c = open(current, 30000)
            if (c.responseCode !in listOf(301, 302, 303, 307, 308)) return c
            val next = c.getHeaderField("Location") ?: return c
            c.disconnect()
            current = URL(URL(current), next).toString().replaceFirst("http://", "https://")
        }
        throw IOException("Too many redirects")
    }

    private fun saveFile(ctx: Context, f: RemoteFile, t: WebTrack, progress: (Float) -> Unit): Uri {
        val base = clean(if (t.artist.isBlank()) f.title else "${t.artist} - ${f.title}").take(90)
        val name = "$base.${f.ext}"
        val mime = mimeFor(f.ext)
        val c = openFollow(f.url)
        var dest: Uri? = null
        try {
            if (c.responseCode !in 200..299) throw IOException("Server answered ${c.responseCode}")
            val type = c.contentType ?: ""
            if (type.startsWith("text/") || type.contains("json") || type.contains("xml"))
                throw IOException("The server did not return an audio file")
            val total = c.contentLengthLong
            val resolver = ctx.contentResolver
            val sink: OutputStream
            var legacy: File? = null
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                    put(MediaStore.Audio.Media.MIME_TYPE, mime)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/GlassPlayer")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                dest = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)
                    ?: throw IOException("Cannot create the file")
                sink = resolver.openOutputStream(dest) ?: throw IOException("Cannot open the file")
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "GlassPlayer")
                dir.mkdirs()
                var file = File(dir, name)
                var n = 1
                while (file.exists()) file = File(dir, "$base ($n).${f.ext}").also { n++ }
                legacy = file
                sink = FileOutputStream(file)
            }
            c.inputStream.use { input ->
                sink.use { out ->
                    val buf = ByteArray(32 * 1024)
                    var done = 0L
                    var last = 0f
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = done.toFloat() / total
                            if (p - last > 0.02f) { last = p; progress(p) }
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                resolver.update(dest!!, v, null, null)
                return dest!!
            }
            // Android 9 and older: let the media scanner register the file and give us its content uri
            val latch = CountDownLatch(1)
            var scanned: Uri? = null
            MediaScannerConnection.scanFile(ctx, arrayOf(legacy!!.absolutePath), arrayOf(mime)) { _, u -> scanned = u; latch.countDown() }
            latch.await(8, TimeUnit.SECONDS)
            return scanned ?: throw IOException("The file was saved but could not be registered")
        } catch (e: Exception) {
            dest?.let { try { ctx.contentResolver.delete(it, null, null) } catch (x: Exception) { } }
            throw e
        } finally {
            c.disconnect()
        }
    }
}
