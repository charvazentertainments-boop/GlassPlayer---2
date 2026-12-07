package com.glass.player

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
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

class PlayerViewModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    val player = PlayerHolder.get(app)
    val fx: AudioFx = PlayerHolder.fx

    var allSongs by mutableStateOf<List<Song>>(emptyList()); private set
    var queue by mutableStateOf<List<Song>>(emptyList()); private set
    private var queueIsAll = true
    var index by mutableIntStateOf(0); private set
    var isPlaying by mutableStateOf(false); private set
    var shuffle by mutableStateOf(false); private set
    var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF); private set
    var position by mutableLongStateOf(0L); private set
    var duration by mutableLongStateOf(1L); private set
    var volume by mutableFloatStateOf(prefs.volume); private set
    var cover by mutableStateOf<Bitmap?>(null); private set
    var loaded by mutableStateOf(false); private set
    var sleepMinutes by mutableIntStateOf(0); private set
    var speed by mutableFloatStateOf(prefs.speed); private set
    var skipSilence by mutableStateOf(prefs.skipSilence); private set
    var minSeconds by mutableIntStateOf(prefs.minSeconds); private set

    private var sleepJob: Job? = null
    private var controller: ListenableFuture<MediaController>? = null

    private val listener = object : Player.Listener {
        override fun onEvents(p: Player, events: Player.Events) { syncState() }

        override fun onVolumeChanged(volume: Float) {
            this@PlayerViewModel.volume = volume.coerceIn(0f, 1f)
            prefs.volume = this@PlayerViewModel.volume
        }
    }

    init {
        player.addListener(listener)
        syncState()
        // keeps the foreground service + notification alive
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        controller = MediaController.Builder(app, token).buildAsync()
        viewModelScope.launch {
            while (true) {
                if (isPlaying) position = player.currentPosition
                delay(250)
            }
        }
    }

    private fun syncState() {
        isPlaying = player.isPlaying
        shuffle = player.shuffleModeEnabled
        repeatMode = player.repeatMode
        duration = if (player.duration > 0) player.duration else 1L
        position = player.currentPosition
        volume = player.volume.coerceIn(0f, 1f)
        val i = player.currentMediaItemIndex
        if (i != index) { index = i; position = 0L; loadCover() }
    }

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
            val list = withContext(Dispatchers.IO) { MusicRepository.load(app, minSeconds * 1000L) }
            val curId = queue.getOrNull(index)?.id
            allSongs = list
            if (queueIsAll) {
                if (list.isEmpty()) {
                    player.clearMediaItems(); queue = emptyList()
                } else if (!(loaded && list.map { it.id } == queue.map { it.id })) {
                    val start = list.indexOfFirst { it.id == curId }.coerceAtLeast(0)
                    setQueue(list, start, player.isPlaying)
                }
            }
            loaded = true
        }
    }

    private fun setQueue(list: List<Song>, start: Int, play: Boolean) {
        queue = list
        index = start
        player.setMediaItems(list.map { it.toMediaItem() }, start, 0L)
        player.prepare()
        if (play) player.play() else player.pause()
        loadCover()
    }

    /** Called only after the carousel/list has settled, or on a tap. */
    fun select(i: Int) {
        if (i in queue.indices && i != player.currentMediaItemIndex) {
            player.seekTo(i, 0L)
            player.play()
        }
    }

    fun toggle() { if (player.isPlaying) player.pause() else player.play() }
    fun next() { player.seekToNextMediaItem(); player.play() }
    fun prev() {
        if (player.currentPosition > 3000) player.seekTo(0) else player.seekToPreviousMediaItem()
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

    fun changeVolume(value: Float) {
        val next = value.coerceIn(0f, 1f)
        volume = next
        prefs.volume = next
        player.volume = next
    }

    fun adjustVolume(delta: Float) = changeVolume(volume + delta)

    fun playGroup(songs: List<Song>) { queueIsAll = false; setQueue(songs, 0, true) }

    fun showAll() {
        if (queueIsAll) return
        val cur = queue.getOrNull(index)?.id
        queueIsAll = true
        setQueue(allSongs, allSongs.indexOfFirst { it.id == cur }.coerceAtLeast(0), player.isPlaying)
    }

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
        player.removeListener(listener)
        controller?.let { MediaController.releaseFuture(it) }
        super.onCleared()
    }
}
