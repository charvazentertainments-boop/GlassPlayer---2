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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlin.math.roundToInt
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
    var bmp by remember(song.id, song.coverPath) { mutableStateOf(CoverLoader.peek(song.id)) }
    LaunchedEffect(song.id, song.coverPath) { if (bmp == null) bmp = CoverLoader.load(ctx, song) }
    Box(modifier.clip(shape)) {
        val b = bmp
        if (b != null) {
            val img = remember(b) { b.asImageBitmap() }
            Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MusicNote, null, Modifier.fillMaxSize(0.34f), tint = Color.White.copy(0.5f))
            }
        }
    }
}

private val CardRim = Brush.linearGradient(listOf(Color.White.copy(0.5f), Color.White.copy(0.10f)))
private val TextShadow = TextStyle(shadow = Shadow(Color.Black.copy(0.30f), Offset(0f, 1f), 3f))

/**
 * Proportions measured from the reference: corner = 11% of width, text strip = 27% of width.
 * The cover is always inset from the card edges. t = 0 -> no text, t = 1 -> text strip below the cover.
 * [w]/[h] are only used for the proportions (the caller sets the real size on [modifier]).
 * [opaque] = frosted body that shows a copy of the blurred background (needed only where cards overlap).
 * progress != null draws a thin white line along the card outline (clockwise from top centre).
 */
@Composable
fun SongCard(
    song: Song, t: Float, w: Dp, h: Dp, modifier: Modifier = Modifier,
    title: String = song.title, subtitle: String = song.artist,
    opaque: Boolean = false,
    origin: () -> Offset = { Offset.Zero },
    progress: (() -> Float)? = null
) {
    val bd = LocalBackdrop.current
    val corner = w * 0.11f
    val shape = RoundedCornerShape(corner)
    val strip = maxOf(w * 0.27f, 19.dp)
    val pad = w * 0.03f
    val coverH = h - strip * t
    val titleSp = maxOf(w.value * 0.082f, 8f)
    val subSp = maxOf(w.value * 0.055f, 6.5f)
    Box(modifier) {
        Box(
            Modifier.fillMaxSize().clip(shape).drawBehind {
                if (opaque) {
                    // the (blurred) background seen through the glass, so cards behind never show through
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
                }
                drawRect(Color.White.copy(0.20f))
                drawRect(Grain.brush)
            }
        ) {
            Cover(
                song, Modifier.padding(pad).fillMaxWidth().height(coverH - pad * 2),
                RoundedCornerShape(corner * 0.75f)
            )
            if (t > 0.01f) {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .height(strip * t).alpha(t).padding(horizontal = 4.dp),
                    Arrangement.Center, Alignment.CenterHorizontally
                ) {
                    Text(
                        title, color = Color.White, fontSize = titleSp.sp, lineHeight = (titleSp * 1.25f).sp,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center, style = TextShadow
                    )
                    Text(
                        subtitle, color = Color.White.copy(0.65f), fontSize = subSp.sp, lineHeight = (subSp * 1.25f).sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, style = TextShadow
                    )
                }
            }
        }
        Box(Modifier.fillMaxSize().border(1.dp, CardRim, shape))
        if (progress != null) {
            Canvas(Modifier.fillMaxSize()) {
                val f = progress().coerceIn(0f, 1f)
                if (f > 0.001f) {
                    val sw = 2.dp.toPx()
                    val inset = sw / 2f
                    val wd = size.width - sw
                    val ht = size.height - sw
                    val r = (corner.toPx() - inset).coerceAtLeast(1f)
                    val path = Path().apply {
                        moveTo(inset + wd / 2f, inset)
                        lineTo(inset + wd - r, inset)
                        arcTo(Rect(inset + wd - 2 * r, inset, inset + wd, inset + 2 * r), -90f, 90f, false)
                        lineTo(inset + wd, inset + ht - r)
                        arcTo(Rect(inset + wd - 2 * r, inset + ht - 2 * r, inset + wd, inset + ht), 0f, 90f, false)
                        lineTo(inset + r, inset + ht)
                        arcTo(Rect(inset, inset + ht - 2 * r, inset + 2 * r, inset + ht), 90f, 90f, false)
                        lineTo(inset, inset + r)
                        arcTo(Rect(inset, inset, inset + 2 * r, inset + 2 * r), 180f, 90f, false)
                        close()
                    }
                    val pm = PathMeasure()
                    pm.setPath(path, false)
                    val seg = Path()
                    pm.getSegment(0f, pm.length * f, seg, true)
                    drawPath(seg, Color.White, style = Stroke(sw, cap = StrokeCap.Round))
                }
            }
        }
    }
}

