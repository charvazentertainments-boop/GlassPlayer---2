package com.glass.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.min

const val ACT_PREV = "com.glass.player.PREV"
const val ACT_PLAY = "com.glass.player.PLAY"
const val ACT_NEXT = "com.glass.player.NEXT"
private const val CHANNEL = "glass_playback_v2"
private const val NOTIF_ID = 1001

/** Buttons of the notification call these. */
class NotifReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        PlayerHolder.get(c)
        when (i.action) {
            ACT_PREV -> PlayerHolder.prev()
            ACT_NEXT -> PlayerHolder.next()
            ACT_PLAY -> PlayerHolder.toggle()
        }
    }
}

/**
 * The player notification in the app's own glass style: blurred cover as background, frosted veil,
 * rounded cover thumbnail and our own transport buttons.
 */
class GlassNotificationProvider(private val ctx: Context) : MediaNotification.Provider {
    private val fallback = DefaultMediaNotificationProvider(ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val tried = HashSet<Long>()
    private var cacheKey = ""
    private var bgSmall: Bitmap? = null
    private var bgBig: Bitmap? = null
    private var thumbSmall: Bitmap? = null
    private var thumbBig: Bitmap? = null

    init {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        // normal importance but without sound/vibration: some launchers (MIUI) fold "low" notifications
        // into a grouped container with an icon and an arrow around our panel
        val ch = NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_DEFAULT)
        ch.setSound(null, null)
        ch.enableVibration(false)
        ch.setShowBadge(false)
        ch.lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        nm.createNotificationChannel(ch)
    }

    override fun createNotification(
        mediaSession: MediaSession,
        customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback
    ): MediaNotification = try {
        build(mediaSession.player, onNotificationChangedCallback)
    } catch (e: Exception) {
        fallback.createNotification(mediaSession, customLayout, actionFactory, onNotificationChangedCallback)
    }

    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle): Boolean = false

    private fun songFrom(item: MediaItem): Song {
        val md = item.mediaMetadata
        val art = md.artworkUri
        return Song(
            item.mediaId.toLongOrNull() ?: 0L, md.title?.toString() ?: "", md.artist?.toString() ?: "",
            md.albumTitle?.toString() ?: "", 0L, 0L, item.localConfiguration?.uri ?: Uri.EMPTY,
            if (art?.scheme == "file") art.path else null
        )
    }

    private fun act(code: String): PendingIntent = PendingIntent.getBroadcast(
        ctx, code.hashCode(), Intent(ctx, NotifReceiver::class.java).setAction(code),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun build(player: Player, cb: MediaNotification.Provider.Callback): MediaNotification {
        val item = player.currentMediaItem
        val md = player.mediaMetadata
        val title = (md.title ?: item?.mediaMetadata?.title)?.toString() ?: APP_NAME
        val artist = (md.artist ?: item?.mediaMetadata?.artist)?.toString() ?: ""
        val id = item?.mediaId?.toLongOrNull() ?: -1L
        val cover = CoverLoader.peek(id)
        if (cover == null && item != null && tried.add(id)) {
            scope.launch {
                CoverLoader.load(ctx, songFrom(item))
                if (player.currentMediaItem?.mediaId == item.mediaId) cb.onNotificationChanged(build(player, cb))
            }
        }
        val key = "$id:${System.identityHashCode(cover)}"
        if (key != cacheKey || bgSmall == null) {
            cacheKey = key
            bgSmall = renderBg(cover, 720, 112)
            bgBig = renderBg(cover, 720, 240)
            thumbSmall = roundCover(cover, 96)
            thumbBig = roundCover(cover, 240)
        }
        val playing = player.isPlaying
        val small = RemoteViews(ctx.packageName, R.layout.notif_small)
        val big = RemoteViews(ctx.packageName, R.layout.notif_big)
        bind(small, title, artist, bgSmall!!, thumbSmall!!, playing)
        bind(big, title, artist, bgBig!!, thumbBig!!, playing)
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentIntent(open)
            .setCustomContentView(small)
            .setCustomBigContentView(big)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        return MediaNotification(NOTIF_ID, n)
    }

    private fun bind(rv: RemoteViews, title: String, artist: String, bg: Bitmap, thumb: Bitmap, playing: Boolean) {
        rv.setImageViewBitmap(R.id.n_bg, bg)
        rv.setImageViewBitmap(R.id.n_cover, thumb)
        rv.setTextViewText(R.id.n_title, title)
        rv.setTextViewText(R.id.n_artist, artist)
        rv.setImageViewResource(R.id.n_play, if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        rv.setOnClickPendingIntent(R.id.n_prev, act(ACT_PREV))
        rv.setOnClickPendingIntent(R.id.n_play, act(ACT_PLAY))
        rv.setOnClickPendingIntent(R.id.n_next, act(ACT_NEXT))
    }

    /** Frosted glass card: tiny blurred cover stretched out + dark scrim for the text + white veil + rim. */
    private fun renderBg(cover: Bitmap?, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val r = h * 0.20f
        val shape = Path().apply { addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Path.Direction.CW) }
        c.clipPath(shape)
        if (cover != null) {
            val tiny = Bitmap.createScaledBitmap(cover, 12, 12, true)
            c.drawBitmap(tiny, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        } else c.drawColor(0xFF3A2A24.toInt())
        c.drawColor(0x66000000)
        c.drawColor(0x2EFFFFFF)
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3f; color = 0x66FFFFFF
        }
        c.drawPath(shape, rim)
        return out
    }

    private fun roundCover(src: Bitmap?, size: Int): Bitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val rad = size * 0.16f
        c.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), rad, rad, p)
        if (src == null) {
            p.color = 0x55FFFFFF
            c.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), rad, rad, p)
            return out
        }
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val s = min(src.width, src.height)
        val sx = (src.width - s) / 2
        val sy = (src.height - s) / 2
        c.drawBitmap(src, Rect(sx, sy, sx + s, sy + s), Rect(0, 0, size, size), p)
        return out
    }
}
