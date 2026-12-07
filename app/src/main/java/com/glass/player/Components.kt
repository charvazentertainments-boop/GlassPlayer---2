package com.glass.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.media3.common.Player
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Fine matte grain (white + black specks) that gives the glass its "frosted" feel. */
object Grain {
    val brush: Brush by lazy {
        val n = 64
        val px = IntArray(n * n)
        val r = java.util.Random(7)
        for (i in px.indices) {
            px[i] = if (r.nextBoolean()) (r.nextInt(20) shl 24) or 0x00FFFFFF else (r.nextInt(12) shl 24)
        }
        val bmp = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
        ShaderBrush(ImageShader(bmp.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
    }
}

/** Small blurred copy of the current background + the window size, so cards can frost it. */
class BackdropInfo(val image: ImageBitmap?, val size: IntSize)

val LocalBackdrop = compositionLocalOf { BackdropInfo(null, IntSize.Zero) }

/** Hexagon (flat top) with softly rounded corners. */
class RoundedHexagon(private val round: Float = 0.24f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = min(size.width / 2f, size.height / 1.7320508f)
        val cx = size.width / 2f
        val cy = size.height / 2f
        val pts = List(6) { i ->
            val a = Math.toRadians(60.0 * i)
            Offset(cx + r * cos(a).toFloat(), cy + r * sin(a).toFloat())
        }
        val path = Path()
        for (i in 0 until 6) {
            val prev = pts[(i + 5) % 6]
            val cur = pts[i]
            val next = pts[(i + 1) % 6]
            val a = Offset(cur.x + (prev.x - cur.x) * round, cur.y + (prev.y - cur.y) * round)
            val b = Offset(cur.x + (next.x - cur.x) * round, cur.y + (next.y - cur.y) * round)
            if (i == 0) path.moveTo(a.x, a.y) else path.lineTo(a.x, a.y)
            path.quadraticBezierTo(cur.x, cur.y, b.x, b.y)
        }
        path.close()
        return Outline.Generic(path)
    }
}

/** Flat frosted panel: light translucent fill + matte grain, no stroke. */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier.clip(shape).background(Color.White.copy(alpha = 0.17f)).drawBehind { drawRect(Grain.brush) },
        content = content
    )
}

@Composable
fun GlassHexButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    GlassSurface(
        modifier.size(46.dp, 40.dp).clickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick
        ),
        RoundedHexagon()
    ) {
        Icon(Icons.Rounded.Settings, "Settings", Modifier.size(16.dp).align(Alignment.Center), tint = Color.White.copy(0.85f))
    }
}

@Composable
fun GlassIcon(
    icon: ImageVector, desc: String, modifier: Modifier = Modifier,
    size: Dp = 18.dp, alpha: Float = 0.95f, onClick: () -> Unit
) {
    Box(
        modifier.size(32.dp).clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null, onClick = onClick
        ),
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
            Box(Modifier.fillMaxSize().background(Color.Black.copy(0.08f)))
        }
    }
}

@Composable
fun Cover(song: Song, modifier: Modifier, shape: Shape) {
    val ctx = LocalContext.current
    var bmp by remember(song.id) { mutableStateOf(CoverLoader.peek(song.id)) }
    val fallback = remember(ctx) {
        runCatching {
            ctx.assets.open("no_cover.png").use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        }.getOrNull()
    }
    LaunchedEffect(song.id) { if (bmp == null) bmp = CoverLoader.load(ctx, song) }
    Box(modifier.clip(shape)) {
        val b = bmp
        if (b != null) {
            val img = remember(b) { b.asImageBitmap() }
            Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (fallback != null) {
            Image(fallback, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MusicNote, null, Modifier.fillMaxSize(0.34f), tint = Color.White.copy(0.5f))
            }
        }
    }
}

/**
 * Proportions measured from the reference: corner = 11% of width, text strip = 27% of width,
 * cover padding = 2.4% of width. t = 0 -> cover fills the card, t = 1 -> cover shrinks up + text.
 */
