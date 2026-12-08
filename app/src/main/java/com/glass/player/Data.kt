package com.glass.player

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val uri: Uri,
    val coverPath: String? = null
) {
    fun toMediaItem(): MediaItem {
        val art = if (coverPath != null) Uri.fromFile(File(coverPath))
        else Uri.parse("content://media/external/audio/albumart/$albumId")
        return MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title).setArtist(artist).setAlbumTitle(album)
                    .setArtworkUri(art).build()
            ).build()
    }
}

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)

    var minSeconds: Int
        get() = sp.getInt("min", 30)
        set(v) { sp.edit().putInt("min", v).apply() }
    var speed: Float
        get() = sp.getFloat("speed", 1f)
        set(v) { sp.edit().putFloat("speed", v).apply() }
    var skipSilence: Boolean
        get() = sp.getBoolean("skip", false)
        set(v) { sp.edit().putBoolean("skip", v).apply() }
    var eqOn: Boolean
        get() = sp.getBoolean("eqOn", false)
        set(v) { sp.edit().putBoolean("eqOn", v).apply() }
    var bands: String
        get() = sp.getString("bands", "") ?: ""
        set(v) { sp.edit().putString("bands", v).apply() }
    var bass: Int
        get() = sp.getInt("bass", 0)
        set(v) { sp.edit().putInt("bass", v).apply() }
    var virt: Int
        get() = sp.getInt("virt", 0)
        set(v) { sp.edit().putInt("virt", v).apply() }

    // ---- resume state ----
    var lastId: Long
        get() = sp.getLong("lastId", -1L)
        set(v) { sp.edit().putLong("lastId", v).apply() }
    var lastPos: Long
        get() = sp.getLong("lastPos", 0L)
        set(v) { sp.edit().putLong("lastPos", v).apply() }
    var wasPlaying: Boolean
        get() = sp.getBoolean("wasPlaying", false)
        set(v) { sp.edit().putBoolean("wasPlaying", v).apply() }
    var shuffle: Boolean
        get() = sp.getBoolean("shuffle", false)
        set(v) { sp.edit().putBoolean("shuffle", v).apply() }
    var repeatMode: Int
        get() = sp.getInt("repeatMode", 0)
        set(v) { sp.edit().putInt("repeatMode", v).apply() }
}

/** User edits of a song: title / artist / album text and a custom cover image file. */
data class Override(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val cover: String? = null
) {
    val isEmpty: Boolean get() = title == null && artist == null && album == null && cover == null
}

class OverrideStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("overrides", Context.MODE_PRIVATE)
    private val map = HashMap<Long, Override>()

    init {
        try {
            val root = JSONObject(sp.getString("data", "{}") ?: "{}")
            for (k in root.keys()) {
                val j = root.getJSONObject(k)
                fun s(key: String): String? = j.optString(key, "").takeIf { it.isNotEmpty() }
                map[k.toLong()] = Override(s("t"), s("a"), s("al"), s("c"))
            }
        } catch (e: Exception) {
        }
    }

    fun get(id: Long): Override? = map[id]

    fun put(id: Long, o: Override) {
        if (o.isEmpty) map.remove(id) else map[id] = o
        val root = JSONObject()
        for ((k, v) in map) {
            val j = JSONObject()
            v.title?.let { j.put("t", it) }
            v.artist?.let { j.put("a", it) }
            v.album?.let { j.put("al", it) }
            v.cover?.let { j.put("c", it) }
            root.put(k.toString(), j)
        }
        sp.edit().putString("data", root.toString()).apply()
    }

    fun apply(s: Song): Song {
        val o = map[s.id] ?: return s
        return s.copy(
            title = o.title ?: s.title, artist = o.artist ?: s.artist,
            album = o.album ?: s.album, coverPath = o.cover
        )
    }
}

object MusicRepository {
    fun load(ctx: Context, minMs: Long): List<Song> {
        val out = ArrayList<Song>()
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION
        )
        val sel = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
        try {
            ctx.contentResolver.query(
                base, proj, sel, arrayOf(minMs.toString()),
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val artist = c.getString(2)?.takeIf { it != "<unknown>" } ?: "Unknown artist"
                    out += Song(
                        id, c.getString(1) ?: "Unknown", artist,
                        c.getString(3) ?: "Unknown album", c.getLong(4), c.getLong(5),
                        ContentUris.withAppendedId(base, id)
                    )
                }
            }
        } catch (e: SecurityException) {
        }
        return out
    }
}

object CoverLoader {
    private val cache = object : LruCache<Long, Bitmap>(40 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }
    private var noCover: Bitmap? = null
    private var noCoverTried = false

    fun peek(id: Long): Bitmap? = cache.get(id)
    fun invalidate(id: Long) { cache.remove(id) }

    suspend fun load(ctx: Context, s: Song): Bitmap? = withContext(Dispatchers.IO) {
        cache.get(s.id) ?: run {
            var b: Bitmap? = null
            val custom = s.coverPath
            if (custom != null) b = decodeFile(custom)
            if (b == null && Build.VERSION.SDK_INT >= 29) {
                b = try {
                    ctx.contentResolver.loadThumbnail(s.uri, Size(480, 480), null)
                } catch (e: Exception) {
                    null
                }
            }
            if (b == null) b = embedded(ctx, s)
            if (b == null) b = noCover(ctx)   // assets/no_cover.png
            b?.also { cache.put(s.id, it) }
        }
    }

    private fun sampleFor(w: Int, h: Int): Int {
        var s = 1
        while (w / (s * 2) >= 480 && h / (s * 2) >= 480) s *= 2
        return s
    }

    private fun decodeFile(path: String): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sampleFor(o.outWidth, o.outHeight) })
    } catch (e: Exception) {
        null
    }

    @Synchronized
    private fun noCover(ctx: Context): Bitmap? {
        if (noCover == null && !noCoverTried) {
            noCoverTried = true
            noCover = try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.assets.open("no_cover.png").use { BitmapFactory.decodeStream(it, null, o) }
                ctx.assets.open("no_cover.png").use {
                    BitmapFactory.decodeStream(it, null,
                        BitmapFactory.Options().apply { inSampleSize = sampleFor(o.outWidth, o.outHeight) })
                }
            } catch (e: Exception) {
                null
            }
        }
        return noCover
    }

    private fun embedded(ctx: Context, s: Song): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, s.uri)
            r.embeddedPicture?.let { bytes ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sampleFor(o.outWidth, o.outHeight) })
            }
        } catch (e: Exception) {
            null
        } finally {
            r.release()
        }
    }
}
