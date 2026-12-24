package com.glass.player

import android.app.Application
import android.app.RecoverableSecurityException
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.UnknownHostException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class StatsSnapshot(
    val totalMs: Long, val todayMs: Long, val weekMs: Long,
    val plays: Int, val songsPlayed: Int, val top: List<Pair<Song, Long>>
)

class PlayerViewModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    private val overrides = OverrideStore(app)
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val player = PlayerHolder.get(app)
    val fx: AudioFx = PlayerHolder.fx
    val eqStore: EqStore = PlayerHolder.eqStore
    private val stats: StatsStore = PlayerHolder.stats
    private val playlistStore = PlaylistStore(app)

    var allSongs by mutableStateOf<List<Song>>(emptyList()); private set
    var queue by mutableStateOf<List<Song>>(emptyList()); private set
    /** Bumped whenever the whole queue is replaced (the carousel restarts on it). */
    var queueVersion by mutableIntStateOf(0); private set
    private var queueIsAll = true
    var activePlaylistId by mutableStateOf<Long?>(null); private set
    var index by mutableIntStateOf(0); private set
    var isPlaying by mutableStateOf(false); private set
    var shuffle by mutableStateOf(false); private set
    var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF); private set
    var position by mutableLongStateOf(0L); private set
    var duration by mutableLongStateOf(1L); private set
    var cover by mutableStateOf<Bitmap?>(null); private set
    var loaded by mutableStateOf(false); private set
    var sleepMinutes by mutableIntStateOf(0); private set
    var speed by mutableFloatStateOf(prefs.speed); private set
    var skipSilence by mutableStateOf(prefs.skipSilence); private set
    var minSeconds by mutableIntStateOf(prefs.minSeconds); private set
    var volume by mutableFloatStateOf(0f); private set
    var volumeTick by mutableIntStateOf(0); private set
    var viewMode by mutableIntStateOf(prefs.viewMode); private set
    var sortMode by mutableIntStateOf(prefs.sortMode); private set
    var profileName by mutableStateOf(prefs.profileName); private set
    var profilePhotoPath by mutableStateOf(prefs.profilePhoto); private set
    var profilePhotoVer by mutableIntStateOf(0); private set
    var lockScreenOn by mutableStateOf(prefs.lockScreen); private set

    // ---- online music ----
    var webQuery by mutableStateOf(""); private set
    var webSource by mutableIntStateOf(prefs.webSource); private set
    var webResults by mutableStateOf<List<WebTrack>>(emptyList()); private set
    var webLoading by mutableStateOf(false); private set
    var webError by mutableStateOf<String?>(null); private set
    var jamendoId by mutableStateOf(prefs.jamendoId); private set
    val downloads = mutableStateMapOf<String, DlState>()
    private var webJob: Job? = null
    private var lastSearch: Pair<String, Int>? = null

    val playlists: List<Playlist> get() = playlistStore.lists

    private var originals: Map<Long, Song> = emptyMap()
    private val dirty = HashSet<Long>()
    private var sleepJob: Job? = null
    private var controller: ListenableFuture<MediaController>? = null
    private var pendingDelete: List<Song> = emptyList()
    private var deleteLauncher: ((IntentSender) -> Unit)? = null

    private val listener = object : Player.Listener {
        override fun onEvents(p: Player, events: Player.Events) { syncState() }
    }

    init {
        player.addListener(listener)
        syncState()
        refreshVolume(false)
        // keeps the foreground service + notification alive
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        controller = MediaController.Builder(app, token).buildAsync()
        viewModelScope.launch {
            var tick = 0
            while (true) {
                if (isPlaying) {
                    position = player.currentPosition
                    tick++
                    if (tick % 8 == 0) saveState()   // every ~2 s
                }
                delay(250)
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()

    // ---------------------------------------------------------------- state sync / resume
    private fun syncState() {
        val playing = player.isPlaying
        val playChanged = playing != isPlaying
        isPlaying = playing
        shuffle = player.shuffleModeEnabled
        repeatMode = player.repeatMode
        duration = if (player.duration > 0) player.duration else 1L
        position = player.currentPosition
        val i = player.currentMediaItemIndex
        val indexChanged = i != index
        if (indexChanged) { index = i; position = 0L; loadCover() }
        if (prefs.shuffle != shuffle) prefs.shuffle = shuffle
        if (prefs.repeatMode != repeatMode) prefs.repeatMode = repeatMode
        if (playChanged || indexChanged) { saveState(); refreshItems() }
    }

    private fun saveState() {
        val s = queue.getOrNull(index) ?: return
        prefs.lastId = s.id
        prefs.lastPos = player.currentPosition
        prefs.wasPlaying = player.playWhenReady
    }

    fun saveStateNow() { saveState(); stats.save() }

    private fun loadCover() {
        val s = queue.getOrNull(index)
        if (s == null) { cover = null; return }
        viewModelScope.launch {
            val b = CoverLoader.load(app, s)
            if (queue.getOrNull(index)?.id == s.id) cover = b
        }
    }

    // ---------------------------------------------------------------- library
    private fun sortSongs(list: List<Song>): List<Song> = when (sortMode) {
        1 -> list.sortedWith(
            compareByDescending<Song> { stats.songs[it.id]?.last ?: 0L }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        )
        2 -> list.sortedWith(
            compareByDescending<Song> { stats.songs[it.id]?.count ?: 0 }
                .thenByDescending { stats.songs[it.id]?.ms ?: 0L }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        )
        else -> list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }

    fun loadSongs() { viewModelScope.launch { reloadLibrary() } }

    private suspend fun reloadLibrary() {
        val raw = withContext(Dispatchers.IO) { MusicRepository.load(app, minSeconds * 1000L) }
        originals = raw.associateBy { it.id }
        val list = sortSongs(raw.map { overrides.apply(it) })
        val curId = queue.getOrNull(index)?.id
        allSongs = list
        when {
            list.isEmpty() -> if (queueIsAll) { player.clearMediaItems(); queue = emptyList() }
            queue.isEmpty() -> restoreOrAdopt(list)
            queueIsAll && list.map { it.id } != queue.map { it.id } -> {
                val start = list.indexOfFirst { it.id == curId }.coerceAtLeast(0)
                // keep playing from the same second while the new song is added to the list
                setQueue(list, start, player.isPlaying, player.currentPosition)
            }
        }
        loaded = true
    }

    /** App (re)opened: continue what the player is already doing, or restore the last session. */
    private fun restoreOrAdopt(list: List<Song>) {
        val byId = list.associateBy { it.id }
        if (player.mediaItemCount > 0) {   // service kept playing while the UI was closed
            val q = (0 until player.mediaItemCount).mapNotNull { byId[player.getMediaItemAt(it).mediaId.toLongOrNull()] }
            if (q.size == player.mediaItemCount) {
                queueIsAll = q.size == list.size
                queue = q
                index = player.currentMediaItemIndex
                queueVersion++
                syncState()
                loadCover()
                return
            }
        }
        val found = list.indexOfFirst { it.id == prefs.lastId }
        val start = if (found >= 0) found else 0
        val pos = if (found >= 0) prefs.lastPos else 0L
        queueIsAll = true
        setQueue(list, start, prefs.wasPlaying && found >= 0, pos)
    }

    private fun setQueue(list: List<Song>, start: Int, play: Boolean, startPos: Long = 0L) {
        queue = list
        queueVersion++
        index = start
        player.setMediaItems(list.map { it.toMediaItem() }, start, startPos)
        player.prepare()
        if (play) player.play() else player.pause()
        position = startPos
        loadCover()
    }

    // ---------------------------------------------------------------- transport
    /** Called only after the carousel/list has settled, or on a tap. */
    fun select(i: Int) {
        if (i in queue.indices && i != player.currentMediaItemIndex) {
            player.seekTo(i, 0L)
            player.play()
        }
    }

    fun toggle() = PlayerHolder.toggle()
    fun next() = PlayerHolder.next()
    fun prev() = PlayerHolder.prev()

    fun toggleShuffle() { player.shuffleModeEnabled = !player.shuffleModeEnabled }
    fun cycleRepeat() {
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun seekFraction(f: Float) {
        val p = (f.coerceIn(0f, 1f) * duration).toLong()
        player.seekTo(p); position = p
    }

    fun playGroup(songs: List<Song>, playlistId: Long? = null) {
        queueIsAll = false
        activePlaylistId = playlistId
        setQueue(songs, 0, true)
    }

    fun showAll() {
        if (queueIsAll) return
        val cur = queue.getOrNull(index)?.id
        queueIsAll = true
        activePlaylistId = null
        setQueue(allSongs, allSongs.indexOfFirst { it.id == cur }.coerceAtLeast(0), player.isPlaying, player.currentPosition)
    }

    fun playNext(songs: List<Song>) {
        PlayerHolder.playNext(songs.map { it.id })
        toast(if (songs.size == 1) "Will play next" else "${songs.size} songs will play next")
    }

    // ---------------------------------------------------------------- view / sort
    fun changeViewMode(m: Int) { viewMode = m; prefs.viewMode = m }

    fun changeSort(mode: Int) {
        sortMode = mode
        prefs.sortMode = mode
        allSongs = sortSongs(allSongs)
        if (queueIsAll && allSongs.isNotEmpty()) {
            val cur = queue.getOrNull(index)?.id
            setQueue(allSongs, allSongs.indexOfFirst { it.id == cur }.coerceAtLeast(0), player.isPlaying, player.currentPosition)
        }
    }

    // ---------------------------------------------------------------- playlists
    fun songsOf(p: Playlist): List<Song> {
        val m = allSongs.associateBy { it.id }
        return p.songIds.mapNotNull { m[it] }
    }

    fun playPlaylist(p: Playlist) {
        val s = songsOf(p)
        if (s.isEmpty()) toast("Playlist is empty") else playGroup(s, p.id)
    }

    fun createPlaylist(name: String, songs: List<Song> = emptyList()) {
        if (name.isBlank()) return
        playlistStore.create(name, songs.map { it.id })
        toast("Playlist created")
    }

    fun addToPlaylist(id: Long, songs: List<Song>) {
        playlistStore.add(id, songs.map { it.id })
        toast("Added to playlist")
    }

    fun renamePlaylist(id: Long, name: String) { if (name.isNotBlank()) playlistStore.rename(id, name) }

    fun deletePlaylist(id: Long) {
        playlistStore.delete(id)
        if (activePlaylistId == id) showAll()
    }

    fun removeFromActivePlaylist(songs: List<Song>) {
        val id = activePlaylistId ?: return
        playlistStore.remove(id, songs.map { it.id }.toSet())
        val pl = playlistStore.lists.firstOrNull { it.id == id }
        val newQ = if (pl == null) emptyList() else songsOf(pl)
        if (newQ.isEmpty()) { showAll(); return }
        val cur = queue.getOrNull(index)?.id
        setQueue(newQ, newQ.indexOfFirst { it.id == cur }.coerceAtLeast(0), player.isPlaying, player.currentPosition)
    }

    // ---------------------------------------------------------------- delete from device
    fun requestDelete(songs: List<Song>, launch: (IntentSender) -> Unit) {
        if (songs.isEmpty()) return
        pendingDelete = songs
        deleteLauncher = launch
        if (Build.VERSION.SDK_INT >= 30) {
            launch(MediaStore.createDeleteRequest(app.contentResolver, songs.map { it.uri }).intentSender)
        } else deleteLegacy()
    }

    private fun deleteLegacy() {
        val done = ArrayList<Song>()
        val left = ArrayList<Song>(pendingDelete)
        for (s in pendingDelete) {
            try {
                if (app.contentResolver.delete(s.uri, null, null) > 0) { done += s; left.remove(s) }
            } catch (e: SecurityException) {
                if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                    pendingDelete = left
                    applyDeleted(done)
                    deleteLauncher?.invoke(e.userAction.actionIntent.intentSender)
                    return
                }
                left.remove(s)
            }
        }
        pendingDelete = emptyList()
        applyDeleted(done)
    }

    fun onDeleteResult(ok: Boolean) {
        if (!ok) { pendingDelete = emptyList(); return }
        if (Build.VERSION.SDK_INT >= 30) {
            val d = pendingDelete
            pendingDelete = emptyList()
            applyDeleted(d)
        } else deleteLegacy()
    }

    private fun applyDeleted(deleted: List<Song>) {
        if (deleted.isEmpty()) return
        val ids = deleted.map { it.id }.toSet()
        for (i in player.mediaItemCount - 1 downTo 0) {
            if (player.getMediaItemAt(i).mediaId.toLongOrNull() in ids) player.removeMediaItem(i)
        }
        allSongs = allSongs.filter { it.id !in ids }
        queue = queue.filter { it.id !in ids }
        index = player.currentMediaItemIndex.coerceIn(0, max(queue.lastIndex, 0))
        queueVersion++
        PlayerHolder.nextQueue.removeAll(ids)
        playlistStore.purge(ids)
        overrides.purge(ids)
        stats.purge(ids)
        loadCover()
        toast(if (deleted.size == 1) "Song deleted" else "${deleted.size} songs deleted")
    }

    // ---------------------------------------------------------------- volume
    private fun maxVol() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    fun refreshVolume(show: Boolean) {
        volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol()
        if (show) volumeTick++
    }

    fun volumeKey(up: Boolean) {
        audio.adjustStreamVolume(
            AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0
        )
        refreshVolume(true)
    }

    fun changeVolume(f: Float) {
        val v = (f.coerceIn(0f, 1f) * maxVol()).roundToInt()
        if (v != audio.getStreamVolume(AudioManager.STREAM_MUSIC))
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
        refreshVolume(true)
    }

    // ---------------------------------------------------------------- song edits
    fun isEdited(song: Song): Boolean {
        val o = originals[song.id] ?: return false
        return o.title != song.title || o.artist != song.artist || o.album != song.album
    }

    fun editInfo(song: Song, title: String, artist: String, album: String) {
        val orig = originals[song.id] ?: return
        fun v(x: String, o: String): String? = x.trim().takeIf { it.isNotEmpty() && it != o }
        updateOverride(song.id) { it.copy(title = v(title, orig.title), artist = v(artist, orig.artist), album = v(album, orig.album)) }
    }

    fun resetInfo(song: Song) { updateOverride(song.id) { it.copy(title = null, artist = null, album = null) } }

    fun setCover(song: Song, uri: Uri) {
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) { saveImage(uri, File(File(app.filesDir, "covers").apply { mkdirs() }, "${song.id}_${System.currentTimeMillis()}.jpg"), 1024, false) }
            if (path != null) {
                File(app.filesDir, "covers").listFiles()?.filter { it.name.startsWith("${song.id}_") && it.absolutePath != path }?.forEach { it.delete() }
                updateOverride(song.id) { it.copy(cover = path) }
            }
        }
    }

    fun resetCover(song: Song) {
        overrides.get(song.id)?.cover?.let { File(it).delete() }
        updateOverride(song.id) { it.copy(cover = null) }
    }

    /** Decodes [uri], optionally centre-crops to a square, and stores it as JPEG. Returns the path. */
    private fun saveImage(uri: Uri, out: File, maxSide: Int, square: Boolean): String? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (o.outWidth / (s * 2) >= maxSide && o.outHeight / (s * 2) >= maxSide) s *= 2
        val bmp = app.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s })
        }
        if (bmp == null) null else {
            val fin = if (square) {
                val side = min(bmp.width, bmp.height)
                Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
            } else bmp
            out.outputStream().use { fin.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            out.absolutePath
        }
    } catch (e: Exception) {
        null
    }

    private fun updateOverride(id: Long, f: (Override) -> Override) {
        val orig = originals[id] ?: return
        overrides.put(id, f(overrides.get(id) ?: Override()))
        CoverLoader.invalidate(id)
        val fresh = overrides.apply(orig)
        allSongs = allSongs.map { if (it.id == id) fresh else it }
        queue = queue.map { if (it.id == id) fresh else it }
        dirty += id
        refreshItems()
        if (queue.getOrNull(index)?.id == id) loadCover()
    }

    /** Pushes edited metadata into the player for every song that is not playing right now. */
    private fun refreshItems() {
        if (dirty.isEmpty()) return
        val cur = player.currentMediaItemIndex
        val it = dirty.iterator()
        while (it.hasNext()) {
            val id = it.next()
            val idx = queue.indexOfFirst { s -> s.id == id }
            if (idx < 0) it.remove()
            else if (idx != cur && idx < player.mediaItemCount) {
                player.replaceMediaItem(idx, queue[idx].toMediaItem())
                it.remove()
            }
        }
    }

    // ---------------------------------------------------------------- profile
    fun changeProfileName(n: String) { profileName = n.trim(); prefs.profileName = profileName }

    fun setProfilePhoto(uri: Uri) {
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) { saveImage(uri, File(app.filesDir, "profile_${System.currentTimeMillis()}.jpg"), 512, true) }
            if (path != null) {
                app.filesDir.listFiles()?.filter { it.name.startsWith("profile_") && it.absolutePath != path }?.forEach { it.delete() }
                prefs.profilePhoto = path
                profilePhotoPath = path
                profilePhotoVer++
            }
        }
    }

    fun statsSnapshot(): StatsSnapshot {
        val byId = allSongs.associateBy { it.id }
        val top = stats.songs.entries
            .filter { it.value.ms > 0 && byId.containsKey(it.key) }
            .sortedByDescending { it.value.ms }
            .take(10)
            .map { byId.getValue(it.key) to it.value.ms }
        return StatsSnapshot(
            stats.totalMs, stats.todayMs(), stats.weekMs(), stats.totalPlays,
            stats.songs.count { it.value.count > 0 }, top
        )
    }

    // ---------------------------------------------------------------- online music
    private fun friendly(e: Exception): String = when (e) {
        is UnknownHostException -> "No internet connection"
        is java.net.SocketException, is java.net.SocketTimeoutException -> "Connection was interrupted - tap to try again"
        else -> e.message ?: "Something went wrong"
    }

    fun changeJamendoId(v: String) { jamendoId = v.trim(); prefs.jamendoId = jamendoId; lastSearch = null }
    fun changeWebSource(s: Int) { webSource = s; prefs.webSource = s }

    fun clearWeb() {
        webJob?.cancel()
        webResults = emptyList(); webError = null; webLoading = false; lastSearch = null
    }

    fun searchWeb(q: String, source: Int) {
        val key = q.trim() to source
        if (key == lastSearch) return
        lastSearch = key
        webQuery = q
        webJob?.cancel()
        webJob = viewModelScope.launch {
            webLoading = true
            webError = null
            try {
                webResults = when {
                    source == 0 && jamendoId.isBlank() -> emptyList()
                    source == 0 -> WebMusic.searchJamendo(jamendoId, key.first)
                    source == 2 -> WebMusic.searchStore(key.first)
                    else -> WebMusic.searchArchive(key.first)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                webError = friendly(e)
                webResults = emptyList()
                lastSearch = null
            }
            webLoading = false
        }
    }

    fun downloadWeb(t: WebTrack) {
        val cur = downloads[t.id]
        if (cur != null && !cur.done && cur.error == null) return
        downloads[t.id] = DlState(0.02f)
        viewModelScope.launch {
            try {
                val saved = WebMusic.download(app, t) { p -> downloads[t.id] = DlState(p.coerceIn(0.02f, 0.99f)) }
                addDownloaded(saved, t)
                downloads[t.id] = DlState(1f, done = true)
                toast(if (saved.size == 1) "Added to your music" else "${saved.size} songs added to your music")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                downloads[t.id] = DlState(error = friendly(e))
            }
        }
    }

    /** Waits until the media scanner shows the new files, then gives them proper title, artist, album and cover. */
    private suspend fun addDownloaded(items: List<WebMusic.Saved>, t: WebTrack) {
        val ids = items.map { ContentUris.parseId(it.uri) }
        for (attempt in 0 until 6) {
            reloadLibrary()
            if (ids.all { originals.containsKey(it) }) break
            delay(800)
        }
        val dir = File(app.filesDir, "covers").apply { mkdirs() }
        ids.forEachIndexed { k, id ->
            if (!originals.containsKey(id)) return@forEachIndexed
            val cover = t.imageUrl?.let {
                WebMusic.downloadImage(it, File(dir, "${id}_${System.currentTimeMillis()}.jpg"))
            }
            updateOverride(id) {
                it.copy(
                    title = items[k].title.ifBlank { null }, artist = t.artist.ifBlank { null },
                    album = t.album.ifBlank { null }, cover = cover
                )
            }
        }
    }

    // ---------------------------------------------------------------- settings
    fun changeSpeed(s: Float) { speed = s; prefs.speed = s; player.setPlaybackSpeed(s) }
    fun changeSkipSilence(b: Boolean) { skipSilence = b; prefs.skipSilence = b; player.setSkipSilenceEnabled(b) }
    fun changeMinSeconds(s: Int) { minSeconds = s; prefs.minSeconds = s; loadSongs() }
    fun changeLockScreen(b: Boolean) { lockScreenOn = b; prefs.lockScreen = b }
    fun changeSleep(min: Int) {
        sleepJob?.cancel()
        sleepMinutes = min
        if (min > 0) sleepJob = viewModelScope.launch {
            delay(min * 60_000L)
            player.pause()
            sleepMinutes = 0
        }
    }

    override fun onCleared() {
        saveState()
        stats.save()
        player.removeListener(listener)
        controller?.let { MediaController.releaseFuture(it) }
        super.onCleared()
    }
}
