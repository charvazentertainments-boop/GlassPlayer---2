package com.glass.player

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Find free (Creative Commons / public domain) music online and add it to the library. */
@Composable
fun WebScreen(vm: PlayerViewModel, onBack: () -> Unit) {
    val m = LocalMetrics.current
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf(vm.webQuery) }
    val source = vm.webSource
    var idDraft by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    // search 600 ms after the typing stops (or on the keyboard's search key)
    LaunchedEffect(query, source, vm.jamendoId) {
        if (query.trim().length >= 2) { delay(600); vm.searchWeb(query, source) } else vm.clearWeb()
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, start = m.listMargin - 8.dp, end = m.listMargin).height(32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassIcon(Icons.Rounded.ArrowBackIosNew, "Back", size = 17.dp, alpha = 0.85f) { onBack() }
            GlassSurface(Modifier.weight(1f).height(28.dp), CircleShape) {
                Row(Modifier.fillMaxSize().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, Modifier.size(14.dp), tint = Color.White.copy(0.7f))
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f), Alignment.CenterStart) {
                        if (query.isEmpty()) Text("Song, artist or album", color = Color.White.copy(0.5f), fontSize = 11.sp)
                        BasicTextField(
                            query, { query = it }, Modifier.fillMaxWidth().focusRequester(focus),
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 11.sp),
                            cursorBrush = SolidColor(Color.White),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { vm.searchWeb(query, source) })
                        )
                    }
                    if (query.isNotEmpty()) GlassIcon(Icons.Rounded.Close, "Clear", Modifier.size(28.dp), size = 14.dp) { query = "" }
                }
            }
        }
        Row(
            Modifier.padding(start = m.listMargin, end = m.listMargin, top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("Stores" to 2, "Jamendo · free" to 0, "Archive · free" to 1).forEach { (label, i) ->
                val sel = i == source
                Box(
                    Modifier.clip(CircleShape).background(Color.White.copy(if (sel) 0.30f else 0.10f))
                        .clickable { vm.changeWebSource(i) }.padding(horizontal = 12.dp, vertical = 5.dp)
                ) { Text(label, color = Color.White, fontSize = 10.5.sp) }
            }
        }
        Text(
            if (source == 2) "All released music. Opens the official store or streaming page (no download)."
            else "Free and Creative Commons music only - you can download these.",
            color = Color.White.copy(0.5f), fontSize = 9.sp,
            modifier = Modifier.padding(start = m.listMargin, end = m.listMargin, top = 8.dp)
        )
        if (source == 2 && query.trim().length >= 2) Row(
            Modifier.padding(start = m.listMargin, end = m.listMargin, top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val term = Uri.encode(query.trim())
            listOf(
                "YouTube Music" to "https://music.youtube.com/search?q=$term",
                "Spotify" to "https://open.spotify.com/search/$term",
                "Beeptunes (فارسی)" to "https://beeptunes.com"
            ).forEach { (label, url) ->
                Box(
                    Modifier.clip(CircleShape).background(Color.White.copy(0.10f))
                        .clickable { openLink(ctx, url) }.padding(horizontal = 11.dp, vertical = 5.dp)
                ) { Text("$label ↗", color = Color.White, fontSize = 10.sp) }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                source == 0 && vm.jamendoId.isBlank() -> Box(Modifier.padding(horizontal = m.listMargin, vertical = 16.dp)) {
                    GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(16.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Jamendo needs a free client ID", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "1. Open developer.jamendo.com and sign in.\n2. Create an application.\n3. Copy its Client ID and paste it here.",
                                color = Color.White.copy(0.7f), fontSize = 10.sp
                            )
                            Field("Client ID", idDraft) { idDraft = it }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Open Jamendo", color = Color.White, fontSize = 10.5.sp,
                                    modifier = Modifier.clip(CircleShape).background(Color.White.copy(0.12f)).clickable {
                                        ctx.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse("https://developer.jamendo.com/v3.0"))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }.padding(horizontal = 13.dp, vertical = 6.dp))
                                Text("Save", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clip(CircleShape).background(Color.White.copy(if (idDraft.isBlank()) 0.08f else 0.24f))
                                        .clickable(enabled = idDraft.isNotBlank()) { vm.changeJamendoId(idDraft) }
                                        .padding(horizontal = 16.dp, vertical = 6.dp))
                            }
                        }
                    }
                }
                query.trim().length < 2 -> Hint("Type a song, artist or album name to search.")
                vm.webLoading -> Box(Modifier.fillMaxSize(), Alignment.Center) { LoadingLine() }
                vm.webError != null -> Hint(vm.webError ?: "")
                vm.webResults.isEmpty() -> Hint(
                    if (source == 2) "Nothing found for \"${query.trim()}\"."
                    else "No free track matches \"${query.trim()}\".\nWell-known commercial songs are only in the Stores tab."
                )
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = m.listMargin, end = m.listMargin, top = 14.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(vm.webResults, key = { it.id }) { t ->
                        WebRow(t, vm.downloads[t.id]) { if (t.source == "Store") openLink(ctx, t.pageUrl) else vm.downloadWeb(t) }
                    }
                }
            }
        }
    }
}

