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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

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

fun emptySong(key: Long) = Song(-1000L - key, "", "", "", 0L, 0L, Uri.EMPTY)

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

    // ---- list preferences ----
    /** 0 = cards, 1 = rows without images */
    var viewMode: Int
        get() = sp.getInt("viewMode", 0)
        set(v) { sp.edit().putInt("viewMode", v).apply() }
    /** 0 = A-Z, 1 = recently played, 2 = most played */
    var sortMode: Int
        get() = sp.getInt("sortMode", 0)
        set(v) { sp.edit().putInt("sortMode", v).apply() }

    // ---- profile / lock screen ----
    var profileName: String
        get() = sp.getString("profileName", "") ?: ""
        set(v) { sp.edit().putString("profileName", v).apply() }
    var profilePhoto: String
        get() = sp.getString("profilePhoto", "") ?: ""
        set(v) { sp.edit().putString("profilePhoto", v).apply() }
    var lockScreen: Boolean
        get() = sp.getBoolean("lockScreen", false)
        set(v) { sp.edit().putBoolean("lockScreen", v).apply() }

    // ---- online music ----
    var jamendoId: String
        get() = sp.getString("jamendoId", "") ?: ""
        set(v) { sp.edit().putString("jamendoId", v).apply() }
    /** 0 = Jamendo, 1 = Internet Archive */
    var webSource: Int
        get() = sp.getInt("webSource", 0)
        set(v) { sp.edit().putInt("webSource", v).apply() }
}

// ============================================================ song edits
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
        save()
    }

    fun purge(ids: Set<Long>) {
        ids.forEach { map.remove(it) }
        save()
    }

    private fun save() {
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

// ============================================================ playlists
data class Playlist(val id: Long, val name: String, val songIds: List<Long>)

class PlaylistStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("playlists", Context.MODE_PRIVATE)
    var lists by mutableStateOf<List<Playlist>>(emptyList()); private set

    init {
        try {
            val arr = JSONArray(sp.getString("data", "[]") ?: "[]")
            lists = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val ids = o.getJSONArray("s")
                Playlist(o.getLong("id"), o.getString("n"), (0 until ids.length()).map { ids.getLong(it) })
            }
        } catch (e: Exception) {
        }
    }

    private fun commit(l: List<Playlist>) {
        lists = l
        val arr = JSONArray()
        for (p in l) {
            val o = JSONObject()
            o.put("id", p.id)
            o.put("n", p.name)
            val ids = JSONArray()
            p.songIds.forEach { ids.put(it) }
            o.put("s", ids)
            arr.put(o)
        }
        sp.edit().putString("data", arr.toString()).apply()
    }

    fun create(name: String, songIds: List<Long> = emptyList()): Long {
        val id = System.currentTimeMillis()
        commit(lists + Playlist(id, name.trim(), songIds.distinct()))
        return id
    }

    fun rename(id: Long, name: String) = commit(lists.map { if (it.id == id) it.copy(name = name.trim()) else it })
    fun delete(id: Long) = commit(lists.filter { it.id != id })
    fun add(id: Long, ids: List<Long>) =
        commit(lists.map { if (it.id == id) it.copy(songIds = (it.songIds + ids).distinct()) else it })
    fun remove(id: Long, ids: Set<Long>) =
        commit(lists.map { if (it.id == id) it.copy(songIds = it.songIds.filter { s -> s !in ids }) else it })
    fun purge(ids: Set<Long>) = commit(lists.map { it.copy(songIds = it.songIds.filter { s -> s !in ids }) })
}

// ============================================================ listening statistics
class SongStat(var count: Int = 0, var last: Long = 0L, var ms: Long = 0L)

class StatsStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("stats", Context.MODE_PRIVATE)
    val songs = HashMap<Long, SongStat>()
    var totalMs = 0L
    var totalPlays = 0
    private val days = HashMap<String, Long>()
    private var dirty = false
    private val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    init {
        try {
            val root = JSONObject(sp.getString("data", "{}") ?: "{}")
            totalMs = root.optLong("total", 0L)
            totalPlays = root.optInt("plays", 0)
            root.optJSONObject("days")?.let { d -> for (k in d.keys()) days[k] = d.getLong(k) }
            root.optJSONObject("songs")?.let { s ->
                for (k in s.keys()) {
                    val a = s.getJSONArray(k)
                    songs[k.toLong()] = SongStat(a.getInt(0), a.getLong(1), a.getLong(2))
                }
            }
        } catch (e: Exception) {
        }
    }

    private fun stat(id: Long) = songs.getOrPut(id) { SongStat() }
    private fun today() = fmt.format(Date())

    fun addListen(id: Long, ms: Long) {
        stat(id).ms += ms
        totalMs += ms
        val t = today()
        days[t] = (days[t] ?: 0L) + ms
        dirty = true
    }

    fun addPlay(id: Long) { stat(id).count++; totalPlays++; dirty = true }
    fun markStart(id: Long) { stat(id).last = System.currentTimeMillis(); dirty = true }

    fun todayMs(): Long = days[today()] ?: 0L

    fun weekMs(): Long {
        val cal = Calendar.getInstance()
        var sum = 0L
        for (i in 0 until 7) {
            sum += days[fmt.format(cal.time)] ?: 0L
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return sum
    }

    fun purge(ids: Set<Long>) { ids.forEach { songs.remove(it) }; dirty = true; save() }

    fun save() {
        if (!dirty) return
        dirty = false
        try {
            val root = JSONObject()
            root.put("total", totalMs)
            root.put("plays", totalPlays)
            val d = JSONObject()
            val keep = days.keys.sortedDescending().take(60)
            keep.forEach { d.put(it, days[it]) }
            root.put("days", d)
            val s = JSONObject()
            for ((k, v) in songs) s.put(k.toString(), JSONArray().put(v.count).put(v.last).put(v.ms))
            root.put("songs", s)
            sp.edit().putString("data", root.toString()).apply()
        } catch (e: Exception) {
        }
    }
}

// ============================================================ per-song equalizer
data class EqProfile(val enabled: Boolean, val levels: List<Int>, val bass: Int, val virt: Int)

class EqStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("eqsong", Context.MODE_PRIVATE)
    private val map = HashMap<Long, EqProfile>()
    var ids by mutableStateOf<Set<Long>>(emptySet()); private set

    init {
        try {
            val root = JSONObject(sp.getString("data", "{}") ?: "{}")
            for (k in root.keys()) {
                val j = root.getJSONObject(k)
                val l = j.getJSONArray("l")
                map[k.toLong()] = EqProfile(j.getBoolean("e"), (0 until l.length()).map { l.getInt(it) }, j.getInt("b"), j.getInt("v"))
            }
            ids = map.keys.toSet()
        } catch (e: Exception) {
        }
    }

    fun get(id: Long): EqProfile? = map[id]
    fun has(id: Long): Boolean = id in ids
    fun put(id: Long, p: EqProfile) { map[id] = p; save() }
    fun remove(id: Long) { map.remove(id); save() }

    private fun save() {
        ids = map.keys.toSet()
        val root = JSONObject()
        for ((k, p) in map) {
            val j = JSONObject()
            j.put("e", p.enabled)
            j.put("l", JSONArray(p.levels))
            j.put("b", p.bass)
            j.put("v", p.virt)
            root.put(k.toString(), j)
        }
        sp.edit().putString("data", root.toString()).apply()
    }
}

// ============================================================ library + covers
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
    private const val TARGET = 360
    private val cache = object : LruCache<Long, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }
    // only a few covers are decoded at the same time, so fast scrolling never floods the device
    private val dispatcher = Executors.newFixedThreadPool(3).asCoroutineDispatcher()
    private var noCover: Bitmap? = null
    private var noCoverTried = false

    fun peek(id: Long): Bitmap? = cache.get(id)
    fun invalidate(id: Long) { cache.remove(id) }

    suspend fun load(ctx: Context, s: Song): Bitmap? = withContext(dispatcher) {
        cache.get(s.id) ?: run {
            var b: Bitmap? = null
            val custom = s.coverPath
            if (custom != null) b = decodeFile(custom)
            if (b == null && s.uri != Uri.EMPTY && Build.VERSION.SDK_INT >= 29) {
                b = try {
                    ctx.contentResolver.loadThumbnail(s.uri, Size(TARGET, TARGET), null)
                } catch (e: Exception) {
                    null
                }
            }
            if (b == null && s.uri != Uri.EMPTY) b = embedded(ctx, s)
            if (b == null) b = noCover(ctx)   // assets/no_cover.png
            b?.also { cache.put(s.id, it) }
        }
    }

    private fun sampleFor(w: Int, h: Int): Int {
        var s = 1
        while (w / (s * 2) >= TARGET && h / (s * 2) >= TARGET) s *= 2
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
