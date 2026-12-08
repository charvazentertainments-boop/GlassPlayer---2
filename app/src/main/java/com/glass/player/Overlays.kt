package com.glass.player

import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

const val APP_NAME = "Glass Player"

/** Start-up screen: logo (res/drawable-nodpi/icon.png) + app name; the library loads behind it. */
@Composable
fun Splash() {
    var go by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { go = true }
    val p by animateFloatAsState(if (go) 1f else 0f, tween(900, easing = FastOutSlowInEasing), label = "splash")
    val inf = rememberInfiniteTransition(label = "loader")
    val x by inf.animateFloat(
        0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "x"
    )
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF1C1715), Color(0xFF090706))))
            .pointerInput(Unit) { detectTapGestures { } },
        Alignment.Center
    ) {
        Column(Modifier.offset(y = (-16).dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painterResource(R.drawable.icon), null,
                Modifier.size(92.dp).clip(RoundedCornerShape(22.dp)).graphicsLayer {
                    alpha = p
                    val s = 0.88f + 0.12f * p
                    scaleX = s; scaleY = s
                }
            )
            Spacer(Modifier.height(22.dp))
            Text(
                APP_NAME.uppercase(), color = Color.White.copy(0.88f), fontSize = 13.sp,
                fontWeight = FontWeight.Light, letterSpacing = 5.sp, modifier = Modifier.graphicsLayer { alpha = p }
            )
            Spacer(Modifier.height(16.dp))
            Box(Modifier.width(44.dp).height(1.5.dp).clip(CircleShape).background(Color.White.copy(0.14f))) {
                Box(Modifier.offset(x = (58f * x - 14f).dp).width(14.dp).fillMaxHeight().background(Color.White.copy(0.75f)))
            }
        }
    }
}

@Composable
private fun DialogBox(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier.widthIn(max = 300.dp).fillMaxWidth().clip(shape)
            .background(Color(0xF0201C1B)).drawBehind { drawRect(Grain.brush) }
            .border(1.dp, Color.White.copy(0.14f), shape).padding(18.dp),
        content = content
    )
}

@Composable
private fun MenuItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onClick() }.padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = Color.White.copy(0.85f))
        Spacer(Modifier.width(12.dp))
        Text(label, color = Color.White, fontSize = 13.sp)
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(label.uppercase(), color = Color.White.copy(0.55f), fontSize = 8.5.sp, letterSpacing = 1.sp)
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(0.10f)).padding(horizontal = 12.dp),
            Alignment.CenterStart
        ) {
            BasicTextField(
                value, onChange, Modifier.fillMaxWidth(), singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                cursorBrush = SolidColor(Color.White)
            )
        }
    }
}

/** Long-press menu of the playing song: custom cover + edit title / artist / album. */
@Composable
fun SongMenu(vm: PlayerViewModel, song: Song, onPickCover: () -> Unit, onDismiss: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss) {
        DialogBox {
            if (!editing) {
                Text(song.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(song.artist, color = Color.White.copy(0.6f), fontSize = 10.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp))
                MenuItem(Icons.Rounded.Image, "Change cover image") { onPickCover(); onDismiss() }
                if (song.coverPath != null)
                    MenuItem(Icons.Rounded.Restore, "Use original cover") { vm.resetCover(song); onDismiss() }
                MenuItem(Icons.Rounded.Edit, "Edit title, artist, album") { editing = true }
                if (vm.isEdited(song))
                    MenuItem(Icons.Rounded.Restore, "Restore original info") { vm.resetInfo(song); onDismiss() }
            } else {
                var title by remember { mutableStateOf(song.title) }
                var artist by remember { mutableStateOf(song.artist) }
                var album by remember { mutableStateOf(song.album) }
                Text("EDIT INFO", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Spacer(Modifier.height(12.dp))
                Field("Title", title) { title = it }
                Spacer(Modifier.height(10.dp))
                Field("Artist", artist) { artist = it }
                Spacer(Modifier.height(10.dp))
                Field("Album", album) { album = it }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), Arrangement.End) {
                    Text("Cancel", color = Color.White.copy(0.7f), fontSize = 12.sp,
                        modifier = Modifier.clip(CircleShape).clickable { onDismiss() }.padding(horizontal = 14.dp, vertical = 8.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(CircleShape).background(Color.White.copy(0.22f))
                            .clickable { vm.editInfo(song, title, artist, album); onDismiss() }
                            .padding(horizontal = 18.dp, vertical = 8.dp))
                }
            }
        }
    }
}