@Composable
fun SongCard(
    song: Song, t: Float, modifier: Modifier = Modifier,
    title: String = song.title, subtitle: String = song.artist,
    origin: () -> Offset = { Offset.Zero }
) {
    val bd = LocalBackdrop.current
    BoxWithConstraints(modifier) {
        val w = maxWidth
        val h = maxHeight
        val corner = w * 0.11f
        val shape = RoundedCornerShape(corner)
        val strip = maxOf(w * 0.27f, 19.dp)
        val pad = w * 0.024f * t
        val coverH = h - strip * t
        val titleSp = maxOf(w.value * 0.082f, 8f)
        val subSp = maxOf(w.value * 0.055f, 6.5f)
        val shadow = TextStyle(shadow = Shadow(Color.Black.copy(0.30f), Offset(0f, 1f), 3f))
        val rim = Brush.linearGradient(listOf(Color.White.copy(0.5f), Color.White.copy(0.10f)))
        Box(
            Modifier.fillMaxSize().clip(shape).drawBehind {
                // opaque frosted body: the (blurred) background seen through the glass, so cards
                // behind this one never show through sharply
                val o = origin()
                val bw = bd.size.width.toFloat()
                val bh = bd.size.height.toFloat()
                translate(-o.x, -o.y) {
                    val img = bd.image
                    if (img != null && bd.size.width > 0) {
                        drawImage(
                            img, srcSize = IntSize(img.width, img.height), dstSize = bd.size,
                            filterQuality = FilterQuality.High
                        )
                    } else {
                        drawRect(
                            Brush.linearGradient(
                                listOf(Color(0xFFD9922E), Color(0xFF8E2A10), Color(0xFF3A0A0A)),
                                Offset.Zero, Offset(bw, bh)
                            ),
                            size = Size(bw, bh)
                        )
                    }
                    drawRect(Color.Black.copy(0.08f), size = Size(bw, bh))
                }
                drawRect(Color.White.copy(0.20f))
                drawRect(Grain.brush)
            }
        ) {
            Cover(
                song, Modifier.padding(pad).fillMaxWidth().height(coverH - pad * 2),
                RoundedCornerShape(lerp(corner, corner * 0.82f, t))
            )
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .height(strip * t).alpha(t).padding(horizontal = 4.dp),
                Arrangement.Center, Alignment.CenterHorizontally
            ) {
                Text(
                    title, color = Color.White, fontSize = titleSp.sp, lineHeight = (titleSp * 1.25f).sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center, style = shadow
                )
                Text(
                    subtitle, color = Color.White.copy(0.65f), fontSize = subSp.sp, lineHeight = (subSp * 1.25f).sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, style = shadow
                )
            }
        }
        Box(Modifier.fillMaxSize().border(1.dp, rim, shape))
    }
}

@Composable
fun ControlPanel(vm: PlayerViewModel, modifier: Modifier = Modifier) {
    GlassSurface(modifier.fillMaxWidth().fillMaxHeight(), CircleShape) {
        Row(
            Modifier.fillMaxSize().padding(start = 13.dp, end = 6.dp),
            Arrangement.SpaceBetween, Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassIcon(Icons.Rounded.FastRewind, "Previous", Modifier.size(28.dp, 38.dp)) { vm.prev() }
                GlassIcon(
                    if (vm.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    "Play/Pause", Modifier.size(28.dp, 38.dp)
                ) { vm.toggle() }
                GlassIcon(Icons.Rounded.FastForward, "Next", Modifier.size(28.dp, 38.dp)) { vm.next() }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassIcon(
                    Icons.Rounded.Shuffle, "Shuffle", Modifier.size(24.dp, 38.dp),
                    alpha = if (vm.shuffle) 1f else 0.45f
                ) { vm.toggleShuffle() }
                GlassIcon(
                    if (vm.repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    "Repeat", Modifier.size(24.dp, 38.dp),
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
    Row(modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(fmt(vm.position), color = Color.White.copy(0.85f), fontSize = 9.sp)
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
                val r = 5.dp.toPx()
                if (x > 0f) drawLine(Color.White, Offset(0f, y), Offset(x, y), 2.dp.toPx(), StrokeCap.Round)
                drawCircle(Color.White, r, Offset(x.coerceIn(r, size.width - r), y))
            }
        }
        Text(fmt(vm.duration), color = Color.White.copy(0.85f), fontSize = 9.sp)
    }
}

/** Volume line, visually matched to the seek line; tap or drag to change player volume. */
@Composable
fun VolumeBar(vm: PlayerViewModel, modifier: Modifier = Modifier) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val frac = (drag ?: vm.volume).coerceIn(0f, 1f)

    Row(modifier.fillMaxWidth().height(20.dp), verticalAlignment = Alignment.CenterVertically) {
        // Keep the thumb aligned with the seek track between its time labels.
        Spacer(Modifier.width(30.dp))
        Box(
            Modifier.weight(1f).fillMaxHeight().padding(horizontal = 12.dp)
                .pointerInput(Unit) { detectTapGestures { vm.changeVolume(it.x / size.width) } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { drag = (it.x / size.width).coerceIn(0f, 1f) },
                        onDragEnd = { drag?.let { value -> vm.changeVolume(value) }; drag = null },
                        onDragCancel = { drag = null },
                        onHorizontalDrag = { change, _ ->
                            drag = (change.position.x / size.width).coerceIn(0f, 1f)
                        }
                    )
                }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val y = size.height / 2
                val x = size.width * frac
                val r = 5.dp.toPx()
                if (x > 0f) drawLine(Color.White, Offset(0f, y), Offset(x, y), 2.dp.toPx(), StrokeCap.Round)
                drawCircle(Color.White, r, Offset(x.coerceIn(r, size.width - r), y))
            }
        }
        Spacer(Modifier.width(30.dp))
    }
}
