package com.glass.player

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlin.math.max
import kotlin.math.min

/** Single player + everything that must work even when the UI is closed. */
object PlayerHolder {
    private var player: ExoPlayer? = null
    lateinit var fx: AudioFx
    lateinit var stats: StatsStore
    lateinit var eqStore: EqStore
    lateinit var prefs: Prefs

    /** "Play next" queue (song ids). */
    val nextQueue = ArrayList<Long>()

    private val handler = Handler(Looper.getMainLooper())
    private var sessionMs = 0L
    private var counted = false
    private var marked = false
    private var lastSave = 0L

    private val tick = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && p.isPlaying) {
                val id = p.currentMediaItem?.mediaId?.toLongOrNull()
                if (id != null) {
                    stats.addListen(id, 1000L)
                    sessionMs += 1000L
                    if (!marked && sessionMs >= 3000L) { marked = true; stats.markStart(id) }
                    val d = if (p.duration > 0) p.duration else 60_000L
                    if (!counted && sessionMs >= min(30_000L, max(5_000L, d / 2))) {
                        counted = true
                        stats.addPlay(id)
                    }
                }
                val now = System.currentTimeMillis()
                if (now - lastSave > 30_000L) { lastSave = now; stats.save() }
            }
            handler.postDelayed(this, 1000L)
        }
    }

    @Synchronized
    fun get(ctx: Context): ExoPlayer {
        player?.let { return it }
        val app = ctx.applicationContext
        prefs = Prefs(app)
        fx = AudioFx(prefs)
        stats = StatsStore(app)
        eqStore = EqStore(app)
        val p = ExoPlayer.Builder(app)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        p.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) { fx.attach(audioSessionId) }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { onTransition(p, mediaItem, reason) }
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (!isPlaying) stats.save() }
        })
        p.shuffleModeEnabled = prefs.shuffle
        p.repeatMode = prefs.repeatMode
        p.setPlaybackSpeed(prefs.speed)
        p.setSkipSilenceEnabled(prefs.skipSilence)
        fx.attach(p.audioSessionId)
        player = p
        handler.postDelayed(tick, 1000L)
        return p
    }

    private fun onTransition(p: ExoPlayer, item: MediaItem?, reason: Int) {
        sessionMs = 0L; counted = false; marked = false
        val id = item?.mediaId?.toLongOrNull()
        if (id != null) {
            nextQueue.remove(id)
            fx.applyForSong(eqStore.get(id))   // per-song equalizer (or back to the global one)
        }
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && nextQueue.isNotEmpty()) jumpToQueued(p)
    }

    private fun jumpToQueued(p: ExoPlayer): Boolean {
        while (nextQueue.isNotEmpty()) {
            val id = nextQueue.removeAt(0).toString()
            val idx = (0 until p.mediaItemCount).firstOrNull { p.getMediaItemAt(it).mediaId == id }
            if (idx != null) { p.seekTo(idx, 0L); return true }
        }
        return false
    }

    fun playNext(ids: List<Long>) {
        nextQueue.removeAll(ids.toSet())
        nextQueue.addAll(0, ids)
    }

    // ---- transport shared by the UI, the notification and the lock screen ----
    fun toggle() { player?.let { if (it.isPlaying) it.pause() else it.play() } }

    fun next() {
        val p = player ?: return
        if (nextQueue.isNotEmpty() && jumpToQueued(p)) { p.play(); return }
        if (p.hasNextMediaItem()) p.seekToNextMediaItem()
        else p.seekTo(if (p.shuffleModeEnabled) (0 until p.mediaItemCount).random() else 0, 0L)
        p.play()
    }

    fun prev() {
        val p = player ?: return
        if (p.currentPosition > 3000) p.seekTo(0)
        else if (p.hasPreviousMediaItem()) p.seekToPreviousMediaItem()
        else p.seekTo(p.mediaItemCount - 1, 0L)
        p.play()
    }
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> maybeShowLockScreen(false)
                // wait a moment so the keyguard is really up
                Intent.ACTION_SCREEN_ON -> Handler(Looper.getMainLooper()).postDelayed({ maybeShowLockScreen(true) }, 350L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        session = MediaSession.Builder(this, PlayerHolder.get(this)).build()
        setMediaNotificationProvider(GlassNotificationProvider(this))
        ContextCompat.registerReceiver(
            this, screenReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    /** Custom full-screen lock screen player (needs "display over other apps"). */
    private fun maybeShowLockScreen(screenOn: Boolean) {
        val p = PlayerHolder.get(this)
        if (!p.isPlaying || !Prefs(this).lockScreen || !Settings.canDrawOverlays(this)) return
        val km = getSystemService(KeyguardManager::class.java)
        if (screenOn && !km.isKeyguardLocked) return      // screen on: only above the lock screen
        if (!screenOn && !km.isKeyguardSecure) return     // screen off: the phone locks (PIN/pattern) -> get ready
        try {
            startActivity(
                Intent(this, LockScreenActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        } catch (e: Exception) {
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady) stopSelf()
    }

    override fun onDestroy() {
        try { unregisterReceiver(screenReceiver) } catch (e: Exception) { }
        session?.release()
        session = null
        super.onDestroy()
    }
}

/** Equalizer + bass boost + virtualizer, state exposed to Compose. Supports a per-song profile. */
class AudioFx(private val prefs: Prefs) {
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private var virt: Virtualizer? = null

    /** true while the current song uses its own equalizer profile (global settings stay untouched). */
    var songActive by mutableStateOf(false); private set
    var enabled by mutableStateOf(prefs.eqOn); private set
    var bandCount by mutableIntStateOf(0); private set
    var minLevel by mutableIntStateOf(-1500); private set
    var maxLevel by mutableIntStateOf(1500); private set
    var freqs by mutableStateOf<List<Int>>(emptyList()); private set
    var levels by mutableStateOf<List<Int>>(emptyList()); private set
    var presets by mutableStateOf<List<String>>(emptyList()); private set
    var bassLevel by mutableIntStateOf(prefs.bass); private set
    var virtLevel by mutableIntStateOf(prefs.virt); private set

    private fun globalLevels(): List<Int> {
        val saved = prefs.bands.split(",").mapNotNull { it.toIntOrNull() }
        return if (saved.size == bandCount) saved else List(bandCount) { 0 }
    }

    fun attach(session: Int) {
        release()
        if (session <= 0) return
        runCatching {
            val e = Equalizer(0, session)
            eq = e
            val n = e.numberOfBands.toInt()
            bandCount = n
            minLevel = e.bandLevelRange[0].toInt()
            maxLevel = e.bandLevelRange[1].toInt()
            freqs = (0 until n).map { e.getCenterFreq(it.toShort()) / 1000 }
            presets = (0 until e.numberOfPresets.toInt()).map { e.getPresetName(it.toShort()) }
            if (levels.size != n) levels = globalLevels()
        }
        runCatching { bass = BassBoost(0, session) }
        runCatching { virt = Virtualizer(0, session) }
        applyAll()
    }

    fun snapshot() = EqProfile(enabled, levels, bassLevel, virtLevel)

    /** Called on every song change: p != null -> that song's own profile, null -> global settings. */
    fun applyForSong(p: EqProfile?) {
        if (p != null) {
            songActive = true
            enabled = p.enabled; bassLevel = p.bass; virtLevel = p.virt
            levels = if (bandCount == 0 || p.levels.size == bandCount) p.levels else globalLevels()
        } else if (songActive) {
            songActive = false
            enabled = prefs.eqOn; bassLevel = prefs.bass; virtLevel = prefs.virt
            levels = globalLevels()
        } else return
        applyAll()
    }

    private fun applyAll() {
        runCatching {
            eq?.let { e ->
                e.setEnabled(enabled)
                levels.forEachIndexed { i, l -> e.setBandLevel(i.toShort(), l.toShort()) }
            }
        }
        runCatching {
            bass?.let { b ->
                b.setEnabled(bassLevel > 0)
                if (b.strengthSupported) b.setStrength(bassLevel.toShort())
            }
        }
        runCatching {
            virt?.let { v ->
                v.setEnabled(virtLevel > 0)
                if (v.strengthSupported) v.setStrength(virtLevel.toShort())
            }
        }
    }

    fun toggleEq(on: Boolean) {
        enabled = on
        if (!songActive) prefs.eqOn = on
        runCatching { eq?.setEnabled(on) }
    }

    fun changeBand(i: Int, level: Int) {
        levels = levels.toMutableList().also { it[i] = level }
        if (!songActive) prefs.bands = levels.joinToString(",")
        runCatching { eq?.setBandLevel(i.toShort(), level.toShort()) }
    }

    fun applyPreset(p: Int) {
        runCatching {
            eq?.let { e ->
                e.usePreset(p.toShort())
                levels = (0 until bandCount).map { e.getBandLevel(it.toShort()).toInt() }
                if (!songActive) prefs.bands = levels.joinToString(",")
            }
        }
    }

    fun changeBass(v: Int) { bassLevel = v; if (!songActive) prefs.bass = v; applyAll() }
    fun changeVirt(v: Int) { virtLevel = v; if (!songActive) prefs.virt = v; applyAll() }

    private fun release() {
        runCatching { eq?.release() }; runCatching { bass?.release() }; runCatching { virt?.release() }
        eq = null; bass = null; virt = null
    }
}