private fun openLink(ctx: android.content.Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
    }
}

@Composable
private fun Hint(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
        Text(text, color = Color.White.copy(0.6f), fontSize = 11.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun LoadingLine() {
    val inf = rememberInfiniteTransition(label = "web")
    val x by inf.animateFloat(
        0f, 1f, infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart), label = "x"
    )
    Box(Modifier.width(56.dp).height(2.dp).clip(CircleShape).background(Color.White.copy(0.14f))) {
        Box(Modifier.offset(x = (70f * x - 14f).dp).width(14.dp).fillMaxHeight().background(Color.White.copy(0.8f)))
    }
}

@Composable
private fun WebImage(url: String?, modifier: Modifier) {
    val bmp by produceState<ImageBitmap?>(WebMusic.cachedImage(url)?.asImageBitmap(), url) {
        if (value == null && url != null) value = WebMusic.image(url)?.asImageBitmap()
    }
    Box(modifier.background(Color.White.copy(0.12f)), Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.MusicNote, null, Modifier.size(18.dp), tint = Color.White.copy(0.5f))
    }
}

@Composable
private fun WebRow(t: WebTrack, st: DlState?, onDownload: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val sub = buildString {
        if (t.artist.isNotBlank()) append(t.artist)
        if (t.durationSec > 0) { if (isNotEmpty()) append(" · "); append(fmt(t.durationSec * 1000L)) }
        if (isNotEmpty()) append(" · ")
        append(t.license)
    }
    Row(
        Modifier.fillMaxWidth().height(58.dp).clip(shape)
            .drawBehind { drawRect(Color.White.copy(0.11f)); drawRect(Grain.brush) }.padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        WebImage(t.imageUrl, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(top = 3.dp)) {
            Text(t.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(st?.error ?: sub, color = if (st?.error != null) Color(0xFFFF8A80) else Color.White.copy(0.6f),
                fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(6.dp))
        val blocked = t.source == "Jamendo" && t.audioUrl.isEmpty()
        Box(
            Modifier.size(38.dp).clip(CircleShape)
                .clickable(enabled = !blocked && (st == null || st.error != null)) { onDownload() },
            Alignment.Center
        ) {
            when {
                st?.done == true -> Icon(Icons.Rounded.CheckCircle, "Added", Modifier.size(22.dp), tint = Color.White)
                st != null && st.error == null -> Ring(st.progress)
                else -> Icon(
                    if (t.source == "Store") Icons.Rounded.OpenInNew
                    else if (st?.error != null) Icons.Rounded.ErrorOutline else Icons.Rounded.Download,
                    if (blocked) "Download not allowed" else "Download", Modifier.size(22.dp),
                    tint = Color.White.copy(if (blocked) 0.25f else 0.92f)
                )
            }
        }
    }
}

@Composable
private fun Ring(p: Float) {
    Canvas(Modifier.size(22.dp)) {
        val sw = 2.dp.toPx()
        val s = Size(size.width - sw, size.height - sw)
        val tl = Offset(sw / 2, sw / 2)
        drawArc(Color.White.copy(0.25f), 0f, 360f, false, tl, s, style = Stroke(sw))
        drawArc(Color.White, -90f, 360f * p, false, tl, s, style = Stroke(sw, cap = StrokeCap.Round))
    }
}
