package com.glass.player

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class PlayerViewModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    private val overrides = OverrideStore(app)
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val player = PlayerHolder.get(app)
    val fx: AudioFx = PlayerHolder.fx

    var allSongs by mutableStateOf<List<Song>>(emptyList()); private set
    var queue by mutableStateOf<List<Song>>(emptyList()); private set
    /** Bumped whenever the whole queue is replaced (the carousel restarts on it). */
    var queueVersion by mutableIntStateOf(0); private set
    private var queueIsAll = true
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

    private var originals: Map<Long, Song> = emptyMap()
    private val dirty = HashSet<Long>()
    private var sleepJob: Job? = null
    private var controller: ListenableFuture<MediaController>? = null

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

    fun saveStateNow() = saveState()

    private fun loadCover() {
        val s = queue.getOrNull(index)
        if (s == null) { cover = null; return }
        viewModelScope.launch {
            val b = CoverLoader.load(app, s)
            if (queue.getOrNull(index)?.id == s.id) cover = b
        }
    }

    fun loadSongs() {
        viewModelScope.launch {
            val raw = withContext(Dispatchers.IO) { MusicRepository.load(app, minSeconds * 1000L) }
            originals = raw.associateBy { it.id }
            val list = raw.map { overrides.apply(it) }
            val curId = queue.getOrNull(index)?.id
            allSongs = list
            when {
                list.isEmpty() -> if (queueIsAll) { player.clearMediaItems(); queue = emptyList() }
                queue.isEmpty() -> restoreOrAdopt(list)
                queueIsAll && list.map { it.id } != queue.map { it.id } -> {
                    val start = list.indexOfFirst { it.id == curId }.coerceAtLeast(0)
                    setQueue(list, start, player.isPlaying)
                }
            }
            loaded = true
        }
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

    fun toggle() { if (player.isPlaying) player.pause() else player.play() }

    fun next() {
        if (player.hasNextMediaItem()) player.seekToNextMediaItem()
        else player.seekTo(if (player.shuffleModeEnabled) (0 until player.mediaItemCount).random() else 0, 0L)
        player.play()
    }

    fun prev() {
        if (player.currentPosition > 3000) player.seekTo(0)
        else if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem()
        else player.seekTo(player.mediaItemCount - 1, 0L)
        player.play()
    }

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

    fun playGroup(songs: List<Song>) { queueIsAll = false; setQueue(songs, 0, true) }

    fun showAll() {
        if (queueIsAll) return
        val cur = queue.getOrNull(index)?.id
        queueIsAll = true
        setQueue(allSongs, allSongs.indexOfFirst { it.id == cur }.coerceAtLeast(0), player.isPlaying)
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

    fun setVolume(f: Float) {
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
            val path = withContext(Dispatchers.IO) { saveCover(song.id, uri) }
            if (path != null) updateOverride(song.id) { it.copy(cover = path) }
        }
    }

    fun resetCover(song: Song) {
        overrides.get(song.id)?.cover?.let { File(it).delete() }
        updateOverride(song.id) { it.copy(cover = null) }
    }

    private fun saveCover(id: Long, uri: Uri): String? = try {
        val dir = File(app.filesDir, "covers").apply { mkdirs() }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (o.outWidth / (s * 2) >= 1024 && o.outHeight / (s * 2) >= 1024) s *= 2
        val bmp = app.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s })
        }
        if (bmp == null) null else {
            dir.listFiles()?.filter { it.name.startsWith("${id}_") }?.forEach { it.delete() }
            val f = File(dir, "${id}_${System.currentTimeMillis()}.jpg")
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            f.absolutePath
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

    // ---------------------------------------------------------------- settings
    fun changeSpeed(s: Float) { speed = s; prefs.speed = s; player.setPlaybackSpeed(s) }
    fun changeSkipSilence(b: Boolean) { skipSilence = b; prefs.skipSilence = b; player.setSkipSilenceEnabled(b) }
    fun changeMinSeconds(s: Int) { minSeconds = s; prefs.minSeconds = s; loadSongs() }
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
        player.removeListener(listener)
        controller?.let { MediaController.releaseFuture(it) }
        super.onCleared()
    }
}
