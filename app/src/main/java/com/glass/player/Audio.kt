package com.glass.player

import android.content.Context
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/** Single player instance shared by the UI and the background service. */
object PlayerHolder {
    private var player: ExoPlayer? = null
    lateinit var fx: AudioFx

    @Synchronized
    fun get(ctx: Context): ExoPlayer {
        player?.let { return it }
        val app = ctx.applicationContext
        val prefs = Prefs(app)
        fx = AudioFx(prefs)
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
        })
        p.shuffleModeEnabled = prefs.shuffle
        p.repeatMode = prefs.repeatMode
        p.setPlaybackSpeed(prefs.speed)
        p.setSkipSilenceEnabled(prefs.skipSilence)
        fx.attach(p.audioSessionId)
        player = p
        return p
    }
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        session = MediaSession.Builder(this, PlayerHolder.get(this)).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady) stopSelf()
    }

    override fun onDestroy() {
        session?.release()
        session = null
        super.onDestroy()
    }
}

/** Equalizer + bass boost + virtualizer, state exposed to Compose. */
class AudioFx(private val prefs: Prefs) {
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private var virt: Virtualizer? = null

    var enabled by mutableStateOf(prefs.eqOn); private set
    var bandCount by mutableIntStateOf(0); private set
    var minLevel by mutableIntStateOf(-1500); private set
    var maxLevel by mutableIntStateOf(1500); private set
    var freqs by mutableStateOf<List<Int>>(emptyList()); private set
    var levels by mutableStateOf<List<Int>>(emptyList()); private set
    var presets by mutableStateOf<List<String>>(emptyList()); private set
    var bassLevel by mutableIntStateOf(prefs.bass); private set
    var virtLevel by mutableIntStateOf(prefs.virt); private set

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
            val saved = prefs.bands.split(",").mapNotNull { it.toIntOrNull() }
            levels = if (saved.size == n) saved else List(n) { 0 }
        }
        runCatching { bass = BassBoost(0, session) }
        runCatching { virt = Virtualizer(0, session) }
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

    fun toggleEq(on: Boolean) { enabled = on; prefs.eqOn = on; runCatching { eq?.setEnabled(on) } }

    fun changeBand(i: Int, level: Int) {
        levels = levels.toMutableList().also { it[i] = level }
        prefs.bands = levels.joinToString(",")
        runCatching { eq?.setBandLevel(i.toShort(), level.toShort()) }
    }

    fun applyPreset(p: Int) {
        runCatching {
            eq?.let { e ->
                e.usePreset(p.toShort())
                levels = (0 until bandCount).map { e.getBandLevel(it.toShort()).toInt() }
                prefs.bands = levels.joinToString(",")
            }
        }
    }

    fun changeBass(v: Int) { bassLevel = v; prefs.bass = v; applyAll() }
    fun changeVirt(v: Int) { virtLevel = v; prefs.virt = v; applyAll() }

    private fun release() {
        runCatching { eq?.release() }; runCatching { bass?.release() }; runCatching { virt?.release() }
        eq = null; bass = null; virt = null
    }
}
