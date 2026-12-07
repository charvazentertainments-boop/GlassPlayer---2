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

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val uri: Uri
) {
    fun toMediaItem(): MediaItem = MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(Uri.parse("content://media/external/audio/albumart/$albumId"))
                .build()
        ).build()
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
    var volume: Float
        get() = sp.getFloat("volume", 1f)
        set(v) { sp.edit().putFloat("volume", v.coerceIn(0f, 1f)).apply() }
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

    fun peek(id: Long): Bitmap? = cache.get(id)

    suspend fun load(ctx: Context, s: Song): Bitmap? = withContext(Dispatchers.IO) {
        cache.get(s.id) ?: run {
            var b: Bitmap? = null
            if (Build.VERSION.SDK_INT >= 29) {
                b = try {
                    ctx.contentResolver.loadThumbnail(s.uri, Size(480, 480), null)
                } catch (e: Exception) {
                    null
                }
            }
            if (b == null) b = embedded(ctx, s)
            b?.also { cache.put(s.id, it) }
        }
    }

    private fun embedded(ctx: Context, s: Song): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, s.uri)
            r.embeddedPicture?.let { bytes ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                var sample = 1
                while (o.outWidth / (sample * 2) >= 480 && o.outHeight / (sample * 2) >= 480) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample })
            }
        } catch (e: Exception) {
            null
        } finally {
            r.release()
        }
    }
}