/** Card of the LISTS tab that creates a new playlist. */
@Composable
fun NewTile(w: Dp, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(w * 0.11f)
    Box(
        modifier.clip(shape).drawBehind { drawRect(Color.White.copy(0.14f)); drawRect(Grain.brush) }
            .border(1.dp, CardRim, shape),
        Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.Add, "New playlist", Modifier.size(26.dp), tint = Color.White.copy(0.85f))
            Spacer(Modifier.height(4.dp))
            Text("New playlist", color = Color.White.copy(0.85f), fontSize = 8.sp)
        }
    }
}

/** One row of the "list" view mode: no image, just title and info. */
@Composable
fun SongRow(
    title: String, sub: String, active: Boolean, selecting: Boolean, selected: Boolean,
    modifier: Modifier = Modifier, progress: (() -> Float)? = null
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier.fillMaxWidth().height(46.dp).clip(shape)
            .drawBehind { drawRect(Color.White.copy(if (active) 0.24f else 0.11f)); drawRect(Grain.brush) }
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                Icon(
                    if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
                    Modifier.size(17.dp), tint = Color.White.copy(0.9f)
                )
                Spacer(Modifier.width(10.dp))
            }
            // the font has more empty space below the baseline than above the capitals;
            // a small top padding makes the space above and below the two lines look equal
            Column(Modifier.weight(1f).padding(top = 5.dp)) {
                Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextShadow)
                Text(sub, color = Color.White.copy(0.6f), fontSize = 10.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (progress != null) {
            Canvas(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.dp)) {
                drawLine(Color.White, Offset(0f, size.height / 2), Offset(size.width * progress().coerceIn(0f, 1f), size.height / 2), size.height)
            }
        }
    }
}

/** Round profile picture (or a person icon). */
@Composable
fun Avatar(path: String, version: Int, size: Dp, modifier: Modifier = Modifier) {
    val bmp = remember(path, version) {
        if (path.isEmpty()) null else try { BitmapFactory.decodeFile(path)?.asImageBitmap() } catch (e: Exception) { null }
    }
    Box(
        modifier.size(size).clip(CircleShape).background(Color.White.copy(0.18f)),
        Alignment.Center
    ) {
        if (bmp != null) Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.Person, null, Modifier.size(size * 0.55f), tint = Color.White.copy(0.7f))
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

/** Shared look of the seek and volume bars: white line up to the value, round thumb. */
@Composable
private fun LineBar(modifier: Modifier, frac: Float) {
    Canvas(modifier) {
        val y = size.height / 2
        val x = size.width * frac.coerceIn(0f, 1f)
        val r = 5.dp.toPx()
        if (x > 0f) drawLine(Color.White, Offset(0f, y), Offset(x, y), 2.dp.toPx(), StrokeCap.Round)
        drawCircle(Color.White, r, Offset(x.coerceIn(r, size.width - r), y))
    }
}

/** Played part = white line, unplayed part invisible but still tappable / draggable. */
@Composable
fun SeekBar(vm: PlayerViewModel, modifier: Modifier = Modifier) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val frac = drag ?: (vm.position.toFloat() / vm.duration.coerceAtLeast(1L))
    Row(modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(fmt(vm.position), color = Color.White.copy(0.85f), fontSize = 9.sp, modifier = Modifier.width(26.dp))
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
        ) { LineBar(Modifier.fillMaxSize(), frac) }
        Text(fmt(vm.duration), color = Color.White.copy(0.85f), fontSize = 9.sp,
            modifier = Modifier.width(26.dp), textAlign = TextAlign.End)
    }
}

/** Appears under the seek bar while the volume changes, then fades away. Same graphics as the seek bar. */
@Composable
fun VolumeBar(vm: PlayerViewModel, modifier: Modifier = Modifier) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val frac = drag ?: vm.volume
    Row(modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(26.dp), Alignment.CenterStart) {
            Icon(
                if (frac <= 0.01f) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, "Volume",
                Modifier.size(13.dp), tint = Color.White.copy(0.85f)
            )
        }
        Box(
            Modifier.weight(1f).fillMaxHeight().padding(horizontal = 12.dp)
                .pointerInput(Unit) { detectTapGestures { vm.updateVolume(it.x / size.width) } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { val f = (it.x / size.width).coerceIn(0f, 1f); drag = f; vm.updateVolume(f) },
                        onDragEnd = { drag = null },
                        onDragCancel = { drag = null },
                        onHorizontalDrag = { change, _ ->
                            val f = (change.position.x / size.width).coerceIn(0f, 1f)
                            drag = f; vm.updateVolume(f)
                        }
                    )
                }
        ) { LineBar(Modifier.fillMaxSize(), frac) }
        Text("${(frac * 100).roundToInt()}", color = Color.White.copy(0.85f), fontSize = 9.sp,
            modifier = Modifier.width(26.dp), textAlign = TextAlign.End)
    }
}
