package com.glass.player

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.media3.common.Player

/** Frosted-glass surface: translucent white gradient + light edge highlight. */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color.White.copy(0.28f), Color.White.copy(0.10f))))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(0.55f), Color.White.copy(0.08f))), shape),
        content = content
    )
}

@Composable
fun GlassIcon(
    icon: ImageVector, desc: String, modifier: Modifier = Modifier,
    size: Dp = 26.dp, alpha: Float = 0.95f, onClick: () -> Unit
) {
    Box(
        modifier.size(46.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, desc, Modifier.size(size), tint = Color.White.copy(alpha)) }
}

fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%02d:%02d".format(s / 60, s % 60)
}

/** Background = heavily blurred version of the current cover. */
@Composable
fun Backdrop(bitmap: Bitmap?) {
    Crossfade(targetState = bitmap, animationSpec = tween(800), label = "bg") { bmp ->
        Box(Modifier.fillMaxSize()) {
            if (bmp != null) {
                val small = remember(bmp) { Bitmap.createScaledBitmap(bmp, 16, 16, true).asImageBitmap() }
                Image(
                    small, null, Modifier.fillMaxSize().blur(40.dp),
                    contentScale = ContentScale.Crop, filterQuality = FilterQuality.High
                )
            } else {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.linearGradient(listOf(Color(0xFFD9922E), Color(0xFF8E2A10), Color(0xFF3A0A0A)))
                    )
                )
            }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(0.10f)))
        }
    }
}

@Composable
fun Cover(song: Song, modifier: Modifier, shape: Shape) {
    val ctx = LocalContext.current
    var bmp by remember(song.id) { mutableStateOf(CoverLoader.peek(song.id)) }
    LaunchedEffect(song.id) { if (bmp == null) bmp = CoverLoader.load(ctx, song) }
    Box(modifier.clip(shape)) {
        val b = bmp
        if (b != null) {
            val img = remember(b) { b.asImageBitmap() }
            Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.linearGradient(listOf(Color(0xFF5A4A44), Color(0xFF2B2422)))
                ),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Rounded.MusicNote, null, Modifier.size(36.dp), tint = Color.White.copy(0.5f)) }
        }
    }
}

/**
 * t = 0 -> cover fills the whole card. t = 1 -> cover shrinks up, title/artist fade in.
 */
@Composable
fun SongCard(
    song: Song, t: Float, modifier: Modifier = Modifier,
    title: String = song.title, subtitle: String = song.artist
) {
    GlassSurface(modifier, RoundedCornerShape(22.dp)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = maxWidth
            val h = maxHeight
            val pad = 6.dp * t
            val outer = lerp(h, w, t)
            Cover(
                song, Modifier.padding(pad).fillMaxWidth().height(outer - pad * 2),
                RoundedCornerShape(lerp(22.dp, 17.dp, t))
            )
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .height((h - outer).coerceAtLeast(0.dp)).alpha(t).padding(horizontal = 6.dp),
                Arrangement.Center, Alignment.CenterHorizontally
            ) {
                Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                Text(subtitle, color = Color.White.copy(0.6f), fontSize = 10.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
fun ControlPanel(vm: PlayerViewModel, modifier: Modifier = Modifier) {
    GlassSurface(modifier.fillMaxWidth().height(64.dp), CircleShape) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            Arrangement.SpaceBetween, Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassIcon(Icons.Rounded.FastRewind, "Previous") { vm.prev() }
                GlassIcon(
                    if (vm.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    "Play/Pause", size = 30.dp
                ) { vm.toggle() }
                GlassIcon(Icons.Rounded.FastForward, "Next") { vm.next() }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassIcon(Icons.Rounded.Shuffle, "Shuffle", size = 22.dp, alpha = if (vm.shuffle) 1f else 0.45f) { vm.toggleShuffle() }
                GlassIcon(
                    if (vm.repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    "Repeat", size = 22.dp,
                    alpha = if (vm.repeatMode == Player.REPEAT_MODE_OFF) 0.45f else 1f
                ) { vm.cycleRepeat() }
            }
        }
    }
}

/** Played part = white line, unplayed part invisible but still tappable / draggable. */
@Composable
fun SeekBar(vm: PlayerViewModel, modifier: Modifier = Modifier) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val frac = drag ?: (vm.position.toFloat() / vm.duration.coerceAtLeast(1L))
    Row(modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(fmt(vm.position), color = Color.White.copy(0.85f), fontSize = 12.sp)
        Box(
            Modifier.weight(1f).fillMaxHeight().padding(horizontal = 12.dp)
                .pointerInput(Unit) { detectTapGestures { vm.seekFraction(it.x / size.width) } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { drag = (it.x / size.width).coerceIn(0f, 1f) },
                        onDragEnd = { drag?.let { f -> vm.seekFraction(f) }; drag = null },
                        onDragCancel = { drag = null },
                        onHorizontalDrag = { change, _ -> drag = (change.position.x / size.width).coerceIn(0f, 1f) }
                    )
                }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val y = size.height / 2
                val x = size.width * frac.coerceIn(0f, 1f)
                val r = 7.dp.toPx()
                if (x > 0f) drawLine(Color.White, Offset(0f, y), Offset(x, y), 3.dp.toPx(), StrokeCap.Round)
                drawCircle(Color.White, r, Offset(x.coerceIn(r, size.width - r), y))
            }
        }
        Text(fmt(vm.duration), color = Color.White.copy(0.85f), fontSize = 12.sp)
    }
}
